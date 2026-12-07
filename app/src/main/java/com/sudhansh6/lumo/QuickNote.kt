package com.sudhansh6.lumo

import android.content.Context
import java.time.LocalDate

/**
 * Search's "New note: '<text>'" row (docs/SPEC.md: Home's bar is Search; writing stays one tap away).
 * Appends [text] as a new line at the end of today's last text run in the journal, through NoteStore's own
 * text-run write (media and structural lines are never touched). Runs off the main thread.
 */
internal object QuickNote {
    /** The run's new text: [text] on its own line after what is there. Pure, for tests. */
    fun appended(existing: String, text: String): String {
        val line = text.trim()
        if (line.isEmpty()) return existing
        val body = existing.trimEnd('\n', ' ')
        return if (body.isEmpty()) line else "$body\n$line"
    }

    /** True when the line was written; false leaves the journal untouched (nothing to append, or no text run). */
    fun append(context: Context, @LogContent text: String, today: LocalDate = LocalDate.now()): Boolean {
        if (text.isBlank()) return false
        val journal = NoteStore.ensureToday(context, today)
        val run = journal.parts(today).filterIsInstance<JournalPart.Text>().lastOrNull() ?: return false
        val updated = NoteStore.saveTextRun(context, today, run.afterEmbedPath, appended(run.text, text))
        return updated != journal
    }
}
