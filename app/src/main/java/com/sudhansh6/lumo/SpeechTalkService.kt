package com.sudhansh6.lumo

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.IntentFilter
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.LocalTime
import java.time.format.DateTimeFormatter

/** Owns the user-started session, not the UI. A MIC foreground service keeps it alive when the screen turns off. */
class SpeechTalkService : Service() {
    internal data class View(
        val connection: SpeechConversationState.Connection = SpeechConversationState.Connection.IDLE,
        val turn: SpeechConversationState.Turn = SpeechConversationState.Turn.LISTENING,
        val provider: AiProviderKind? = null,
        val muted: Boolean = false,
        val save: Boolean = false,
        val exchanges: List<LiveExchange> = emptyList(),
        val cards: List<AskCard> = emptyList(),
        val cue: LiveLocalTools.Cue? = null,
        val status: String = "",
        val failure: LiveFailure? = null
    )
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private data class MicFrame(val generation: Long, val pcm: ByteArray)
    @Volatile private var micGeneration = 0L
    private val audio = Channel<MicFrame>(20)
    private val microphone = LiveMicrophone()
    private val vad = LiveVad()
    private val conversation = LiveConversation(keep = 120)
    private val latencies = mutableListOf<Long>()
    private lateinit var speaker: LiveSpeaker
    private lateinit var manager: AudioManager
    private var focusRequest: AudioFocusRequest? = null
    private var startMs = 0L
    private var startedTime = LocalTime.MIDNIGHT
    @Volatile private var state = SpeechConversationState.idle()
    @Volatile private var route: LiveRoute? = null
    private var provider: AiProviderKind? = null
    private val screenOff = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (provider == AiProviderKind.OPENAI && intent.action == Intent.ACTION_SCREEN_OFF) end()
        }
    }
    @Volatile private var externalCapture: String? = null
    private var detachedCapture: (() -> Unit)? = null
    private var client: TalkTransport? = null
    @Volatile private var approvedDraft: GuardedText? = null
    private var wireComplete = false
    private var replyAudio = false
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var offlineFrames: Channel<ByteArray>? = null
    private var offlinePartial = ""

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        manager = getSystemService(AudioManager::class.java)
        registerReceiver(screenOff, IntentFilter(Intent.ACTION_SCREEN_OFF))
        speaker = LiveSpeaker(
            onLevel = { value -> if (current === this) levels.update { it.copy(second = value) } },
            onWrite = { output -> scope.launch { if (playbackCurrent()) onFirstWrite(output) } },
            onDrained = { scope.launch { if (playbackCurrent() && wireComplete && !speaker.busy) replyDrained() } },
            onError = { code -> scope.launch { fail(LiveFailure.OUTPUT, code) } }
        )
        scope.launch { for (frame in audio) if (frame.generation == micGeneration) consume(frame.pcm) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == END) { end(commit = true); return START_NOT_STICKY }
        if (intent?.action != START || state.connection != SpeechConversationState.Connection.IDLE) return START_NOT_STICKY
        val online = intent.getBooleanExtra(ONLINE, false)
        provider = if (!online) null else AiProviderKind.entries.firstOrNull { it.name == intent.getStringExtra(PROVIDER) }
        val selected = provider
        if (LiveLocalTools.locked(this) || online && (selected == null || !SettingsStore.liveMicrophoneAllowed(this, selected) ||
                selected == AiProviderKind.OPENAI && !screenAvailable())) {
            fail(LiveFailure.CONSENT); return START_NOT_STICKY
        }
        try { startForeground(NOTIFICATION, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE) }
        catch (_: Exception) { fail(LiveFailure.MIC); return START_NOT_STICKY }
        current = this
        activeView.value = View(provider = selected)
        externalCapture = intent.getStringExtra(CAPTURE)
        val earlierSpeech = externalCapture?.let { if (selected == AiProviderKind.GEMINI) takeDraft(it) else { clearDraft(it); null } }
        startMs = SystemClock.elapsedRealtime()
        startedTime = LocalTime.now()
        if (mediaMuted()) { fail(LiveFailure.MEDIA_MUTED); return START_NOT_STICKY }
        if (!requestMediaFocus()) { fail(LiveFailure.FOCUS); return START_NOT_STICKY }
        apply(if (online) SpeechConversationState.Event.StartOnline else SpeechConversationState.Event.StartOffline)
        scope.launch {
            val (session, draft) = withContext(Dispatchers.IO) {
                val app = this@SpeechTalkService
                val session = selected?.let { SettingsStore.openLiveRoute(app, it) }
                val draft = if (session?.provider == AiProviderKind.GEMINI && !earlierSpeech.isNullOrBlank() && !LiveLocalTools.locked(app)) {
                    // The user explicitly hands this draft to Live; use the same reviewed submission gate as Ask.
                    runCatching { SemanticPrivacyGuard.forRequest(app).inspect(earlierSpeech, sources = setOf(CloudSource.ASK)).cloudAllow() }.getOrNull()
                } else null
                session to draft
            }
            if (state.connection == SpeechConversationState.Connection.ENDED) return@launch
            route = session
            if (online && session == null) { fail(LiveFailure.PROVIDER); return@launch }
            if (session != null && !authorized(session)) { fail(LiveFailure.CONSENT); return@launch }
            approvedDraft = draft
            if (externalCapture == null) {
                // First chunk after setup/mute/unmute may straddle that boundary. Never enqueue it.
                var readGeneration = micGeneration
                val started = withContext(Dispatchers.IO) {
                    synchronized(microphone) {
                        state.connection != SpeechConversationState.Connection.ENDED && (session == null || authorized(session)) &&
                            microphone.start(scope, { pcm ->
                                val generation = micGeneration
                                if (readGeneration == generation && state.mayCaptureMic) audio.trySend(MicFrame(generation, pcm))
                                readGeneration = generation
                            }, { scope.launch { fail(LiveFailure.MIC) } })
                    }
                }
                if (!started) { fail(LiveFailure.MIC); return@launch }
            }
            if (state.connection == SpeechConversationState.Connection.ENDED) return@launch
            if (session == null) startOffline() else {
                val epoch = state.socketEpoch
                val started = MindReasoning.startVoice(this@SpeechTalkService,
                    authorized = { state.socketEpoch == epoch && state.connection == SpeechConversationState.Connection.CONNECTING &&
                        authorized(session) },
                    connect = { connect(session) })
                if (started == MindReasoning.Result.Unavailable &&
                    state.connection != SpeechConversationState.Connection.ENDED) {
                    fail(if (authorized(session)) LiveFailure.MIND else LiveFailure.CONSENT)
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun screenAvailable() = getSystemService(PowerManager::class.java).isInteractive && !LiveLocalTools.locked(this)

    private fun authorized(session: LiveRoute) = session.active(current === this && route === session, ::screenAvailable) {
        SettingsStore.liveRouteActive(this, session)
    }

    private fun playbackCurrent() = current === this &&
        (route?.let(::authorized) ?: (state.connection == SpeechConversationState.Connection.OFFLINE))

    private fun connect(session: LiveRoute) {
        if (!authorized(session)) { fail(LiveFailure.CONSENT); return }
        val epoch = state.socketEpoch
        val listener = object : GeminiLiveClient.Listener {
            private fun event(block: () -> Unit) = scope.launch {
                if (state.socketEpoch != epoch || route !== session) return@launch
                if (authorized(session)) block() else fail(LiveFailure.CONSENT)
            }
            override fun onSetupComplete() { event {
                vad.clear()
                micGeneration++
                while (audio.tryReceive().isSuccess) { /* Do not replay frames captured before setup. */ }
                apply(SpeechConversationState.Event.SetupComplete(epoch))
                scope.launch {
                    kotlinx.coroutines.delay(3_000)
                    if (state.socketEpoch == epoch && state.maySendMic && client?.micFramesSent == 0) fail(LiveFailure.MIC)
                }
            } }
            override fun onAudio(data: ByteArray) { event {
                if (mediaMuted()) { fail(LiveFailure.MEDIA_MUTED); return@event }
                apply(SpeechConversationState.Event.ServerReplyStarted(epoch))
                if (!speaker.play(data, state.outputEpoch)) fail(LiveFailure.BACKPRESSURE)
                else replyAudio = true
            } }
            override fun onInputTranscription(text: String, finished: Boolean) { event {
                if (text.isNotEmpty()) { conversation.input(text); renderText() }
                if (finished) {
                    apply(SpeechConversationState.Event.ServerReplyStarted(epoch))
                    watchSpokenReply()
                }
            } }
            override fun onOutputTranscription(text: String, finished: Boolean) { event {
                if (text.isNotEmpty() && state.acceptsReply(epoch, state.outputEpoch)) { conversation.output(text); renderText() }
            } }
            override fun onInterrupted() { event {
                replyAudio = false
                wireComplete = false
                vad.clear()
                conversation.turnComplete()
                apply(SpeechConversationState.Event.ServerInterrupted(epoch, state.outputEpoch))
                renderText()
            } }
            override fun onTurnComplete() { event {
                if (!replyAudio) {
                    if (state.turn == SpeechConversationState.Turn.WAITING_FOR_REPLY) fail(LiveFailure.RESPONSE)
                    return@event
                }
                replyAudio = false
                wireComplete = true; conversation.turnComplete(); if (!speaker.busy) replyDrained()
            } }
            override fun onToolCalls(calls: List<LiveFunctionCall>) { event {
                if (session.provider != AiProviderKind.GEMINI) return@event
                apply(SpeechConversationState.Event.ServerReplyStarted(epoch))
                watchSpokenReply()
                calls.take(6).forEach(::tool)
            } }
            override fun onToolCancellation(ids: Set<String>) { event {
                if (session.provider != AiProviderKind.GEMINI) return@event
                ids.forEach { id -> apply(SpeechConversationState.Event.ToolFinished(epoch, state.outputEpoch, id)) }
            } }
            override fun onFailure(failure: LiveFailure) { event { fail(failure, log = session.provider == AiProviderKind.OPENAI) } }
        }
        val connection: TalkTransport = session.transport(
            gemini = {
                val consent = LiveMicrophoneConsent.forSession(this) { authorized(session) }
                if (consent == null) { fail(LiveFailure.CONSENT); return }
                GeminiLiveClient(session.config, listener, draftContext = { approvedDraft.takeUnless { LiveLocalTools.locked(this) } }, microphoneConsent = consent)
            },
            openAi = { OpenAiLiveClient(session.config, listener) { authorized(session) } }
        )
        client = connection
        connection.connect()
        // A revoked session must close even with no frames or callbacks (muted, idle, connecting).
        scope.launch {
            while (route === session) {
                if (!authorized(session)) { fail(LiveFailure.CONSENT); break }
                kotlinx.coroutines.delay(200)
            }
        }
        // No microphone data before setup, including frames buffered during connection.
        scope.launch {
            kotlinx.coroutines.delay(25_000)
            if (state.socketEpoch == epoch && state.connection == SpeechConversationState.Connection.CONNECTING) fail(LiveFailure.SETUP)
        }
    }

    private fun fail(failure: LiveFailure, code: Int? = null, log: Boolean = true) {
        if (state.connection == SpeechConversationState.Connection.ENDED) return
        if (log) LumoLog.record(if (provider == AiProviderKind.OPENAI) LogEvent.OPENAI_LIVE_FAILED else LogEvent.LIVE_SERVER_ERROR,
            code = code, state = failure)
        end(status = failure.liveMessage(provider), failure = failure)
    }

    private fun headset() = manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { it.type in HEADSETS }

    private fun mediaMuted() = manager.getStreamVolume(AudioManager.STREAM_VOICE_CALL) == 0

    private fun requestMediaFocus(): Boolean = runCatching {
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(liveMediaAttributes()).setWillPauseWhenDucked(true)
            .setOnAudioFocusChangeListener { change -> if (change < 0) scope.launch { fail(LiveFailure.FOCUS) } }
            .build()
        if (manager.requestAudioFocus(request) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) false
        else { focusRequest = request; enterCallAudio(); true }
    }.getOrDefault(false)

    private fun abandonMediaFocus() {
        focusRequest?.let { runCatching { manager.abandonAudioFocusRequest(it) }; leaveCallAudio() }
        focusRequest = null
    }

    /** Call mode on the loudspeaker: the mic's echo canceller hears Lumo's reply as the far end and removes it. */
    private fun enterCallAudio() = runCatching {
        manager.mode = AudioManager.MODE_IN_COMMUNICATION
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            manager.availableCommunicationDevices.firstOrNull { it.type == android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                ?.let { manager.setCommunicationDevice(it) }
        } else @Suppress("DEPRECATION") { manager.isSpeakerphoneOn = true }
    }

    private fun leaveCallAudio() = runCatching {
        if (android.os.Build.VERSION.SDK_INT >= 31) manager.clearCommunicationDevice()
        else @Suppress("DEPRECATION") { manager.isSpeakerphoneOn = false }
        manager.mode = AudioManager.MODE_NORMAL
    }

    private fun startOffline() {
        approvedDraft = null
        if (tts != null) return
        tts = TextToSpeech(this) { status -> scope.launch {
            val engine = tts ?: return@launch
            if (status == TextToSpeech.SUCCESS) {
                val locale = java.util.Locale.getDefault()
                val localVoice = engine.voices.orEmpty().filterNot { it.isNetworkConnectionRequired }
                    .maxByOrNull { (if (it.locale == locale) 10_000 else if (it.locale.language == locale.language) 5_000 else 0) + it.quality }
                if (localVoice != null && engine.setVoice(localVoice) == TextToSpeech.SUCCESS) {
                    ttsReady = engine.setAudioAttributes(liveMediaAttributes()) == TextToSpeech.SUCCESS
                    engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(id: String) { scope.launch { id.toLongOrNull()?.let(::onFirstWrite) } }
                        override fun onDone(id: String) { scope.launch { if (id.toLongOrNull() == state.outputEpoch) replyDrained() } }
                        @Deprecated("Android TTS callback") override fun onError(id: String) {
                            scope.launch { if (id.toLongOrNull() == state.outputEpoch) fail(LiveFailure.OUTPUT) }
                        }
                    })
                }
            }
            if (!ttsReady) fail(LiveFailure.OUTPUT)
        } }
    }

    private fun consume(frame: ByteArray) {
        if (!state.mayCaptureMic || frame.isEmpty()) return
        val now = SystemClock.elapsedRealtime()
        levels.update { it.copy(first = pcmLevel(frame)) }
        // Provider VAD owns online barge-in, except on the loudspeaker while Lumo is audible (LiveEcho): those frames go up
        // as silence. Local amplitude never gates uploads. Still detect local turn ends for the reply watchdog.
        if (state.maySendMic) {
            val session = route
            if (session == null || !authorized(session)) { fail(LiveFailure.CONSENT); return }
            // The headset check is a system call: make it only while Lumo is audible.
            val echo = LiveEcho.silenced(now, speaker.audibleUntil, headset = false) && !headset()
            client?.sendPcm16(if (echo) ByteArray(frame.size) else frame)
            if (state.turn == SpeechConversationState.Turn.WAITING_FOR_REPLY || state.turn == SpeechConversationState.Turn.PLAYING_REPLY) return
        }
        val batch = vad.frame(frame, now)
        if (batch.start) {
            conversation.turnComplete()
            wireComplete = false
            replyAudio = false
            apply(SpeechConversationState.Event.SpeechStarted)
            if (!state.maySendMic) offlineTurn()
        }
        if (!state.maySendMic) batch.frames.forEach { offlineFrames?.trySend(it) }
        batch.endedAtMs?.let {
            apply(SpeechConversationState.Event.SpeechEnded(it))
            if (state.maySendMic) watchSpokenReply()
            else { offlineFrames?.close(); offlineFrames = null }
        }
    }

    private fun watchSpokenReply() {
        val turn = state.outputEpoch
        scope.launch {
            kotlinx.coroutines.delay(20_000)
            if (state.connection == SpeechConversationState.Connection.STREAMING && state.outputEpoch == turn &&
                state.turn == SpeechConversationState.Turn.WAITING_FOR_REPLY && !replyAudio) fail(LiveFailure.RESPONSE)
        }
    }

    private fun offlineTurn() {
        val turn = state.outputEpoch
        offlineFrames?.cancel()
        offlinePartial = ""
        val frames = Channel<ByteArray>(256)
        offlineFrames = frames
        scope.launch {
            try {
                val user = withContext(Dispatchers.Default) {
                    SpeechEngine.openLive(this@SpeechTalkService)?.use { session ->
                        for (frame in frames) {
                            val pcm = LiveAudioFormat.shorts(frame)
                            session.acceptPcm16(pcm)?.let { text -> withContext(Dispatchers.Main.immediate) {
                                if (state.outputEpoch == turn && state.connection == SpeechConversationState.Connection.OFFLINE) {
                                    offlinePartial = text; renderText()
                                }
                            } }
                        }
                        session.finish()
                    }.orEmpty()
                }
                if (state.outputEpoch != turn || state.connection != SpeechConversationState.Connection.OFFLINE) return@launch
                offlinePartial = ""
                if (user.isBlank()) { replyDrained(); return@launch }
                val reply = withContext(Dispatchers.IO) {
                    val app = this@SpeechTalkService
                    if (LiveLocalTools.locked(app)) null
                    else if (MindDeviceRuntime.accepts(user)) {
                        val answer = MindDeviceRuntime.check(app)
                        LiveOfflineReply(answer, answer)
                    } else MindClient.handle(app, user, focusActive = false)?.let { answer -> LiveOfflineReply(answer, answer) }
                        ?: LiveOfflineReply.focus(user) { FocusTool.items(app, it, allowCloud = false) }
                        ?: if (LiveLocalTools.locked(app)) null else LiveOfflineReply.search(AskLocal.search(app, user))
                }
                if (state.outputEpoch != turn || state.connection != SpeechConversationState.Connection.OFFLINE) return@launch
                // Lookup can finish after screen-off; do not publish or speak private results then.
                if (reply == null || LiveLocalTools.locked(this@SpeechTalkService)) {
                    activeView.update { it.copy(cards = emptyList(), cue = null) }
                    replyDrained()
                    return@launch
                }
                conversation.input(user)
                activeView.update { it.copy(cards = listOfNotNull(reply.card), cue = reply.cue) }
                conversation.output(reply.display); renderText()
                val spoken = ttsReady && tts?.speak(reply.spoken, TextToSpeech.QUEUE_FLUSH, null, turn.toString()) == TextToSpeech.SUCCESS
                if (!spoken) fail(if (mediaMuted()) LiveFailure.MEDIA_MUTED else LiveFailure.OUTPUT)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) {
                LumoLog.record(LogEvent.LIVE_FALLBACK, failure = failure)
                if (state.outputEpoch == turn) { offlinePartial = ""; replyDrained() }
            }
        }
    }

    private fun tool(call: LiveFunctionCall) {
        val session = route ?: return
        if (session.provider != AiProviderKind.GEMINI || !authorized(session)) return
        val epoch = state.socketEpoch
        val reply = state.outputEpoch
        if (call.id in state.pendingTools) return
        apply(SpeechConversationState.Event.ToolStarted(epoch, reply, call.id))
        if (call.id !in state.pendingTools) return
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                try {
                    if (!authorized(session)) return@withContext null
                    LiveLocalTools.execute(this@SpeechTalkService, call)
                }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { LiveLocalTools.Result(LiveLocalTools.Response(LiveLocalTools.Status.WITHHELD)) }
            }
            if (result == null || !authorized(session) || state.socketEpoch != epoch || state.outputEpoch != reply || call.id !in state.pendingTools) return@launch
            apply(SpeechConversationState.Event.ToolFinished(epoch, reply, call.id))
            if (LiveLocalTools.locked(this@SpeechTalkService)) {
                client?.sendToolResponse(call, LiveLocalTools.Response(LiveLocalTools.Status.WITHHELD)); return@launch
            }
            // Send the acknowledgement now; the user's subsequent tap is the only mutation authority.
            client?.sendToolResponse(call, result.response)
            activeView.update { old -> old.copy(cards = result.card?.let { (listOf(it) + old.cards).take(3) } ?: old.cards,
                cue = old.cue ?: result.cue, status = if (result.response.status == LiveLocalTools.Status.WITHHELD) result.response.status.message else old.status) }
        }
    }

    private fun onFirstWrite(output: Long) {
        val transition = apply(SpeechConversationState.Event.AudioStarted(state.socketEpoch, output, SystemClock.elapsedRealtime()))
        if (state.connection == SpeechConversationState.Connection.STREAMING) transition.firstAudioMs?.let { ms ->
            if (latencies.size < 256) latencies.add(ms)
            LumoLog.record(LogEvent.LIVE_FIRST_AUDIO, durationMs = ms)
        }
    }

    private fun replyDrained() {
        wireComplete = false
        vad.clear()
        conversation.turnComplete()
        apply(SpeechConversationState.Event.ReplyDrained(state.socketEpoch, state.outputEpoch))
        renderText()
    }

    private fun renderText() {
        val turns = conversation.visible.takeLast(2)
        val preview = if (offlinePartial.isEmpty()) turns else (turns + LiveExchange(user = offlinePartial)).takeLast(2)
        activeView.update { it.copy(exchanges = preview) }
    }

    private fun apply(event: SpeechConversationState.Event): SpeechConversationState.Transition {
        val next = state.step(event)
        val before = state.outputEpoch
        state = next.state
        if (next.stopPlayback) { speaker.flush(); tts?.stop() }
        if (before != state.outputEpoch) activeView.update { it.copy(cue = null) }
        activeView.update { it.copy(connection = state.connection, turn = state.turn, muted = state.muted) }
        return next
    }

    private fun mute() {
        route?.let { if (!authorized(it)) { fail(LiveFailure.CONSENT); return } }
        micGeneration++
        if (state.maySendMic) client?.endAudioStream()
        if (!state.muted && state.turn == SpeechConversationState.Turn.USER_SPEAKING) {
            offlineFrames?.cancel(); offlineFrames = null
        }
        vad.clear()
        apply(SpeechConversationState.Event.SetMuted(!state.muted))
        levels.update { it.copy(first = 0f) }
    }

    private fun end(status: String = "", commit: Boolean = false, failure: LiveFailure? = null) {
        if (state.connection == SpeechConversationState.Connection.ENDED) return
        val session = route
        val maySave = session == null || authorized(session)
        route = null
        micGeneration++
        approvedDraft = null
        apply(SpeechConversationState.Event.End)
        offlineFrames?.cancel(); offlineFrames = null
        val turns = conversation.visible
        conversation.clear()
        val save = commit && maySave && activeView.value.save && !LiveLocalTools.locked(this)
        val duration = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(0L)
        val sorted = latencies.sorted()
        if (sorted.isNotEmpty()) for (p in listOf(50, 90)) {
            LumoLog.record(LogEvent.LIVE_FIRST_AUDIO, count = sorted.size, code = p, durationMs = sorted[((p * sorted.size + 99) / 100) - 1])
        }
        activeView.value = View(connection = state.connection, provider = provider, status = status)
        abandonMediaFocus()
        if (current === this) current = null
        client?.close(); client = null
        val finishCapture = detachedCapture.also { detachedCapture = null }
        scope.launch {
            try { withContext(Dispatchers.IO) {
                synchronized(microphone) { microphone.stop() }
                finishCapture?.invoke()
                if (save && turns.isNotEmpty()) saveSession(turns, duration)
            } } catch (failure: Exception) { LumoLog.record(LogEvent.VOICE_SAVE_FAILED, failure = failure) }
            stopSelf()
            if (failure != null && current == null) activeView.value = View(connection = state.connection, provider = provider, failure = failure, status = status)
        }
    }

    private suspend fun saveSession(turns: List<LiveExchange>, duration: Long) {
        val guard = SemanticPrivacyGuard.forRequest(this)
        val kept = turns.map { exchange -> LiveExchange(
            exchange.user.takeUnless { it.isBlank() || guard.inspect(it).verdict == PrivacyVerdict.DROP }.orEmpty(),
            exchange.model.takeUnless { it.isBlank() || guard.inspect(it).verdict == PrivacyVerdict.DROP }.orEmpty()
        ) }.filter { it.user.isNotBlank() || it.model.isNotBlank() }
        if (kept.isEmpty()) return
        fun oneLine(text: String) = text.replace(Regex("\\s+"), " ").take(170)
        val title = "Talk · ${startedTime.format(DateTimeFormatter.ofPattern("HH:mm"))} (${maxOf(1, (duration + 30_000) / 60_000)} min)"
        val summary = listOf("Asked: ${oneLine(kept.firstOrNull { it.user.isNotBlank() }?.user.orEmpty()).ifEmpty { "No question captured" }}",
            "Lumo: ${oneLine(kept.lastOrNull { it.model.isNotBlank() }?.model.orEmpty()).ifEmpty { "No reply captured" }}")
        val transcript = kept.flatMap { t -> listOfNotNull(t.user.takeIf(String::isNotBlank)?.let { "You: $it" }, t.model.takeIf(String::isNotBlank)?.let { "Lumo: $it" }) }.joinToString("\n")
        NoteStore.appendTalk(this, title, summary, transcript)
    }

    override fun onDestroy() {
        route = null
        unregisterReceiver(screenOff)
        if (current === this) { current = null; activeView.value = View() }
        client?.close(); synchronized(microphone) { microphone.stop() }; speaker.shutdown(); tts?.shutdown(); scope.cancel()
        abandonMediaFocus()
        levels.value = 0f to 0f
        super.onDestroy()
    }

    private fun notification(): Notification {
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel(CHANNEL, "Talk with Lumo", NotificationManager.IMPORTANCE_LOW))
        val show = PendingIntent.getActivity(this, 0, Intent(this, LiveActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, SpeechTalkService::class.java).setAction(END), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL).setContentTitle("Talk with Lumo")
            .setContentText(provider?.let { "Microphone · ${it.label}" } ?: "Microphone · Offline")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now).setContentIntent(show).setOngoing(true).setVisibility(Notification.VISIBILITY_PRIVATE)
            .addAction(Notification.Action.Builder(null, "End", stop).build()).build()
    }

    companion object {
        private val HEADSETS = setOf(android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET, android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO, android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, android.media.AudioDeviceInfo.TYPE_USB_HEADSET)
        private const val START = "com.sudhansh6.lumo.TALK_START"
        private const val END = "com.sudhansh6.lumo.TALK_END"
        private const val ONLINE = "online"
        private const val PROVIDER = "live_provider"
        private const val CAPTURE = "capture"
        private const val CHANNEL = "lumo-talk"
        private const val NOTIFICATION = 301
        @Volatile private var current: SpeechTalkService? = null
        private val activeView = MutableStateFlow(View())
        internal val view = activeView.asStateFlow()
        private val levels = MutableStateFlow(0f to 0f)
        internal val meter = levels.asStateFlow()
        private var pendingDraft: Pair<String, String>? = null
        internal fun offerDraft(capture: String, text: String) {
            // Main thread only; never put transcript text in an Intent, log or persisted handoff.
            pendingDraft = capture to text.trim().takeLast(1_500)
        }
        private fun takeDraft(capture: String): String? = pendingDraft?.takeIf { it.first == capture }?.second
            .also { clearDraft(capture) }
        internal fun clearDraft(capture: String) { if (pendingDraft?.first == capture) pendingDraft = null }
        internal fun start(context: Context, provider: AiProviderKind?, capture: String?) = runCatching {
            ContextCompat.startForegroundService(context, Intent(context, SpeechTalkService::class.java).setAction(START)
                .putExtra(ONLINE, provider != null).putExtra(PROVIDER, provider?.name).putExtra(CAPTURE, capture))
        }.isSuccess
        internal fun end(context: Context, save: Boolean) {
            val service = current
            if (service != null) service.end(commit = save)
            else context.stopService(Intent(context, SpeechTalkService::class.java))
        }
        internal fun muteMic() { current?.mute() }
        internal fun save(value: Boolean) { activeView.update { it.copy(save = value) } }
        internal fun takeCue(): Pair<LiveLocalTools.Cue, () -> Boolean>? {
            val service = current ?: return null
            val cue = activeView.value.cue ?: return null
            val output = service.state.outputEpoch
            val session = service.route
            val allowed = {
                current === service && service.state.outputEpoch == output && service.screenAvailable() &&
                    (if (session == null) service.state.connection == SpeechConversationState.Connection.OFFLINE
                    else session.provider == AiProviderKind.GEMINI && service.authorized(session))
            }
            activeView.update { it.copy(cue = null) }
            return if (allowed()) cue to allowed else null
        }
        /** Snapshot before AudioRecord.read so a frame already in flight cannot cross the handoff boundary. */
        internal fun captureSink(capture: String): ((ShortArray, Int) -> Unit)? {
            val service = current?.takeIf { it.externalCapture == capture && it.state.mayCaptureMic } ?: return null
            val generation = service.micGeneration
            return sink@{ samples, count ->
                if (current !== service || generation != service.micGeneration || !service.state.mayCaptureMic || count <= 0) return@sink
                val bytes = ByteBuffer.allocate(count * 2).order(ByteOrder.LITTLE_ENDIAN).apply { asShortBuffer().put(samples, 0, count) }.array()
                service.audio.trySend(MicFrame(generation, bytes))
            }
        }
        internal fun keepCaptureUntilEnd(capture: String, save: () -> Unit): Boolean {
            val service = current ?: return false
            if (service.externalCapture != capture) return false
            service.detachedCapture = save
            return true
        }
        internal fun captureClosed(capture: String) {
            val service = current ?: return
            if (service.externalCapture == capture) service.scope.launch { service.end() }
        }
    }
}
