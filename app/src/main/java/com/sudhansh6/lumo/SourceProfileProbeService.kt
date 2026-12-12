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

/** Private, cold browser process for synthetic and signed-out checks only. */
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
        val runId = msg.data.getString(SourceProfileProbe.RUN).orEmpty()
        val compatHost = msg.data.getString(SourceProfileProbe.COMPAT_HOST).orEmpty()
        val compatDesktop = msg.data.getBoolean(SourceProfileProbe.COMPAT_DESKTOP)
        val fixture = SourceProfileScope.fixture(runId)
        val phase = SourceProfileProbe.Phase.entries.firstOrNull { it.name == msg.data.getString(SourceProfileProbe.PHASE) }
        if (used || fixture == null || phase == null || phoneLocked() || !privateProcess()) {
            reply(sender, SourceProfileProbe.Outcome.FAILED)
            return@Handler true
        }
        used = true
        job = work.launch {
            val outcome = try {
                withTimeout(43_000) {
                    if (phase == SourceProfileProbe.Phase.PUBLIC_COMPATIBILITY) {
                        val profile = PublicBrowserCompatibility.profile(WebSites.all(this@SourceProfileProbeService), compatHost)
                            ?: return@withTimeout SourceProfileProbe.Outcome.FAILED
                        WebView.setDataDirectorySuffix("compat_public_$runId")
                        return@withTimeout PublicBrowserCompatibility.run(this@SourceProfileProbeService, profile, compatDesktop)
                    }
                    val link = fixture[phase.directorySlot]
                    // Must be the very first WebView access in this distinct cold worker.
                    // These APIs see only this synthetic directory, never the app default.
                    WebView.setDataDirectorySuffix("probe_cold_${link.profileName}")
                    coldDirectoryProfile = link.profileName
                    directoryPhase(fixture, link, phase.directorySlot, phase.directoryStep)
                    SourceProfileProbe.Outcome.OK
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
        // Each source directory may be loaded only in a fresh synthetic worker.
        // Never stop the app or the ordinary connector process.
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

    private suspend fun active(view: WebView, scope: SourceProfileScope, marker: String): SignedReaderEvidence.Active? {
        if (phoneLocked() || view.url != PAGE || coldDirectoryProfile != scope.profileName) return null
        return SignedReaderEvidence.Active(scope, scope.profileName, PAGE, owns(view, marker))
    }

    private suspend fun directoryPhase(fixture: List<SourceProfileScope>, scope: SourceProfileScope, slot: Int, step: SourceProfileProbe.Step) {
        check(coldDirectoryProfile == scope.profileName)
        val marker = if (slot == 0) "alpha" else "beta"
        val lifecycle = step in setOf(SourceProfileProbe.Step.PREVIEW, SourceProfileProbe.Step.APPLY,
            SourceProfileProbe.Step.REFRESH, SourceProfileProbe.Step.UNDO, SourceProfileProbe.Step.REMOVED)
        fixtureView(scope, evidenceShell = lifecycle || step == SourceProfileProbe.Step.AUTHOR) { view, guard ->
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
                    check(SignedReaderFixtureStore(noBackupFilesDir, scope, PAGE).absent())
                }
                SourceProfileProbe.Step.CHECK_FOREIGN -> {
                    checkpoint = Check.STALE_PROFILE
                    check(owns(view, "beta"))
                    val grant = requireNotNull(SignedReaderEvidence.open(fixture[0], PAGE, System.currentTimeMillis()))
                    check(grant.discover("not-executable", { active(view, scope, "beta") }, System::currentTimeMillis) {
                        error("A different source must not reach the browser evaluator.")
                    } == null)
                }
                SourceProfileProbe.Step.AUTHOR -> {
                    checkpoint = Check.AUTHOR
                    check(owns(view, "alpha"))
                    val script = assets.open("connectors/discover.js").bufferedReader().use { it.readText() }
                    SignedReaderFixture.exercise(scope, PAGE, script, { active(view, scope, "alpha") }, { evaluate(view, it) })
                    checkpoint = Check.REVOKE
                    check(evaluate(view, "document.cookie='$KEY=; Path=/; Secure; Max-Age=0'; localStorage.removeItem('$KEY'); true") == "true")
                    check(empty(view))
                    val grant = requireNotNull(SignedReaderEvidence.open(scope, PAGE, System.currentTimeMillis()))
                    check(grant.discover("not-executable", { active(view, scope, "alpha") }, System::currentTimeMillis) {
                        error("A signed-out source must not reach the browser evaluator.")
                    } == null)
                }
                SourceProfileProbe.Step.PREVIEW, SourceProfileProbe.Step.APPLY, SourceProfileProbe.Step.REFRESH,
                SourceProfileProbe.Step.UNDO, SourceProfileProbe.Step.REMOVED -> {
                    checkpoint = Check.AUTHOR
                    check(slot == 0)
                    val script = assets.open("connectors/discover.js").bufferedReader().use { it.readText() }
                    val store = SignedReaderFixtureStore(noBackupFilesDir, scope, PAGE)
                    SignedReaderFixture.lifecycle(step, scope, PAGE, script, store,
                        { active(view, scope, marker) }, { evaluate(view, it) })
                }
                SourceProfileProbe.Step.PUBLIC_COMPAT -> error("Not a fixture phase")
                SourceProfileProbe.Step.ERASE -> {
                    checkpoint = Check.CLEAN
                    if (slot == 0) SignedReaderFixtureStore(noBackupFilesDir, scope, PAGE).remove()
                    check(evaluate(view, "document.cookie='$KEY=; Path=/; Secure; Max-Age=0'; localStorage.removeItem('$KEY'); true") == "true")
                    check(empty(view))
                    delay(5_500)
                }
            }
        }
    }

    private suspend fun fixtureView(scope: SourceProfileScope, evidenceShell: Boolean = false, block: suspend (WebView, Guard) -> Unit) {
        check(!phoneLocked() && scope.permits(PAGE) && !scope.permits(OUTSIDE))
        checkpoint = Check.PROFILE
        val view = WebView(this)
        try {
            check(coldDirectoryProfile == scope.profileName)
            val cookies = CookieManager.getInstance()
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
