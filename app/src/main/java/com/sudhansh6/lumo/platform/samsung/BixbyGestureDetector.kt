package com.sudhansh6.lumo

/**
 * Turns Samsung side-key edges (one `startBixbyService` log line per key down/up) into gestures.
 *
 * Only a double press is a gesture: a single press triggered by accident too often. Edges closer than
 * [BURST_GAP_MS] form one burst; the third edge of a burst (the second press going down) is a double press,
 * and the rest of that burst is ignored. A burst has no state that outlives it, so a missed edge, a hold
 * (edges ≥ 500 ms apart, then the screen sleeps) or a screen-off press can never leave the detector stuck,
 * and screen on/off behave the same.
 */
class BixbyGestureDetector {
    enum class Gesture { DOUBLE }

    private var lastEdgeMs: Long? = null
    private var edges = 0

    fun onEdge(timeMs: Long): Gesture? {
        val last = lastEdgeMs
        lastEdgeMs = timeMs
        edges = if (last != null && timeMs - last in 0 until BURST_GAP_MS) edges + 1 else 1
        return if (edges == DOUBLE_EDGE) Gesture.DOUBLE else null
    }

    companion object {
        /** Real S9 double presses: edges 99–163 ms apart. A hold's edges are ~500 ms apart. */
        const val BURST_GAP_MS = 420L
        /** Down, up, down: the second press. */
        private const val DOUBLE_EDGE = 3
    }
}
