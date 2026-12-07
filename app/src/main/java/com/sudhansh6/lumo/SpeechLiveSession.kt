package com.sudhansh6.lumo

/** Bounded rolling partials. Call finish only after all recorded PCM has reached this session. */
internal class SpeechLiveSession(
    private val onCommit: (Int) -> Unit = {},
    private val decode: (FloatArray, Int, Boolean) -> String
) : LiveTranscriber {
    private val pcm = FloatArray(4 * SpeechPcm.RATE)
    private var firstWindow = true
    private val committed = StringBuilder()
    private var count = 0
    private var sinceDecode = 0
    private var lastPartial = ""
    private var ended = false

    override fun acceptPcm16(samples: ShortArray, sampleCount: Int): String? {
        check(!ended)
        require(sampleCount in 0..samples.size)
        var update: String? = null
        for (i in 0 until sampleCount) {
            pcm[count++] = samples[i] / 32768f
            sinceDecode++
            when {
                count == pcm.size -> {
                    val boundary = SpeechPcm.quietCut(pcm)
                    commit(boundary)
                    pcm.copyInto(pcm, startIndex = boundary, endIndex = count)
                    count -= boundary
                    sinceDecode = 0
                    update = committed.toString()
                }
                firstWindow && sinceDecode >= SpeechPcm.RATE * 4 / 5 -> {
                    update = joined(decode(pcm, count, true))
                    sinceDecode = 0
                    firstWindow = update.isBlank()
                }
                !firstWindow && sinceDecode >= SpeechPcm.RATE * 6 / 5 -> {
                    update = joined(decode(pcm, count, true))
                    sinceDecode = 0
                }
            }
        }
        return update?.takeIf { it != lastPartial }?.also { lastPartial = it }
    }

    override fun finish(): String {
        check(!ended)
        ended = true
        if (count > 0) commit(count)
        return committed.toString()
    }

    override fun close() {
        ended = true
        count = 0
        lastPartial = ""
        pcm.fill(0f)
        committed.clear()
    }

    private fun commit(samples: Int) {
        val text = decode(pcm, samples, true)
        if (text.isBlank()) return
        onCommit(samples)
        if (committed.isNotEmpty()) committed.append(' ')
        committed.append(text)
    }

    private fun joined(text: String): String = when {
        text.isBlank() -> committed.toString()
        committed.isEmpty() -> text
        else -> "$committed $text"
    }
}
