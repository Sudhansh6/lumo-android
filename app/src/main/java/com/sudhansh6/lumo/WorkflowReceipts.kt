package com.sudhansh6.lumo

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** Local metadata only. There is deliberately no field for a source label, URL, record identifier, or content. */
internal object WorkflowReceipts {
    private const val MAX_ROWS = 48
    private const val TTL_MINUTES = 3L * 24 * 60
    private const val MAX_FILE_BYTES = 12_288L
    private const val MAX_COUNT = 200
    private val lock = Any()
    private val token = Regex("[a-f0-9]{32}")

    enum class Kind { NATIVE_NOTICE }
    enum class Origin { HOME_EVALUATION, AGENT_INSPECTION, MIND_BACKGROUND }
    enum class State { EVALUATED, UNAVAILABLE, SOURCE_CHANGED, OVER_LIMIT }

    data class Metrics(val active: Int = 0, val eligible: Int = 0, val replyControls: Int = 0,
                       val stale: Int = 0, val unknownTime: Int = 0, val ambiguous: Int = 0) {
        init {
            require(active in 0..MAX_COUNT && listOf(eligible, replyControls, stale, unknownTime, ambiguous).all { it in 0..active })
            require(replyControls <= eligible && eligible + stale + unknownTime + ambiguous <= active)
        }
    }
    data class Receipt(val kind: Kind, val origin: Origin, val sourceToken: String, val configRevision: Long,
                       val minute: Long, val state: State, val metrics: Metrics,
                       val snapshotMs: Int, val evaluationMs: Int, val proof: String? = null) {
        init {
            require(sourceToken.matches(token) && configRevision >= 0 && minute > 0)
            require(snapshotMs in 0..60_000 && evaluationMs in 0..60_000)
            require(state == State.EVALUATED || metrics == Metrics())
            require((origin == Origin.MIND_BACKGROUND) == (proof != null))
            require(proof == null || proof.matches(token))
        }
    }

    private fun directory(filesDir: File) = File(filesDir, "workflow-inspection")
    private fun key(dir: File, create: Boolean): ByteArray? {
        val secret = File(dir, "local-key")
        if (!secret.isFile && create) {
            dir.mkdirs()
            val random = ByteArray(32).also(SecureRandom()::nextBytes)
            write(secret, random)
        }
        return secret.takeIf { it.isFile && it.length() == 32L }?.readBytes()
    }

    private fun sourceToken(dir: File, sourceKey: String, create: Boolean): String? {
        require(sourceKey.length in 1..200)
        val key = key(dir, create) ?: return null
        return MessageDigest.getInstance("SHA-256").apply { update(key) }.digest(sourceKey.toByteArray(Charsets.UTF_8))
            .take(16).joinToString("") { "%02x".format(it) }
    }

    fun record(filesDir: File, kind: Kind, origin: Origin, sourceKey: String, configRevision: Long,
               now: Long, state: State, metrics: Metrics, snapshotMs: Int, evaluationMs: Int,
               evidence: Map<String, String>? = null): Boolean = synchronized(lock) {
        runCatching {
            val dir = directory(filesDir)
            val minute = now / 60_000
            val id = sourceToken(dir, sourceKey, create = true) ?: return false
            if ((origin == Origin.MIND_BACKGROUND) != (evidence != null)) return false
            val proof = evidence?.let { entries ->
                require(entries.size <= 200)
                val mac = Mac.getInstance("HmacSHA256")
                mac.init(SecretKeySpec(requireNotNull(key(dir, create = false)), "HmacSHA256"))
                fun field(value: String) {
                    val bytes = value.toByteArray(Charsets.UTF_8)
                    require(bytes.size <= 4096)
                    mac.update(java.nio.ByteBuffer.allocate(4).putInt(bytes.size).array())
                    mac.update(bytes)
                }
                field("background-evidence-v1")
                field(id)
                entries.toSortedMap().forEach { (key, revision) -> field(key); field(revision) }
                mac.doFinal().take(16).joinToString("") { "%02x".format(it) }
            }
            val row = Receipt(kind, origin, id, configRevision, minute, state, metrics,
                snapshotMs.coerceIn(0, 60_000), evaluationMs.coerceIn(0, 60_000), proof)
            val file = File(dir, "receipts-v1.tsv")
            val current = read(file, minute)
            val previous = current.lastOrNull { it.kind == kind && it.origin == origin && it.sourceToken == id }
            // Home recomposition can repeat an unchanged proof. Do not fill history or write on every render.
            if (previous != null && previous.configRevision == configRevision && previous.state == state &&
                previous.metrics == metrics && (if (proof != null) previous.proof == proof else previous.minute == minute)) return false
            val updated = (current + row).takeLast(MAX_ROWS)
            write(file, updated.joinToString("\n", postfix = "\n", transform = ::encode).toByteArray(Charsets.UTF_8))
            true
        }.getOrDefault(false)
    }

    /** Only enabled scopes reappear in Mind; disabling a workflow does not resurrect old evidence. */
    fun recent(filesDir: File, sources: Set<String>, now: Long): List<Pair<String, Receipt>> = synchronized(lock) {
        runCatching {
            if (sources.isEmpty()) return emptyList()
            val dir = directory(filesDir)
            val ids = sources.mapNotNull { key -> sourceToken(dir, key, create = false)?.let { it to key } }.toMap()
            read(File(dir, "receipts-v1.tsv"), now / 60_000).asReversed().mapNotNull { row ->
                ids[row.sourceToken]?.let { it to row }
            }
        }.getOrDefault(emptyList())
    }

    private fun read(file: File, minute: Long): List<Receipt> {
        if (!file.isFile || file.length() !in 1..MAX_FILE_BYTES) return emptyList()
        return file.readLines().takeLast(MAX_ROWS).mapNotNull(::decode)
            .filter { it.minute in (minute - TTL_MINUTES + 1)..minute }
    }

    private fun encode(row: Receipt) = with(row) {
        listOf(kind, origin, sourceToken, configRevision, minute, state, metrics.active, metrics.eligible,
            metrics.replyControls, metrics.stale, metrics.unknownTime, metrics.ambiguous, snapshotMs, evaluationMs).joinToString("\t") +
            (proof?.let { "\t$it" } ?: "")
    }

    private fun decode(line: String): Receipt? = runCatching {
        val fields = line.split('\t')
        require(fields.size in 14..15)
        Receipt(Kind.valueOf(fields[0]), Origin.valueOf(fields[1]), fields[2], fields[3].toLong(), fields[4].toLong(),
            State.valueOf(fields[5]), Metrics(fields[6].toInt(), fields[7].toInt(), fields[8].toInt(), fields[9].toInt(),
                fields[10].toInt(), fields[11].toInt()), fields[12].toInt(), fields[13].toInt(), fields.getOrNull(14))
    }.getOrNull()

    private fun write(file: File, bytes: ByteArray) {
        val temp = File(file.parentFile, "${file.name}.tmp")
        try {
            temp.writeBytes(bytes)
            Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } finally { temp.delete() }
    }
}
