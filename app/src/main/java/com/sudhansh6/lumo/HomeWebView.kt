package com.sudhansh6.lumo

import android.content.Context
import android.webkit.WebView
import org.json.JSONObject

/** True while the visible section has height and text; otherwise Chromium lost its transparent surface. */
private const val PAINTED_JS = "(function(){var s=document.querySelector('section.page:not([hidden])');" +
    "return s&&s.getBoundingClientRect().height>0&&!!document.body.textContent.trim()?1:0})()"

/** Keeps Home's DOM, open thread and scroll through data updates and attachment/size changes. */
internal class HomeWebView(context: Context) : WebView(context) {
    var onReturn: (() -> Unit)? = null
    var shown: String? = null
    var ready = false
    @Volatile var hRows: List<HRow> = emptyList()

    /** A window point in CSS px, or null when it isn't on this WebView. */
    fun toPage(x: Float, y: Float): Pair<Float, Float>? {
        if (!isAttachedToWindow || !isShown) return null
        val at = IntArray(2).also(::getLocationInWindow)
        val lx = x - at[0]
        val ly = y - at[1]
        if (lx < 0f || ly < 0f || lx >= width || ly >= height) return null
        val density = resources.displayMetrics.density
        return lx / density to (ly + scrollY) / density
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); onReturn?.invoke() }
    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (oldh > 0 && h > oldh) onReturn?.invoke()
    }

    fun show(page: String) {
        shown = page
        ready = false
        hRows = emptyList()
        GenUiPage.load(this, page)
    }

    /** Data never navigates: patch after initial load, keeping the open thread and row positions. */
    fun update(page: String, content: String?) {
        if (!ready || shown == null || content == null) { show(page); return }
        shown = page
        evaluateJavascript("window.lumoPatch?window.lumoPatch(${JSONObject.quote(content)}):0") { done ->
            if (shown == page) {
                if (done == "1") GenUiPage.committed(page) else show(page)
            }
        }
    }

    /** Repaint only after load completion, never racing an in-flight navigation. */
    fun ensurePainted() {
        val page = shown ?: return
        if (!ready) return
        evaluateJavascript(PAINTED_JS) { painted ->
            if (painted != "1" && shown == page) {
                LumoLog.record(LogEvent.GENUI_OPEN_FAILED, code = 1)
                show(page)
            }
        }
    }
}
