package com.sudhansh6.lumo

import android.Manifest
import android.app.KeyguardManager
import android.content.ClipData
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.view.PreviewView
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.view.WindowCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val SHEET_GONE_TIMEOUT_MS = 1_000L

/**
 * Voice note sheet. A side-key double press opens it; another double press (onNewIntent), swipe down,
 * Back or Done saves through NoteStore into today's journal. Cancel discards. A tap above the sheet
 * switches to video, which starts recording at once.
 */
class VoiceNoteActivity : ComponentActivity(), VoiceNoteRecorder.Listener {
    private var state by mutableStateOf(VoiceNoteState())
    private val captureToken = java.util.UUID.randomUUID().toString()
    private val recorder = VoiceNoteRecorder(this, captureToken) { SpeechEngine.openLive(applicationContext) }
    private val sheetGone = CompletableDeferred<Unit>()

    private val requestMic = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startRecording() else close(save = false)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = android.graphics.Color.TRANSPARENT
        window.navigationBarColor = android.graphics.Color.TRANSPARENT
        onBackPressedDispatcher.addCallback(this) { done() }
        setContent {
            LumoTheme {
                VoiceNoteSheet(
                    state = state,
                    onPauseResume = ::togglePause,
                    onCancel = { if (state.cancelNeedsConfirm) state = state.copy(confirmingCancel = true) else close(save = false) },
                    onKeep = { state = state.copy(confirmingCancel = false) },
                    onDiscard = { close(save = false) },
                    onDone = ::done,
                    onGone = { sheetGone.complete(Unit) },
                    onLive = ::openLive,
                    onVideo = ::switchToVideo
                )
            }
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            startRecording()
        } else {
            requestMic.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    override fun onResume() {
        super.onResume()
        LumoLog.record(LogEvent.SURFACE_SHOWN, state = Surface.CAPTURE)
    }

    private fun openLive() {
        if (!state.active || keyguardLocked()) return
        if (state.phase == VoiceNoteState.Phase.PAUSED) togglePause()
        SpeechTalkService.offerDraft(captureToken, state.liveText)
        startActivity(Intent(this, LiveActivity::class.java).putExtra(LiveActivity.EXTRA_CAPTURE, captureToken))
    }

    /** The side key relaunches this singleTask activity: a second press means Done. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        done()
    }

    override fun onFrame(level: Float, elapsedMs: Long) {
        if (state.phase == VoiceNoteState.Phase.RECORDING) state = state.withFrame(level, elapsedMs)
        if (state.liveText.isNotEmpty() && keyguardLocked()) state = state.copy(liveText = "")
    }

    override fun onLiveText(text: String) {
        if (state.active && !keyguardLocked()) state = state.copy(liveText = text.trim())
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (state.liveText.isNotEmpty() && keyguardLocked()) state = state.copy(liveText = "")
    }

    private fun keyguardLocked() = getSystemService(KeyguardManager::class.java).isKeyguardLocked

    private fun startRecording() {
        if (state.phase != VoiceNoteState.Phase.STARTING || isFinishing) return
        val file = File(File(filesDir, "notes/voice").apply { mkdirs() }, "${timestamp()}.m4a")
        if (!recorder.start(file)) {
            state = state.copy(phase = VoiceNoteState.Phase.UNAVAILABLE)
            return
        }
        state = state.copy(phase = VoiceNoteState.Phase.RECORDING)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun togglePause() {
        when (state.phase) {
            VoiceNoteState.Phase.RECORDING -> { recorder.pause(); state = state.copy(phase = VoiceNoteState.Phase.PAUSED) }
            VoiceNoteState.Phase.PAUSED -> { recorder.resume(); state = state.copy(phase = VoiceNoteState.Phase.RECORDING) }
            else -> Unit
        }
    }

    private fun done() = close(save = true)

    /** Keeps a take long enough that Cancel would ask first (the same rule), then opens the camera recording. */
    private fun switchToVideo() {
        if (state.phase == VoiceNoteState.Phase.CLOSING || state.confirmingCancel) return
        close(save = state.cancelNeedsConfirm) {
            VideoNoteActivity.recordOnOpen = true
            startActivity(Intent(this, VideoNoteActivity::class.java))
        }
    }

    /** Stops once, finalizes and saves (or deletes) off the main thread, and finishes after the sheet slid away. */
    private fun close(save: Boolean, afterStop: (() -> Unit)? = null) {
        if (state.phase == VoiceNoteState.Phase.CLOSING) return
        SpeechTalkService.clearDraft(captureToken)
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        state = state.copy(phase = VoiceNoteState.Phase.CLOSING, confirmingCancel = false, liveText = "")
        lifecycleScope.launch {
            withContext(Dispatchers.IO) { recorder.stop(save)?.let(::saveNote) }
            afterStop?.invoke() // the mic is released: the camera can record audio
            // The slide-away pauses while the screen is off; never let that leave a dead sheet behind.
            withTimeoutOrNull(SHEET_GONE_TIMEOUT_MS) { sheetGone.await() }
            finish()
            overridePendingTransition(0, 0)
        }
    }

    private fun saveNote(take: VoiceNoteRecorder.Take) {
        val file = take.file
        val sidecar = File(file.parentFile, file.nameWithoutExtension + ".txt")
        // Write before note.saved so the file worker can skip an already complete transcript.
        val text = take.transcript?.takeIf { runCatching { SpeechTranscript(it, take.language).save(file) }.isSuccess }
        runCatching { NoteStore.save(applicationContext, "voice", file) }
            .onSuccess {
                if (text != null) LumoBus.publish("transcript.ready",
                    "path" to sidecar.relativeTo(filesDir).invariantSeparatorsPath, "text" to text.take(4000))
            }
            .onFailure { LumoLog.record(LogEvent.VOICE_SAVE_FAILED, failure = it) }
    }

    override fun onDestroy() {
        SpeechTalkService.clearDraft(captureToken)
        // During Talk the foreground service finishes this same take even if its sheet is destroyed.
        if (state.phase != VoiceNoteState.Phase.CLOSING) {
            val save = { recorder.stop(save = true)?.let(::saveNote); Unit }
            if (!SpeechTalkService.keepCaptureUntilEnd(captureToken, save)) Thread(save).start()
        }
        super.onDestroy()
    }
}

/**
 * Lumo's camera. A tap on the voice-note sheet opens it already recording (also over the lock screen; saving
 * needs no unlock); a side-key double press while open starts or stops a take, or keeps a reviewed one and
 * closes. After a take: review, then Save or Discard.
 * "Samsung camera" hands off to the stock camera in video mode for maximum quality.
 */
class VideoNoteActivity : ComponentActivity(), CameraSession.Listener, VideoNoteActions {
    private var state by mutableStateOf(VideoNoteState())
    private lateinit var camera: CameraSession
    private var discardWhenFinished = false
    private var samsungOutput: File? = null
    private var autoRecord = false

    private val requestPermissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (granted(Manifest.permission.CAMERA)) camera.open() else finish()
    }

    private val samsungCamera = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val file = samsungOutput
        samsungOutput = null
        val data = result.data?.data
        if (result.resultCode == RESULT_OK && file != null) {
            if ((!file.isFile || file.length() == 0L) && data != null) {
                runCatching { contentResolver.openInputStream(data)?.use { input -> file.outputStream().use { input.copyTo(it) } } }
            }
            if (file.isFile && file.length() > 0) saveNote(file) else file.delete()
        } else {
            file?.delete()
        }
        finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = android.graphics.Color.TRANSPARENT
        window.navigationBarColor = android.graphics.Color.TRANSPARENT
        camera = CameraSession(this, this)
        // Process memory, not an intent extra: this activity is exported, and no other app may start a take.
        autoRecord = savedInstanceState == null && recordOnOpen
        recordOnOpen = false
        onBackPressedDispatcher.addCallback(this) {
            when (state.phase) {
                VideoNoteState.Phase.RECORDING -> record()
                VideoNoteState.Phase.REVIEW -> if (state.saved) done() else save()
                VideoNoteState.Phase.FINALIZING, VideoNoteState.Phase.CLOSING -> Unit
                else -> close()
            }
        }
        setContent { LumoTheme { VideoNoteScreen(state, this) } }
        // Back from the Samsung camera after the system reclaimed this activity: only its result matters.
        samsungOutput = savedInstanceState?.getString(SAMSUNG_OUTPUT)?.let(::File)
        if (samsungOutput != null) return
        if (granted(Manifest.permission.CAMERA) && granted(Manifest.permission.RECORD_AUDIO)) camera.open()
        else requestPermissions.launch(arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO))
    }

    /** Side key double press while the camera is open acts as the shutter. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        recordOnOpen = false // already open: a switch from voice and the shutter both start the take below
        when (state.phase) {
            VideoNoteState.Phase.PREVIEW, VideoNoteState.Phase.RECORDING -> record()
            // An undecided take is kept on close (onDestroy), like Back from review.
            VideoNoteState.Phase.REVIEW -> finish()
            else -> Unit
        }
    }

    override fun onResume() {
        super.onResume()
        resumed = true
    }

    override fun onPause() {
        resumed = false
        super.onPause()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        samsungOutput?.let { outState.putString(SAMSUNG_OUTPUT, it.absolutePath) }
        super.onSaveInstanceState(outState)
    }

    // CameraSession.Listener
    override fun onCamera(hasFlash: Boolean, busy: Boolean) {
        state = state.withCamera(hasFlash, busy)
        if (autoRecord && state.phase == VideoNoteState.Phase.PREVIEW) { autoRecord = false; record() }
    }

    override fun onProgress(elapsedMs: Long) {
        if (state.phase == VideoNoteState.Phase.RECORDING) state = state.copy(elapsedMs = elapsedMs)
        hideLockedCaptions()
    }

    override fun onLiveText(text: String) { state = state.withLiveText(text, keyguardLocked()) }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        hideLockedCaptions()
    }

    private fun keyguardLocked() = getSystemService(KeyguardManager::class.java).isKeyguardLocked

    private fun hideLockedCaptions() {
        if (state.liveText.isNotEmpty() && keyguardLocked()) state = state.withLiveText("", locked = true)
    }

    override fun onFinished(file: File?) {
        state = state.copy(liveText = "")
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        when {
            discardWhenFinished -> { file?.delete(); finish() }
            // The take outlived the screen (e.g. the activity was destroyed mid-recording): keep it.
            isDestroyed -> file?.let { saved -> Thread { saveNote(saved) }.start() }
            file == null -> state = state.copy(phase = VideoNoteState.Phase.PREVIEW, elapsedMs = 0)
            else -> state = state.copy(phase = VideoNoteState.Phase.REVIEW, clip = file, torch = false)
        }
    }

    // VideoNoteActions
    override fun preview(view: PreviewView) = camera.attach(view)

    override fun record() {
        when (state.phase) {
            VideoNoteState.Phase.PREVIEW -> {
                val file = File(File(filesDir, "notes/video").apply { mkdirs() }, "${timestamp()}.mp4")
                if (!camera.start(file)) return
                window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                state = state.copy(phase = VideoNoteState.Phase.RECORDING, elapsedMs = 0)
            }
            VideoNoteState.Phase.RECORDING -> {
                state = state.copy(phase = VideoNoteState.Phase.FINALIZING, confirmingCancel = false, liveText = "")
                camera.stop()
            }
            else -> Unit
        }
    }

    override fun flip() = camera.flip()

    override fun torch() {
        val on = !state.torch
        camera.torch(on)
        state = state.copy(torch = on)
    }

    override fun close() {
        when {
            state.phase == VideoNoteState.Phase.RECORDING && state.cancelNeedsConfirm -> state = state.copy(confirmingCancel = true)
            state.phase == VideoNoteState.Phase.RECORDING -> discardTake()
            else -> finish()
        }
    }

    override fun keep() { state = state.copy(confirmingCancel = false) }

    override fun discardTake() {
        discardWhenFinished = true
        state = state.copy(phase = VideoNoteState.Phase.CLOSING, confirmingCancel = false, liveText = "")
        camera.stop()
    }

    override fun samsung() {
        if (camera.recordingActive) return
        val file = File(File(filesDir, "notes/video").apply { mkdirs() }, "${timestamp()}.mp4")
        val uri: Uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
        val capture = Intent(MediaStore.ACTION_VIDEO_CAPTURE).apply {
            setPackage(SamsungCamera.PACKAGE)
            putExtra(MediaStore.EXTRA_OUTPUT, uri)
            putExtra(MediaStore.EXTRA_VIDEO_QUALITY, 1)
            clipData = ClipData.newUri(contentResolver, "Lumo video", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        }
        if (capture.resolveActivity(packageManager) == null) { capture.setPackage(null) }
        if (capture.resolveActivity(packageManager) == null) return
        val launch = {
            camera.release()
            samsungOutput = file
            runCatching { samsungCamera.launch(capture) }.onFailure { samsungOutput = null; camera.open() }
        }
        // The stock camera can't return a video over the lock screen; unlock first only when locked.
        val keyguard = getSystemService(KeyguardManager::class.java)
        if (!keyguard.isKeyguardLocked) { launch(); return }
        keyguard.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
            override fun onDismissSucceeded() { launch() }
            override fun onDismissError() { if (!keyguard.isKeyguardLocked) launch() }
        })
    }

    override fun save() {
        val clip = state.clip ?: return
        if (state.saved) return
        val expected = VideoNoteState.transcriptPath(clip.relativeTo(filesDir).invariantSeparatorsPath)
        // Subscribe before saving so the pipeline's transcript.ready can't be missed.
        lifecycleScope.launch(start = CoroutineStart.UNDISPATCHED) {
            val ready = LumoBus.events.first { it.type == "transcript.ready" && it.payload["path"] == expected }
            state = state.copy(transcript = ready.payload["text"].orEmpty())
        }
        state = state.copy(saved = true)
        lifecycleScope.launch { withContext(Dispatchers.IO) { saveNote(clip) } }
    }

    override fun discardClip() {
        state.clip?.delete()
        state = state.copy(phase = VideoNoteState.Phase.CLOSING)
        finish()
    }

    override fun done() = finish()

    private fun saveNote(file: File) {
        runCatching { NoteStore.save(applicationContext, "video", file) }
            .onFailure { LumoLog.record(LogEvent.CAMERA_SAVE_FAILED, failure = it) }
    }

    private fun granted(permission: String) = ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

    override fun onDestroy() {
        // Leaving a reviewed take undecided (Home, screen off then reclaimed) keeps it, like Voice Memos.
        val clip = state.clip
        if (clip != null && !state.saved && state.phase == VideoNoteState.Phase.REVIEW) Thread { saveNote(clip) }.start()
        camera.release()
        super.onDestroy()
    }

    companion object {
        /** Set by the voice note's switch just before it opens this screen: start a take once the camera is ready. */
        @Volatile internal var recordOnOpen = false
        private const val SAMSUNG_OUTPUT = "video_samsung_output"
        /** The side key's double press goes here (the shutter) only while this screen is in front. */
        @Volatile var resumed = false
            private set
    }
}

private fun timestamp(): String = SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.US).format(Date())
