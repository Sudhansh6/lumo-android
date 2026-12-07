package com.sudhansh6.lumo

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Owner-operated BYOK only. [consent] must check current session, unlock, and OpenAI-specific raw mic grant.
 * No provider discovery, redirection, retry, reconnection, arbitrary input, or persistence.
 */
internal class OpenAiLiveClient(
    config: LumoConfig,
    private val listener: GeminiLiveClient.Listener,
    private val consent: () -> Boolean
) : TalkTransport {
    private var pendingConfig: LumoConfig? = config
    private val lock = Any()
    @Volatile private var closed = false
    private var started = false
    private var tokenCall: Call? = null
    private var socket: WebSocket? = null
    private val watchdog = Executors.newSingleThreadScheduledExecutor()
    private val http = OkHttpClient.Builder()
        .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
        .connectTimeout(10, TimeUnit.SECONDS).readTimeout(10, TimeUnit.SECONDS).pingInterval(20, TimeUnit.SECONDS)
        // OkHttp schedules both the HTTPS exchange and the WS upgrade asynchronously. Recheck the grant on
        // the actual request thread, not just when it was enqueued. Never inspect/log an exception or body.
        .addInterceptor { chain ->
            if (!allowed()) throw IOException("Live consent ended")
            chain.proceed(chain.request())
        }.build()
    private val wire = OpenAiLiveWire(listener, ::send, ::fail)
    @Volatile override var micFramesSent = 0
        private set

    private fun allowed(): Boolean = !closed && try {
        consent() && CloudEgress.gate.request(setOf(CloudSource.ASK), AiProviderKind.OPENAI) { true }
    } catch (_: Exception) { false }

    private inline fun guarded(action: () -> Unit) = synchronized(lock) {
        if (!closed) { if (allowed()) action() else fail(LiveFailure.CONSENT) }
    }

    override fun connect() = guarded {
        if (started) return@guarded
        started = true
        val key = pendingConfig?.settings?.openAiKey.orEmpty().trim()
        pendingConfig = null
        if (!validBearer(key)) { fail(LiveFailure.PROVIDER); return@guarded }
        // Enforce consent even during silence, token exchange, and while the microphone is muted.
        watchdog.scheduleWithFixedDelay({ guarded { } }, 250, 250, TimeUnit.MILLISECONDS)
        watchdog.schedule({ guarded { fail(LiveFailure.CLOSED) } }, OpenAiLiveWire.SESSION_MINUTES, TimeUnit.MINUTES)
        val call = http.newCall(mintRequest(key))
        tokenCall = call
        call.timeout().timeout(10, TimeUnit.SECONDS)
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = guarded { fail(LiveFailure.NETWORK) }
            override fun onResponse(call: Call, response: Response) {
                response.use { reply ->
                    // Do not hold the lifecycle lock over a network read: close/revocation must cancel it.
                    LumoLog.record(LogEvent.OPENAI_LIVE_STATUS, code = reply.code)
                    if (!reply.isSuccessful) {
                        val body = try { reply.peekBody(8_192).string() } catch (_: IOException) { "" }
                        guarded { fail(mintFailure(reply.code, body)) }
                        return
                    }
                    val raw = try { reply.peekBody(32_769).bytes() } catch (_: IOException) {
                        guarded { fail(LiveFailure.NETWORK) }; return
                    }
                    guarded {
                        tokenCall = null
                        val secret = if (raw.size <= 32_768) clientSecret(raw.toString(Charsets.UTF_8), System.currentTimeMillis() / 1000) else null
                        if (secret == null) fail(LiveFailure.REJECTED) else open(secret)
                    }
                }
            }
        })
    }

    private fun open(secret: String) {
        socket = http.newWebSocket(socketRequest(secret), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) = guarded {
                LumoLog.record(LogEvent.OPENAI_LIVE_STATUS, state = LiveStage.SOCKET_OPEN)
                listener.onConnected()
            }
            override fun onMessage(webSocket: WebSocket, text: String) = guarded {
                val wasReady = wire.ready
                wire.receive(text)
                if (!wasReady && wire.ready) LumoLog.record(LogEvent.OPENAI_LIVE_STATUS, state = LiveStage.SETUP_COMPLETE)
            }
            override fun onMessage(webSocket: WebSocket, bytes: ByteString) = guarded { fail(LiveFailure.FORMAT) }
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) = guarded { fail(LiveFailure.server(code, fallback = LiveFailure.CLOSED)) }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = guarded { fail(LiveFailure.CLOSED) }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = guarded {
                response?.let { LumoLog.record(LogEvent.OPENAI_LIVE_STATUS, code = it.code) }
                fail(response?.let { OpenAiLiveWire.serverFailure("", it.code) } ?: LiveFailure.NETWORK)
            }
        })
    }

    // All callers hold the lifecycle lock. Recheck at the final socket write, including control messages.
    private fun send(message: String) {
        if (closed) return
        if (!allowed()) return fail(LiveFailure.CONSENT)
        val ws = socket ?: return fail(LiveFailure.NETWORK)
        if (ws.queueSize() + message.length > 65_536L || !ws.send(message)) fail(LiveFailure.BACKPRESSURE)
    }

    @JvmSynthetic override fun sendPcm16(data: ByteArray) = guarded {
        if (wire.append(data) && !closed) micFramesSent++
    }

    @JvmSynthetic override fun endAudioStream() = guarded {
        // OkHttp cannot selectively remove frames already enqueued. Do not drain queued microphone bytes
        // after mute. A quiet socket can instead clear the uncommitted server buffer and retain playback.
        if ((socket?.queueSize() ?: 0) > 0) fail(LiveFailure.BACKPRESSURE) else wire.endAudioStream()
    }

    @JvmSynthetic override fun sendToolResponse(call: LiveFunctionCall, result: LiveLocalTools.Response) = Unit

    private fun fail(reason: LiveFailure) {
        if (closed) return
        finish(if (reason == LiveFailure.CONSENT) CallOutcome.STOPPED else CallOutcome.ERROR)
        listener.onFailure(reason)
    }

    override fun close() = finish(CallOutcome.STOPPED)

    private fun finish(outcome: CallOutcome) = synchronized(lock) {
        if (closed) return@synchronized
        closed = true
        pendingConfig = null
        tokenCall?.cancel(); tokenCall = null
        socket?.cancel(); socket = null
        wire.clear(outcome)
        watchdog.shutdownNow()
        http.dispatcher.executorService.shutdown()
        http.connectionPool.evictAll()
    }

    companion object {
        private const val MINT = "https://api.openai.com/v1/realtime/client_secrets"
        private const val SOCKET = "wss://api.openai.com/v1/realtime?model=gpt-realtime"
        private val SECRET = Regex("ek_[A-Za-z0-9_.~-]{1,4093}")
        private fun validBearer(value: String) = value.length in 1..4096 && value.all { it.code in 33..126 }
        internal fun mintRequest(key: String): Request = Request.Builder().url(MINT).header("Authorization", "Bearer $key")
            .post(OpenAiLiveWire.mintBody().toRequestBody("application/json".toMediaType())).build()
        /** Read only the API's fixed machine code. Neither key nor server message enters diagnostics. */
        internal fun mintFailure(status: Int, raw: String): LiveFailure {
            val obj = runCatching { Json.parseToJsonElement(raw) as? JsonObject }.getOrNull()
            val code = ((obj?.get("error") as? JsonObject)?.get("code") as? JsonPrimitive)?.content.orEmpty()
            return OpenAiLiveWire.serverFailure(code, status)
        }
        internal fun clientSecret(raw: String, nowSeconds: Long): String? {
            val obj = runCatching { Json.parseToJsonElement(raw) as? JsonObject }.getOrNull() ?: return null
            val expires = (obj["expires_at"] as? JsonPrimitive)?.longOrNull ?: return null
            if (expires <= nowSeconds || expires > nowSeconds + OpenAiLiveWire.SECRET_SECONDS + 30) return null
            return (obj["value"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf(SECRET::matches)
        }
        internal fun socketRequest(secret: String): Request {
            require(SECRET.matches(secret))
            return Request.Builder().url(SOCKET).header("Authorization", "Bearer $secret").build()
        }
    }
}
