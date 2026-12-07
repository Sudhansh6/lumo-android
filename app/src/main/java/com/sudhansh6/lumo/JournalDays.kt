package com.sudhansh6.lumo

import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale

/** One month in the journal's month list. */
data class JournalMonth(val month: YearMonth, val entries: Int, val latest: LocalDate)

/** A journal day without its text: the feed pages through these (NOTE-5). */
data class JournalDayInfo(val date: LocalDate, val hasEntries: Boolean)

/** Only [dates]' sections: one page of the feed. */
fun Journal.only(dates: Set<LocalDate>): Journal = Journal(sections = sections.filter { it.date in dates })

/**
 * The journal as one continuous feed (NOTE-2, NOTE-9): every day newest first, today on top and the
 * journal opening at today's latest note. Pure, so ordering, paging and chunking are tested.
 */
object JournalDays {
    /** Days the feed loads per page (NOTE-5); more load as the reader nears the end. */
    const val PAGE_DAYS = 14

    /** A text run longer than this is edited as several bounded editors, so a huge note never lays out at once. */
    const val CHUNK_LINES = 120

    fun index(journal: Journal): List<JournalDayInfo> = journal.sections.groupBy { it.date }
        .map { (date, sections) -> JournalDayInfo(date, sections.any { it.body.isNotBlank() }) }
        .sortedByDescending { it.date }

    /**
     * The feed's days, newest first: days with entries, plus today (always, even empty, so writing can
     * start). Future-dated days never outrank today. [thisMonth] keeps only [today]'s month.
     */
    fun days(index: List<JournalDayInfo>, today: LocalDate, thisMonth: Boolean): List<LocalDate> {
        val all = (index.filter { it.hasEntries }.map { it.date } + today).filter { it <= today }.distinct().sortedDescending()
        return if (thisMonth) all.filter { YearMonth.from(it) == YearMonth.from(today) } else all
    }

    /** Months that have writing or media, newest first, with how many days hold something. */
    fun months(index: List<JournalDayInfo>): List<JournalMonth> = index.filter { it.hasEntries }
        .map { it.date }.distinct()
        .groupBy(YearMonth::from)
        .map { (month, days) -> JournalMonth(month, days.size, days.max()) }
        .sortedByDescending { it.month }

    /** How many of [days] to load so [target] (and a page beyond it) is in the feed. */
    fun loadedFor(days: List<LocalDate>, target: LocalDate, loaded: Int): Int {
        val at = days.indexOfFirst { it <= target }.takeIf { it >= 0 } ?: days.lastIndex
        return maxOf(loaded, at + 1 + PAGE_DAYS).coerceAtMost(days.size)
    }

    /**
     * A long run split into editors of at most [max] lines, preferring to break after a blank line in the
     * last quarter. Joining the chunks with "\n" gives back [text] exactly.
     */
    fun chunks(text: String, max: Int = CHUNK_LINES): List<String> {
        val lines = text.split('\n')
        if (lines.size <= max) return listOf(text)
        val out = ArrayList<String>()
        var start = 0
        while (lines.size - start > max) {
            val limit = start + max
            val blank = (limit - 1 downTo start + max * 3 / 4).firstOrNull { lines[it].isBlank() }
            val end = (blank ?: (limit - 1)) + 1
            out += lines.subList(start, end).joinToString("\n")
            start = end
        }
        out += lines.subList(start, lines.size).joinToString("\n")
        return out
    }

    fun monthLabel(month: YearMonth): String = month.format(DateTimeFormatter.ofPattern("MMM yyyy", Locale.getDefault()))
}

/** "Nov 2026 ▾": opens the month list (entry counts) with a "This month" filter at the top. */
@Composable
internal fun MonthChip(
    current: YearMonth,
    months: List<JournalMonth>,
    thisMonthOnly: Boolean,
    onThisMonth: (Boolean) -> Unit,
    onPick: (JournalMonth) -> Unit
) {
    var open by remember { mutableStateOf(false) }
    // The menu is capped to the space below the chip (it scrolls), so a long month list never
    // flips up over the status strip.
    var chipBottom by remember { mutableFloatStateOf(0f) }
    val windowHeight = LocalView.current.rootView.height.toFloat()
    val density = LocalDensity.current
    val maxMenu = with(density) { (windowHeight - chipBottom).coerceAtLeast(0f).toDp() } - 24.dp
    Box {
        Row(
            Modifier.onGloballyPositioned { chipBottom = it.boundsInWindow().bottom }
                .clip(RoundedCornerShape(LumoRadii.pill)).background(LumoPalette.Group).clickable { open = true }
                .heightIn(min = 36.dp).padding(start = LumoSpace.small, end = LumoSpace.compact),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(JournalDays.monthLabel(current), style = LumoType.subhead, color = LumoPalette.Label)
            Icon(NoteIcons.unfold, "Choose month", tint = LumoPalette.Label2, modifier = Modifier.padding(start = LumoSpace.tight).size(NoteType.glyphSmall))
        }
        DropdownMenu(
            expanded = open, onDismissRequest = { open = false }, containerColor = LumoPalette.Elevated,
            modifier = Modifier.heightIn(max = maxMenu.coerceAtLeast(160.dp))
        ) {
            DropdownMenuItem(
                text = { Text("This month", style = LumoType.callout, color = LumoPalette.Label) },
                trailingIcon = { if (thisMonthOnly) Icon(LumoIcons.check, "On", tint = LumoPalette.Tint) },
                onClick = { onThisMonth(!thisMonthOnly); open = false }
            )
            HorizontalDivider(color = LumoPalette.Separator)
            // Months with writing only: picking one scrolls the journal there (month pages are storage, not a place).
            months.sortedByDescending { it.month }.forEach { month ->
                DropdownMenuItem(
                    text = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(month.month.format(DateTimeFormatter.ofPattern("MMMM yyyy", Locale.getDefault())), style = LumoType.callout, color = LumoPalette.Label)
                            if (month.entries > 0) Text("${month.entries}", Modifier.padding(start = LumoSpace.compact), style = LumoType.footnote, color = LumoPalette.Label3)
                        }
                    },
                    trailingIcon = { if (month.month == current) Icon(LumoIcons.check, "Showing", tint = LumoPalette.Label2) },
                    onClick = { open = false; onPick(month) }
                )
            }
        }
    }
}
