package com.sudhansh6.lumo

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import java.security.MessageDigest
import java.util.Locale

internal enum class MindDecision { ADD, UPDATE, DELETE, NOOP }

@Serializable
internal data class MindCandidate(
    val id: String, val folder: String, val title: String, val text: String, val source: MindSource,
    val observedAt: Long, val expiresAt: Long? = null, val confidence: Double = .7, val forget: Boolean = false,
    // Older staged candidates came from unrequested source text. Never promote those after upgrade.
    val requested: Boolean = false
)

internal object MindLearning {
    private val explicitPreference = Regex("^(?:remember(?: that)?[ ,]+)?(?:i (?:now )?prefer|my preference is) (.{1,65}?) for (.{1,42})$", RegexOption.IGNORE_CASE)
    private val simplePreference = Regex("^(?:remember(?: that)?[ ,]+)?i (?:now )?prefer (.{1,65})$", RegexOption.IGNORE_CASE)
    private val home = Regex("^(?:remember(?: that)?[ ,]+)?(?:my home city is|i (?:now )?live in) (.{1,60})$", RegexOption.IGNORE_CASE)
    private val routine = Regex("^(?:remember(?: that)?[ ,]+)?i (.{1,65}?) every (.{1,35})$", RegexOption.IGNORE_CASE)
    private val person = Regex("^(?:remember(?: that)?[ ,]+)?my (?:colleague|teammate) ([\\p{L}][\\p{L} .'-]{0,38}) (?:works on|handles) (.{1,65})$", RegexOption.IGNORE_CASE)
    private val forget = Regex("^forget (?:my )?(preference for|home city|routine for|person)(?: (.+))?$", RegexOption.IGNORE_CASE)
    private val safePart = Regex("[\\p{L}\\p{N}][\\p{L}\\p{N} .,'’&()-]*")
    private val unsafe = Regex("(?i)\\b(?:password|passcode|otp|api key|secret|card number|pin code|verification code)\\b")
    private const val DAY = 86_400_000L

    private val requestPrefix = Regex("(?i)^(?:remember(?: that)?[ ,]+(?:i|my)\\b|forget (?:my )?(?:preference for|home city|routine for|person)\\b)")
    fun isRequest(text: String) = requestPrefix.containsMatchIn(text.trimStart())

    /** One deliberate first-person command. Never parse quoted lines, a note delta, or a connector preview. */
    fun request(text: String, at: Long): MindCandidate? {
        val line = text.trim().trimEnd('.', '!')
        if (!isRequest(line) || text.length !in 6..170 || text.any(Char::isISOControl) || unsafe.containsMatchIn(line) ||
            PrivacyPatterns.find(line)?.isEmpty() != true) return null
        fun make(folder: String, key: String, title: String, value: String, ttl: Int? = null, remove: Boolean = false): MindCandidate? {
            if (!key.matches(safePart) || !title.matches(safePart) || !remove && !value.matches(safePart)) return null
            return MindCandidate(id(folder, key), folder, title, value, MindSource.ASK, at, ttl?.let { at + DAY * it },
                confidence = 1.0, forget = remove, requested = true)
        }
        forget.matchEntire(line)?.let { match ->
            val topic = match.groupValues[2].trim()
            val (folder, key) = when (match.groupValues[1].lowercase(Locale.ROOT)) {
                "home city" -> if (topic.isEmpty()) "places" to "home city" else return null
                "routine for" -> "routines" to topic
                "person" -> "people" to topic
                else -> "prefs" to topic
            }
            return make(folder, key, key, "", remove = true)
        }
        home.matchEntire(line)?.let { return make("places", "home city", "Home city", it.groupValues[1]) }
        explicitPreference.matchEntire(line)?.let {
            val (value, topic) = it.destructured
            return make("prefs", topic, topic, value)
        }
        simplePreference.matchEntire(line)?.let {
            val value = it.groupValues[1]
            val key = if (Regex("(?i)\\b(tea|coffee|espresso|latte|water)\\b").containsMatchIn(value)) "drink" else value
            return make("prefs", key, key, value)
        }
        person.matchEntire(line)?.let { val (who, work) = it.destructured; return make("people", who, who, work, 120) }
        routine.matchEntire(line)?.let { val (what, whenText) = it.destructured; return make("routines", whenText, whenText, what, 60) }
        return null
    }

    fun decide(old: MindMemory?, next: MindCandidate, now: Long): MindDecision = when {
        next.forget -> if (old != null && next.requested && next.source == MindSource.ASK && next.observedAt >= old.updatedAtMillis) MindDecision.DELETE else MindDecision.NOOP
        (next.expiresAt ?: Long.MAX_VALUE) <= now -> MindDecision.NOOP
        old == null -> MindDecision.ADD
        next.observedAt < old.updatedAtMillis -> MindDecision.NOOP
        old.status == MindMemoryStatus.CONFIRMED && !next.requested -> MindDecision.NOOP
        old.status != MindMemoryStatus.CONFIRMED && next.requested -> MindDecision.UPDATE
        normalize(old.text) == normalize(next.text) && !(old.expiresAtMillis != null && next.expiresAt != null && next.expiresAt > old.expiresAtMillis) -> MindDecision.NOOP
        else -> MindDecision.UPDATE
    }

    fun id(folder: String, key: String): String = "$folder-${digest(normalize(key))}"
    fun normalize(text: String): String = text.trim().lowercase(Locale.ROOT).replace(Regex("\\s+"), " ")
    fun digest(value: String): String = MessageDigest.getInstance("SHA-256").digest(value.encodeToByteArray()).take(10).joinToString("") { "%02x".format(it) }

    suspend fun curate(context: Context): MindConsolidation {
        val files = context.filesDir
        var engine: OnDeviceEmbedder? = null
        var triedEngine = false
        suspend fun vector(text: String): FloatArray? {
            if (!triedEngine) { triedEngine = true; engine = runCatching { OnDeviceEmbedder(context) }.getOrNull() }
            return try { engine?.embed(text) } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { null }
        }
        val decisions = mutableMapOf<MindDecision, Int>()
        try {
            val now = System.currentTimeMillis()
            MindFiles.purgeExpired(files, now).forEach { id ->
                decisions[MindDecision.DELETE] = decisions.getOrDefault(MindDecision.DELETE, 0) + 1
                SearchIndex.delete(context, mindId(id))
            }
            for ((pendingId, candidate) in MindFiles.pending(files, limit = 24)) {
                // Replay the exact requested topic, never merge/delete another similar-sounding fact.
                val (decision, memoryId) = MindFiles.consolidate(files, pendingId, candidate, now)
                decisions[decision] = decisions.getOrDefault(decision, 0) + 1
                if (decision == MindDecision.DELETE && memoryId != null) SearchIndex.delete(context, mindId(memoryId))
                if (decision == MindDecision.ADD || decision == MindDecision.UPDATE) {
                    MindFiles.activeMemories(files, now).firstOrNull { it.id == memoryId }?.let { memory -> index(context, memory, vector(memory.title)) }
                }
            }
            // Repair the projection if a previous worker stopped between a file commit and indexing.
            val active = MindFiles.activeMemories(files, now)
            SearchIndex.removeStaleMindRows(context, active.map { mindId(it.id) }.toSet())
            for (memory in active.take(64)) {
                if (SearchIndex.getById(context, mindId(memory.id)) == null) index(context, memory, vector(memory.title))
            }
            return MindConsolidation(decisions, MindSkills.offer(MindFiles.readyRoot(files), now))
        } finally { engine?.close() }
    }

    fun index(context: Context, memory: MindMemory, vector: FloatArray?) {
        SearchIndex.upsert(context, SearchHit(mindId(memory.id), memory.title, memory.text, SearchIndex.MIND_SOURCE, "mind/memories/${memory.id}.md"), memory.updatedAtMillis)
        if (vector != null) SearchIndex.saveVector(context, mindId(memory.id), vector)
    }

    fun mindId(id: String) = "mind:$id"
}

internal data class MindConsolidation(val decisions: Map<MindDecision, Int>, val offered: String?) {
    fun receipt(): String {
        val changes = listOf(MindDecision.ADD to "added", MindDecision.UPDATE to "updated", MindDecision.DELETE to "removed")
            .mapNotNull { (action, label) -> decisions[action]?.takeIf { it > 0 }?.let { "$it $label" } }
        return when {
            changes.isNotEmpty() -> changes.joinToString(" · ")
            decisions.isEmpty() -> "No new memories to review."
            else -> "No memories changed."
        }
    }
}
