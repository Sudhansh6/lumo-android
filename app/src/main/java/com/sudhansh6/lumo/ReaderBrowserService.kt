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
        main.postDelayed(deadline, 8_000)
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
        // Give the offscreen renderer real bounds without adding an overlay or requesting permissions.
        val metrics = resources.displayMetrics
        val width = android.view.View.MeasureSpec.makeMeasureSpec(metrics.widthPixels, android.view.View.MeasureSpec.EXACTLY)
        val height = android.view.View.MeasureSpec.makeMeasureSpec(metrics.heightPixels, android.view.View.MeasureSpec.EXACTLY)
        view.measure(width, height)
        view.layout(0, 0, metrics.widthPixels, metrics.heightPixels)
        view.settings.apply {
            javaScriptEnabled = true // Only the packaged probe, enforced by response CSP.
            allowFileAccess = false
            allowContentAccess = false
            domStorageEnabled = false
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false)
            setGeolocationEnabled(false)
            blockNetworkImage = true
            blockNetworkLoads = true
            safeBrowsingEnabled = false
        }
        android.webkit.CookieManager.getInstance().setAcceptCookie(false)
        view.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                request.isForMainFrame || request.url.toString() != "about:srcdoc"

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse =
                WebResourceResponse("text/plain", "UTF-8", 403, "Blocked", emptyMap(), ByteArrayInputStream(ByteArray(0)))

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                fail(Problem.RENDERER)
                return true
            }
        }
        // Do not start an HTTPS request merely to intercept it. Android Q can reject that request
        // before the interceptor runs with network loads blocked. The browser gets local bytes,
        // and the original page is an escaped attribute of a no-scripts sandbox, not top-level HTML.
        val content = android.text.TextUtils.htmlEncode(html)
        view.loadDataWithBaseURL(SNAPSHOT, """<!doctype html><meta charset="utf-8">
            <meta http-equiv="Content-Security-Policy" content="$csp">
            <meta http-equiv="x-dns-prefetch-control" content="off">
            <iframe id="evidence" sandbox="allow-same-origin" referrerpolicy="no-referrer"
                style="width:100%;height:100vh;border:0" srcdoc="$content"></iframe>
        """.trimIndent(), "text/html", "UTF-8", null)
        awaitSnapshot(view, url, script, reader)
    }

    private fun awaitSnapshot(view: WebView, url: String, script: String, reader: AuthoredConnector?) {
        if (view !== web) return
        if (phoneLocked()) { fail(Problem.LOCKED); return }
        val ready = """(() => globalThis.location.href==='$SNAPSHOT' &&
            document.getElementById('evidence')?.contentDocument?.URL==='about:srcdoc' &&
            document.getElementById('evidence').contentDocument.readyState==='complete')()"""
        view.evaluateJavascript(ready) { result ->
            if (view !== web) return@evaluateJavascript
            if (result != "true") {
                main.postDelayed({ awaitSnapshot(view, url, script, reader) }, 120)
            } else runProbe(view, url, script, reader)
        }
    }

    private fun runProbe(view: WebView, url: String, script: String, reader: AuthoredConnector?) {
        fun evaluate(mode: String, fields: ConnectorFields? = null, callback: (String?) -> Unit) {
            val recipe = fields?.let { Json.encodeToString(ConnectorFields.serializer(), it) } ?: "null"
            val address = JSONObject.quote(SNAPSHOT)
            val source = JSONObject.quote(url)
            val invocation = """(() => {
                const frame = globalThis.document.getElementById('evidence');
                const page = frame?.contentWindow;
                if (!page || page.location.href !== 'about:srcdoc') return null;
                const document = page.document, location = page.location, getComputedStyle = page.getComputedStyle.bind(page);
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

    private enum class Problem { START, RENDERER, NO_DOCUMENT, DISCOVERY, VERIFICATION, RECORDS, LOCKED }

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
    @Serializable data class Row(val title: String, val href: String)
    companion object {
        fun decode(wire: String?): ReaderBrowserRows? {
            if (wire == null || wire.length !in 2..65_536) return null
            return runCatching {
                Json.decodeFromString<ReaderBrowserRows>(wire).also { result ->
                    require(result.version == 1 && result.rows.size in 3..50 &&
                        result.rows.all { it.title.length in 1..180 && PublicReaderSnapshot.target(it.href) != null })
                }
            }.getOrNull()
        }
    }
}
