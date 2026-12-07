package com.sudhansh6.lumo

import kotlin.math.abs
import kotlin.math.sign

/**
 * A horizontal scroller inside a page (generative UI's Focus cards, or any `overflow-x` row), in the
 * page's own coordinates (CSS px from the document's top-left), with whether its content is at the
 * start or the end.
 */
internal data class HRow(val left: Float, val top: Float, val right: Float, val bottom: Float, val atStart: Boolean, val atEnd: Boolean) {
    fun contains(x: Float, y: Float) = x >= left && x < right && y >= top && y < bottom
}

/**
 * The native nested-horizontal-list rule for the shell pager (Home ↔ Search/Ask): a horizontal drag
 * that starts on a row which can still scroll that way belongs to the row; once the row is at its
 * start/end edge in the drag's direction the pager may take over, in the same gesture. Vertical
 * drags are never affected. Surfaces (each generative WebView) register a [Source]; the pager asks
 * [at] on touch-down and drives a [PagerDragGate].
 */
internal object NestedHorizontal {
    private const val MAX_ROWS = 32

    /** A page's report: rows as "left,top,right,bottom,atStart,atEnd" joined by ';' (flags 1/0). Malformed rows are dropped. */
    fun parse(report: String): List<HRow> = report.split(';').mapNotNull { part ->
        val v = part.split(',').map { it.trim() }
        if (v.size != 6) return@mapNotNull null
        val l = v[0].toFloatOrNull(); val t = v[1].toFloatOrNull(); val r = v[2].toFloatOrNull(); val b = v[3].toFloatOrNull()
        if (l == null || t == null || r == null || b == null || r <= l || b <= t) null else HRow(l, t, r, b, v[4] == "1", v[5] == "1")
    }.take(MAX_ROWS)

    /** The row under a page point, if any (the innermost listed last wins, as the page lists outer rows first). */
    fun hit(rows: List<HRow>, x: Float, y: Float): HRow? = rows.lastOrNull { it.contains(x, y) }

    /**
     * Whether the pager may take a horizontal drag of [dx] (finger px, + = right) that began on [row].
     * A finger moving right scrolls a row toward its start, so the pager takes it only once the row is
     * at its start; moving left, only at its end. Off any row the pager always may.
     */
    fun pagerMayTake(row: HRow?, dx: Float): Boolean = when {
        row == null || dx == 0f -> true
        dx > 0f -> row.atStart
        else -> row.atEnd
    }

    /** One surface's rows: [toPage] maps a window point to page coordinates (null when the point isn't on it). */
    class Source(val toPage: (Float, Float) -> Pair<Float, Float>?, val rows: () -> List<HRow>)

    private val sources = mutableListOf<Source>() // main thread only

    fun register(source: Source) { if (source !in sources) sources += source }
    fun unregister(source: Source) { sources -= source }

    /**
     * The row under a touch-down at window ([x], [y]) as a live lookup: each call re-reads that row's
     * edges, which the page updates as it scrolls, so the hand-off happens when the row actually ends.
     */
    fun at(x: Float, y: Float): (() -> HRow?)? {
        for (source in sources.asReversed()) {
            val (px, py) = source.toPage(x, y) ?: continue
            if (hit(source.rows(), px, py) == null) continue
            return { hit(source.rows(), px, py) }
        }
        return null
    }
}

