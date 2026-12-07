package com.sudhansh6.lumo

import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Notification Center row geometry (DES-4): spacing on LumoSpace's 4 dp grid, glyphs at LumoSpace's icon sizes. A row's separator starts at its text
 * column, the same contract as [LumoComponents.ListRow] (inset + leading glyph + gap).
 */
internal object InboxMetrics {
    val rowInset: Dp = LumoSpace.inset
    val rowVertical: Dp = LumoSpace.small
    val gap: Dp = LumoSpace.small
    val textGap: Dp = 2.dp // between stacked lines of one row, as in NotificationCard
    val avatar: Dp = 36.dp
    val appGlyph: Dp = LumoSpace.iconRow
    val inlineBadge: Dp = 14.dp

    /** Needs-you rows lead with a 36 dp avatar. */
    val needsTextStart: Dp = rowInset + avatar + gap
    /** Digest/Held lines lead with the app's glyph; their expanded items sit on the same text column. */
    val digestTextStart: Dp = rowInset + appGlyph + gap
    /** Codes and History have no leading glyph. */
    val plainTextStart: Dp = rowInset

    val pillHeight: Dp = 32.dp
    val pillHorizontal: Dp = LumoSpace.small
    val pillGap: Dp = LumoSpace.compact
    val moreWidth: Dp = 44.dp

    /** The list's side padding; NC's sentence and headers sit [railInset] further in, on [textRail]. */
    val listInset: Dp = LumoSpace.inset
    val railInset: Dp = LumoSpace.tight
    /** NC's left text edge: where the shell clock's NC pose puts the time (ShadeClock's ClockInset), so they align. */
    val textRail: Dp = listInset + railInset

    /**
     * DES-7: Notification Center's band for the one shell header (date in subhead over time in largeTitle), at the
     * phone's font scale. The text is in sp, so a fixed dp band let a larger font push the clock
     * into the summary sentence. At scale 1 it is the shell's [ClockHeight].
     */
    fun clockBand(fontScale: Float): Dp =
        ((LumoType.largeTitle.lineHeight.value + LumoType.subhead.lineHeight.value) * fontScale).dp
    val clockGap: Dp = LumoSpace.compact

    /** Follow the actual clock spacer through the list's top padding. Counting following rows would
     * jump as short headings scroll out at different font scales. null offset = spacer off-screen. */
    fun clockScroll(spacerOffset: Int?, bandPx: Float, topPx: Float): Float? = when {
        spacerOffset != null -> (-spacerOffset).coerceAtLeast(0).toFloat()
        bandPx > 0f -> bandPx + topPx
        else -> null
    }

    /** Codes and running timers: Lumo's title face with tabular figures, as the clocks use (never system Monospace). */
    val digits: TextStyle get() = LumoType.title1.copy(fontFeatureSettings = "tnum")

    /** The expand chevron (Lumo's right-pointing glyph) turns down when closed and up when open, never swaps. */
    fun chevronDegrees(expanded: Boolean): Float = if (expanded) -90f else 90f
}
