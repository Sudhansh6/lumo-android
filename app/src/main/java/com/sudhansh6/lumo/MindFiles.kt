package com.sudhansh6.lumo

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import java.nio.file.Files
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

/** Disk projection under filesDir/mind. This code does not ingest source text or do network I/O. */
internal object MindFiles {
    const val ADVANCED_LEARNING_ENABLED = true
    private val json = Json { ignoreUnknownKeys = true }
    private const val MAX_ENTRY_BYTES = 16_384L
    private const val MAX_EPISODE_BYTES = 524_288L
    private val lock = Any()
    private val dirs = listOf("system", "memories", "memories/people", "memories/places", "memories/routines", "memories/prefs", "episodes", "skills", "docs")
    private val idPattern = Regex("[a-z0-9][a-z0-9_-]{0,63}")
    private val dayFile = Regex("\\d{4}-\\d{2}-\\d{2}\\.md")
    private const val EPISODE_HEADER = "# Episodes\n\n"

    // One process-local Settings hint. No history, payload, or source-item identifier.
    private var latestSignal: Pair<File, MindSignal>? = null
    private enum class Topic(val wire: String, val source: MindSource) {
        NOTIFICATION("notification.posted", MindSource.NOTIFICATION), CALENDAR("calendar.changed", MindSource.CALENDAR),
        NOTE_SAVED("note.saved", MindSource.NOTE), NOTE_EDITED("note.edited", MindSource.NOTE),
        TRANSCRIPT("transcript.ready", MindSource.NOTE), ASK("ask.turn", MindSource.ASK), IMPORT("context.web", MindSource.IMPORT),
        LOCAL_IMPORT("mind.imported", MindSource.IMPORT), SILENT_ON(SILENT_EVENT, MindSource.CONTROLS)
    }

    const val SILENT_EVENT = "control.silent.enabled"
    internal data class Content(val paused: Boolean, val memories: List<MindMemory>, val skills: List<MindSkill>, val files: List<MindFile>,
        val pendingCount: Int = 0, val silentDays: Int = 0, val silentRoutineHidden: Boolean = false, val recentSignal: MindSignal? = null)
    internal data class Entry(val headers: Map<String, String>, val body: String)

    fun initialize(filesDir: File) = synchronized(lock) { readyRoot(filesDir); Unit }

    fun content(filesDir: File, now: Long): Content = synchronized(lock) {
        val root = readyRoot(filesDir)
        val zone = ZoneId.systemDefault()
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val paused = isPaused(root)
        Content(paused, memories(root).map { it.second }.filter { (it.expiresAtMillis ?: Long.MAX_VALUE) > now },
            MindSkills.read(root), tree(root), queue(root).count { (_, c) -> c.eligible && (c.expiresAt ?: Long.MAX_VALUE) > now },
            silentDays(root, today.toEpochDay()).size, child(root, ".deleted-$silentId").exists(),
            latestSignal?.takeIf { it.first == root && !paused }?.second?.takeIf {
                it.atMillis in today.atStartOfDay(zone).toInstant().toEpochMilli()..now
            })
    }

    fun recordEvent(filesDir: File, type: String, at: Long, zone: ZoneId = ZoneId.systemDefault()): Boolean {
        val topic = Topic.entries.firstOrNull { it.wire == type } ?: return false
        if (topic == Topic.SILENT_ON) return recordSilent(filesDir, at, zone)
        return synchronized(lock) {
            val root = child(filesDir, "mind") // Read privacy markers; a passive signal must not create files.
            acceptsSource(root, topic.source, at) && rememberSignal(root, topic.source, at)
        }
    }

    private fun rememberSignal(root: File, source: MindSource, at: Long): Boolean {
        val last = latestSignal?.takeIf { it.first == root }?.second
        val next = MindSignal(source, at)
        if (last == next || last != null && last.atMillis > at) return false
        latestSignal = root to next
        return true
    }

    // A fixed device gesture, never an app, calendar entry, note or message. One day counts once.
    private const val silentId = "routines-control-silent-on" // outside the hashed namespace of explicit Ask routines
    private const val SILENT_DAYS = ".silent-days"
    private fun silentDays(root: File, day: Long): Set<Long> = child(root, SILENT_DAYS).takeIf { it.length() in 1..128 }
        ?.readLines()?.mapNotNull(String::toLongOrNull)?.filter { it in (day - 6)..day }?.toSet().orEmpty()

    private fun recordSilent(filesDir: File, at: Long, zone: ZoneId): Boolean = synchronized(lock) {
        val root = readyRoot(filesDir)
        // Deleting this automatically learned routine opts out of proposing it again.
        if (!acceptsSource(root, MindSource.CONTROLS, at) || child(root, ".deleted-$silentId").exists()) return@synchronized false
        val day = Instant.ofEpochMilli(at).atZone(zone).toLocalDate().toEpochDay()
        val days = silentDays(root, day)
        if (day in days) return@synchronized false
        val next = days + day
        if (next.size >= 3) stage(filesDir, MindCandidate(silentId, "routines", "Silent mode", "You turned on silent mode in Control Center on at least three days in a week.",
            MindSource.CONTROLS, at, at + 14L * 86_400_000, confidence = .8))
        MemoryStore.writeAtomically(child(root, SILENT_DAYS), next.sorted().joinToString("\n"))
        rememberSignal(root, MindSource.CONTROLS, at)
        true
    }

    private enum class Episode(val wire: String) {
        ADDED("memory_added"), UPDATED("memory_updated"), FORGOTTEN("memory_forgotten"), RAN("skill_run")
    }

    fun recordSkillRun(filesDir: File, at: Long, succeeded: Boolean) = synchronized(lock) {
        if (succeeded) appendEpisode(readyRoot(filesDir), at, Episode.RAN, null)
    }

    /** Under [lock], after the mutation or explicit run succeeded. Activity receipts are not proof of either. */
    private fun appendEpisode(root: File, at: Long, kind: Episode, source: MindSource?) {
        try {
            if (isPaused(root) || source != null && !acceptsSource(root, source, at)) return
            val instant = Instant.ofEpochMilli(at)
            val name = "${instant.atZone(ZoneId.systemDefault()).toLocalDate()}.md"
            if (!dayFile.matches(name)) return
            val file = child(root, "episodes/$name")
            val header = if (file.exists()) "" else EPISODE_HEADER
            val row = "$header- $instant | action | ${kind.wire} | ${source?.name ?: "NONE"} | completed\n"
            if (file.length() + row.length <= MAX_EPISODE_BYTES) file.appendText(row) // ASCII only
        } catch (_: Exception) {
            // A receipt is optional; a full or unavailable journal must not undo or misreport the actual change.
        }
    }

    /** Read the pause marker without reading any memories, episodes or source text. */
    fun learningPaused(filesDir: File) = synchronized(lock) { isPaused(readyRoot(filesDir)) }

    fun setPaused(filesDir: File, paused: Boolean) = synchronized(lock) {
        if (paused) launcherCueGate.invalidate()
        val root = readyRoot(filesDir)
        val marker = child(root, ".paused")
        if (paused) {
            marker.writeText("paused\n")
            if (latestSignal?.first == root) latestSignal = null
        } else if (marker.exists()) check(marker.delete())
    }

    fun forgetSource(filesDir: File, source: MindSource): Int = forgetSourceIds(filesDir, source).size

    fun forgetSourceIds(filesDir: File, source: MindSource, now: Long = System.currentTimeMillis(), calendarIds: Set<Long>? = null): List<String> = synchronized(lock) {
        launcherCueGate.invalidate { evidence -> when (source) {
            MindSource.CALENDAR -> evidence is LauncherEvidenceId.Calendar
            MindSource.NOTIFICATION -> evidence is LauncherEvidenceId.Notification
            MindSource.IMPORT -> evidence is LauncherEvidenceId.Web
            else -> false
        } }
        val root = readyRoot(filesDir)
        MemoryStore.writeAtomically(child(root, ".forgot-${source.name.lowercase(Locale.ROOT)}"), now.toString())
        if (latestSignal?.let { it.first == root && it.second.source == source } == true) latestSignal = null
        if (source == MindSource.CONTROLS) child(root, SILENT_DAYS).let { if (it.exists()) check(it.delete()) }
        if (source == MindSource.CALENDAR) {
            val marker = child(root, ".calendar-excluded")
            // Remember only opaque ID fingerprints, never old calendar text or event IDs.
            if (calendarIds != null) MemoryStore.writeAtomically(marker, calendarIds.joinToString("\n") { MindLearning.digest(it.toString()) })
            else if (marker.exists()) check(marker.delete())
        }
        val removed = memories(root).filter { it.second.source == source }.mapNotNull { (file, memory) ->
            if (file.delete()) memory.id else null
        }
        queue(root).filter { (_, candidate) -> candidate.source == source }.forEach { (file, _) -> check(file.delete()) }
        // Explicit forgetting is the only rewrite of an episode file. Source records are fixed columns.
        children(child(root, "episodes")).filter { it.isFile && dayFile.matches(it.name) }.forEach { file ->
            if (file.length() > MAX_EPISODE_BYTES + 256) return@forEach
            val lines = file.readLines()
            val kept = lines.filterNot { it.startsWith("- ") && it.split(" | ").getOrNull(3) == source.name }
            if (kept.size != lines.size) {
                if (kept.none { it.startsWith("- ") }) check(file.delete())
                else MemoryStore.writeAtomically(file, kept.joinToString("\n", postfix = "\n"))
            }
        }
        removed
    }

    fun accepts(filesDir: File, source: MindSource, observedAt: Long): Boolean = synchronized(lock) {
        acceptsSource(readyRoot(filesDir), source, observedAt)
    }

    private fun acceptsSource(root: File, source: MindSource, observedAt: Long): Boolean =
        !isPaused(root) && observedAt > cutoff(root, ".forgot-${source.name.lowercase(Locale.ROOT)}")

    fun forgottenAt(filesDir: File, source: MindSource): Long = synchronized(lock) {
        cutoff(readyRoot(filesDir), ".forgot-${source.name.lowercase(Locale.ROOT)}")
    }

    fun calendarExclusions(filesDir: File): Set<String>? = synchronized(lock) {
        val root = readyRoot(filesDir)
        if (cutoff(root, ".forgot-calendar") == Long.MIN_VALUE) return@synchronized emptySet()
        child(root, ".calendar-excluded").takeIf(File::isFile)?.useLines { it.toHashSet() }
    }

    fun readFile(filesDir: File, path: String): String? = synchronized(lock) {
        if (path.split('/').any { it.startsWith('.') } || !path.endsWith(".md")) return@synchronized null
        child(readyRoot(filesDir), path).takeIf { it.isFile && it.length() in 1..MAX_EPISODE_BYTES }?.readText()
    }

    private fun cutoff(root: File, name: String): Long = child(root, name).takeIf(File::isFile)?.readText()?.toLongOrNull() ?: Long.MIN_VALUE

    private val MindCandidate.eligible get() = source == MindSource.LEARNED || (source == MindSource.ASK && requested) || (source == MindSource.CONTROLS && id == silentId)

    fun stage(filesDir: File, candidate: MindCandidate): String? = synchronized(lock) {
        val root = readyRoot(filesDir)
        if (!candidate.eligible || !acceptsSource(root, candidate.source, candidate.observedAt) || candidate.observedAt <= cutoff(root, ".deleted-${candidate.id}")) return@synchronized null
        val dir = child(root, ".pending").apply { mkdirs() }
        val name = "${candidate.id}-${candidate.source.name.lowercase(Locale.ROOT)}-${MindLearning.digest(candidate.text + candidate.forget)}.json"
        val target = child(dir, name)
        val previous = pendingValue(target)
        if (previous == null || previous.observedAt < candidate.observedAt) MemoryStore.writeAtomically(target, json.encodeToString(MindCandidate.serializer(), candidate))
        children(dir).sortedByDescending(File::lastModified).drop(192).forEach { check(it.delete()) }
        name
    }

    fun pending(filesDir: File, limit: Int): List<Pair<String, MindCandidate>> = synchronized(lock) {
        val root = readyRoot(filesDir)
        if (isPaused(root)) return@synchronized emptyList()
        val (eligible, obsolete) = queue(root).partition { it.second.eligible }
        // The prior extractor staged copied note/notification/import content and unrequested Ask statements.
        obsolete.forEach { (file, _) -> check(file.delete()) }
        eligible.sortedWith(compareBy({ it.second.observedAt }, { it.first.name })).take(limit).map { it.first.name to it.second }
    }

    private fun queue(root: File) = children(child(root, ".pending")).mapNotNull { file -> pendingValue(file)?.let { file to it } }
    private fun pendingValue(file: File): MindCandidate? = file.takeIf { it.length() in 1..MAX_ENTRY_BYTES }?.let {
        runCatching { json.decodeFromString(MindCandidate.serializer(), it.readText()) }.getOrNull()
    }

    fun activeMemories(filesDir: File, now: Long): List<MindMemory> = synchronized(lock) {
        memories(readyRoot(filesDir)).map { it.second }.filter { (it.expiresAtMillis ?: Long.MAX_VALUE) > now }
    }

    fun purgeExpired(filesDir: File, now: Long): List<String> = synchronized(lock) {
        val root = readyRoot(filesDir)
        if (isPaused(root)) return@synchronized emptyList()
        memories(root).filter { (_, memory) -> (memory.expiresAtMillis ?: Long.MAX_VALUE) <= now }.mapNotNull { (file, memory) ->
            if (file.delete()) memory.id else null
        }
    }

    fun consolidate(filesDir: File, pendingId: String, candidate: MindCandidate, now: Long): Pair<MindDecision, String?> = synchronized(lock) {
        val root = readyRoot(filesDir)
        val staged = child(root, ".pending/$pendingId")
        if (!candidate.eligible || pendingValue(staged) != candidate || isPaused(root)) return@synchronized MindDecision.NOOP to null
        val id = candidate.id
        val old = memories(root).firstOrNull { it.second.id == id }
        val decision = if (!acceptsSource(root, candidate.source, candidate.observedAt) || candidate.observedAt <= cutoff(root, ".deleted-$id")) {
            MindDecision.NOOP
        } else MindLearning.decide(old?.second, candidate, now)
        when (decision) {
            MindDecision.ADD, MindDecision.UPDATE -> {
                val file = old?.first ?: child(root, "memories/${candidate.folder}/${candidate.id}.md")
                val value = old?.second
                val unchanged = value != null && MindLearning.normalize(value.text) == MindLearning.normalize(candidate.text)
                MemoryStore.writeAtomically(file, encode(MindMemory(id, candidate.title, candidate.text,
                    if (!candidate.requested && unchanged) requireNotNull(value).source else candidate.source, value?.createdAtMillis ?: candidate.observedAt,
                    candidate.observedAt, candidate.expiresAt, candidate.confidence,
                    when { candidate.requested -> MindMemoryStatus.CONFIRMED; unchanged -> requireNotNull(value).status; else -> MindMemoryStatus.SUGGESTED })))
            }
            MindDecision.DELETE -> {
                MemoryStore.writeAtomically(child(root, ".deleted-$id"), candidate.observedAt.toString())
                check(requireNotNull(old).first.delete())
            }
            MindDecision.NOOP -> Unit
        }
        check(staged.delete())
        if (candidate.requested && candidate.source == MindSource.ASK) {
            when (decision) {
                MindDecision.ADD -> appendEpisode(root, now, Episode.ADDED, MindSource.ASK)
                MindDecision.UPDATE -> appendEpisode(root, now, Episode.UPDATED, MindSource.ASK)
                MindDecision.DELETE -> appendEpisode(root, now, Episode.FORGOTTEN, MindSource.ASK)
                MindDecision.NOOP -> Unit
            }
        }
        decision to id
    }

    fun systemText(filesDir: File): String = synchronized(lock) {
        val root = readyRoot(filesDir)
        listOf("profile", "rules").joinToString("\n\n") { name ->
            child(root, "system/$name.md").takeIf { it.length() in 1..950 }?.readText().orEmpty()
        }.trim()
    }

    fun editSystem(filesDir: File, path: String, text: String): Boolean = synchronized(lock) {
        if (path !in setOf("system/profile.md", "system/rules.md") || text.encodeToByteArray().size !in 1..950) return@synchronized false
        MemoryStore.writeAtomically(child(readyRoot(filesDir), path), text.trim())
        true
    }

    /**
     * `system/preferences.md`: standing notification preferences the user taught Lumo Inbox (Teach:
     * Always show / Quiet / Never show). Local only; not part of [systemText], so it never reaches a model.
     */
    fun preferences(filesDir: File): String? = readFile(filesDir, PREFERENCES)

    fun editPreferences(filesDir: File, text: String): Boolean = synchronized(lock) {
        if (text.encodeToByteArray().size !in 1..MAX_ENTRY_BYTES.toInt()) return@synchronized false
        MemoryStore.writeAtomically(child(readyRoot(filesDir), PREFERENCES), text.trim() + "\n")
        true
    }

    private const val PREFERENCES = "system/preferences.md"

    fun editMemory(filesDir: File, id: String, text: String?, confirm: Boolean, now: Long): Boolean = synchronized(lock) {
        val root = readyRoot(filesDir)
        val (file, value) = memories(root).singleOrNull { it.second.id == id && (it.second.expiresAtMillis ?: Long.MAX_VALUE) > now }
            ?: return@synchronized false
        val body = text?.trim() ?: value.text
        val status = if (confirm) MindMemoryStatus.CONFIRMED else value.status
        if (body.isBlank() || body.length > 8_000 || body == value.text && status == value.status) return@synchronized false
        MemoryStore.writeAtomically(file, encode(value.copy(text = body, updatedAtMillis = now, status = status)))
        appendEpisode(root, now, Episode.UPDATED, value.source)
        true
    }

    fun deleteMemory(filesDir: File, id: String): Boolean = synchronized(lock) {
        val root = readyRoot(filesDir)
        val (target, memory) = memories(root).singleOrNull { it.second.id == id } ?: return@synchronized false
        val now = System.currentTimeMillis()
        MemoryStore.writeAtomically(child(root, ".deleted-$id"), now.toString())
        if (id == silentId) child(root, SILENT_DAYS).let { if (it.exists()) check(it.delete()) }
        queue(root).filter { it.second.id == id }.forEach { (file, _) -> check(file.delete()) }
        target.delete().also { if (it) appendEpisode(root, now, Episode.FORGOTTEN, memory.source) }
    }

    fun deleteSkill(filesDir: File, id: String): Boolean = MindSkills.delete(readyRoot(filesDir), id)

    fun docsStamp(filesDir: File): File = synchronized(lock) { child(readyRoot(filesDir), "docs/.apk-stamp") }

    /** The APK's docs are the source of truth: the mirror becomes exactly [docs] (relative path → text), so a doc
     *  dropped from the bundle disappears from the phone too. The stamp is written by the caller afterwards. */
    fun replaceDocs(filesDir: File, docs: Map<String, String>) = synchronized(lock) {
        val root = child(readyRoot(filesDir), "docs")
        root.listFiles().orEmpty().forEach { it.deleteRecursively() }
        docs.forEach { (relative, text) ->
            if (relative.endsWith(".md") && text.toByteArray().size <= 256 * 1024) MemoryStore.writeAtomically(child(root, relative), text)
        }
    }

    internal fun readyRoot(filesDir: File): File {
        val root = File(filesDir, "mind")
        check(!Files.isSymbolicLink(root.toPath()))
        dirs.forEach { child(root, it).mkdirs() }
        seed(child(root, "system/profile.md"), "# Profile\n\nNo confirmed profile facts yet.\n")
        seed(child(root, "system/rules.md"), "# Standing rules\n\nKeep learning on this phone. Do not send personal data without explicit cloud consent and a passed privacy check.\n")
        return root
    }

    private fun seed(file: File, text: String) { if (!file.exists()) MemoryStore.writeAtomically(file, text) }
    private fun isPaused(root: File) = child(root, ".paused").isFile

    internal fun child(root: File, relative: String): File {
        var file = root
        for (part in relative.split('/')) {
            require(part.isNotBlank() && part != "." && part != "..")
            file = File(file, part)
            check(!Files.isSymbolicLink(file.toPath()))
        }
        return file
    }

    internal fun children(directory: File): List<File> = directory.listFiles().orEmpty().filterNot { it.name.startsWith('.') || Files.isSymbolicLink(it.toPath()) }.sortedBy { it.name }

    private fun tree(root: File): List<MindFile> {
        fun visit(file: File, relative: String, depth: Int): List<MindFile> {
            val isDir = file.isDirectory
            val children = if (isDir && depth < 8) children(file).flatMap { visit(it, "$relative/${it.name}", depth + 1) } else emptyList()
            val size = if (isDir) children.filterNot { it.isDirectory }.sumOf { it.sizeBytes } else file.length()
            return listOf(MindFile(relative, size, isDir, relative == "docs" || relative.startsWith("docs/"))) + children
        }
        return children(root).flatMap { visit(it, it.name, 0) }
    }

    private fun memories(root: File): List<Pair<File, MindMemory>> {
        val directory = child(root, "memories")
        val files = children(directory).flatMap { if (it.isDirectory) children(it) else listOf(it) }
        return files.filter { it.isFile && it.extension == "md" && idPattern.matches(it.nameWithoutExtension) }.mapNotNull { file ->
            val entry = parse(file) ?: return@mapNotNull null
            val fields = entry.headers
            val source = enum<MindSource>(fields["source"]) ?: return@mapNotNull null
            val status = enum<MindMemoryStatus>(fields["status"]) ?: return@mapNotNull null
            val created = time(fields["created"]) ?: return@mapNotNull null
            val updated = time(fields["updated"]) ?: return@mapNotNull null
            val expiry = fields["expires"]?.takeIf { it.isNotBlank() && it != "null" }
            val expires = expiry?.let { time(it) ?: return@mapNotNull null }
            val confidence = fields["confidence"]?.toDoubleOrNull()?.takeIf { it in 0.0..1.0 } ?: return@mapNotNull null
            val id = file.nameWithoutExtension
            file to MindMemory(id, fields["title"]?.take(120) ?: id, entry.body, source, created, updated, expires, confidence, status)
        }.sortedByDescending { it.second.updatedAtMillis }
    }

    internal fun parse(file: File): Entry? {
        if (file.length() !in 1..MAX_ENTRY_BYTES) return null
        val data = file.readText().replace("\r\n", "\n")
        if (!data.startsWith("---\n")) return null
        val end = data.indexOf("\n---\n", 4)
        if (end < 0) return null
        val headers = data.substring(4, end).lineSequence().mapNotNull { line ->
            val key = line.substringBefore(':')
            if (':' !in line || !key.matches(Regex("[a-zA-Z]+"))) return@mapNotNull null
            val value = line.substringAfter(':').trim()
            key to if (value.startsWith('"')) runCatching { (Json.parseToJsonElement(value) as JsonPrimitive).content }.getOrDefault("") else value
        }.toMap()
        return Entry(headers, data.substring(end + 5).trim())
    }

    private fun encode(memory: MindMemory): String = buildString {
        append("---\ntitle: ${JsonPrimitive(memory.title)}\nsource: ${memory.source.name.lowercase(Locale.ROOT)}\n")
        append("created: ${Instant.ofEpochMilli(memory.createdAtMillis)}\nupdated: ${Instant.ofEpochMilli(memory.updatedAtMillis)}\n")
        memory.expiresAtMillis?.let { append("expires: ${Instant.ofEpochMilli(it)}\n") }
        append("confidence: ${memory.confidence}\nstatus: ${memory.status.name.lowercase(Locale.ROOT)}\n---\n")
        append(memory.text).append('\n')
    }

    internal inline fun <reified T : Enum<T>> enum(value: String?): T? = enumValues<T>().firstOrNull { it.name.equals(value, ignoreCase = true) }
    internal fun time(value: String?): Long? = value?.let { it.toLongOrNull() ?: runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() }
}
