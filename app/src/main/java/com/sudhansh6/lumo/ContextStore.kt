package com.sudhansh6.lumo

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract
import androidx.core.content.ContextCompat
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/** The sole reader/writer boundary for notification, calendar, note and connected-web context. */
/** [calendar] is the calendar's display name ("Lumo Test" holds invented test events; see TestData). */
data class CalendarContext(val id: Long, val title: String, val startMillis: Long, val endMillis: Long, val location: String = "", val description: String = "", val calendar: String = "", val blocksTime: Boolean = true, val allDay: Boolean = false)
data class NoteMedia(val kind: String, val path: String, val id: String = "")

object ContextStore {
    private val json = Json { ignoreUnknownKeys = true }
    private val notificationLock = Any()
    private val embed = Regex("!\\[(voice|video)]\\(([^)]+)\\)", RegexOption.IGNORE_CASE)
    private val dayHeading = Regex("^\\s*@?(\\d{4}-\\d{2}-\\d{2})\\s*$")
    private const val MAX_NOTIFICATION_BYTES = 5L * 1024 * 1024

    fun notifications(context: Context): List<ContextNotification> = notifications(File(context.filesDir, "context/notifications.jsonl"))

    fun notifications(file: File): List<ContextNotification> {
        if (!file.isFile) return emptyList()
        return file.useLines { lines -> lines.mapNotNull { line -> runCatching {
            val row = JSONObject(line)
            fun text(key: String) = if (row.isNull(key)) "" else row.optString(key, "")
            ContextNotification(text("pkg"), text("app"), text("title"), text("text"), text("bigText"), text("subText"), text("category"), row.optLong("postTime"), text("key"))
        }.getOrNull() }.toList() }
    }

    /** Rewrites context/notifications.jsonl line by line (null drops a line); false if it couldn't be rewritten. */
    fun rewriteNotifications(filesDir: File, transform: (String) -> String?): Boolean = synchronized(notificationLock) {
        rewriteLines(File(filesDir, "context/notifications.jsonl"), transform)
    }

    fun appendNotification(filesDir: File, row: JSONObject): Boolean = synchronized(notificationLock) {
        val file = File(filesDir, "context/notifications.jsonl").apply { parentFile?.mkdirs() }
        if (file.isFile && file.length() > 0) {
            val last = runCatching { JSONObject(file.useLines { it.lastOrNull().orEmpty() }) }.getOrNull()
            if (last?.optString("key") == row.optString("key") && nullableText(last, "text") == nullableText(row, "text")) return@synchronized false
        }
        file.appendText(row.toString() + "\n", Charsets.UTF_8)
        if (file.length() > MAX_NOTIFICATION_BYTES) {
            val retained = file.readLines(Charsets.UTF_8).takeLast(500)
            file.writeText(retained.joinToString("\n", postfix = if (retained.isEmpty()) "" else "\n"), Charsets.UTF_8)
        }
        true
    }

    /**
     * Items of one Web source, or of every source (newest first). Files: context/web/<id>.jsonl, encrypted per line
     * (WebItemFiles). Email accounts are separate (EmailAccounts, source "email").
     */
    fun webItems(context: Context, connectorId: String? = null): List<WebContextItem> {
        val files = WebSources.items(context)
        val ids = if (connectorId != null) listOf(connectorId).filter(WebSourceIds::isSafe) else files.ids()
        return ids.flatMap(files::read).sortedByDescending { it.ts }
    }

    /** The pre-19-Nov Gmail connector's items, until EmailAccounts.migrateOnce deletes them. Search reads these. */
    fun connectorItems(context: Context): List<WebContextItem> = WebSources.items(context).read(ConnectorIds.GMAIL)

    /** Replaces one source's items with its latest extraction (already diffed; see WebDiff). */
    fun replaceWebItems(context: Context, sourceId: String, items: List<WebContextItem>): Int {
        require(WebSourceIds.isSafe(sourceId))
        val clean = WebContextWriter.normalize(items)
        WebSources.items(context).write(sourceId, clean)
        return clean.size
    }

    fun canReadCalendar(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED

    fun calendar(context: Context, start: Instant, end: Instant, limit: Int = 100, testData: Boolean? = null): List<CalendarContext> {
        if (!canReadCalendar(context) || !end.isAfter(start)) return emptyList()
        val begin = start.toEpochMilli()
        val finish = end.toEpochMilli()
        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().appendPath(begin.toString()).appendPath(finish.toString()).build()
        val calendarName = CalendarContract.Instances.CALENDAR_DISPLAY_NAME
        val scope = CalendarSources.eventScope(testData) { CalendarSources.scope(context) }
        return runCatching {
            context.contentResolver.query(uri, arrayOf(CalendarContract.Instances.EVENT_ID, CalendarContract.Instances.TITLE,
                CalendarContract.Instances.BEGIN, CalendarContract.Instances.END, CalendarContract.Instances.EVENT_LOCATION,
                CalendarContract.Instances.DESCRIPTION, calendarName, CalendarContract.Instances.ALL_DAY,
                CalendarContract.Instances.AVAILABILITY, CalendarContract.Instances.STATUS), scope.where,
                scope.args, "${CalendarContract.Instances.BEGIN} ASC")?.use { cursor ->
                val id = cursor.getColumnIndexOrThrow(CalendarContract.Instances.EVENT_ID)
                val title = cursor.getColumnIndexOrThrow(CalendarContract.Instances.TITLE)
                val startColumn = cursor.getColumnIndexOrThrow(CalendarContract.Instances.BEGIN)
                val endColumn = cursor.getColumnIndexOrThrow(CalendarContract.Instances.END)
                val location = cursor.getColumnIndex(CalendarContract.Instances.EVENT_LOCATION)
                // Description stays on the phone: AppCues reads meeting links from it; prompts use title and location only.
                val description = cursor.getColumnIndex(CalendarContract.Instances.DESCRIPTION)
                val calendar = cursor.getColumnIndex(calendarName)
                val allDay = cursor.getColumnIndexOrThrow(CalendarContract.Instances.ALL_DAY)
                val availability = cursor.getColumnIndexOrThrow(CalendarContract.Instances.AVAILABILITY)
                val status = cursor.getColumnIndexOrThrow(CalendarContract.Instances.STATUS)
                buildList { while (cursor.moveToNext() && size < limit.coerceAtLeast(0)) {
                    val wholeDay = cursor.getInt(allDay) != 0
                    fun time(column: Int) = cursor.getLong(column).let { if (wholeDay) allDayLocal(it) else it }
                    add(CalendarContext(
                    cursor.getLong(id), cursor.getString(title).orEmpty(), time(startColumn), time(endColumn),
                    if (location >= 0) cursor.getString(location).orEmpty() else "",
                    if (description >= 0) cursor.getString(description).orEmpty().take(2_000) else "",
                    if (calendar >= 0) cursor.getString(calendar).orEmpty() else "",
                    blocksTime = cursor.getInt(allDay) == 0 && cursor.getInt(availability) != CalendarContract.Events.AVAILABILITY_FREE &&
                        cursor.getInt(status) != CalendarContract.Events.STATUS_CANCELED,
                    allDay = wholeDay
                )) } }
            }.orEmpty()
        }.getOrDefault(emptyList())
    }

    /** Android stores all-day events at UTC midnight; the user means that date in their own zone. */
    internal fun allDayLocal(utcMillis: Long, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): Long =
        java.time.Instant.ofEpochMilli(utcMillis).atZone(java.time.ZoneOffset.UTC).toLocalDate().atStartOfDay(zone).toInstant().toEpochMilli()

    /** IDs only: Mind uses this to avoid re-reading old calendar rows after explicit forgetting. */
    internal fun calendarEventIds(context: Context): Set<Long>? {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) != PackageManager.PERMISSION_GRANTED) return null
        val scope = CalendarSources.scope(context)
        return runCatching<Set<Long>?> {
            context.contentResolver.query(CalendarContract.Events.CONTENT_URI, arrayOf(CalendarContract.Events._ID), scope.where, scope.args, null)?.use { rows ->
                if (rows.count > 100_000) return@use null
                buildSet<Long> { while (rows.moveToNext()) add(rows.getLong(0)) }
            }
        }.getOrNull()
    }

    fun upcomingCalendar(context: Context, now: Instant = Instant.now(), days: Long = 14): List<CalendarContext> =
        calendar(context, now, now.plus(days, ChronoUnit.DAYS))

    fun searchCalendar(context: Context, query: String, limit: Int = 30): List<CalendarContext> {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) != PackageManager.PERMISSION_GRANTED || query.isBlank()) return emptyList()
        val pattern = "%${query.trim()}%"
        val scope = CalendarSources.scope(context)
        val selection = "(${scope.where}) AND (${CalendarContract.Events.TITLE} LIKE ? OR ${CalendarContract.Events.EVENT_LOCATION} LIKE ? OR ${CalendarContract.Events.DESCRIPTION} LIKE ?)"
        return runCatching {
            context.contentResolver.query(CalendarContract.Events.CONTENT_URI,
                arrayOf(CalendarContract.Events._ID, CalendarContract.Events.TITLE, CalendarContract.Events.DTSTART, CalendarContract.Events.DTEND, CalendarContract.Events.EVENT_LOCATION, CalendarContract.Events.DESCRIPTION),
                selection, scope.args + arrayOf(pattern, pattern, pattern), "${CalendarContract.Events.DTSTART} DESC")?.use { cursor ->
                buildList { while (cursor.moveToNext() && size < limit.coerceAtLeast(0)) add(CalendarContext(
                    cursor.getLong(0), cursor.getString(1).orEmpty(), cursor.getLong(2), cursor.getLong(3), cursor.getString(4).orEmpty(), cursor.getString(5).orEmpty()
                )) }
            }.orEmpty()
        }.getOrDefault(emptyList())
    }

    fun notes(context: Context, now: Instant = Instant.now()): List<ContextNote> {
        val since = now.minus(7, ChronoUnit.DAYS)
        val notes = NoteStore.all(context).mapNotNull { block ->
            val created = Instant.ofEpochMilli(block.createdAt)
            if (created.isBefore(since) || created.isAfter(now)) return@mapNotNull null
            val media = block.mediaPath?.let { File(context.filesDir, it) }
            val transcript = media?.let { File(it.parentFile, it.nameWithoutExtension + ".txt") }
            val text = transcript?.takeIf(File::isFile)?.readText()?.takeIf(String::isNotBlank) ?: block.text
            if (text.isBlank()) null else ContextNote(block.kind.name.lowercase(), created.toString(), text.take(5000))
        }.toMutableList()
        notes += journalNotes(context, now)
        return notes.distinctBy { it.text }.takeLast(100)
    }

    fun noteText(context: Context, id: String?, path: String?): String {
        val block = id?.let { NoteStore.loadBlock(context, it) }
        val mediaPath = block?.mediaPath ?: path?.takeIf { it.startsWith("notes/") }
        val mediaText = mediaPath?.let { relative ->
            val root = context.filesDir.canonicalFile
            val media = runCatching { File(root, relative).canonicalFile }.getOrNull() ?: return@let ""
            if (!media.path.startsWith(root.path + File.separator)) return@let ""
            File(media.parentFile, media.nameWithoutExtension + ".txt").takeIf(File::isFile)?.readText()
        }.orEmpty()
        if (mediaText.isNotBlank()) return mediaText.take(4000)
        if (block?.text?.isNotBlank() == true) return block.text.take(4000)
        if (path == "journal.md") return latestJournalText(context)
        return ""
    }

    fun latestJournalText(context: Context): String = journalNotes(
        File(context.filesDir, "journal.md"), Instant.now().minus(7, ChronoUnit.DAYS), Instant.now()
    ).lastOrNull()?.text.orEmpty().take(4000)

    fun noteMedia(context: Context): List<NoteMedia> {
        val fromStore = NoteStore.all(context).mapNotNull { block ->
            val path = block.mediaPath ?: return@mapNotNull null
            val kind = when (block.kind) { NoteKind.VOICE -> "voice"; NoteKind.VIDEO -> "video"; else -> return@mapNotNull null }
            NoteMedia(kind, path, block.id)
        }
        val journal = journalMedia(File(context.filesDir, "journal.md"))
        return (fromStore + journal).distinctBy { it.path }
    }

    fun journalNotes(context: Context, now: Instant = Instant.now()): List<ContextNote> =
        journalNotes(File(context.filesDir, "journal.md"), now.minus(7, ChronoUnit.DAYS), now)

    private fun journalNotes(file: File, since: Instant, now: Instant): List<ContextNote> {
        if (!file.isFile) return emptyList()
        val output = mutableListOf<ContextNote>()
        var date: LocalDate? = null
        val body = mutableListOf<String>()
        fun flush() {
            val day = date ?: return
            val at = day.atStartOfDay(ZoneId.systemDefault()).toInstant()
            if (at.isBefore(since) || at.isAfter(now)) { body.clear(); return }
            val text = body.joinToString("\n").trim()
            if (text.isNotBlank()) output += ContextNote("journal", at.toString(), text.take(5000))
            body.clear()
        }
        file.useLines { lines -> lines.forEach { line ->
            val heading = dayHeading.matchEntire(line)
            if (heading != null) {
                flush()
                date = runCatching { LocalDate.parse(heading.groupValues[1]) }.getOrNull()
            } else if (date != null && !embed.containsMatchIn(line)) body += line
        } }
        flush()
        return output
    }

    private fun journalMedia(file: File): List<NoteMedia> {
        if (!file.isFile) return emptyList()
        val root = file.parentFile?.canonicalFile ?: return emptyList()
        return embed.findAll(runCatching { file.readText() }.getOrDefault("")).mapNotNull { match ->
            val kind = match.groupValues[1].lowercase()
            val raw = match.groupValues[2].trim().removeSurrounding("<", ">").substringBefore('?')
            if (raw.isBlank() || raw.contains('\\') || raw.split('/').any { it == ".." }) return@mapNotNull null
            val relative = when {
                raw.startsWith("notes/") -> raw
                raw.startsWith("voice/") || raw.startsWith("video/") -> "notes/$raw"
                '/' !in raw -> "notes/$kind/$raw"
                else -> return@mapNotNull null
            }
            val media = runCatching { File(root, relative).canonicalFile }.getOrNull() ?: return@mapNotNull null
            if (!media.path.startsWith(root.path + File.separator) || !media.isFile || media.extension.lowercase() !in setOf("m4a", "mp3", "wav", "mp4")) return@mapNotNull null
            NoteMedia(kind, media.relativeTo(root).invariantSeparatorsPath)
        }.distinctBy { it.path }.toList()
    }

    private fun nullableText(row: JSONObject, key: String): String? = if (!row.has(key) || row.isNull(key)) null else row.optString(key)
}
