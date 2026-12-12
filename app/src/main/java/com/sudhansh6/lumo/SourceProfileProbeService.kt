package com.sudhansh6.lumo

import android.app.Application
import android.app.Service
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.Process
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import java.io.ByteArrayInputStream
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import kotlin.coroutines.resume

/** Private browser process for synthetic proof only. Never uses ordinary/default connector storage. */
class SourceProfileProbeService : Service() {
    private val boot = UUID.randomUUID().toString()
    private val work = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val main = Handler(Looper.getMainLooper())
    private var job: Job? = null
    private var used = false
    private var coldDirectoryProfile: String? = null
    private enum class Check {
        BOOT, PROFILE, DOCUMENT, EMPTY_A, COOKIE_A, EMPTY_B, COOKIE_B, REDIRECT,
        REOPEN, PRE_AUTH, STALE_PROFILE, AUTHOR, REVOKE, CLEAN,
        EMPTY_ADDRESS, EMPTY_COOKIE_PRESENT, EMPTY_STORAGE_PRESENT, EMPTY_API_ERROR, EMPTY_NO_RESULT,
    }
    private var checkpoint = Check.BOOT
    private val inbox = Messenger(Handler(Looper.getMainLooper()) { msg ->
        if (msg.what != SourceProfileProbe.COMMAND || msg.sendingUid != applicationInfo.uid) return@Handler false
        val sender = msg.replyTo ?: return@Handler true
        val fixture = SourceProfileScope.fixture(msg.data.getString(SourceProfileProbe.RUN).orEmpty())
        val phase = SourceProfileProbe.Phase.entries.firstOrNull { it.name == msg.data.getString(SourceProfileProbe.PHASE) }
        if (used || fixture == null || phase == null || phoneLocked() || !privateProcess()) {
            reply(sender, SourceProfileProbe.Outcome.FAILED)
            return@Handler true
        }
        used = true
        job = work.launch {
            val outcome = try {
                withTimeout(43_000) {
                    val op = phase.directoryStep
                    if (op != null) {
                        val link = fixture[phase.directorySlot]
                        // Must be the very first WebView access in this distinct cold worker.
                        // All cookie access below is to this synthetic directory, not the app default.
                        WebView.setDataDirectorySuffix("probe_cold_${link.profileName}")
                        coldDirectoryProfile = link.profileName
                        directoryPhase(link, phase.directorySlot, op)
                        SourceProfileProbe.Outcome.OK
                    } else {
                        WebView.setDataDirectorySuffix("source_profile_probe")
                        if (!WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) SourceProfileProbe.Outcome.UNSUPPORTED
                        else {
                            when (phase) {
                                SourceProfileProbe.Phase.SEED -> seed(fixture, proveRedirect = true)
                                SourceProfileProbe.Phase.SEED_AUTHOR -> seed(fixture, proveRedirect = false)
                                SourceProfileProbe.Phase.REOPEN -> reopen(fixture)
                                SourceProfileProbe.Phase.AUTHOR -> author(fixture)
                                SourceProfileProbe.Phase.CLEAN -> clean(fixture)
                                else -> error("Unexpected synthetic phase")
                            }
                            SourceProfileProbe.Outcome.OK
                        }
                    }
                }
            } catch (_: kotlinx.coroutines.TimeoutCancellationException) {
                SourceProfileProbe.Outcome.FAILED
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                SourceProfileProbe.Outcome.FAILED
            }
            if (outcome == SourceProfileProbe.Outcome.FAILED)
                LumoLog.record(LogEvent.SOURCE_PROFILE_TEST_FAILED, state = checkpoint, code = phase.ordinal)
            reply(sender, if (phoneLocked()) SourceProfileProbe.Outcome.FAILED else outcome)
        }
        true
    })

    private fun privateProcess() = Application.getProcessName() == "$packageName:source_profile_probe"
    override fun onBind(intent: Intent): IBinder = inbox.binder
    override fun onUnbind(intent: Intent): Boolean {
        // ProfileStore cannot delete profiles loaded in this process. Verify/clean in a new one,
        // and never stop the app or the ordinary connector process.
        job?.cancel()
        if (privateProcess()) main.postDelayed({ Process.killProcess(Process.myPid()) }, 130)
        return false
    }
    override fun onDestroy() { work.cancel(); super.onDestroy() }

    private fun reply(to: Messenger, outcome: SourceProfileProbe.Outcome) {
        runCatching { to.send(Message.obtain(null, SourceProfileProbe.REPLY).apply {
            data = Bundle().apply {
                putString(SourceProfileProbe.OUTCOME, outcome.name)
                putString(SourceProfileProbe.BOOT, boot)
            }
        }) }
    }

    private suspend fun seed(fixture: List<SourceProfileScope>, proveRedirect: Boolean) {
        fixtureView(fixture[0]) { view, _ ->
            checkpoint = Check.EMPTY_A
            check(empty(view))
            checkpoint = Check.COOKIE_A
            write(view, "alpha")
            check(owns(view, "alpha"))
        }
        fixtureView(fixture[1]) { view, _ ->
            checkpoint = Check.EMPTY_B
            check(empty(view))
            checkpoint = Check.COOKIE_B
            write(view, "beta")
            check(owns(view, "beta"))
        }
        if (proveRedirect) fixtureView(fixture[0]) { view, guard ->
            checkpoint = Check.REDIRECT
            check(owns(view, "alpha"))
            // Deliberately request an outside navigation from the fixture; native must stop it.
            evaluate(view, "location.replace('$OUTSIDE'); true")
            repeat(45) {
                if (guard.blocked) return@repeat
                delay(80)
            }
            check(guard.blocked && owns(view, "alpha"))
        }
        delay(5_500) // Give Chromium’s asynchronous web storage transaction time to settle before cold restart.
    }

    private suspend fun reopen(fixture: List<SourceProfileScope>) {
        fixtureView(fixture[0]) { view, _ -> checkpoint = Check.REOPEN; check(owns(view, "alpha")) }
        fixtureView(fixture[1]) { view, _ -> checkpoint = Check.REOPEN; check(owns(view, "beta")) }
        fixtureView(fixture[2]) { view, _ -> checkpoint = Check.REOPEN; check(empty(view)) }
    }

    private suspend fun author(fixture: List<SourceProfileScope>) {
        val script = assets.open("connectors/discover.js").bufferedReader().use { it.readText() }
        val now = System::currentTimeMillis
        val grant = requireNotNull(SignedReaderEvidence.open(fixture[0], PAGE, now()))
        // Empty relink is not allowed even though the underlying domain is identical.
        fixtureView(fixture[2]) { view, _ ->
            checkpoint = Check.PRE_AUTH
            check(empty(view))
            check(grant.discover(script, { active(view, fixture[2], "alpha") }, now) { evaluate(view, it) } == null)
        }
        // The other source has its own positive login marker, not authority over A.
        fixtureView(fixture[1]) { view, _ ->
            checkpoint = Check.STALE_PROFILE
            check(owns(view, "beta"))
            check(grant.discover(script, { active(view, fixture[1], "beta") }, now) { evaluate(view, it) } == null)
        }
        fixtureView(fixture[0], evidenceShell = true) { view, _ ->
            checkpoint = Check.AUTHOR
            check(owns(view, "alpha"))
            check(grant.discover(script, { active(view, fixture[0], "beta") }, now) { evaluate(view, it) } == null)
            SignedReaderFixture.exercise(fixture[0], PAGE, script,
                active = { active(view, fixture[0], "alpha") }, evaluate = { evaluate(view, it) })
            checkpoint = Check.REVOKE
            check(evaluate(view, "document.cookie='$KEY=; Path=/; Secure; Max-Age=0'; localStorage.removeItem('$KEY'); true") == "true")
            check(empty(view))
            check(grant.discover(script, { active(view, fixture[0], "alpha") }, now) { evaluate(view, it) } == null)
        }
    }

    private suspend fun active(view: WebView, scope: SourceProfileScope, marker: String): SignedReaderEvidence.Active? {
        if (phoneLocked() || view.url != PAGE) return null
        return SignedReaderEvidence.Active(scope, WebViewCompat.getProfile(view).name, PAGE, owns(view, marker))
    }

    private suspend fun directoryPhase(scope: SourceProfileScope, slot: Int, step: SourceProfileProbe.Step) {
        check(coldDirectoryProfile == scope.profileName)
        val marker = if (slot == 0) "alpha" else "beta"
        fixtureView(scope) { view, guard ->
            when (step) {
                SourceProfileProbe.Step.SEED -> {
                    checkpoint = Check.EMPTY_A
                    check(empty(view))
                    checkpoint = Check.COOKIE_A
                    write(view, marker)
                    check(owns(view, marker))
                    // localStorage is committed asynchronously; fixture process is cold after reply.
                    delay(5_500)
                }
                SourceProfileProbe.Step.CHECK -> {
                    checkpoint = Check.REOPEN
                    check(owns(view, marker))
                    if (slot == 0) {
                        checkpoint = Check.REDIRECT
                        evaluate(view, "location.replace('$OUTSIDE'); true")
                        repeat(40) { if (!guard.blocked) delay(100) }
                        check(guard.blocked && owns(view, marker))
                    }
                }
                SourceProfileProbe.Step.EMPTY -> {
                    checkpoint = Check.PRE_AUTH
                    check(empty(view))
                }
                SourceProfileProbe.Step.ERASE -> {
                    checkpoint = Check.CLEAN
                    check(evaluate(view, "document.cookie='$KEY=; Path=/; Secure; Max-Age=0'; localStorage.removeItem('$KEY'); true") == "true")
                    check(empty(view))
                    delay(5_500)
                }
            }
        }
    }

    private fun clean(fixture: List<SourceProfileScope>) {
        checkpoint = Check.CLEAN
        val store = ProfileStore.getInstance()
        fixture.forEach {
            if (it.profileName in store.allProfileNames) check(store.deleteProfile(it.profileName))
        }
        check(fixture.none { it.profileName in store.allProfileNames })
    }

    private suspend fun fixtureView(scope: SourceProfileScope, evidenceShell: Boolean = false, block: suspend (WebView, Guard) -> Unit) {
        check(!phoneLocked() && scope.permits(PAGE) && !scope.permits(OUTSIDE))
        checkpoint = Check.PROFILE
        val view = WebView(this)
        try {
            // Bind before settings, navigation, or any profile read. Never use the default profile.
            val boundDirectory = coldDirectoryProfile
            val cookies = if (boundDirectory != null) {
                check(boundDirectory == scope.profileName)
                CookieManager.getInstance()
            } else {
                WebViewCompat.setProfile(view, scope.profileName)
                val p = WebViewCompat.getProfile(view)
                check(p.name == scope.profileName)
                p.cookieManager
            }
            view.settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                allowFileAccess = false
                allowContentAccess = false
                javaScriptCanOpenWindowsAutomatically = false
                setSupportMultipleWindows(false)
                safeBrowsingEnabled = false // Only the packaged synthetic document can load.
            }
            cookies.setAcceptThirdPartyCookies(view, false)
            val guard = Guard(scope, evidenceShell)
            view.webViewClient = guard
            checkpoint = Check.DOCUMENT
            view.loadUrl(PAGE)
            withTimeout(9_000) {
                while (evaluate(view, "location.href==='$PAGE' && isSecureContext && !!document.getElementById('probe')") != "true") {
                    check(!phoneLocked() && !guard.gone)
                    delay(100)
                }
            }
            block(view, guard)
            check(!guard.gone && !phoneLocked())
            cookies.flush()
        } finally { view.destroy() }
    }

    private class Guard(private val scope: SourceProfileScope, private val evidenceShell: Boolean) : WebViewClient() {
        var blocked = false
            private set
        var gone = false
            private set
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            if (request.isForMainFrame && request.url.toString() == OUTSIDE) blocked = true
            return true // No page-originated navigation is permitted.
        }
        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse =
            if (request.isForMainFrame && request.method == "GET" && request.url.toString() == PAGE && scope.permits(PAGE))
                response(200, "OK", "<!doctype html><meta charset=utf-8><div id=probe></div>" +
                    if (evidenceShell) "<div id=lumo-reader-proof></div><main></main>" else "")
            else response(403, "Forbidden", "")
        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            gone = true
            return true
        }
        private fun response(status: Int, reason: String, body: String) = WebResourceResponse(
            "text/html", "UTF-8", status, reason,
            mapOf("Content-Security-Policy" to "default-src 'none'; form-action 'none'; base-uri 'none'",
                "Cache-Control" to "no-store", "X-DNS-Prefetch-Control" to "off"),
            ByteArrayInputStream(body.toByteArray(Charsets.UTF_8))
        )
    }

    private suspend fun evaluate(view: WebView, script: String): String? = suspendCancellableCoroutine { next ->
        view.evaluateJavascript(script) { if (next.isActive) next.resume(it) }
    }
    private suspend fun empty(view: WebView): Boolean {
        // Report the failing category only. Never return or log a cookie, storage value, or URL.
        val result = evaluate(view, """(() => {
            try {
                if (location.href !== '$PAGE' || !isSecureContext) return 'EMPTY_ADDRESS';
                if (typeof document.cookie !== 'string' || !window.localStorage) return 'EMPTY_API_ERROR';
                if (document.cookie !== '') return 'EMPTY_COOKIE_PRESENT';
                if (localStorage.getItem('$KEY') !== null) return 'EMPTY_STORAGE_PRESENT';
                return 'EMPTY_OK';
            } catch (_) { return 'EMPTY_API_ERROR'; }
        })()""")
        if (result == "\"EMPTY_OK\"") return true
        checkpoint = when (result) {
            "\"EMPTY_ADDRESS\"" -> Check.EMPTY_ADDRESS
            "\"EMPTY_COOKIE_PRESENT\"" -> Check.EMPTY_COOKIE_PRESENT
            "\"EMPTY_STORAGE_PRESENT\"" -> Check.EMPTY_STORAGE_PRESENT
            "\"EMPTY_API_ERROR\"" -> Check.EMPTY_API_ERROR
            else -> Check.EMPTY_NO_RESULT
        }
        return false
    }
    private suspend fun write(view: WebView, value: String) {
        check(value == "alpha" || value == "beta")
        evaluate(view, "document.cookie='$KEY=$value; Path=/; Secure; SameSite=Strict; Max-Age=600'; localStorage.setItem('$KEY','$value'); true")
    }
    private suspend fun owns(view: WebView, value: String): Boolean =
        evaluate(view, "location.href==='$PAGE' && document.cookie==='$KEY=$value' && localStorage.getItem('$KEY')==='$value'") == "true"

    companion object {
        private const val PAGE = "https://lumo-profile-fixture.invalid/probe"
        private const val OUTSIDE = "https://lumo-profile-other.invalid/probe"
        private const val KEY = "lumo_profile_probe"
    }
}
