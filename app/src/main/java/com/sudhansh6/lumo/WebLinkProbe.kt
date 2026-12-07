package com.sudhansh6.lumo

import android.os.Handler
import android.webkit.WebView

/** Fixed diagnostic values only; the WebView never hands the native probe DOM text or QR data. */
internal enum class WebLinkStage {
    STARTED, COMMITTED, FINISHED, LOAD_ERROR, HTTP_ERROR, LOADING, EMPTY, QR_IN_VIEWPORT, QR_OUTSIDE_VIEWPORT, PAIRING_PAGE,
    LINKED_LIST, UNSUPPORTED_BROWSER, PAIRING_FAILED, OTHER;

    companion object {
        fun fromProbe(json: String?): WebLinkStage? = entries.drop(5).firstOrNull { "\"${it.name}\"" == json }
    }
}

internal class WebLinkProbe(private val view: WebView, private val url: String, private val handler: Handler, private val script: String) {
    private var active = false
    private var epoch = 0L
    private var pending: Long? = null
    private var last: WebLinkStage? = null
    private val sample = object : Runnable {
        override fun run() {
            if (!active) return
            handler.postDelayed(this, 3_000)
            val generation = epoch
            if (pending == generation || !view.isShown || !WebWatchSnapshot.samePage(url, view.url)) return
            pending = generation
            view.evaluateJavascript(script) { raw ->
                if (pending == generation) pending = null
                if (!active || generation != epoch || !WebWatchSnapshot.samePage(url, view.url)) return@evaluateJavascript
                val stage = WebLinkStage.fromProbe(raw) ?: return@evaluateJavascript
                if (last != stage) { last = stage; LumoLog.record(LogEvent.WEB_LINK_STAGE, state = stage) }
            }
        }
    }

    fun resume() { if (!active) { active = true; handler.post(sample) } }
    fun pause() { active = false; epoch++; handler.removeCallbacks(sample) }
    fun navigation(stage: WebLinkStage, code: Int? = null) {
        if (stage == WebLinkStage.STARTED) { epoch++; last = null }
        LumoLog.record(LogEvent.WEB_LINK_STAGE, code = code, state = stage)
    }
}
