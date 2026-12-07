package com.sudhansh6.lumo

import android.content.Context
import java.io.File
import java.util.Locale

internal object SpeechLanguages {
    const val MAX_PREFERRED = 5
    // Whisper's language codes (the runtime validates them again when applying the preference).
    val codes = ("en zh de es ru ko fr ja pt tr pl ca nl ar sv it id hi fi vi he uk el ms cs ro da hu ta no th ur hr bg lt la mi ml cy sk te fa lv bn sr az sl kn et mk br eu is hy ne mn bs kk sq sw gl mr pa si km sn yo so af oc ka be tg sd gu am yi lo uz fo ht ps tk nn mt sa lb my bo tl mg as tt haw ln ha ba jw su yue").split(' ')
    private val supported = codes.toSet()

    fun normalize(values: Iterable<String>): List<String> = values.asSequence()
        .map { it.trim().lowercase(Locale.ROOT) }.filter { it in supported }.distinct().take(MAX_PREFERRED).toList()

    fun read(context: Context): List<String> = normalize(context.getSharedPreferences("speech", Context.MODE_PRIVATE)
        .getString("languages", "").orEmpty().split(','))

    fun write(context: Context, values: List<String>) {
        context.getSharedPreferences("speech", Context.MODE_PRIVATE).edit()
            .putString("languages", normalize(values).joinToString(",")).apply()
    }

    fun label(code: String): String = Locale.forLanguageTag(code).getDisplayLanguage(Locale.getDefault()).ifBlank { code }

    /** Whisper's sound tags ("*munt*", "[BLANK_AUDIO]", "(music)", "♪") are noise, not words. */
    private val nonSpeech = Regex("""\*[^*\n]{1,30}\*|\[[^\]\n]{1,30}]|\([^)\n]{1,30}\)|♪+""")

    /** A transcript without sound tags; also cleans transcripts saved before decoding dropped them ("[Motor]"). */
    fun withoutSoundTags(text: String): String =
        text.replace(nonSpeech, " ").replace(Regex("[ \\t]{2,}"), " ").lines().joinToString("\n") { it.trim() }.trim()

    fun decoded(payload: ByteArray): SpeechTranscript {
        val value = payload.toString(Charsets.UTF_8)
        val separator = value.indexOf('\n')
        check(separator >= 0) { "Speech decoder did not return language metadata" }
        val text = withoutSoundTags(value.substring(separator + 1))
        val language = value.substring(0, separator).takeIf { it in supported && text.isNotBlank() }
        return SpeechTranscript(text, language)
    }

    /** Prefer the language backed by the most decoded speech, not the latest brief segment. */
    internal class Detection {
        private val weights = linkedMapOf<String, Long>()
        fun add(language: String?, samples: Int) {
            if (language in supported && language != null && samples > 0) {
                weights[language] = (weights[language] ?: 0L) + samples
            }
        }
        fun primary(): String? = weights.maxByOrNull { it.value }?.key
    }
}

internal data class SpeechTranscript(@LogContent val text: String, val language: String?) {
    /** .txt remains compatible with Journal; the companion metadata contains only a language code. */
    fun save(media: File): File {
        val transcript = File(media.parentFile, "${media.nameWithoutExtension}.txt")
        val metadata = metadataFor(media)
        if (language == null) metadata.delete() else MemoryStore.writeAtomically(metadata, language)
        MemoryStore.writeAtomically(transcript, text)
        return transcript
    }

    companion object {
        fun metadataFor(media: File) = File(media.parentFile, "${media.nameWithoutExtension}.lang")
    }
}
