package com.sudhansh6.lumo

import android.app.KeyguardManager
import android.content.Context
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Shared local search; only individually approved, attributed rows can cross the transport boundary. */
internal object LiveLocalTools {
    enum class Status(val message: String) {
        FOUND("Found approved items."), EMPTY("Nothing matched."),
        WITHHELD("I can't share that over cloud."), BAD_INPUT("The arguments were invalid."),
        APPROVAL_REQUIRED("A confirmation is on the phone. Do not claim this happened."),
        SAVED("The user confirmed and the note was saved."), CANCELLED("No action was taken.")
    }
    data class Row(val source: CloudSource, val text: GuardedText)
    data class Response(val status: Status, val items: List<Row> = emptyList())
    sealed interface Cue {
        data class Note(val text: String) : Cue
        data class App(val title: String, val packageName: String) : Cue
        /** Only created by the local offline Focus lookup, never as a wire tool response. */
        data class OpenFocus(val id: String, val title: String) : Cue
    }
    data class Result(val response: Response, val card: AskCard? = null, val cue: Cue? = null)
    private data class Item(val source: CloudSource?, val title: String, val detail: String)

    suspend fun execute(context: Context, call: LiveFunctionCall): Result {
        if (locked(context)) return Result(Response(Status.WITHHELD))
        return when (call.name) {
            SearchTool.NAME -> {
                val query = call.args.optString("query").trim().take(180)
                if (query.isBlank()) return Result(Response(Status.BAD_INPUT))
                val kinds = call.args.optJSONArray("kinds")?.let { a ->
                    (0 until minOf(12, a.length())).map { a.optString(it) }.filter { it in SearchTool.KINDS }.toSet()
                }
                val rows = SearchTool.search(context, query, kinds, call.args.optInt("limit", 5).coerceIn(1, 6))
                approved(context, rows.map { Item(source(it.source), it.title, it.body) })
            }
            "calendar_range_lookup" -> calendar(context, call)
            "notes_append" -> {
                val text = call.args.optString("text").trim().take(1_500)
                val verdict = SemanticPrivacyGuard.forRequest(context).inspect(text).verdict
                if (text.isBlank() || verdict == PrivacyVerdict.DROP) Result(Response(Status.BAD_INPUT))
                else Result(Response(Status.APPROVAL_REQUIRED), cue = Cue.Note(text))
            }
            "open_app" -> {
                val query = call.args.optString("name").trim().take(80)
                val app = if (query.isNotEmpty()) SearchTool.search(context, query, setOf("apps"), 4)
                    .firstOrNull { it.source == "apps" && it.title.equals(query, ignoreCase = true) } else null
                val pkg = app?.path?.removePrefix("app:")?.substringBefore('/')
                    ?.takeIf { context.packageManager.getLaunchIntentForPackage(it) != null }
                if (app == null || pkg == null) Result(Response(Status.EMPTY))
                else Result(Response(Status.APPROVAL_REQUIRED), cue = Cue.App(app.title, pkg))
            }
            else -> Result(Response(Status.BAD_INPUT))
        }
    }

    private suspend fun calendar(context: Context, call: LiveFunctionCall): Result {
        val start = runCatching { LocalDate.parse(call.args.optString("startDate")) }.getOrNull()
        val end = runCatching { LocalDate.parse(call.args.optString("endDate")) }.getOrNull()
        if (start == null || end == null || end.isBefore(start) || end.toEpochDay() - start.toEpochDay() > 30) {
            return Result(Response(Status.BAD_INPUT))
        }
        val zone = ZoneId.systemDefault()
        val time = DateTimeFormatter.ofPattern("EEE, MMM d · h:mm a").withZone(zone)
        val rows = ContextStore.calendar(context, start.atStartOfDay(zone).toInstant(), end.plusDays(1).atStartOfDay(zone).toInstant(), 6)
        return approved(context, rows.map { event ->
            Item(CloudSource.CALENDAR, event.title, "${time.format(Instant.ofEpochMilli(event.startMillis))} · ${event.location}")
        })
    }

    private suspend fun approved(context: Context, items: List<Item>): Result {
        val consent = SettingsStore.cloudConsent(context)
        val guard = SemanticPrivacyGuard.forRequest(context)
        val kept = arrayListOf<Row>()
        val cards = arrayListOf<ReadingItem>()
        for (item in items) {
            val source = item.source ?: continue
            if (source !in consent.sources || locked(context)) continue
            val text = guard.inspect("${item.title.take(160)}\n${item.detail.take(420)}", sources = setOf(source)).cloudAllow() ?: continue
            kept.add(Row(source, text))
            cards.add(ReadingItem(item.title.take(80), item.detail.take(140)))
        }
        return when {
            kept.isNotEmpty() -> Result(Response(Status.FOUND, kept), AskCard("On this phone", cards))
            items.isNotEmpty() -> Result(Response(Status.WITHHELD))
            else -> Result(Response(Status.EMPTY))
        }
    }

    private fun source(s: String): CloudSource? = when (s) {
        "calendar" -> CloudSource.CALENDAR
        "notification", "notifications" -> CloudSource.NOTIFICATIONS
        "notes" -> CloudSource.NOTES
        "contacts" -> CloudSource.CONTACTS
        "sms" -> CloudSource.SMS
        "call_log" -> CloudSource.CALL_LOG
        else -> null // No source grant for apps, files, settings or ambiguous message types.
    }

    fun locked(context: Context) = context.getSystemService(KeyguardManager::class.java).isKeyguardLocked
}
