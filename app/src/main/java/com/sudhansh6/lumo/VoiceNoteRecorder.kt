package com.sudhansh6.lumo

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import java.io.File
import java.nio.ByteOrder

/**
 * The one voice recorder. A single speech-recognition AudioRecord stream (16 kHz mono PCM; the call-tuned source
 * suppresses a voice that isn't right at the mic)
 * feeds AAC/M4A, local transcription, and Talk only after explicit opt-in. Decoding runs behind a bounded queue,
 * so a slow decoder can drop caption frames but never drops audio destined for the M4A file.
 * Control methods are called from the main thread; [stop] blocks briefly, so call it off main.
 */
class VoiceNoteRecorder(
    private val listener: Listener,
    private val captureToken: String,
    private val openLive: () -> LiveTranscriber?
) {
    data class Take(val file: File, val transcript: String?, val language: String? = null)
    interface Listener {
        /** Main thread, about 25 times a second while recording. Elapsed time excludes pauses. */
        fun onFrame(level: Float, elapsedMs: Long)
        /** Main thread: the live transcriber's full current text (replace, don't append). */
        fun onLiveText(text: String)
    }

    private val main = Handler(Looper.getMainLooper())
    private val pauseLock = Object()
    @Volatile private var paused = false
    @Volatile private var stopping = false
    @Volatile private var usable = false
    private var worker: Thread? = null
    private var captions: CaptureTranscription? = null
    private var file: File? = null

    /** Returns false when the mic or encoder is unavailable; nothing is left on disk then. Caller holds RECORD_AUDIO. */
    @SuppressLint("MissingPermission")
    fun start(output: File): Boolean {
        if (worker != null) return true
        val minBuffer = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (minBuffer <= 0) return false
        val record = runCatching {
            AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuffer * 4, CHUNK * 8))
        }.getOrNull()?.takeIf { it.state == AudioRecord.STATE_INITIALIZED }
        val codec = record?.let { runCatching { encoder() }.getOrNull() }
        val muxer = codec?.let { runCatching { MediaMuxer(output.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4) }.getOrNull() }
        // Echo cancelling only matters while Talk plays Lumo's voice; for a plain note it would suppress the speaker.
        val effects = record?.let { LiveInputEffects(it.audioSessionId, on = false) }
        if (record != null && muxer != null) runCatching { record.startRecording() }
        if (record == null || codec == null || muxer == null || record.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
            LumoLog.record(LogEvent.VOICE_MIC_UNAVAILABLE)
            effects?.close(); record?.release(); codec?.release(); muxer?.release(); output.delete()
            return false
        }
        file = output
        val live = CaptureTranscription(openLive) { text -> main.post { listener.onLiveText(text) } }
        captions = live
        worker = Thread({ record(record, codec, muxer, effects, live) }, "lumo-voice").apply { start() }
        return true
    }

    fun pause() { paused = true }

    fun resume() = synchronized(pauseLock) { paused = false; pauseLock.notifyAll() }

    /** Stop off-main. On discard or decode failure, do not persist any caption text. */
    fun stop(save: Boolean): Take? {
        val thread = worker ?: return null
        stopping = true
        synchronized(pauseLock) { pauseLock.notifyAll() }
        thread.join(STOP_TIMEOUT_MS)
        val output = file
        val keep = save && usable && !thread.isAlive && output != null && output.length() > 0
        val transcript = if (keep) captions?.finish() else { captions?.cancel(); null }
        captions = null
        worker = null
        file = null
        if (keep && output != null) return Take(output, transcript?.text, transcript?.language)
        output?.delete()
        return null
    }

    private fun record(record: AudioRecord, codec: MediaCodec, muxer: MediaMuxer, effects: LiveInputEffects?, live: CaptureTranscription) {
        val muxing = Muxing(codec, muxer)
        val pcm = ShortArray(CHUNK)
        var samples = 0L
        try {
            while (!stopping) {
                if (paused) {
                    record.stop()
                    synchronized(pauseLock) { while (paused && !stopping) pauseLock.wait() }
                    if (!stopping) record.startRecording()
                    continue
                }
                val talk = SpeechTalkService.captureSink(captureToken)
                effects?.on = talk != null
                val read = record.read(pcm, 0, pcm.size)
                if (read < 0) break
                if (read == 0) continue
                muxing.queue(pcm, read, samples)
                samples += read
                val level = VoiceNoteState.level(VoiceNoteState.peak(pcm, read))
                val elapsed = samples * 1000 / RATE
                main.post { listener.onFrame(level, elapsed) }
                talk?.invoke(pcm, read)
                live.offer(pcm, read)
            }
            muxing.finish(samples)
            usable = muxing.wrote
        } catch (e: Exception) {
            LumoLog.record(LogEvent.VOICE_RECORD_FAILED, failure = e)
        } finally {
            SpeechTalkService.captureClosed(captureToken)
            runCatching { record.stop() }
            effects?.close()
            record.release()
            runCatching { codec.stop() }
            codec.release()
            if (muxing.started) runCatching { muxer.stop() }
            muxer.release()
        }
    }

    /** AAC encoder → MP4 muxer, synchronous mode, on the recording thread only. */
    private class Muxing(private val codec: MediaCodec, private val muxer: MediaMuxer) {
        private val info = MediaCodec.BufferInfo()
        private var track = -1
        var started = false
        var wrote = false

        fun queue(pcm: ShortArray, count: Int, firstSample: Long) {
            var offset = 0
            while (offset < count) {
                val index = codec.dequeueInputBuffer(TIMEOUT_US)
                if (index < 0) { drain(endOfStream = false); continue }
                val buffer = codec.getInputBuffer(index) ?: continue
                buffer.clear()
                val n = minOf(count - offset, buffer.remaining() / 2)
                buffer.order(ByteOrder.nativeOrder()).asShortBuffer().put(pcm, offset, n)
                codec.queueInputBuffer(index, 0, n * 2, (firstSample + offset) * 1_000_000 / RATE, 0)
                offset += n
            }
            drain(endOfStream = false)
        }

        fun finish(samples: Long) {
            repeat(EOS_TRIES) {
                val index = codec.dequeueInputBuffer(TIMEOUT_US)
                if (index >= 0) {
                    codec.queueInputBuffer(index, 0, 0, samples * 1_000_000 / RATE, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    drain(endOfStream = true)
                    return
                }
                drain(endOfStream = false)
            }
        }

        private fun drain(endOfStream: Boolean) {
            var tries = 0
            while (tries < EOS_TRIES) {
                val index = codec.dequeueOutputBuffer(info, if (endOfStream) TIMEOUT_US else 0)
                when {
                    index == MediaCodec.INFO_TRY_AGAIN_LATER -> if (endOfStream) tries++ else return
                    index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        track = muxer.addTrack(codec.outputFormat)
                        muxer.start()
                        started = true
                    }
                    index >= 0 -> {
                        val out = codec.getOutputBuffer(index)
                        val config = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                        if (out != null && started && !config && info.size > 0) {
                            out.position(info.offset)
                            out.limit(info.offset + info.size)
                            muxer.writeSampleData(track, out, info)
                            wrote = true
                        }
                        codec.releaseOutputBuffer(index, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                    }
                    else -> tries++ // deprecated buffer-change notices: just ask again, bounded
                }
            }
        }
    }

    private fun encoder(): MediaCodec {
        val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, RATE, 1).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, BIT_RATE)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, CHUNK * 2)
        }
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
        } catch (e: Exception) {
            codec.release()
            throw e
        }
        return codec
    }

    private companion object {
        const val TAG = "LumoVoice"
        const val RATE = LiveAudioFormat.INPUT_RATE
        const val BIT_RATE = 48_000
        const val CHUNK = LiveAudioFormat.CHUNK_BYTES / 2
        const val TIMEOUT_US = 10_000L
        const val EOS_TRIES = 100
        const val STOP_TIMEOUT_MS = 3_000L
    }
}
