package com.sudhansh6.lumo

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.widget.LinearLayout
import android.webkit.CookieManager
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.ComposeView

/**
 * A source's site inside Lumo, in the same isolated WebView profile as the runner: sign in, link a device by QR,
 * or read and reply (WhatsApp Web). The user types and taps; Lumo never does.
 */
class ConnectorLoginActivity : androidx.activity.ComponentActivity() {
    private var webView: WebView? = null
    private var visibleWatch: VisibleWebWatch? = null
    private var linkProbe: WebLinkProbe? = null
    private var resumed = false
    private var sourceId = ""
    private var acquired = false
    private var finishWithSync = false
    private val host = mutableStateOf("")
    private val loadProblem = mutableStateOf<String?>(null)
    private val handler = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (BuildConfig.DEBUG && intent.getBooleanExtra(EXTRA_DEBUG_SHOW_LOCKED, false)) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        }
        if (!ConnectorWebProfile.ready) { finish(); return }
        acquireThenStart(0)
    }

    /** The user's action wins over a background sync: stop it (it reports its unfinished sites as skipped). */
    private fun acquireThenStart(attempt: Int) {
        if (isFinishing || isDestroyed) return
        if (ConnectorWebSessionLock.acquire()) { acquired = true; start(); return }
        if (attempt == 0) stopService(Intent(this, ConnectorWebSyncService::class.java))
        if (attempt < 20) handler.postDelayed({ acquireThenStart(attempt + 1) }, 150)
        else {
            android.widget.Toast.makeText(this, "A website is syncing. Try again shortly.", android.widget.Toast.LENGTH_SHORT).show()
            finish()
        }
    }

    private fun start() {
        ConnectorWebProfile.applyForgets(this)
        sourceId = intent.getStringExtra(EXTRA_ID)?.takeIf(WebSourceIds::isSafe).orEmpty()
        val url = WebUrls.normalize(intent.getStringExtra(EXTRA_URL).orEmpty())
        if (sourceId.isEmpty() || url == null) { finish(); return }
        if (!intent.getBooleanExtra(EXTRA_SYNC_ON_CLOSE, true)) {
            val existing = WebSources.get(this, sourceId)
            if (phoneLocked() || existing == null || existing.state != WebSourceState.SYNCED || WebUrls.origin(existing.url) != WebUrls.origin(url)) {
                finish()
                return
            }
        }
        val profile = WebSites.forUrl(this, url)
        val showHint = intent.getBooleanExtra(EXTRA_SHOW_HINT, false)
        host.value = Uri.parse(url).host.orEmpty()
        val view = WebView(this).apply {
            ConnectorWebRunner.configure(this, this@ConnectorLoginActivity, profile)
            // Keep the desktop layout fitted to the phone, with manual zoom for the site's QR or sign-in form.
            settings.builtInZoomControls = true
            settings.displayZoomControls = false
            webViewClient = object : WebViewClient() {
                // Always show the host actually displayed, including after redirects (where you are typing).
                override fun onPageStarted(view: WebView, pageUrl: String?, favicon: android.graphics.Bitmap?) {
                    visibleWatch?.navigating()
                    linkProbe?.navigation(WebLinkStage.STARTED)
                    host.value = pageUrl?.let { Uri.parse(it).host }.orEmpty()
                    loadProblem.value = null
                }
                override fun onPageCommitVisible(view: WebView, url: String?) {
                    linkProbe?.navigation(WebLinkStage.COMMITTED)
                }
                override fun onPageFinished(view: WebView, url: String?) {
                    linkProbe?.navigation(WebLinkStage.FINISHED)
                }
                override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                    if (request.isForMainFrame) {
                        linkProbe?.navigation(WebLinkStage.LOAD_ERROR, error.errorCode)
                        loadProblem.value = WebFailure.signInLoad(error.errorCode)
                    }
                }
                override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
                    if (request.isForMainFrame) {
                        linkProbe?.navigation(WebLinkStage.HTTP_ERROR, response.statusCode)
                        loadProblem.value = WebFailure.signInHttp(response.statusCode)
                    }
                }
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    if (request.url.host.equals("accounts.google.com", true)) {
                        android.widget.Toast.makeText(this@ConnectorLoginActivity, "Google sign-in can't run inside an app. Use the site's own sign-in.", android.widget.Toast.LENGTH_LONG).show()
                    }
                    return ConnectorWebRunner.blocked(request.url)
                }
                // A dead renderer must not take :connector_web down. The session (cookies, IndexedDB) is kept.
                override fun onRenderProcessGone(view: WebView, detail: android.webkit.RenderProcessGoneDetail): Boolean {
                    if (view === webView) {
                        visibleWatch?.pause(disconnect = false)
                        visibleWatch = null
                        linkProbe?.pause()
                        linkProbe = null
                        webView = null
                    }
                    (view.parent as? ViewGroup)?.removeView(view)
                    runCatching { view.destroy() }
                    android.widget.Toast.makeText(this@ConnectorLoginActivity, "The page crashed. Open it again to retry.", android.widget.Toast.LENGTH_LONG).show()
                    finish()
                    return true
                }
            }
        }
        webView = view
        if (profile.qr && showHint) {
            runCatching { assets.open("connectors/link-status.js").bufferedReader().use { it.readText() } }.getOrNull()?.let { script ->
                linkProbe = WebLinkProbe(view, url, handler, WebSites.hintsScript(profile) + script).also { if (resumed) it.resume() }
            }
        }
        if (profile.watchesList) {
            // This Activity runs in the connector process; use a fresh read of the atomically saved config.
            Thread {
                val cfg = kotlinx.coroutines.runBlocking { UiConfigStore(filesDir).load().config }
                val reader = MessageReaders.forSource(cfg, sourceId, url)
                runOnUiThread {
                    if (view === webView && !isFinishing && !isDestroyed)
                        visibleWatch = VisibleWebWatch(this, view, sourceId, url, profile, reader).also { if (resumed) it.resume() }
                }
            }.start()
        }
        val header = ComposeView(this).apply {
            setContent {
                LumoTheme {
                    ConnectorLoginHeader(
                        host = host.value,
                        title = if (profile.qr && showHint) "Link ${profile.name}" else "",
                        hint = profile.signInHint.takeIf { showHint }.orEmpty(),
                        onBack = { if (view.canGoBack()) view.goBack() else finishLogin() },
                        onDone = ::finishLogin,
                        loadProblem = loadProblem.value,
                        onRetry = { view.loadUrl(url) }
                    )
                }
            }
        }
        // Keep the browser directly in the native view tree; Compose only draws the header.
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(header, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(view, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        })
        view.loadUrl(url)
    }

    private fun finishLogin() { finishWithSync = intent.getBooleanExtra(EXTRA_SYNC_ON_CLOSE, true); finish() }

    override fun onResume() {
        super.onResume()
        resumed = true
        visibleWatch?.resume()
        linkProbe?.resume()
    }

    override fun onPause() {
        resumed = false
        visibleWatch?.pause()
        linkProbe?.pause()
        CookieManager.getInstance().flush()
        super.onPause()
    }

    override fun onDestroy() {
        linkProbe?.pause()
        linkProbe = null
        handler.removeCallbacksAndMessages(null)
        visibleWatch?.pause(disconnect = false)
        visibleWatch = null
        CookieManager.getInstance().flush()
        webView?.let { view ->
            view.stopLoading()
            (view.parent as? ViewGroup)?.removeView(view)
            view.destroy()
        }
        webView = null
        if (acquired) ConnectorWebSessionLock.release()
        if (finishWithSync && sourceId.isNotEmpty()) {
            sendBroadcast(Intent(this, ConnectorEventReceiver::class.java)
                .setAction(ConnectorEventReceiver.ACTION_SYNC_AFTER_LOGIN)
                .putExtra(ConnectorEventReceiver.EXTRA_ID, sourceId))
        }
        super.onDestroy()
    }

    companion object {
        const val EXTRA_ID = "connector.id"
        const val EXTRA_URL = "connector.url"
        /** Sign-in/link (not reading or replying): show the site's sign-in hint above the page. */
        const val EXTRA_SHOW_HINT = "connector.show_hint"
        /** Viewing a connected fare page is not a connector refresh request. */
        const val EXTRA_SYNC_ON_CLOSE = "connector.sync_on_close"
        const val EXTRA_DEBUG_SHOW_LOCKED = "debug_show_when_locked"
    }
}

@Composable
private fun ConnectorLoginHeader(host: String, title: String, hint: String, onBack: () -> Unit, onDone: () -> Unit,
                                 loadProblem: String?, onRetry: () -> Unit) {
    Column(modifier = Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background)) {
        PageBar(onBack, Modifier.padding(end = LumoSpace.compact), title = title.ifBlank { host }) {
            TextButton(onClick = onDone) { Text("Done") }
        }
        val note = listOf(host.takeIf { title.isNotBlank() }, hint.ifBlank { null }).filterNotNull().joinToString(" · ")
        if (note.isNotEmpty()) {
            Text(note, modifier = Modifier.fillMaxWidth().padding(horizontal = LumoSpace.inset, vertical = LumoSpace.tight), style = LumoType.footnote, color = LumoPalette.Label2)
        }
        if (loadProblem != null) {
            Row(Modifier.fillMaxWidth().padding(horizontal = LumoSpace.inset), verticalAlignment = Alignment.CenterVertically) {
                Text(loadProblem, Modifier.weight(1f), style = LumoType.subhead, color = LumoPalette.Label2)
                LumoComponents.PillButton("Try again", LumoComponents.PillVariant.Quiet, onRetry)
            }
        }
    }
}
