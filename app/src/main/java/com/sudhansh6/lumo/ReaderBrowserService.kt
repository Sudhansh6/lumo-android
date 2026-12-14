package com.sudhansh6.lumo

import android.app.Service
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import java.io.ByteArrayInputStream
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.json.JSONObject
import org.json.JSONTokener

/** Reconstruct only one anonymous HTML snapshot. Never navigate a live session or run page scripts. */
class ReaderBrowserService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private var web: WebView? = null
    private var peer: Messenger? = null
    private val deadline = Runnable { fail(Problem.NO_DOCUMENT) }
    private val inbox = Messenger(Handler(Looper.getMainLooper()) { msg ->
        if (msg.what != INSPECT || msg.sendingUid != applicationInfo.uid) return@Handler false
        val sender = msg.replyTo ?: return@Handler true
        val url = msg.data.getString(URL).orEmpty()
        val requested = msg.data.getString(READER)
        val reader = requested?.let(AuthoredConnectors::decode)
        val html = msg.data.getString(HTML).orEmpty()
        if (peer != null || phoneLocked() || PublicReaderSnapshot.target(url) == null ||
            (requested != null && (reader == null || reader.publicLinkedAt <= 0)) || html.length !in 1..PublicReaderSnapshot.MAX_BYTES) {
            send(sender, null)
            return@Handler true
        }
        peer = sender
        main.postDelayed(deadline, 22_000)
        if (runCatching { inspect(url, html, reader) }.isFailure) fail(Problem.START)
        true
    })

    override fun onBind(intent: Intent): IBinder = inbox.binder

    private fun inspect(url: String, html: String, reader: AuthoredConnector?) {
        if (!configured) {
            WebView.setDataDirectorySuffix("reader_discovery")
            configured = true
        }
        val script = assets.open("connectors/discover.js").bufferedReader().use { it.readText() }
        val csp = assets.open("connectors/snapshot.csp").bufferedReader().use { it.readText().trim() }
        val bytes = html.toByteArray(Charsets.UTF_8)
        if (bytes.size > PublicReaderSnapshot.MAX_BYTES) { finish(null); return }
        val view = WebView(this)
        web = view
        view.settings.apply {
            javaScriptEnabled = true // Only the packaged probe, enforced by response CSP.
            allowFileAccess = false
            allowContentAccess = false
            domStorageEnabled = false
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false)
            setGeolocationEnabled(false)
            blockNetworkImage = true
            // Only the packaged shell is ever navigated to. Use the proven MindDevice bootstrap
            // pattern; WebView Q providers may not start their detached renderer with HTTPS blocked.
            blockNetworkLoads = false
            safeBrowsingEnabled = false
        }
        android.webkit.CookieManager.getInstance().setAcceptCookie(false)
        val shell = """<!doctype html><meta charset="utf-8"><div id="lumo-reader-proof"></div>"""
        val served = java.util.concurrent.atomic.AtomicBoolean(false)
        view.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean = true

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
                if (request.isForMainFrame && request.method == "GET" && request.url.toString() == SNAPSHOT &&
                    served.compareAndSet(false, true)) {
                    return WebResourceResponse("text/html", "UTF-8", 200, "OK", mapOf(
                        "Content-Security-Policy" to csp, "Cache-Control" to "no-store",
                        "X-DNS-Prefetch-Control" to "off", "X-Content-Type-Options" to "nosniff",
                    ), ByteArrayInputStream(shell.toByteArray(Charsets.UTF_8)))
                }
                return WebResourceResponse("text/plain", "UTF-8", 403, "Blocked", emptyMap(), ByteArrayInputStream(ByteArray(0)))
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: android.webkit.WebResourceError) {
                if (view === web && request.isForMainFrame) fail(Problem.SHELL_NAVIGATION)
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                fail(Problem.RENDERER)
                return true
            }
        }
        // The HTML from the source is never a navigation or a response from this interceptor.
        val evidence = android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
        view.loadUrl(SNAPSHOT)
        awaitSnapshot(view, url, script, reader, evidence)
    }

    private fun awaitSnapshot(view: WebView, url: String, script: String, reader: AuthoredConnector?, evidence: String) {
        if (view !== web) return
        if (phoneLocked()) { fail(Problem.LOCKED); return }
        val ready = "globalThis.location.href === '$SNAPSHOT' && Boolean(document.getElementById('lumo-reader-proof')) && document.readyState !== 'loading'"
        view.evaluateJavascript(ready) { result ->
            if (view !== web) return@evaluateJavascript
            if (result != "true") {
                main.postDelayed({ awaitSnapshot(view, url, script, reader, evidence) }, 120)
            } else {
                view.settings.blockNetworkLoads = true
                runProbe(view, url, script, reader, evidence)
            }
        }
    }

    private fun runProbe(view: WebView, url: String, script: String, reader: AuthoredConnector?, evidence: String) {
        fun evaluate(mode: String, fields: ConnectorFields? = null, callback: (String?) -> Unit) {
            val recipe = fields?.let { Json.encodeToString(ConnectorFields.serializer(), it) } ?: "null"
            val address = JSONObject.quote(SNAPSHOT)
            val source = JSONObject.quote(url)
            val invocation = """(() => {
                const LUMO_PUBLIC_HTML = new TextDecoder().decode(Uint8Array.from(atob('$evidence'), c => c.charCodeAt(0)));
                const LUMO_DISCOVERY = {url:$address,source:$source,mode:'$mode',recipe:$recipe};
                return $script;})()"""
            view.evaluateJavascript(invocation) {
                if (view === web) {
                    if (phoneLocked()) fail(Problem.LOCKED)
                    else callback(it)
                }
            }
        }
        if (reader != null) {
            evaluate("read", reader.primary) { wire ->
                if (ReaderBrowserRows.decode(wire) != null) finish(wire) else fail(Problem.RECORDS)
            }
            return
        }
        evaluate("discover") { wire ->
            val proof = ReaderBrowserProof.decode(wire)
            if (proof == null) fail(Problem.DISCOVERY)
            else evaluate("verify", proof.recipe.primary) { verified ->
                val second = runCatching { JSONTokener(verified).nextValue() as? JSONObject }.getOrNull()
                if (second?.optInt("version") == 1 && second.optInt("verified") == proof.verified) finish(wire)
                else fail(Problem.VERIFICATION)
            }
        }
    }

    private enum class Problem { START, SHELL_NAVIGATION, RENDERER, NO_DOCUMENT, DISCOVERY, VERIFICATION, RECORDS, LOCKED }

    private fun fail(problem: Problem) {
        // Fixed phase only: no URL, selectors, document, exception text or records.
        LumoLog.record(LogEvent.WEB_READER_AUTHOR_FAILED, state = problem)
        finish(null)
    }

    private fun finish(wire: String?) {
        main.removeCallbacks(deadline)
        val view = web
        web = null
        view?.destroy()
        val sender = peer
        peer = null
        if (sender != null) send(sender, wire)
    }

    private fun send(sender: Messenger, wire: String?) {
        runCatching {
            sender.send(Message.obtain(null, RESULT).apply { data = Bundle().apply { putString(PROOF, wire) } })
        }
    }

    override fun onDestroy() { finish(null); super.onDestroy() }

    internal companion object {
        private var configured = false
        private const val SNAPSHOT = "https://lumo-reader.invalid/snapshot"
        const val INSPECT = 1
        const val RESULT = 2
        const val URL = "reader.url"
        const val HTML = "reader.html"
        const val READER = "reader.mapping"
        const val PROOF = "reader.proof"
    }
}

@Serializable
internal data class ReaderBrowserProof(val version: Int, val recipe: AuthoredConnector, val verified: Int) {
    companion object {
        fun decode(wire: String?): ReaderBrowserProof? {
            if (wire == null || wire.length !in 2..2048) return null
            return runCatching {
                Json.decodeFromString<ReaderBrowserProof>(wire).also {
                    require(it.version == 1 && it.verified in 3..50 && it.recipe.fallback == null && it.recipe.publicLinkedAt == 0L)
                    it.recipe.validated()
                }
            }.getOrNull()
        }
    }
}


@Serializable
internal data class ReaderBrowserRows(val version: Int, val rows: List<Row>) {
    @Serializable data class Row(val title: String, val href: String, val time: String = "")
    companion object {
        fun decode(wire: String?, allowed: (String) -> Boolean = { PublicReaderSnapshot.target(it) != null }): ReaderBrowserRows? {
            if (wire == null || wire.length !in 2..65_536) return null
            return runCatching {
                Json.decodeFromString<ReaderBrowserRows>(wire).also { result ->
                    require(result.version == 1 && result.rows.size in 3..50 &&
                        result.rows.map(Row::href).distinct().size == result.rows.size &&
                        result.rows.all { it.title.length in 1..180 && allowed(it.href) &&
                            (it.time.isEmpty() || AuthoredConnectors.recordTime(it.time) != null) })
                }
            }.getOrNull()
        }
    }
}
