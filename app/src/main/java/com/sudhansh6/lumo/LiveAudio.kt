package com.sudhansh6.lumo

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.LockSupport

internal object LiveAudioFormat {
    const val INPUT_RATE = 16_000
    const val OUTPUT_RATE = 24_000
    const val CHUNK_BYTES = 640 // 20 ms PCM16
    fun shorts(bytes: ByteArray): ShortArray = ShortArray(bytes.size / 2).also {
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(it)
    }
}

/** Lumo's voice plays as a call, not media: the echo canceller only subtracts audio on the communication path. */
internal fun liveMediaAttributes(): AudioAttributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()

internal interface LivePcmOutput {
    fun write(bytes: ByteArray, offset: Int): Int
    fun flush()
    fun close()
}

/** Bounded reply queue. Barge-in invalidates the active writer and flushes the track before new audio. */
/**
 * R36: on the loudspeaker the S9's echo canceller leaves enough of Lumo's voice for the provider to hear and answer it.
 * While Lumo is audible there (plus a short room tail), the mic sends silence of the same length instead. A headset
 * keeps full duplex. Speaking over Lumo on the loudspeaker then needs the screen's stop, not the voice.
 */
internal object LiveEcho {
    const val TAIL_MS = 350L
    fun silenced(now: Long, audibleUntil: Long, headset: Boolean): Boolean = !headset && now < audibleUntil + TAIL_MS
    /** Milliseconds of 24 kHz PCM16 mono audio in [bytes]. */
    fun playMs(bytes: Int): Long = bytes / (LiveAudioFormat.OUTPUT_RATE * 2 / 1000L)
}

internal class LiveSpeaker(
    private val onLevel: (Float) -> Unit, private val onWrite: (Long) -> Unit, private val onDrained: () -> Unit,
    private val onError: (Int) -> Unit,
    private val createOutput: () -> LivePcmOutput? = ::createLiveTrack
) {
    private data class Frame(val bytes: ByteArray, val reply: Long, val generation: Long)
    private val executor = Executors.newSingleThreadExecutor()
    private val queue = ArrayBlockingQueue<Frame>(64)
    private val draining = AtomicBoolean(false)
    private val generation = AtomicLong(0)
    private val outputLock = Any()
    private var track: LivePcmOutput? = null
    @Volatile private var closed = false

    val busy: Boolean get() = draining.get() || queue.isNotEmpty()
    /** When the audio written so far stops being audible (elapsed-realtime ms); 0 after a flush. */
    @Volatile var audibleUntil = 0L
        private set

    fun play(pcm: ByteArray, reply: Long): Boolean {
        if (closed || pcm.isEmpty() || pcm.size > 96_000 || pcm.size % 2 != 0) return false
        val accepted = queue.offer(Frame(pcm, reply, generation.get()))
        if (accepted) schedule()
        return accepted
    }

    private fun schedule() {
        if (!draining.compareAndSet(false, true)) return
        if (runCatching { executor.execute(::drain) }.isFailure) draining.set(false)
    }

    private fun drain() {
        try {
            while (!closed) {
                val frame = queue.poll() ?: break
                var offset = 0
                var stalledAt = System.nanoTime()
                while (offset < frame.bytes.size && generation.get() == frame.generation && !closed) {
                    val write = synchronized(outputLock) {
                        if (generation.get() != frame.generation || closed) return@synchronized -1
                        val output = track ?: createOutput()?.also { track = it } ?: return@synchronized -1
                        runCatching { output.write(frame.bytes, offset) }.getOrDefault(-1)
                    }
                    if (write < 0 || write == 0 && System.nanoTime() - stalledAt >= 2_000_000_000L) {
                        if (!closed && generation.get() == frame.generation) { flush(); onError(write) }
                        break
                    }
                    if (write == 0) { LockSupport.parkNanos(4_000_000L); continue }
                    stalledAt = System.nanoTime()
                    val now = android.os.SystemClock.elapsedRealtime()
                    audibleUntil = maxOf(audibleUntil, now) + LiveEcho.playMs(write)
                    if (offset == 0 && generation.get() == frame.generation) {
                        onLevel(pcmLevel(frame.bytes))
                        onWrite(frame.reply)
                    }
                    offset += write
                }
            }
        } finally {
            draining.set(false)
            if (!closed && queue.isNotEmpty()) schedule() else if (!closed) { onLevel(0f); onDrained() }
        }
    }

    fun flush() {
        generation.incrementAndGet()
        queue.clear()
        audibleUntil = 0L
        synchronized(outputLock) { track?.let { runCatching(it::flush) } }
        onLevel(0f)
    }

    fun shutdown() {
        closed = true
        flush()
        synchronized(outputLock) { track?.close(); track = null }
        executor.shutdownNow()
    }

}

private fun createLiveTrack(): LivePcmOutput? {
    val minimum = AudioTrack.getMinBufferSize(LiveAudioFormat.OUTPUT_RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
    if (minimum <= 0) return null
    val output = runCatching {
        AudioTrack.Builder().setAudioAttributes(liveMediaAttributes())
            .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(LiveAudioFormat.OUTPUT_RATE)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setTransferMode(AudioTrack.MODE_STREAM).setBufferSizeInBytes(minimum).build()
    }.getOrNull() ?: return null
    if (output.state != AudioTrack.STATE_INITIALIZED) { output.release(); return null }
    return object : LivePcmOutput {
        override fun write(bytes: ByteArray, offset: Int): Int {
            if (output.playState != AudioTrack.PLAYSTATE_PLAYING) {
                output.play()
                if (output.playState != AudioTrack.PLAYSTATE_PLAYING) return AudioTrack.ERROR_INVALID_OPERATION
                LumoLog.record(LogEvent.LIVE_STATUS, state = LiveStage.TRACK_PLAYING_PCM16_MONO_MEDIA, sampleRateHz = output.sampleRate)
            }
            return output.write(bytes, offset, bytes.size - offset, AudioTrack.WRITE_NON_BLOCKING)
        }
        override fun flush() { output.pause(); output.flush() }
        override fun close() = output.release()
    }
}

/** Echo cancelling and noise suppression for a capture session; [on] switches both, e.g. only while Lumo speaks. */
internal class LiveInputEffects(session: Int, on: Boolean = true) : AutoCloseable {
    private val echo = if (AcousticEchoCanceler.isAvailable()) runCatching { AcousticEchoCanceler.create(session)?.apply { enabled = on } }.getOrNull() else null
    private val noise = if (NoiseSuppressor.isAvailable()) runCatching { NoiseSuppressor.create(session)?.apply { enabled = on } }.getOrNull() else null
    var on = on
        set(value) { if (field != value) { field = value; runCatching { echo?.enabled = value }; runCatching { noise?.enabled = value } } }
    override fun close() { runCatching { echo?.release() }; runCatching { noise?.release() } }
}

/** Dedicated microphone only for sessions that did not start from an existing Voice Note. */
internal class LiveMicrophone {
    private var input: AudioRecord? = null
    private var effects: LiveInputEffects? = null
    private var job: Job? = null

    @SuppressLint("MissingPermission")
    fun start(scope: CoroutineScope, onChunk: (ByteArray) -> Unit, onError: () -> Unit): Boolean {
        if (input != null) return true
        val minimum = AudioRecord.getMinBufferSize(LiveAudioFormat.INPUT_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (minimum <= 0) return false
        val record = runCatching { AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, LiveAudioFormat.INPUT_RATE,
            AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minimum, LiveAudioFormat.CHUNK_BYTES * 4)) }.getOrNull()
        if (record == null || record.state != AudioRecord.STATE_INITIALIZED) { record?.release(); return false }
        input = record
        effects = LiveInputEffects(record.audioSessionId)
        if (runCatching { record.startRecording() }.isFailure) { stop(); return false }
        job = scope.launch(Dispatchers.IO) {
            val buffer = ByteArray(LiveAudioFormat.CHUNK_BYTES)
            while (isActive) {
                val count = runCatching { record.read(buffer, 0, buffer.size) }.getOrDefault(-1)
                if (count > 0) onChunk(buffer.copyOf(count and 1.inv()))
                else if (count < 0) { if (isActive) onError(); break }
            }
        }
        return true
    }

    fun stop() {
        job?.cancel(); job = null
        val record = input; input = null
        effects?.close(); effects = null
        if (record != null) { runCatching { record.stop() }; runCatching { record.release() } }
    }
}

/** 40 ms onset, 420 ms endpoint, with bounded post-consent pre-roll. SpeechEnd is timestamped at the last voiced frame. */
internal class LiveVad {
    data class Batch(val frames: List<ByteArray> = emptyList(), val start: Boolean = false, val endedAtMs: Long? = null)
    private val head = ArrayDeque<ByteArray>()
    private var onset = 0
    private var voicedAt: Long? = null
    private var startedAt = 0L
    fun frame(bytes: ByteArray, now: Long): Batch {
        val loud = pcmRms(bytes) >= 350
        val last = voicedAt
        if (last == null) {
            if (head.size == 5) head.removeFirst()
            head.addLast(bytes)
            onset = if (loud) onset + 1 else 0
            if (onset < 2) return Batch()
            voicedAt = now
            startedAt = now
            return Batch(head.toList().also { head.clear() }, start = true)
        }
        if (loud) voicedAt = now
        val end = if ((!loud && now - last >= 420) || now - startedAt >= 30_000) voicedAt else null
        if (end != null) clear()
        return Batch(listOf(bytes), endedAtMs = end)
    }
    fun clear() { head.clear(); onset = 0; voicedAt = null; startedAt = 0L }
}
