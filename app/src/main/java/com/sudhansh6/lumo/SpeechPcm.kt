package com.sudhansh6.lumo

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.SystemClock
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

/** Stream the first audio track (including MP4 video audio) into 16 kHz mono PCM without buffering the media. */
internal object SpeechPcm {
    const val RATE = 16_000
    private const val POLL_US = 10_000L

    fun read(file: File, checkpoint: () -> Unit, emit: (Float) -> Unit) {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: return
            val format = extractor.getTrackFormat(track)
            extractor.selectTrack(track)
            if (format.getString(MediaFormat.KEY_MIME) == "audio/raw") {
                val pcm = converter(format, emit)
                val buffer = ByteBuffer.allocate(1024 * 1024)
                while (true) {
                    checkpoint()
                    buffer.clear()
                    val count = extractor.readSampleData(buffer, 0)
                    if (count < 0) break
                    buffer.limit(count)
                    pcm.accept(buffer)
                    extractor.advance()
                }
            } else decode(extractor, format, checkpoint, emit)
        } finally {
            extractor.release()
        }
    }

    private fun decode(extractor: MediaExtractor, format: MediaFormat, checkpoint: () -> Unit, emit: (Float) -> Unit) {
        val codec = MediaCodec.createDecoderByType(checkNotNull(format.getString(MediaFormat.KEY_MIME)))
        try {
            codec.configure(format, null, null, 0)
            codec.start()
            val info = MediaCodec.BufferInfo()
            var pcm: Converter? = null
            var sentEos = false
            var lastProgress = SystemClock.elapsedRealtime()
            while (true) {
                checkpoint()
                if (!sentEos) {
                    val index = codec.dequeueInputBuffer(0)
                    if (index >= 0) {
                        val input = checkNotNull(codec.getInputBuffer(index)).apply { clear() }
                        val count = extractor.readSampleData(input, 0)
                        sentEos = count < 0
                        val flags = if (sentEos) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0
                        codec.queueInputBuffer(index, 0, maxOf(0, count), if (sentEos) 0L else extractor.sampleTime, flags)
                        if (!sentEos) extractor.advance()
                        lastProgress = SystemClock.elapsedRealtime()
                    }
                }
                when (val index = codec.dequeueOutputBuffer(info, POLL_US)) {
                    MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> pcm = converter(codec.outputFormat, emit)
                    MediaCodec.INFO_TRY_AGAIN_LATER -> check(SystemClock.elapsedRealtime() - lastProgress < 5_000L) { "Audio decoder stalled" }
                    else -> if (index >= 0) {
                        try {
                            if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                                val output = checkNotNull(codec.getOutputBuffer(index))
                                output.limit(info.offset + info.size)
                                output.position(info.offset)
                                val active = pcm ?: converter(codec.outputFormat, emit).also { pcm = it }
                                active.accept(output)
                            }
                        } finally {
                            codec.releaseOutputBuffer(index, false)
                        }
                        lastProgress = SystemClock.elapsedRealtime()
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                    }
                }
            }
        } finally {
            codec.release()
        }
    }

    private fun converter(format: MediaFormat, emit: (Float) -> Unit): Converter {
        val encoding = if (format.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
            format.getInteger(MediaFormat.KEY_PCM_ENCODING)
        } else AudioFormat.ENCODING_PCM_16BIT
        return Converter(format.getInteger(MediaFormat.KEY_SAMPLE_RATE), format.getInteger(MediaFormat.KEY_CHANNEL_COUNT), encoding, emit)
    }

    // Weight inputs by how long they overlap one output sample; phase persists across codec buffers.
    internal class Converter(private val inputRate: Int, private val channels: Int, private val encoding: Int, private val emit: (Float) -> Unit) {
        private val bytes = when (encoding) {
            AudioFormat.ENCODING_PCM_8BIT -> 1
            AudioFormat.ENCODING_PCM_16BIT -> 2
            AudioFormat.ENCODING_PCM_FLOAT -> 4
            else -> error("Unsupported PCM encoding")
        }
        private var remaining = inputRate
        private var weighted = 0f

        init { require(inputRate in 8_000..384_000 && channels in 1..32) }

        fun accept(buffer: ByteBuffer) {
            buffer.order(ByteOrder.LITTLE_ENDIAN)
            check(buffer.remaining() % (bytes * channels) == 0) { "Unaligned audio frame" }
            while (buffer.hasRemaining()) {
                var sum = 0f
                repeat(channels) {
                    sum += when (encoding) {
                        AudioFormat.ENCODING_PCM_8BIT -> ((buffer.get().toInt() and 255) - 128) / 128f
                        AudioFormat.ENCODING_PCM_16BIT -> buffer.short / 32768f
                        else -> buffer.float.let { if (it.isFinite()) it.coerceIn(-1f, 1f) else 0f }
                    }
                }
                val sample = sum / channels
                var left = RATE
                while (left > 0) {
                    val use = minOf(left, remaining)
                    weighted += sample * use
                    remaining -= use
                    left -= use
                    if (remaining == 0) {
                        emit(weighted / inputRate)
                        remaining = inputRate
                        weighted = 0f
                    }
                }
            }
        }
    }

    fun peakIsSilent(pcm: FloatArray, count: Int): Boolean = (0 until count).none { abs(pcm[it]) >= 0.001f }

    /** Latest quietest 100 ms in the last 2 s; cut in its middle. */
    fun quietCut(pcm: FloatArray): Int {
        val block = RATE / 10
        var best = pcm.size - block / 2
        var bestEnergy = Double.POSITIVE_INFINITY
        for (end in pcm.size downTo pcm.size - 2 * RATE + block step block) {
            var energy = 0.0
            for (index in end - block until end) energy += pcm[index] * pcm[index]
            if (energy < bestEnergy) {
                bestEnergy = energy
                best = end - block / 2
            }
        }
        return best
    }
}
