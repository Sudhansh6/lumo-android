package com.sudhansh6.lumo

import android.content.Context
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/**
 * One-time cleanup of content older builds wrote before notification history and event logs became metadata-only
 * (ported from D's connector cleanup, without its connector removal): notification title/text in
 * context/notifications.jsonl and non-allowlisted payload fields (message text, screen titles) in agents/events.jsonl.
 * Current writers already store metadata only, so a rerun changes nothing.
 */
object LegacyScrub {
    private const val PREFS = "legacy_scrub"
    private const val DONE = "content_v1"

    fun runOnce(context: Context) {
        val app = context.applicationContext
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getBoolean(DONE, false)) return
        val notifications = ContextStore.rewriteNotifications(app.filesDir, LegacyScrubRules::notificationRow)
        val events = OrchestratorStore.rewriteEvents(app.filesDir) { LegacyScrubRules.eventRow(it, OrchestratorStore.EVENT_KEYS) }
        if (notifications && events) prefs.edit().putBoolean(DONE, true).apply()
    }
}

/** Pure line rules (JVM-testable). Unparseable lines are dropped: their content can't be checked. */
internal object LegacyScrubRules {
    private val json = Json { ignoreUnknownKeys = true }
    val NOTIFICATION_TEXT = listOf("title", "text", "bigText", "subText")

    private fun parse(line: String): JsonObject? =
        if (line.isBlank()) null else runCatching { json.parseToJsonElement(line).jsonObject }.getOrNull()

    fun notificationRow(line: String): String? {
        val row = parse(line) ?: return null
        if (NOTIFICATION_TEXT.all { row[it] == null || row[it] == JsonNull }) return line
        return JsonObject(row + NOTIFICATION_TEXT.associateWith { JsonNull }).toString()
    }

    fun eventRow(line: String, keys: Set<String>): String? {
        val row = parse(line) ?: return null
        val payload = row["payload"] as? JsonObject ?: return line
        if (payload.keys.all { it in keys }) return line
        return JsonObject(row + ("payload" to JsonObject(payload.filterKeys { it in keys }))).toString()
    }
}

/** Atomic line-by-line rewrite of a local file (missing file: nothing to do). Callers hold the file's lock. */
internal fun rewriteLines(file: java.io.File, transform: (String) -> String?): Boolean {
    if (!file.isFile) return true
    return runCatching {
        val lines = file.readLines(Charsets.UTF_8)
        val kept = lines.mapNotNull(transform)
        if (kept == lines) return@runCatching true
        val temp = java.io.File(file.parentFile, file.name + ".tmp")
        temp.writeText(kept.joinToString("\n", postfix = if (kept.isEmpty()) "" else "\n"), Charsets.UTF_8)
        try {
            java.nio.file.Files.move(temp.toPath(), file.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        } catch (_: Exception) {
            java.nio.file.Files.move(temp.toPath(), file.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        }
        true
    }.getOrDefault(false)
}
