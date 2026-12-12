package com.sudhansh6.lumo

import android.content.Context
import android.graphics.Bitmap
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.ServiceWorkerController
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import java.io.ByteArrayInputStream
import java.net.URI
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/** Optional signed-out compatibility check for a bundled source. It never opens a user's session. */
internal object PublicBrowserCompatibility {
    private val command = Regex("(?i)check (desktop )?browser compatibility for (.{1,100})")
    data class Request(val source: String, val desktop: Boolean)

    fun target(text: String): Request? = text.takeIf { it.length <= 145 && it.none(Char::isISOControl) }
        ?.trim()?.trimEnd('?', '!', '.')?.let(command::matchEntire)?.let {
            Request(it.groupValues[2].trim(), it.groupValues[1].isNotEmpty())
        }

    fun profile(profiles: List<WebSiteProfile>, requested: String): WebSiteProfile? =
        profiles.singleOrNull { it.publicBrowserCheckHosts.isNotEmpty() &&
            (it.name.equals(requested, true) || it.host.equals(requested, true)) }
            ?.takeIf { vetted(it) }

    private fun vetted(p: WebSiteProfile): Boolean =
        p.url == "https://${p.host}/" && host(p.url) == p.host && p.publicBrowserCheckHosts.size <= 4 &&
            p.publicBrowserCheckHosts.all { host("https://$it/") == it }

    private fun host(address: String): String? = runCatching {
        val uri = URI(address)
        uri.host?.takeIf { uri.scheme == "https" && uri.rawUserInfo == null && uri.port == -1 &&
            it.matches(Regex("[a-z][a-z0-9.-]{1,126}[a-z]")) && '.' in it }
    }.getOrNull()

    fun allowed(profile: WebSiteProfile, address: String, main: Boolean, method: String): Boolean {
        if (method != "GET") return false
        val host = host(address) ?: return false
        return if (main) address == profile.url else host == profile.host || host in profile.publicBrowserCheckHosts
    }

    suspend fun run(context: Context, profile: WebSiteProfile, desktop: Boolean): SourceProfileProbe.Outcome {
        check(vetted(profile) && !context.phoneLocked() && (!desktop || profile.desktop))
        val cookies = CookieManager.getInstance()
        cookies.setAcceptCookie(false)
        ServiceWorkerController.getInstance().serviceWorkerWebSettings.blockNetworkLoads = true
        val view = WebView(context)
        var result: SourceProfileProbe.Outcome? = null
        try {
            view.settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                allowFileAccess = false
                allowContentAccess = false
                setSupportMultipleWindows(false)
                javaScriptCanOpenWindowsAutomatically = false
                safeBrowsingEnabled = true
                // Explicitly compare the source's existing desktop-site profile; no automatic fallback
                // and no session reuse. This never sets a login or grants a source capability.
                if (desktop) {
                    userAgentString = WebSites.desktopUserAgent(userAgentString)
                    useWideViewPort = true
                    loadWithOverviewMode = true
                }
                setGeolocationEnabled(false)
            }
            cookies.setAcceptThirdPartyCookies(view, false)
            view.webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    val allowed = allowed(profile, request.url.toString(), request.isForMainFrame, request.method)
                    if (!allowed && request.isForMainFrame) result = redirect(profile, request.url.toString())
                    return !allowed
                }

                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                    if (allowed(profile, request.url.toString(), request.isForMainFrame, request.method)) null
                    else WebResourceResponse("text/plain", "UTF-8", 403, "Forbidden", emptyMap(), ByteArrayInputStream(byteArrayOf()))

                override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                    if (url != profile.url) {
                        result = redirect(profile, url)
                        view.stopLoading()
                    }
                }
                override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                    if (request.isForMainFrame && result == null) result = SourceProfileProbe.Outcome.COMPAT_INCONCLUSIVE
                }
                override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                    result = SourceProfileProbe.Outcome.COMPAT_INCONCLUSIVE
                    return true
                }
            }
            view.loadUrl(profile.url)
            repeat(38) {
                if (context.phoneLocked()) return SourceProfileProbe.Outcome.FAILED
                result?.let { return it }
                if (view.url == profile.url) {
                    when (evaluate(view)) {
                        "\"SIGN_IN\"" -> return SourceProfileProbe.Outcome.COMPAT_SIGN_IN
                        "\"UNSUPPORTED\"" -> return SourceProfileProbe.Outcome.COMPAT_UNSUPPORTED
                    }
                }
                delay(675)
            }
            return SourceProfileProbe.Outcome.COMPAT_INCONCLUSIVE
        } finally {
            view.stopLoading()
            view.clearCache(true)
            view.destroy()
            // This is the worker's never-shared data directory, selected before any WebView use.
            WebStorage.getInstance().deleteAllData()
        }
    }

    private fun redirect(profile: WebSiteProfile, address: String) =
        if (host(address) == profile.host) SourceProfileProbe.Outcome.COMPAT_ROUTE else SourceProfileProbe.Outcome.COMPAT_REDIRECT

    private suspend fun evaluate(view: WebView): String? = suspendCancellableCoroutine { call ->
        view.evaluateJavascript("""(() => {
          if (!isSecureContext || document.readyState === 'loading' || !document.body) return null;
          const body = (document.body.innerText || '').slice(0, 4096).toLowerCase();
          if (/browser (isn't|is not) supported|browser (is )?unsupported|works with google chrome|update (your )?browser/.test(body)) return 'UNSUPPORTED';
          if (/scan (the |this )?qr code|link with phone number|log in with phone number/.test(body)) return 'SIGN_IN';
          const marks = Array.from(document.querySelectorAll('[role="img"][aria-label],img[alt],canvas[aria-label]')).slice(0,40);
          return marks.some(e => e.getClientRects().length && /qr code/i.test(e.getAttribute('aria-label') || e.alt || ''))
            ? 'SIGN_IN' : null;
        })()""") { if (call.isActive) call.resume(it) }
    }
}
