package com.sudhansh6.lumo

/**
 * What the shell's Lumo dot means right now; it shows only when one of these is true, beside Controls and
 * Notifications in the header row (never in the status-bar band). Derived from existing signals, no new tracking.
 * Listening has no state here: voice runs in LiveActivity, which covers the shell and shows its own orb.
 */
internal enum class LumoDot(val label: String, val active: Boolean) {
    HIDDEN("", false),
    /** A phone action waits in Ask for the user's OK. Tap: Ask. */
    REVIEW("Lumo needs your OK in Agent", false),
    /** Ask is thinking or streaming while the user is elsewhere. Tap: Ask. */
    ANSWERING("Lumo is answering in Agent", true),
    /** A Home refresh or a Focus refresh is running. Tap: Activity. */
    WORKING("Lumo is working in the background", true);

    companion object {
        /** [onAsk]: Ask is the visible page, which already shows its own thinking and review. */
        fun of(askBusy: Boolean, askNeedsReview: Boolean, backgroundRun: Boolean, onAsk: Boolean): LumoDot = when {
            askNeedsReview && !onAsk -> REVIEW
            askBusy && !onAsk -> ANSWERING
            backgroundRun -> WORKING
            else -> HIDDEN
        }
    }
}
