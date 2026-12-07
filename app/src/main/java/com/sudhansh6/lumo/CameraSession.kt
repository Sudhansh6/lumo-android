package com.sudhansh6.lumo

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.view.OrientationEventListener
import android.view.Surface
import androidx.activity.ComponentActivity
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraState
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.LumoAudioTap
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import java.io.File

/**
 * The one Lumo camera: CameraX preview plus 1080p30 video, bound to the activity's lifecycle.
 * Everything is event-driven (camera state LiveData, recording events). Main thread only.
 */
class CameraSession(private val activity: ComponentActivity, private val listener: Listener) {
    interface Listener {
        fun onCamera(hasFlash: Boolean, busy: Boolean)
        fun onProgress(elapsedMs: Long)
        fun onLiveText(text: String)
        /** The recording ended; [file] is null when nothing usable was written (and it is deleted). */
        fun onFinished(file: File?)
    }

    private val main = ContextCompat.getMainExecutor(activity)
    private val preview = Preview.Builder().build()
    @Volatile private var captions: CaptureTranscription? = null
    private var captionGeneration = 0
    private val recorder = LumoAudioTap.install(
        Recorder.Builder().setQualitySelector(QualitySelector.from(Quality.FHD, FallbackStrategy.lowerQualityOrHigherThan(Quality.FHD)))
    ) { pcm, rate, channels -> captions?.offer(pcm, rate, channels) }.build()
    private val videoCapture = VideoCapture.withOutput(recorder)
    private var provider: ProcessCameraProvider? = null
    private var camera: Camera? = null
    private var recording: Recording? = null
    private var output: File? = null
    private var front = false

    // The UI is portrait-locked like the iOS camera; this keeps clips upright when the phone is turned.
    private val orientation = object : OrientationEventListener(activity) {
        override fun onOrientationChanged(degrees: Int) {
            if (degrees == ORIENTATION_UNKNOWN) return
            videoCapture.targetRotation = when (degrees) {
                in 45 until 135 -> Surface.ROTATION_270
                in 135 until 225 -> Surface.ROTATION_180
                in 225 until 315 -> Surface.ROTATION_90
                else -> Surface.ROTATION_0
            }
        }
    }

    val recordingActive: Boolean get() = recording != null

    fun attach(view: PreviewView) = preview.setSurfaceProvider(view.surfaceProvider)

    fun open() {
        orientation.enable()
        provider?.let { bind(it); return }
        val future = ProcessCameraProvider.getInstance(activity)
        future.addListener({
            val ready = runCatching { future.get() }.getOrNull()
            if (ready == null) { LumoLog.record(LogEvent.CAMERA_UNAVAILABLE); listener.onCamera(false, busy = true) }
            else { provider = ready; bind(ready) }
        }, main)
    }

    fun flip() {
        if (recording != null) return
        front = !front
        provider?.let(::bind)
    }

    fun torch(on: Boolean) { camera?.cameraControl?.enableTorch(on) }

    /** Returns false if recording could not start (e.g. the camera is busy). Audio only with RECORD_AUDIO (checked here). */
    @SuppressLint("MissingPermission")
    fun start(file: File): Boolean {
        if (recording != null) return true
        val pending = recorder.prepareRecording(activity, FileOutputOptions.Builder(file).build())
        val withAudio = ContextCompat.checkSelfPermission(activity, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (withAudio) {
            val generation = ++captionGeneration
            captions = CaptureTranscription({ SpeechEngine.openLive(activity.applicationContext) }) { text ->
                main.execute { if (generation == captionGeneration) listener.onLiveText(text) }
            }
        }
        val started = runCatching {
            if (withAudio) pending.withAudioEnabled().start(main, ::onEvent) else pending.start(main, ::onEvent)
        }.onFailure { LumoLog.record(LogEvent.CAMERA_RECORD_FAILED, failure = it) }.getOrNull()
        if (started == null) { stopCaptions(); return false }
        output = file
        recording = started
        return true
    }

    /** Ends the take; [Listener.onFinished] follows when the file is finalized. */
    fun stop() { stopCaptions(); recording?.stop() }

    private fun stopCaptions() {
        captionGeneration++
        captions?.cancel()
        captions = null
    }

    /** Frees the camera (e.g. before the Samsung camera opens). A take in progress still finalizes. */
    fun release() {
        orientation.disable()
        stop()
        camera?.cameraInfo?.cameraState?.removeObservers(activity)
        camera = null
        provider?.unbindAll()
    }

    private fun bind(cameras: ProcessCameraProvider) {
        camera?.cameraInfo?.cameraState?.removeObservers(activity)
        cameras.unbindAll()
        val selector = if (front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
        val bound = runCatching { cameras.bindToLifecycle(activity, selector, preview, videoCapture) }
            .onFailure { LumoLog.record(LogEvent.CAMERA_BIND_FAILED, failure = it) }
            .getOrNull()
        camera = bound
        if (bound == null) { listener.onCamera(false, busy = true); return }
        bound.cameraInfo.cameraState.observe(activity) { state ->
            // In use by another app, too many cameras, disabled by policy: CameraX reopens by itself when freed.
            val busy = state.error != null && state.type != CameraState.Type.OPEN
            listener.onCamera(bound.cameraInfo.hasFlashUnit(), busy)
        }
    }

    private fun onEvent(event: VideoRecordEvent) {
        when (event) {
            is VideoRecordEvent.Status -> listener.onProgress(event.recordingStats.recordedDurationNanos / 1_000_000)
            is VideoRecordEvent.Finalize -> {
                stopCaptions() // Authoritative text comes from the final MP4, not this live preview.
                val file = output
                recording = null
                output = null
                val usable = event.error != VideoRecordEvent.Finalize.ERROR_NO_VALID_DATA && file != null && file.isFile && file.length() > 0
                if (event.hasError()) LumoLog.record(LogEvent.CAMERA_FINALIZED_WITH_ERROR, code = event.error)
                if (!usable) file?.delete()
                listener.onFinished(file.takeIf { usable })
            }
        }
    }

    private companion object { const val TAG = "LumoCamera" }
}
