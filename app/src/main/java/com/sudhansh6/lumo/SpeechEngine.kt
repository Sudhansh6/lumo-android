package com.sudhansh6.lumo

import android.content.Context
import androidx.annotation.Keep
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/** The sole speech recognizer. No network or provider configuration is used. */
object SpeechEngine {
    private const val model = "ggml-base-q5_1.bin"
    private const val modelSize = 59_707_625L
    private const val sha256 = "422f1ae452ade6f30a004d7e5c6a43195e4433bc370bf23fac9cc591f01a8898"
    private const val window = 29 * SpeechPcm.RATE
    /** The model is ~60 MB of weights plus decoder buffers; hold it only while speech is in use. */
    private const val IDLE_RELEASE_MS = 60_000L
    private var handle = 0L
    private var lastUse = 0L
    private var staged: File? = null
    private var pendingRelease: ScheduledFuture<*>? = null
    private val releaser = Executors.newSingleThreadScheduledExecutor { Thread(it, "speech-release").apply { isDaemon = true } }

    suspend fun transcribeFile(context: Context, path: String): String = transcribeFile(context, File(path))

    suspend fun transcribeFile(context: Context, file: File): String = transcribe(context, file).text

    internal suspend fun transcribe(context: Context, file: File): SpeechTranscript = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        val job = currentCoroutineContext()
        val preferred = SpeechLanguages.read(app).joinToString(",")
        val prompts = SpeechVocabulary.prompts(app)
        val detection = SpeechLanguages.Detection()
        val pcm = FloatArray(window)
        var count = 0
        val text = StringBuilder()
        // End long chunks near a quiet boundary. The remaining samples carry over intact.
        fun emit(n: Int) {
            job.ensureActive()
            val part = decode(app, pcm, n, partial = false, preferred = preferred, prompts = prompts)
            if (part.text.isNotEmpty()) {
                if (text.isNotEmpty()) text.append(' ')
                text.append(part.text)
                detection.add(part.language, n)
            }
            pcm.copyInto(pcm, endIndex = count, startIndex = n)
            count -= n
        }
        SpeechPcm.read(file, checkpoint = { job.ensureActive() }) { sample ->
            pcm[count++] = sample
            if (count == pcm.size) emit(SpeechPcm.quietCut(pcm))
        }
        if (count > 0) emit(count)
        SpeechTranscript(text.toString(), detection.primary())
    }

    /** Open on the caption worker so model staging can overlap the first microphone frames. */
    fun openLive(context: Context): LiveTranscriber? {
        if (!android.os.Build.SUPPORTED_ABIS.contains("arm64-v8a")) return null
        val app = context.applicationContext
        synchronized(this) { loadModel(app); releaseWhenIdle() }
        val preferred = SpeechLanguages.read(app).joinToString(",")
        val prompts = SpeechVocabulary.prompts(app)
        val detection = SpeechLanguages.Detection()
        var lastLanguage: String? = null
        val session = SpeechLiveSession(onCommit = { count -> detection.add(lastLanguage, count) }) { pcm, count, partial ->
            decode(app, pcm, count, partial, preferred, prompts).also { lastLanguage = it.language }.text
        }
        return object : LiveTranscriber by session {
            override val language: String? get() = detection.primary()
        }
    }

    @Synchronized
    private fun decode(context: Context, samples: FloatArray, count: Int, partial: Boolean, preferred: String, prompts: ByteArray): SpeechTranscript {
        if (count == 0 || SpeechPcm.peakIsSilent(samples, count)) return SpeechTranscript("", null)
        loadModel(context)
        try {
            return SpeechLanguages.decoded(checkNotNull(SpeechNative.decode(handle, samples, count, partial, prompts, preferred)))
        } finally { releaseWhenIdle() }
    }

    /** Frees the native model once nothing has decoded for [IDLE_RELEASE_MS]; the next use reloads it. */
    private fun releaseWhenIdle() {
        lastUse = System.nanoTime()
        pendingRelease?.cancel(false)
        pendingRelease = releaser.schedule({
            synchronized(this) {
                if (handle != 0L && System.nanoTime() - lastUse >= TimeUnit.MILLISECONDS.toNanos(IDLE_RELEASE_MS)) {
                    SpeechNative.free(handle)
                    handle = 0L
                }
            }
        }, IDLE_RELEASE_MS, TimeUnit.MILLISECONDS)
    }

    private fun loadModel(context: Context) {
        if (handle == 0L) {
            // Convert link failures into ordinary transcription failures the recorder/worker can handle.
            handle = try {
                SpeechNative.open((staged?.takeIf { it.isFile } ?: verifiedModel(context).also { staged = it }).absolutePath)
            } catch (_: LinkageError) {
                error("On-device speech library unavailable")
            }
            check(handle != 0L) { "On-device speech model unavailable" }
        }
    }

    private fun verifiedModel(context: Context): File {
        // The decoder needs a regular file. Name it by digest to make model upgrades atomic.
        val dir = File(context.noBackupFilesDir, "speech")
        check(dir.isDirectory || dir.mkdirs())
        val target = File(dir, "$sha256.bin")
        if (target.isFile && target.length() == modelSize && target.inputStream().buffered().use(::digest) == sha256) return target
        val temp = File.createTempFile("model-", ".tmp", dir)
        try {
            context.assets.open("speech/$model").use { source -> temp.outputStream().use { source.copyTo(it) } }
            check(temp.length() == modelSize && temp.inputStream().buffered().use(::digest) == sha256) {
                "On-device speech asset failed verification"
            }
            check(temp.renameTo(target)) { "On-device speech asset could not be staged" }
            File(dir, "4baf70dd0d7c4247ba2b81fafd9c01005ac77c2f9ef064e00dcf195d0e2fdd2f.bin").delete()
            return target
        } finally {
            temp.delete()
        }
    }

    private fun digest(input: java.io.InputStream): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val block = ByteArray(64 * 1024)
        while (true) {
            val n = input.read(block)
            if (n < 0) break
            digest.update(block, 0, n)
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}

@Keep
internal object SpeechNative {
    init { System.loadLibrary("lumo_speech") }
    external fun open(path: String): Long
    external fun decode(handle: Long, pcm: FloatArray, count: Int, partial: Boolean, prompt: ByteArray, preferred: String): ByteArray?
    external fun free(handle: Long)
}
