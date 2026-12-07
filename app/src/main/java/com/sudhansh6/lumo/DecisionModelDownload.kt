package com.sudhansh6.lumo

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/** Explicit, pinned download. App launch and notification arrival never fetch an artifact. */
internal object DecisionModelDownload {
    const val NAME = "EmbeddingGemma 2 · text"
    const val DISPLAY_SIZE = "165 MB"
    const val BYTES = 164_626_432L
    const val SHA256 = "2d079ee2f6f066b1f368e8d7c819f55214eaef1d0513b312321901f30ab286fb"
    private const val REVISION = "9be6e8b90982095dc05c2bd162e4b954ee4dbac7"
    internal const val URL_STRING = "https://huggingface.co/litert-community/embeddinggemma-2-text-270m-litert-lm/resolve/$REVISION/embeddinggemma-2-text-270m.litertlm"
    internal const val WORK = "notification-decision-model-download"
    private val changes = MutableStateFlow(0L)
    val revision = changes.asStateFlow()

    fun artifact(context: Context) = File(context.noBackupFilesDir, "decision-models/embeddinggemma2-text-$REVISION.litertlm")
    fun isInstalled(context: Context) = artifact(context).let { it.isFile && it.length() == BYTES }
    internal fun installed() { changes.value += 1 }

    fun enqueue(context: Context) {
        val constraints = Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED).build()
        val request = OneTimeWorkRequestBuilder<DecisionModelWorker>().setConstraints(constraints).build()
        WorkManager.getInstance(context).enqueueUniqueWork(WORK, ExistingWorkPolicy.KEEP, request)
    }

    fun verifiedCopy(source: InputStream, target: OutputStream, size: Long, expected: String, check: () -> Unit) {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        var copied = 0L
        while (true) {
            check()
            val count = source.read(buffer)
            if (count < 0) break
            copied += count
            require(copied <= size)
            digest.update(buffer, 0, count)
            target.write(buffer, 0, count)
        }
        check()
        require(copied == size && digest.digest().joinToString("") { "%02x".format(it) } == expected)
    }

    fun trustedDownloadUrl(url: URL) = url.protocol == "https" && url.userInfo == null && url.port in listOf(-1, 443) &&
        (url.host == "huggingface.co" || url.host.endsWith(".hf.co"))
}

class DecisionModelWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        if (DecisionModelDownload.isInstalled(applicationContext)) return@withContext Result.success()
        val connectivity = applicationContext.getSystemService(ConnectivityManager::class.java) ?: return@withContext Result.failure()
        val network = connectivity.activeNetwork ?: return@withContext Result.retry()
        fun onWifi(): Boolean = connectivity.activeNetwork == network && connectivity.getNetworkCapabilities(network)?.let {
            it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) && !it.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
                it.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        } == true
        if (!onWifi()) return@withContext Result.retry()
        val target = DecisionModelDownload.artifact(applicationContext)
        target.parentFile?.mkdirs()
        val partial = File(target.parentFile, "${target.name}.partial")
        val job = coroutineContext
        var url = URL(DecisionModelDownload.URL_STRING)
        try {
            repeat(5) {
                job.ensureActive()
                if (!onWifi()) return@withContext Result.retry()
                require(DecisionModelDownload.trustedDownloadUrl(url))
                val conn = network.openConnection(url) as HttpURLConnection
                conn.instanceFollowRedirects = false
                conn.connectTimeout = 10_000
                conn.readTimeout = 15_000
                try {
                    when (val status = conn.responseCode) {
                        in 300..399 -> url = URL(url, requireNotNull(conn.getHeaderField("Location")))
                        200 -> {
                            val announced = conn.getHeaderField("Content-Length")?.toLongOrNull()
                            require(announced == null || announced == DecisionModelDownload.BYTES)
                            conn.inputStream.use { input -> partial.outputStream().use { output ->
                                DecisionModelDownload.verifiedCopy(input, output, DecisionModelDownload.BYTES, DecisionModelDownload.SHA256) {
                                    job.ensureActive()
                                    if (!onWifi()) throw WifiLost()
                                }
                                output.fd.sync()
                            } }
                            Files.move(partial.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                            DecisionModelDownload.installed()
                            return@withContext Result.success()
                        }
                        in 500..599 -> return@withContext Result.retry()
                        else -> return@withContext Result.failure()
                    }
                } finally { conn.disconnect() }
            }
            Result.failure()
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: java.io.IOException) { Result.retry() }
        catch (_: Exception) { Result.failure() }
        finally { partial.delete() }
    }

    private class WifiLost : java.io.IOException()
}
