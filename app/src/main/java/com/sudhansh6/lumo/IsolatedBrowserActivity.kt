package com.sudhansh6.lumo

import android.app.Application
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream

/** User-operated browser only. No JS bridge, DOM capture, background access, or sign-in automation. */
class IsolatedBrowserActivity : ComponentActivity() {
    private val message = mutableStateOf("")
    private val reviewLayout = mutableStateOf(false)
    private val checkingLayout = mutableStateOf(false)
    private var web: WebView? = null
    private fun privateProcess() = Application.getProcessName() == "$packageName:isolated_source"
    private val handler = Handler(Looper.getMainLooper())
    private var active = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val id = intent.getStringExtra(ID).orEmpty()
        val nonce = intent.getStringExtra(NONCE).orEmpty()
        val state = IsolatedBrowserLinks.read(this, id)?.takeIf { it.nonce == nonce }
        if (!privateProcess() || phoneLocked() || state == null || savedInstanceState != null || initialized) {
            finish(); return
        }
        val current = WebSources.get(this, id)
        val profile = current?.let { IsolatedBrowserLinks.profile(WebSites.all(this), it) }
        if (!state.revoked && (!state.matches(current) || profile == null)) {
            finish(); return
        }
        initialized = true
        if (runCatching { WebView.setDataDirectorySuffix(state.directory) }.isFailure) { finish(); return }
        if (state.revoked) {
            clear(state)
        } else if (profile != null) {
            active = true
            showBrowser(state, profile)
            lifecycleScope.launch {
                while (!isFinishing && !isDestroyed) {
                    val allowed = withContext(Dispatchers.IO) { stillAllowed(state) }
                    if (!allowed) { active = false; finish(); break }
                    delay(750)
                }
            }
        }
    }

    private fun showBrowser(state: IsolatedBrowserLink, profile: WebSiteProfile) {
        val cookies = CookieManager.getInstance()
        cookies.setAcceptCookie(true)
        val view = WebView(this)
        web = view
        view.isSaveEnabled = false
        view.setOnLongClickListener { true }
        view.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false)
            safeBrowsingEnabled = true
            setGeolocationEnabled(false)
            userAgentString = WebSites.desktopUserAgent(userAgentString)
            useWideViewPort = true
            loadWithOverviewMode = true
            builtInZoomControls = true
            displayZoomControls = false
        }
        cookies.setAcceptThirdPartyCookies(view, false)
        view.webChromeClient = object : WebChromeClient() {
            override fun onPermissionRequest(request: PermissionRequest) = request.deny()
            override fun onGeolocationPermissionsShowPrompt(origin: String?, callback: GeolocationPermissions.Callback) =
                callback.invoke(origin, false, false)
        }
        view.setDownloadListener { _, _, _, _, _ -> message.value = "Downloads are disabled in this isolated browser." }
        view.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (!active || phoneLocked()) { finish(); return true }
                val allowed = IsolatedBrowserLinks.permits(profile, request.url.toString(), request.isForMainFrame, request.method)
                if (!allowed && request.isForMainFrame) message.value = "This browser only opens the connected source."
                return !allowed
            }

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                if (IsolatedBrowserLinks.permits(profile, request.url.toString(), request.isForMainFrame, request.method)) null
                else WebResourceResponse("text/plain", "UTF-8", 403, "Forbidden", emptyMap(), ByteArrayInputStream(byteArrayOf()))

            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                if (!IsolatedBrowserLinks.permits(profile, url, true) || !active || phoneLocked()) {
                    // No external handoff, new window, or scheme upgrade with this browser's session.
                    view.stopLoading()
                    message.value = "Navigation outside the isolated source was stopped."
                }
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                finish()
                return true
            }
        }
        setContent {
            LumoTheme {
                LumoPage("Isolated source browser", onBack = ::finish, scroll = false, actions = {
                    if (profile.extract.listLabel.isNotBlank()) {
                        LumoComponents.PillButton("Check layout", LumoComponents.PillVariant.Quiet,
                            onClick = { reviewLayout.value = true }, enabled = !checkingLayout.value)
                    }
                }) {
                    Column(Modifier.fillMaxSize()) {
                        Text("Sign in on the website yourself. No reader or background access is enabled.",
                            modifier = Modifier.padding(LumoSpace.inset), style = LumoType.footnote)
                        if (message.value.isNotBlank()) Text(message.value,
                            modifier = Modifier.padding(LumoSpace.inset), style = LumoType.footnote)
                        AndroidView(factory = { view }, modifier = Modifier.weight(1f))
                    }
                }
                if (reviewLayout.value) AlertDialog(
                    onDismissRequest = { reviewLayout.value = false },
                    title = { Text("Check this page’s layout?") },
                    text = { Text("Lumo will count visible list rows on this phone. It won’t read or save messages, sign in, or send anything.") },
                    confirmButton = {
                        LumoComponents.PillButton("Check locally", LumoComponents.PillVariant.Primary, onClick = {
                            reviewLayout.value = false
                            checkingLayout.value = true
                            lifecycleScope.launch {
                                try {
                                    message.value = IsolatedBrowserStructure.check(this@IsolatedBrowserActivity, view, state,
                                        profile.extract.listLabel) {
                                        active && web === view && !phoneLocked() &&
                                            withContext(Dispatchers.IO) { stillAllowed(state) }
                                    }
                                } finally { checkingLayout.value = false }
                            }
                        })
                    },
                    dismissButton = {
                        LumoComponents.PillButton("Cancel", LumoComponents.PillVariant.Quiet,
                            onClick = { reviewLayout.value = false })
                    },
                )
            }
        }
        view.loadUrl(state.page)
    }

    private fun stillAllowed(state: IsolatedBrowserLink): Boolean =
        !phoneLocked() && IsolatedBrowserLinks.read(this, state.source) == state &&
            state.matches(WebSources.get(this, state.source))

    private fun clear(state: IsolatedBrowserLink) {
        val cookies = CookieManager.getInstance()
        cookies.setAcceptCookie(false)
        cookies.removeAllCookies {
            cookies.flush()
            WebStorage.getInstance().deleteAllData()
            // Clearing uses the revoked directory and opens no website. A revoked directory is never reused.
            val view = WebView(this)
            view.clearCache(true)
            view.destroy()
            val removed = IsolatedBrowserLinks.finishClear(this, state)
            Toast.makeText(this, if (removed) "Isolated browser access removed on this phone."
                else "Could not finish revoking this isolated browser.", Toast.LENGTH_SHORT).show()
            finish()
        }
    }

    override fun onStop() {
        super.onStop()
        // No account page can remain running after the person leaves the visible browser.
        active = false
        if (web != null) finish()
    }

    override fun onDestroy() {
        active = false
        handler.removeCallbacksAndMessages(null)
        web?.let { view ->
            runCatching { view.stopLoading(); CookieManager.getInstance().flush(); view.destroy() }
        }
        web = null
        super.onDestroy()
        if (privateProcess()) handler.postDelayed({ Process.killProcess(Process.myPid()) }, 150)
    }

    companion object {
        private const val ID = "isolated-source"
        private const val NONCE = "isolated-epoch"
        private var initialized = false

        internal fun open(context: Context, link: IsolatedBrowserLink) {
            context.startActivity(Intent(context, IsolatedBrowserActivity::class.java)
                .putExtra(ID, link.source).putExtra(NONCE, link.nonce))
        }
    }
}
