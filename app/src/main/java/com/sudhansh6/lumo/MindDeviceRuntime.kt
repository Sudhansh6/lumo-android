package com.sudhansh6.lumo

import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.json.JSONTokener
import java.io.ByteArrayInputStream
import java.util.Locale
import java.util.UUID

/** Local, content-free bridge to the single packaged Pi Durable conversation. */
internal object MindDeviceRuntime {
    private val checks = Mutex()
    private val admission = MindAdmission()
    internal const val WORK_GENERATION = 2L
    private const val CHECK_TTL_MS = 300_000L

    fun ttl(wake: MindCompanionWire.Wake): Long =
        when (wake.purpose) {
            MindCompanionWire.Purpose.APP_WORK -> MindWorkContract.TTL_MS
            MindCompanionWire.Purpose.SOURCE_JOB, MindCompanionWire.Purpose.HOME_JOB, MindCompanionWire.Purpose.MEMORY_JOB, MindCompanionWire.Purpose.REASON_JOB -> LocalMindJob.TRANSPORT_TTL
            else -> CHECK_TTL_MS
        }

    fun receiptMatches(receipt: MindCompanionWire.Receipt, wake: MindCompanionWire.Wake, now: Long): Boolean =
        MindCompanionWire.matches(receipt, wake, wake.scope, wake.expiry - ttl(wake), now, alreadyConsumed = false)
    private val scope = MindCompanionWire.Scope(1, 1)
    const val WAKE = 1
    const val RESULT = 2
    const val FRAME = "frame"
    const val BOOT = "boot"
    const val REPLAYED = "replayed"

    fun accepts(input: String): Boolean = input.length <= 64 &&
        input.trim().trimEnd('?', '.', '!').lowercase(Locale.ROOT).replace(Regex("\\s+"), " ") in
        setOf("check mind runtime", "check local mind runtime")

    suspend fun check(context: Context): String = checks.withLock {
        val app = context.applicationContext
        if (app.phoneLocked()) return "Unlock this phone to check the Mind."
        val now = System.currentTimeMillis()
        val prefs = app.getSharedPreferences("mind_device_check", Context.MODE_PRIVATE)
        val previousFrame = prefs.getString(FRAME, null)
        val previous = previousFrame?.let(MindCompanionWire::wake)?.takeIf {
            it.scope == scope && it.purpose == MindCompanionWire.Purpose.RECIPE_HEALTH_REVIEW &&
                it.expiry in (now + 1)..(now + MindCompanionWire.MAX_TTL_MS)
        }
        val wake = previous ?: MindCompanionWire.Wake(UUID.randomUUID().toString(), scope, now + 300_000,
            MindCompanionWire.Purpose.RECIPE_HEALTH_REVIEW, MindCompanionWire.Kind.NONE, MindCompanionWire.Freshness.UNKNOWN)
        val frame = MindCompanionWire.renderWake(wake) ?: return unavailable
        val oldReceipt = prefs.getString("receipt", null).takeIf { previous != null }
        val oldBoot = prefs.getString(BOOT, null).takeIf { previous != null }
        if (previous == null && !withContext(Dispatchers.IO) {
            prefs.edit().clear().putString(FRAME, frame).commit()
        }) return unavailable
        val result = admission.run(MindAdmission.Lane.INTERACTIVE) { evaluate(app, frame) } ?: return unavailable
        val reply = MindCompanionWire.receipt(result.frame) ?: return unavailable
        if (app.phoneLocked()) return "Unlock this phone to check the Mind."
        if (reply.outcome != MindCompanionWire.Outcome.EVALUATED || !receiptMatches(reply, wake, System.currentTimeMillis())) return unavailable
        if (oldReceipt != null && (oldReceipt != result.frame || !result.replayed)) return unavailable
        if (!withContext(Dispatchers.IO) {
            prefs.edit().putString("receipt", result.frame).putString(BOOT, result.boot).commit()
        }) return unavailable
        if (oldReceipt == null) "The Mind completed a local persistence check. No network or paid model was used."
        else if (oldBoot != null && oldBoot != result.boot) "The Mind recovered the same result after restarting. No duplicate work or network call."
        else "The Mind returned the same local result. No duplicate work or network call."
    }

    /** Keep the private WebView alive only for the current bounded local job. Commands still
     * go through the locked and validated individual handshakes, not this lifetime binding. */
    suspend fun <T> withLocalLease(context: Context, block: suspend () -> T): T {
        val app = context.applicationContext
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) = Unit
            override fun onServiceDisconnected(name: ComponentName) = Unit
        }
        var bound = false
        try {
            withContext(Dispatchers.Main.immediate) {
                bound = !app.phoneLocked() && runCatching {
                    app.bindService(Intent(app, MindDeviceService::class.java), connection, Context.BIND_AUTO_CREATE)
                }.getOrDefault(false)
            }
            return block()
        } finally {
            if (bound) withContext(kotlinx.coroutines.NonCancellable + Dispatchers.Main.immediate) {
                runCatching { app.unbindService(connection) }
            }
        }
    }

    /** The admitted frame is bounded and contains no user text, source ID or permission. */
    suspend fun admitWork(context: Context, wake: MindCompanionWire.Wake): Boolean =
        admission.run(MindAdmission.Lane.ROUTINE) {
            val app = context.applicationContext
            if (app.phoneLocked() || wake.scope.generation != WORK_GENERATION || wake.purpose != MindCompanionWire.Purpose.APP_WORK)
                return@run false
            val frame = MindCompanionWire.renderWake(wake) ?: return@run false
            val result = evaluate(app, frame) ?: return@run false
            val receipt = MindCompanionWire.receipt(result.frame) ?: return@run false
            !app.phoneLocked() && receipt.outcome == MindCompanionWire.Outcome.EVALUATED &&
                receiptMatches(receipt, wake, System.currentTimeMillis())
        } ?: false

    suspend fun localJobStep(
        context: Context, wake: MindCompanionWire.Wake, lane: MindAdmission.Lane = MindAdmission.Lane.ROUTINE,
    ): MindCompanionWire.Outcome? = admission.run(lane) {
        val app = context.applicationContext
        if (app.phoneLocked() || !LocalMindJob.accepts(wake, System.currentTimeMillis())) return@run null
        val frame = MindCompanionWire.renderWake(wake) ?: return@run null
        val result = evaluate(app, frame) ?: return@run null
        val receipt = MindCompanionWire.receipt(result.frame) ?: return@run null
        receipt.outcome.takeIf { !app.phoneLocked() && receiptMatches(receipt, wake, System.currentTimeMillis()) }
    }

    private const val unavailable = "The on-phone Mind check didn’t complete. No network fallback was used."
    private data class Reply(val frame: String, val boot: String, val replayed: Boolean)
    private suspend fun evaluate(app: Context, frame: String): Reply? = withContext(Dispatchers.Main.immediate) {
        val response = CompletableDeferred<Reply?>()
        val receiver = Messenger(Handler(Looper.getMainLooper()) { message ->
            if (message.what != RESULT) return@Handler false
            val value = message.data.getString(FRAME)?.takeIf { it.length in 1..128 }
            val boot = message.data.getString(BOOT)?.takeIf { it.matches(Regex("[a-f0-9-]{36}")) }
            response.complete(if (value != null && boot != null) Reply(value, boot, message.data.getBoolean(REPLAYED)) else null)
            true
        })
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                if (response.isCompleted) return
                val request = Message.obtain(null, WAKE).apply {
                    replyTo = receiver
                    data = Bundle().apply { putString(FRAME, frame) }
                }
                if (runCatching { Messenger(binder).send(request) }.isFailure) response.complete(null)
            }
            override fun onServiceDisconnected(name: ComponentName) { response.complete(null) }
            override fun onBindingDied(name: ComponentName) { response.complete(null) }
            override fun onNullBinding(name: ComponentName) { response.complete(null) }
        }
        val bound = runCatching {
            app.bindService(Intent(app, MindDeviceService::class.java), connection, Context.BIND_AUTO_CREATE)
        }.getOrDefault(false)
        if (!bound) return@withContext null
        try { withTimeoutOrNull(25_000L) { response.await() } }
        finally { runCatching { app.unbindService(connection) } }
    }
}

/** Private, non-exported worker. Only packaged code at a single offline origin can execute. */
class MindDeviceService : Service() {
    private data class Request(val peer: Messenger, val frame: String, val wake: MindCompanionWire.Wake)
    private val main = Handler(Looper.getMainLooper())
    private var waiting: Request? = null
    private var web: WebView? = null
    private val timeout = Runnable { fail(Failure.TIMEOUT) }
    private var dispatching = false
    private val inbox = Messenger(Handler(Looper.getMainLooper()) { message ->
        if (message.what != MindDeviceRuntime.WAKE) return@Handler false
        val peer = message.replyTo ?: return@Handler true
        val frame = message.data.getString(MindDeviceRuntime.FRAME).orEmpty()
        val wake = MindCompanionWire.wake(frame)
        val now = System.currentTimeMillis()
        val permitted = when (wake?.purpose) {
            MindCompanionWire.Purpose.RECIPE_HEALTH_REVIEW ->
                wake.scope == MindCompanionWire.Scope(1, 1) && wake.expiry in (now + 1)..(now + 300_000)
            MindCompanionWire.Purpose.APP_WORK ->
                wake.scope.generation == MindDeviceRuntime.WORK_GENERATION &&
                    wake.expiry in (now + 1)..(now + MindWorkContract.TTL_MS)
            MindCompanionWire.Purpose.SOURCE_JOB, MindCompanionWire.Purpose.HOME_JOB, MindCompanionWire.Purpose.MEMORY_JOB, MindCompanionWire.Purpose.REASON_JOB -> LocalMindJob.accepts(wake, now)
            else -> false
        }
        if (waiting != null || phoneLocked() || wake == null || !permitted) {
            send(peer, null)
            return@Handler true
        }
        waiting = Request(peer, frame, wake)
        main.postDelayed(timeout, 22_000L)
        val opened = runCatching { if (web == null) openPage() }
        if (opened.isFailure) fail(Failure.WEBVIEW_START)
        else awaitPage(waiting ?: return@Handler true)
        true
    })

    override fun onBind(intent: Intent): IBinder = inbox.binder
    override fun onDestroy() {
        finish(null)
        web?.destroy()
        web = null
        super.onDestroy()
    }

    private fun openPage() {
        if (web != null) return
        if (!configured) {
            WebView.setDataDirectorySuffix("mind_device")
            configured = true
        }
        val view = WebView(this)
        web = view
        view.settings.apply {
            javaScriptEnabled = true // Only binary-shipped runtime; no external JavaScript or messaging bridge.
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            setSupportMultipleWindows(false)
            javaScriptCanOpenWindowsAutomatically = false
            // Chromium may reject HTTPS before calling the interceptor when this is true.
            // The closed interceptor below denies every request except two packaged assets.
            blockNetworkLoads = false
            safeBrowsingEnabled = false
        }
        view.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean = true
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
                val url = request.url
                val asset = if (request.method == "GET" && url.scheme == "https" && url.encodedAuthority == HOST &&
                    url.encodedQuery == null && url.encodedFragment == null) when {
                        url.encodedPath == "/mind.html" && request.isForMainFrame -> "mind-device/mind.html" to "text/html"
                        url.encodedPath == "/pi.js" && !request.isForMainFrame -> "mind-device/pi.js" to "application/javascript"
                        else -> null
                    } else null
                if (asset != null) {
                    val bytes = runCatching { assets.open(asset.first) }.getOrNull()
                    if (bytes != null) return WebResourceResponse(asset.second, "UTF-8", 200, "OK", mapOf(
                        "Content-Security-Policy" to "default-src 'none'; script-src 'self'; connect-src 'none'; frame-src 'none'; worker-src 'none'; form-action 'none'; base-uri 'none'; frame-ancestors 'none'",
                        "Cache-Control" to "no-store", "X-Content-Type-Options" to "nosniff"
                    ), bytes)
                }
                return WebResourceResponse("text/plain", "UTF-8", 403, "Forbidden", emptyMap(), ByteArrayInputStream(byteArrayOf()))
            }
            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                fail(Failure.RENDERER_EXITED)
                if (web === view) web = null
                view.destroy()
                return true
            }
        }
        view.loadUrl(PAGE)
    }

    private fun awaitPage(req: Request) {
        if (waiting !== req || dispatching) return
        val view = web ?: return fail(Failure.NO_WEBVIEW)
        val ready = "globalThis.location.origin==='https://$HOST'&&isSecureContext&&typeof globalThis.lumoPiWake==='function'"
        view.evaluateJavascript(ready) {
            if (waiting !== req || dispatching) return@evaluateJavascript
            if (it == "true") {
                dispatching = true
                dispatch()
            } else main.postDelayed({ awaitPage(req) }, 120)
        }
    }

    private fun dispatch() {
        val req = waiting ?: return
        if (phoneLocked()) return finish(null)
        val view = web ?: return finish(null)
        val arg = JSONObject.quote(req.frame)
        val run = JSONObject.quote(UUID.randomUUID().toString())
        val code = "(function(){if(typeof globalThis.lumoPiWake!=='function')return false;" +
            "globalThis.__lumoPiRun=$run;globalThis.__lumoPiResult=null;" +
            "const save=r=>{if(globalThis.__lumoPiRun===$run)globalThis.__lumoPiResult=typeof r==='string'?r:''};" +
            "Promise.resolve(globalThis.lumoPiWake($arg,${req.wake.scope.generation},${req.wake.scope.revision})).then(save,()=>save(''));return true;})()"
        view.evaluateJavascript(code) { if (waiting === req) { if (it == "true") poll(req) else fail(Failure.DISPATCH_REJECTED) } }
    }

    private fun poll(req: Request) {
        if (waiting !== req) return
        if (phoneLocked()) return finish(null)
        val view = web ?: return finish(null)
        view.evaluateJavascript("globalThis.__lumoPiResult") { raw ->
            if (waiting !== req) return@evaluateJavascript
            if (raw == null || raw == "null") {
                main.postDelayed({ poll(req) }, 100)
            } else {
                val reply = runCatching {
                    if (raw.length <= 140) JSONTokener(raw).nextValue() as? String else null
                }.getOrNull()
                val replayed = reply?.startsWith("REPLAY|") == true
                val frame = when {
                    replayed -> reply?.removePrefix("REPLAY|")
                    reply?.startsWith("NEW|") == true -> reply.removePrefix("NEW|")
                    else -> null
                }
                val valid = frame?.takeIf { text ->
                    val receipt = MindCompanionWire.receipt(text) ?: return@takeIf false
                    MindDeviceRuntime.receiptMatches(receipt, req.wake, System.currentTimeMillis()) && !phoneLocked()
                }
                if (valid != null) finish(valid, replayed)
                else fail(if (frame == null) Failure.NO_RUNTIME_RECEIPT else Failure.WIRE_RECEIPT_REJECTED)
            }
        }
    }

    private enum class Failure { TIMEOUT, WEBVIEW_START, RENDERER_EXITED, NO_WEBVIEW, DISPATCH_REJECTED, NO_RUNTIME_RECEIPT, WIRE_RECEIPT_REJECTED }

    private fun fail(reason: Failure) {
        LumoLog.record(LogEvent.MIND_DEVICE_RUNTIME_FAILED, state = reason)
        finish(null)
    }

    private fun finish(result: String?, replayed: Boolean = false) {
        main.removeCallbacks(timeout)
        val request = waiting ?: return
        waiting = null
        dispatching = false
        send(request.peer, result, replayed)
    }

    private fun send(peer: Messenger, result: String?, replayed: Boolean = false) {
        val message = Message.obtain(null, MindDeviceRuntime.RESULT).apply {
            data = Bundle().apply {
                putString(MindDeviceRuntime.FRAME, result)
                putString(MindDeviceRuntime.BOOT, boot)
                putBoolean(MindDeviceRuntime.REPLAYED, replayed)
            }
        }
        runCatching { peer.send(message) }
    }

    private companion object {
        const val HOST = "lumo-mind.invalid"
        const val PAGE = "https://lumo-mind.invalid/mind.html"
        var configured = false
        val boot = UUID.randomUUID().toString()
    }
}
