package com.sudhansh6.lumo

import android.content.Context
import android.util.AtomicFile
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.time.Instant
import java.util.concurrent.TimeUnit

/** Disk and network boundary. Search and in-place edits read only the in-memory table. */
internal object AnswerRates {
    private const val WORK = "answer-rates"
    private val current = MutableStateFlow<AnswerRateTable?>(null)
    val table = current.asStateFlow()
    private val http by lazy { OkHttpClient.Builder().callTimeout(20, TimeUnit.SECONDS).build() }
    private fun cache(context: Context) = AtomicFile(File(context.filesDir, "answer-rates.json"))

    /** Search arrival, off the main thread. WorkManager owns daily scheduling, connectivity and backoff. */
    fun prepare(context: Context) {
        if (current.value == null) load(context)
        val connected = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
        val work = WorkManager.getInstance(context)
        work.enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<AnswerRatesWorker>(1, TimeUnit.DAYS).setConstraints(connected).build())
        if (current.value?.fetchedAt?.plusSeconds(86_400)?.isAfter(Instant.now()) != true) {
            work.enqueueUniqueWork("$WORK-first", ExistingWorkPolicy.KEEP,
                OneTimeWorkRequestBuilder<AnswerRatesWorker>().setConstraints(connected).build())
        }
    }

    private fun load(context: Context) {
        val file = cache(context)
        if (!file.baseFile.exists()) return
        try { current.value = file.openRead().bufferedReader().use { AnswerCurrency.readCache(it.readText()) } }
        catch (failure: Exception) { LumoLog.record(LogEvent.ANSWER_RATES_FAILED, failure = failure) }
    }

    @Synchronized fun refresh(context: Context) {
        if (current.value == null) load(context)
        if (current.value?.fetchedAt?.plusSeconds(86_400)?.isAfter(Instant.now()) == true) return
        val body = http.newCall(Request.Builder().url(AnswerCurrency.URL).build()).execute().use { response ->
            if (!response.isSuccessful) throw IOException("Rates unavailable")
            response.body?.string() ?: throw IOException("Missing rates")
        }
        val fetchedAt = Instant.now()
        val next = AnswerCurrency.parse(body, fetchedAt)
        val file = cache(context)
        val stream = file.startWrite()
        try {
            stream.write(AnswerCurrency.cache(body, fetchedAt).toByteArray(Charsets.UTF_8))
            file.finishWrite(stream)
        } catch (failure: Exception) { file.failWrite(stream); throw failure }
        current.value = next
    }
}

class AnswerRatesWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        try { AnswerRates.refresh(applicationContext); Result.success() }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) {
            LumoLog.record(LogEvent.ANSWER_RATES_FAILED, failure = failure)
            if (runAttemptCount < 2) Result.retry() else Result.failure()
        }
    }
}
