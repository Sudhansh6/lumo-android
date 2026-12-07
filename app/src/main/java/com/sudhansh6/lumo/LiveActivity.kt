package com.sudhansh6.lumo

import android.Manifest
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Lumo's existing Talk surface; its service owns the microphone and conversation across screen-off. */
class LiveActivity : ComponentActivity() {
    private var locked by mutableStateOf(true)
    private var canTalk by mutableStateOf(false)
    private var selected by mutableStateOf<AiProviderKind?>(null)
    private var disclosure by mutableStateOf<AiProviderKind?>(null)
    private var starting by mutableStateOf(false)
    private data class NoteApproval(val note: LiveLocalTools.Cue.Note, val allowed: () -> Boolean)
    private var noteConfirmation by mutableStateOf<NoteApproval?>(null)
    private var warning by mutableStateOf("")
    private var requestedProvider: AiProviderKind? = null
    private var awaitingPermission = false
    private var entryOffered = false
    private var sourceReviewOffered = false
    private val micPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (awaitingPermission && !isFinishing) {
            awaitingPermission = false
            if (granted) begin(requestedProvider) else warning = "Allow the microphone to talk"
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        volumeControlStream = AudioManager.STREAM_MUSIC
        refreshLock()
        registerReceiver(lockEvents, IntentFilter().apply { addAction(Intent.ACTION_SCREEN_OFF); addAction(Intent.ACTION_USER_PRESENT) })
        entryOffered = savedInstanceState != null
        sourceReviewOffered = savedInstanceState != null
        onBackPressedDispatcher.addCallback(this) { closeTalk(save = false) }
        setContent {
            LumoTheme {
                val session by SpeechTalkService.view.collectAsState()
                val meter by SpeechTalkService.meter.collectAsState()
                val active = session.connection in activeConnections
                val matchingFailure = session.failure.takeIf { session.provider == null || session.provider == selected }
                androidx.compose.runtime.LaunchedEffect(session.connection) { if (active || session.connection == SpeechConversationState.Connection.ENDED) starting = false }
                val status = when {
                    warning.isNotBlank() -> warning
                    locked -> "Unlock to use Talk"
                    session.connection == SpeechConversationState.Connection.CONNECTING || starting -> "Connecting…"
                    session.turn == SpeechConversationState.Turn.WAITING_FOR_REPLY -> "Preparing reply…"
                    session.turn == SpeechConversationState.Turn.PLAYING_REPLY -> "Speaking"
                    session.muted -> "Muted"
                    session.status.isNotBlank() && (session.provider == null || session.provider == selected) -> session.status
                    session.connection == SpeechConversationState.Connection.OFFLINE -> "Listening · Offline"
                    active -> "Listening"
                    else -> ""
                }
                val showAiDot = liveStatusShowsAiDot(session.connection, session.turn, session.muted) &&
                    !locked && !starting && warning.isBlank()
                val speaking = session.turn == SpeechConversationState.Turn.PLAYING_REPLY
                LiveScreen(
                    state = LiveUiState(active, status, locked, if (locked) emptyList() else session.exchanges,
                        showAiDot, speaking, visibleLiveError(matchingFailure, locked, starting, session.provider)),
                    provider = if (active) session.provider else selected,
                    level = if (speaking) meter.second else meter.first, cards = if (locked) emptyList() else session.cards,
                    cue = if (locked) null else session.cue, muted = session.muted, save = session.save,
                    canTalk = canTalk, starting = starting,
                    onStart = ::startOnline,
                    onOffline = { request(null) }, onMute = SpeechTalkService::muteMic,
                    onSave = SpeechTalkService::save, onEnd = { closeTalk(save = true) },
                    onClose = { closeTalk(save = false) }, onCue = ::takeCue,
                    onRetry = { if (session.provider == null) request(null) else startOnline() }
                )
                disclosure?.takeUnless { locked }?.let { kind ->
                    AlertDialog(onDismissRequest = { disclosure = null },
                        title = { Text("Send microphone audio to ${kind.label}?", style = LumoType.title2, color = LumoPalette.Label) },
                        text = { Text(when (kind) {
                            AiProviderKind.OPENROUTER -> "OpenRouter does not support Live voice."
                            AiProviderKind.OPENAI -> "OpenAI receives raw microphone audio for transcription and replies. Lumo cannot screen it first. OpenAI may charge your API account. Mute stops new audio; End, screen off, or locking your phone closes the session. Earlier voice notes, drafts, contacts and tools are not shared. You can remove this permission in Settings › AI."
                            AiProviderKind.GEMINI -> "Google Gemini receives raw microphone audio until you mute or end Live, even with the screen off. Lumo cannot screen it first. Google may charge your API account. If you switch from a voice note, only its approved transcript excerpt may be sent; earlier audio stays here. You can remove this permission in Settings › AI."
                        }, style = LumoType.body, color = LumoPalette.Label2) },
                        confirmButton = { LumoComponents.PillButton("Allow ${kind.label} and start", LumoComponents.PillVariant.Primary, { allowLive(kind) }) },
                        dismissButton = { LumoComponents.PillButton("Don’t send", LumoComponents.PillVariant.Quiet, { disclosure = null }) }
                    )
                }
                noteConfirmation?.takeIf { !locked && active && it.allowed() }?.let { cue -> AlertDialog(
                    onDismissRequest = { noteConfirmation = null }, title = { Text("Add to today’s journal?") },
                    text = { Text(cue.note.text) },
                    confirmButton = { TextButton(onClick = { noteConfirmation = null; appendNote(cue) }) { Text("Add to journal") } },
                    dismissButton = { TextButton(onClick = { noteConfirmation = null }) { Text("Don’t add") } }
                ) }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshLock() // SurfaceLog's application lifecycle callback records this resume once.
        if (shouldListenOnEntry(intent.getBooleanExtra(EXTRA_START_LISTENING, false),
                intent.hasExtra(EXTRA_CAPTURE), entryOffered, locked, isFinishing,
                SpeechTalkService.view.value.connection in activeConnections)) {
            entryOffered = true
            request(null) // Write-hold authorizes local listening, never raw cloud microphone egress.
        }
        val kind = SettingsStore.liveProvider(this)
        if (selected != kind) { disclosure = null; warning = "" }
        selected = kind
        canTalk = false
        lifecycleScope.launch {
            val available = withContext(Dispatchers.IO) { kind != null && SettingsStore.cloudConsent(applicationContext).allowsLive(kind) &&
                LiveProviderPolicy.config(kind, SettingsStore.read(applicationContext)) != null }
            if (kind != selected || isFinishing) return@launch
            canTalk = available
            // Opening Live is the start: one tap, with the provider chosen in Settings. A Write-hold only listens locally.
            if (!locked && !entryOffered && !intent.getBooleanExtra(EXTRA_START_LISTENING, false) &&
                SpeechTalkService.view.value.connection !in activeConnections) {
                if (canTalk) {
                    entryOffered = true
                    startOnline()
                } else if (!sourceReviewOffered) {
                    sourceReviewOffered = true
                    reviewCloud(this@LiveActivity)
                }
            }
        }
    }

    private fun startOnline() {
        if (locked || isFinishing) return
        val kind = selected
        if (!canTalk || kind == null || kind != SettingsStore.liveProvider(this)) reviewCloud(this)
        else if (SettingsStore.liveMicrophoneAllowed(this, kind)) request(kind)
        else disclosure = kind
    }

    private fun allowLive(kind: AiProviderKind) {
        if (disclosure != kind || locked || LiveLocalTools.locked(this)) return
        disclosure = null
        lifecycleScope.launch {
            val allowed = withContext(Dispatchers.IO) { SettingsStore.allowLiveMicrophone(applicationContext, kind) }
            if (allowed) request(kind) else warning = "Live permission couldn’t be saved"
        }
    }

    private fun request(kind: AiProviderKind?) {
        if (locked || isFinishing || awaitingPermission || starting || SpeechTalkService.view.value.connection in activeConnections) return
        requestedProvider = kind
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) begin(kind)
        else { awaitingPermission = true; micPermission.launch(Manifest.permission.RECORD_AUDIO) }
    }

    private fun begin(kind: AiProviderKind?) {
        if (isFinishing || locked || LiveLocalTools.locked(this) || kind != null && !SettingsStore.liveMicrophoneAllowed(this, kind)) return
        warning = ""
        starting = SpeechTalkService.start(this, kind, intent.getStringExtra(EXTRA_CAPTURE))
        if (!starting) warning = "Couldn't start Talk"
        else lifecycleScope.launch {
            kotlinx.coroutines.delay(3_000)
            if (starting) { starting = false; warning = "Couldn't start Talk" }
        }
    }

    private fun refreshLock() {
        locked = getSystemService(KeyguardManager::class.java).isKeyguardLocked
        if (locked) { disclosure = null; awaitingPermission = false; noteConfirmation = null }
    }

    private val lockEvents = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_SCREEN_OFF) { locked = true; disclosure = null; awaitingPermission = false; noteConfirmation = null }
            else refreshLock()
        }
    }

    private fun takeCue() {
        if (locked || LiveLocalTools.locked(this)) return
        val (cue, allowed) = SpeechTalkService.takeCue() ?: return
        when (cue) {
            is LiveLocalTools.Cue.Note -> noteConfirmation = NoteApproval(cue, allowed)
            is LiveLocalTools.Cue.App -> packageManager.getLaunchIntentForPackage(cue.packageName)?.let { launch ->
                // This runs only from a visible chip tap, never from an inbound tool callback.
                runCatching { startActivity(launch) }
            }
            is LiveLocalTools.Cue.OpenFocus -> if (FocusRuntime.open(this, cue.id)) {
                closeTalk(save = false)
                startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            }
        }
    }

    private fun appendNote(cue: NoteApproval) {
        lifecycleScope.launch {
            val saved = withContext(Dispatchers.IO) {
                cue.allowed() && runCatching { NoteStore.appendConfirmedText(applicationContext, cue.note.text) }.getOrDefault(false)
            }
            warning = if (saved) "Added to today’s journal" else "Journal unchanged"
        }
    }

    private fun closeTalk(save: Boolean) {
        intent.getStringExtra(EXTRA_CAPTURE)?.let(SpeechTalkService::clearDraft)
        SpeechTalkService.end(this, save)
        finish()
    }

    override fun onDestroy() { runCatching { unregisterReceiver(lockEvents) }; super.onDestroy() }

    companion object {
        internal const val EXTRA_CAPTURE = "com.sudhansh6.lumo.extra.TALK_CAPTURE"
        internal const val EXTRA_START_LISTENING = "com.sudhansh6.lumo.extra.START_LISTENING"
        internal fun shouldListenOnEntry(fromWriteHold: Boolean, hasCapture: Boolean, offered: Boolean, locked: Boolean,
            finishing: Boolean, active: Boolean): Boolean = fromWriteHold && !hasCapture && !offered && !locked && !finishing && !active

        private val activeConnections = setOf(SpeechConversationState.Connection.CONNECTING, SpeechConversationState.Connection.STREAMING,
            SpeechConversationState.Connection.OFFLINE)
        internal fun reviewCloud(context: Context) {
            context.startActivity(MainActivity.settingsIntent(context))
        }
    }
}
