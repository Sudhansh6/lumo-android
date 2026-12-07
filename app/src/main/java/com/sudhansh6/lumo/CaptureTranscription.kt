package com.sudhansh6.lumo

import android.media.AudioFormat
import java.nio.ByteBuffer
import java.util.concurrent.ArrayBlockingQueue

/** A bounded, non-blocking PCM tap; capture never waits for Whisper. One instance per take. */
internal class CaptureTranscription(
    private val open: () -> LiveTranscriber?,
    private val onText: (String) -> Unit
) {
    private sealed interface Frame {
        class Mono(val samples: ShortArray) : Frame
        class Codec(val bytes: ByteArray, val rate: Int, val channels: Int) : Frame
        data object End : Frame
    }

    private val frames = ArrayBlockingQueue<Frame>(MAX_FRAMES + 1) // EOF always fits
    private var accepting = true
    private var dropped = false
    @Volatile private var result: SpeechTranscript? = null
    private val worker = Thread(::decode, "lumo-capture-captions").apply { start() }

    @Synchronized fun offer(samples: ShortArray, count: Int) = enqueue { Frame.Mono(samples.copyOf(count)) }

    @Synchronized fun offer(pcm: ByteBuffer, rate: Int, channels: Int) {
        if (!pcm.hasRemaining() || rate !in 8_000..384_000 || channels !in 1..32 || pcm.remaining() % (channels * 2) != 0) return
        enqueue { Frame.Codec(ByteArray(pcm.remaining()).also { pcm.duplicate().get(it) }, rate, channels) }
    }

    private inline fun enqueue(frame: () -> Frame) {
        if (!accepting || !worker.isAlive) return
        if (frames.size >= MAX_FRAMES) dropped = true else frames.offer(frame())
    }

    /** After the producer has stopped; must run off main. A partial or dropped stream isn't authoritative. */
    fun finish(): SpeechTranscript? {
        val complete = synchronized(this) {
            if (!accepting) return null
            accepting = false
            !dropped && frames.offer(Frame.End)
        }
        try {
            if (!complete) return null
            worker.join(2_000)
            return result.takeUnless { worker.isAlive }
        } finally { cancel() }
    }

    @Synchronized fun cancel() {
        accepting = false
        worker.interrupt()
        frames.clear()
    }

    private fun decode() {
        try {
            open()?.use { session ->
                val converted = ShortArray(SpeechPcm.RATE / 50)
                var used = 0
                var format: Pair<Int, Int>? = null
                var converter: SpeechPcm.Converter? = null
                fun emit(samples: ShortArray, count: Int) {
                    session.acceptPcm16(samples, count)?.let(onText)
                }
                while (!Thread.currentThread().isInterrupted) {
                    when (val frame = frames.take()) {
                        is Frame.Mono -> emit(frame.samples, frame.samples.size)
                        is Frame.Codec -> {
                            val current = frame.rate to frame.channels
                            if (format != current) {
                                format = current
                                converter = SpeechPcm.Converter(frame.rate, frame.channels, AudioFormat.ENCODING_PCM_16BIT) { sample ->
                                    converted[used++] = (sample * 32768).toInt().coerceIn(-32768, 32767).toShort()
                                    if (used == converted.size) { emit(converted, used); used = 0 }
                                }
                            }
                            checkNotNull(converter).accept(ByteBuffer.wrap(frame.bytes))
                        }
                        Frame.End -> {
                            if (used > 0) emit(converted, used)
                            val text = session.finish()
                            if (text.isNotBlank()) result = SpeechTranscript(text, session.language)
                            return
                        }
                    }
                }
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } catch (e: Exception) {
            LumoLog.record(LogEvent.VOICE_TRANSCRIPTION_STOPPED, failure = e)
        }
    }

    private companion object { const val MAX_FRAMES = 100 }
}
