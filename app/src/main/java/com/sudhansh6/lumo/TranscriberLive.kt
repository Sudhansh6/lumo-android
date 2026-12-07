package com.sudhansh6.lumo

/**
 * One live recognition session for one recording. Call serially on a worker thread;
 * decoding can block. This is not the recorder and does not own the microphone.
 */
interface LiveTranscriber : AutoCloseable {
    /** Dominant detected speech language, or null before recognition. Read on the decoder thread. */
    val language: String? get() = null

    /**
     * Consume signed, mono, 16 kHz PCM samples without retaining the input array.
     * [sampleCount] is the number of valid samples starting at index 0.
     * Returns the full current partial (replace, don't append), or null if unchanged.
     */
    fun acceptPcm16(samples: ShortArray, sampleCount: Int = samples.size): String?

    /** Flush and return the complete transcript. No more PCM may follow. */
    fun finish(): String

    /** Release resources, discarding unfinished audio. Safe to call after finish. */
    override fun close()
}
