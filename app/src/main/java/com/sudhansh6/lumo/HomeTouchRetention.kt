package com.sudhansh6.lumo

/** Compose's AndroidView forwards later samples only if dispatch accepts the opening contact. */
internal class HomeTouchRetention {
    private var retained = false

    /**
     * Keep a declined foreground Home contact only for its original stream. A terminal event still
     * belongs to that stream; cancellation/detach clears state before the next one.
     */
    fun dispatch(down: Boolean, terminal: Boolean, allowBlankContact: Boolean, chromeHandled: Boolean): Boolean {
        if (down) retained = allowBlankContact && !chromeHandled
        val result = chromeHandled || retained
        if (terminal) reset()
        return result
    }

    fun reset() { retained = false }
}
