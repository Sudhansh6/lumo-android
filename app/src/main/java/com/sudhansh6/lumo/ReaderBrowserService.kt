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
    private val deadline = Runnable { finish(null) }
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
        if (runCatching { inspect(url, html, reader) }.isFailure) finish(null)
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
        val served = java.util.concurrent.atomic.AtomicBoolean(false)
        view.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
                if (request.isForMainFrame && request.method == "GET" && request.url.toString() == SNAPSHOT &&
                    served.compareAndSet(false, true)) {
                    return WebResourceResponse("text/html", "UTF-8", 200, "OK", mapOf(
                        "Content-Security-Policy" to csp,
                        "X-DNS-Prefetch-Control" to "off", "Cache-Control" to "no-store", "Referrer-Policy" to "no-referrer", "Permissions-Policy" to
                            "geolocation=(), camera=(), microphone=()"
                    ), ByteArrayInputStream(bytes))
                }
                return WebResourceResponse("text/plain", "UTF-8", 403, "Blocked", emptyMap(), ByteArrayInputStream(ByteArray(0)))
            }

            override fun onPageFinished(view: WebView, address: String) {
                if (view !== web) return
                if (address != SNAPSHOT || !served.get() || phoneLocked()) { finish(null); return }
                val source = JSONObject.quote(url)
                val addressLiteral = JSONObject.quote(SNAPSHOT)
                if (reader != null) {
                    val recipe = Json.encodeToString(ConnectorFields.serializer(), reader.primary)
                    view.evaluateJavascript("(() => {const LUMO_DISCOVERY={url:$addressLiteral,source:$source,mode:'read',recipe:$recipe};return $script;})()") {
                        if (view === web) finish(it?.takeIf { !phoneLocked() && ReaderBrowserRows.decode(it) != null })
                    }
                    return
                }
                view.evaluateJavascript("(() => {const LUMO_DISCOVERY={url:$addressLiteral,source:$source,mode:'discover'};return $script;})()") { wire ->
                    if (view !== web) return@evaluateJavascript
                    val proof = ReaderBrowserProof.decode(wire)
                    if (proof == null || phoneLocked()) { finish(null); return@evaluateJavascript }
                    val recipe = Json.encodeToString(ConnectorFields.serializer(), proof.recipe.primary)
                    view.evaluateJavascript("(() => {const LUMO_DISCOVERY={url:$addressLiteral,source:$source,mode:'verify',recipe:$recipe};return $script;})()") verification@ { verified ->
                        if (view !== web) return@verification
                        val second = runCatching { JSONTokener(verified).nextValue() as? JSONObject }.getOrNull()
                        finish(wire.takeIf { !phoneLocked() && second?.optInt("version") == 1 &&
                            second.optInt("verified") == proof.verified })
                    }
                }
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                finish(null)
                return true
            }
        }
        view.loadUrl(SNAPSHOT)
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
