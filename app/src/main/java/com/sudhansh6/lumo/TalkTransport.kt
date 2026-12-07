package com.sudhansh6.lumo

/** Only the operations SpeechTalkService uses. Never expose an arbitrary text, JSON or URL send. */
internal interface TalkTransport {
    val micFramesSent: Int
    fun connect()
    @JvmSynthetic fun sendPcm16(data: ByteArray)
    @JvmSynthetic fun endAudioStream()
    @JvmSynthetic fun sendToolResponse(call: LiveFunctionCall, result: LiveLocalTools.Response)
    fun close()
}
