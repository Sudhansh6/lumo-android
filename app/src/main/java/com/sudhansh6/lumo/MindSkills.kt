package com.sudhansh6.lumo

import android.app.Activity
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import java.time.Instant
import java.util.Locale

/** Replayable Interface/Action operations only. No learned intents, URLs, payloads, or free-form code. */
@Serializable
internal enum class MindStep(val label: String) {
    SILENT_ON("Turn on silent mode"), SILENT_OFF("Turn off silent mode"),
    WIFI_SETTINGS("Open Wi-Fi settings"), BLUETOOTH_SETTINGS("Open Bluetooth settings");

    suspend fun execute(activity: Activity): Boolean {
        val tools = InterfaceTileActions(activity)
        return when (this) {
            SILENT_ON, SILENT_OFF -> tools.setLumoSilent(this == SILENT_ON)
            WIFI_SETTINGS -> tools.openConnectivity(InterfaceConnectivityControl.WIFI) == InterfaceTileOutcome.Done
            BLUETOOTH_SETTINGS -> tools.openConnectivity(InterfaceConnectivityControl.BLUETOOTH) == InterfaceTileOutcome.Done
        }
    }

    val opensPanel: Boolean get() = this == WIFI_SETTINGS || this == BLUETOOTH_SETTINGS
}

internal object MindSkills {
    private val lock = Any()
    private val json = Json { ignoreUnknownKeys = true }
    private val validId = Regex("[a-z0-9][a-z0-9_-]{0,63}")
    private const val WINDOW = 90L * 86_400_000
    private const val FAILURE_LIMIT = 2

    @Serializable
    private data class Repetition(val id: String, val at: Long, val steps: List<MindStep>)

    private fun valid(steps: List<MindStep>): Boolean = steps.size in 2..4 && steps.distinct().size >= 2 && steps.dropLast(1).none { it.opensPanel }
    private fun skillId(steps: List<MindStep>) = "sequence-${MindLearning.digest(steps.joinToString { it.name })}"

    fun record(root: File, sessionId: String, at: Long, steps: List<MindStep>): Boolean = synchronized(lock) {
        if (!valid(steps) || !validId.matches(sessionId)) return@synchronized false
        val id = skillId(steps)
        if (offered(root, id).exists() || File(root, ".paused").exists()) return@synchronized false
        val reps = recent(root, at)
        if (reps.any { it.id == sessionId }) return@synchronized false
        save(root, (reps + Repetition(sessionId, at, steps)).takeLast(96))
        true
    }

    fun offer(root: File, now: Long): String? = synchronized(lock) {
        if (File(root, ".paused").exists() || read(root).any { it.status == MindSkillStatus.SUGGESTED }) return@synchronized null
        val reps = recent(root, now)
        val (steps, _) = reps.groupBy { it.steps }.entries.firstOrNull { (steps, occurrences) ->
            occurrences.map { it.id }.distinct().size >= 3 && !offered(root, skillId(steps)).exists()
        } ?: return@synchronized null
        val id = skillId(steps)
        val title = steps.joinToString(", then ") { it.label }.take(120)
        val skill = MindSkill(id, title, "You repeated this sequence three times", MindSkillStatus.SUGGESTED,
            null, null, 0, 0, null, steps.map { it.label })
        write(root, skill, steps)
        MemoryStore.writeAtomically(offered(root, id), "offered\n")
        save(root, reps.filterNot { it.steps == steps })
        id
    }

    fun read(root: File): List<MindSkill> = MindFiles.children(MindFiles.child(root, "skills")).mapNotNull { readOne(root, it.name)?.first }

    fun approve(root: File, id: String): Boolean = synchronized(lock) {
        val (skill, steps) = readOne(root, id) ?: return@synchronized false
        if (skill.status != MindSkillStatus.SUGGESTED || !valid(steps)) return@synchronized false
        write(root, skill.copy(status = MindSkillStatus.CONFIRMED), steps)
        true
    }

    fun rename(root: File, id: String, title: String): Boolean = synchronized(lock) {
        val (skill, steps) = readOne(root, id) ?: return@synchronized false
        if (title.isBlank() || title.length > 120 || title.any(Char::isISOControl) || !valid(steps)) return@synchronized false
        write(root, skill.copy(title = title.trim()), steps)
        true
    }

    fun delete(root: File, id: String): Boolean = synchronized(lock) {
        if (!validId.matches(id)) return@synchronized false
        val file = path(root, id)
        file.delete().also { if (it) file.parentFile?.delete() }
    }

    fun plan(root: File, id: String): List<MindStep>? = synchronized(lock) {
        readOne(root, id)?.takeIf { (skill, steps) -> skill.status == MindSkillStatus.CONFIRMED && valid(steps) }?.second
    }

    fun finish(root: File, id: String, succeeded: Boolean, now: Long) = synchronized(lock) {
        val (skill, steps) = readOne(root, id) ?: return@synchronized
        val failures = skill.failureCount + if (succeeded) 0 else 1
        val disabled = failures >= FAILURE_LIMIT
        write(root, skill.copy(lastRunAtMillis = now, lastOutcome = if (succeeded) "Completed" else "A step was unavailable",
            successCount = skill.successCount + if (succeeded) 1 else 0, failureCount = failures,
            status = if (disabled) MindSkillStatus.DISABLED else skill.status,
            disabledReason = if (disabled) "Two runs could not complete" else null), steps)
    }

    private fun readOne(root: File, id: String): Pair<MindSkill, List<MindStep>>? {
        if (!validId.matches(id)) return null
        val file = path(root, id)
        val fields = MindFiles.parse(file)?.headers ?: return null
        val status = MindFiles.enum<MindSkillStatus>(fields["status"]) ?: return null
        val tokens = fields["steps"].orEmpty().split(',')
        val steps = tokens.mapNotNull { MindFiles.enum<MindStep>(it) }.takeIf { it.size == tokens.size }.orEmpty()
        val safe = steps.takeIf { valid(it) && skillId(it) == id }.orEmpty()
        val skill = MindSkill(id, fields["title"]?.take(120) ?: id, fields["trigger"].orEmpty().take(180), status,
            MindFiles.time(fields["lastRun"]), fields["lastOutcome"]?.take(120), fields["successCount"]?.toIntOrNull()?.coerceAtLeast(0) ?: 0,
            fields["failureCount"]?.toIntOrNull()?.coerceAtLeast(0) ?: 0, fields["disabledReason"]?.take(160), safe.map { it.label })
        return skill to safe
    }

    private fun write(root: File, skill: MindSkill, steps: List<MindStep>) {
        val file = path(root, skill.id)
        file.parentFile?.mkdirs()
        MemoryStore.writeAtomically(file, buildString {
            append("---\ntitle: ${JsonPrimitive(skill.title)}\ntrigger: ${JsonPrimitive(skill.trigger)}\nstatus: ${skill.status.name.lowercase(Locale.ROOT)}\n")
            append("source: interface\nsuccessCount: ${skill.successCount}\nfailureCount: ${skill.failureCount}\nsteps: ${steps.joinToString(",") { it.name }}\n")
            skill.lastRunAtMillis?.let { append("lastRun: ${Instant.ofEpochMilli(it)}\n") }
            skill.lastOutcome?.let { append("lastOutcome: ${JsonPrimitive(it)}\n") }
            skill.disabledReason?.let { append("disabledReason: ${JsonPrimitive(it)}\n") }
            append("---\n# Steps\n\n")
            steps.forEachIndexed { i, step -> append("${i + 1}. ${step.label}\n") }
        })
    }

    private fun path(root: File, id: String) = MindFiles.child(root, "skills/$id/SKILL.md")
    private fun offered(root: File, id: String) = MindFiles.child(root, ".offered-$id")
    private fun evidence(root: File) = MindFiles.child(root, ".skill-evidence.json")
    private fun recent(root: File, now: Long): List<Repetition> = evidence(root).takeIf { it.length() in 1..65_536 }?.let {
        runCatching { json.decodeFromString<List<Repetition>>(it.readText()) }.getOrNull()
    }.orEmpty().filter { it.at in (now - WINDOW)..now }
    private fun save(root: File, reps: List<Repetition>) = MemoryStore.writeAtomically(evidence(root), json.encodeToString(kotlinx.serialization.builtins.ListSerializer(Repetition.serializer()), reps))
}
