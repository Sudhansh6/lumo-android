package com.sudhansh6.lumo

import android.content.Context
import android.os.Debug
import android.os.SystemClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.roundToLong

/** Local-only diagnostic invoked by a debug SearchScreen query; never sends data over the network. */
data class UseBenchmarkResult(
    val coldLoadMs: Long,
    val queryMs: List<Long>,
    val heapDeltaBytes: Long,
    val nativeHeapDeltaBytes: Long,
    val pssDeltaBytes: Long,
    val semanticQuery: String,
    val topId: String?,
    val topScore: Float?,
    val expectedTopId: String,
    val semanticPass: Boolean
) {
    fun display(): String = buildString {
        append("USE cold load ${coldLoadMs} ms · query ${queryMs.joinToString("/")} ms · ")
        append("RAM Δ heap ${mib(heapDeltaBytes)} MB / native ${mib(nativeHeapDeltaBytes)} MB / PSS ${mib(pssDeltaBytes)} MB · ")
        append("semantic ${if (semanticPass) "PASS" else "FAIL"}: ${topId ?: "no match"} (${topScore?.let { "%.3f".format(java.util.Locale.US, it) } ?: "n/a"})")
    }

    fun toJson(): JSONObject = JSONObject()
        .put("coldLoadMs", coldLoadMs)
        .put("queryMs", JSONArray(queryMs))
        .put("heapDeltaBytes", heapDeltaBytes)
        .put("nativeHeapDeltaBytes", nativeHeapDeltaBytes)
        .put("pssDeltaBytes", pssDeltaBytes)
        .put("semanticQuery", semanticQuery)
        .put("topId", topId)
        .put("topScore", topScore)
        .put("expectedTopId", expectedTopId)
        .put("semanticPass", semanticPass)

    private fun mib(bytes: Long): String = "%.1f".format(java.util.Locale.US, bytes / (1024.0 * 1024.0))
}

object UseEmbedderBenchmark {
    private const val EXPECTED_ID = "note:smoke-seed-keys"
    private const val SEMANTIC_QUERY = "Where did I leave my house keys?"
    private val querySamples = listOf(
        "What should I finish today?",
        "Where did I leave my house keys?",
        "How can I repair my bicycle?",
        "When do I review the monthly budget?",
        "Find the note about the entryway."
    )

    suspend fun run(context: Context): UseBenchmarkResult = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        val candidates = NoteStore.all(app).filter { it.id.startsWith("smoke-seed-") && it.text.isNotBlank() }
        require(candidates.size >= 3) { "Seed at least three smoke-seed notes before benchmarking." }
        System.gc()
        val before = memorySnapshot()
        val loadStart = SystemClock.elapsedRealtimeNanos()
        val embedder = OnDeviceEmbedder(app)
        val coldLoadMs = elapsedMs(loadStart)
        val afterLoad = memorySnapshot()
        try {
            val candidateIds = candidates.mapTo(LinkedHashSet()) { "note:${it.id}" }
            candidates.forEach { block ->
                SearchIndex.upsert(app, block)
                SearchIndex.saveVector(app, "note:${block.id}", embedder.embed("${block.text}\n${block.searchableText}"))
            }
            val timings = ArrayList<Long>(querySamples.size)
            var semanticVector = FloatArray(0)
            querySamples.forEach { query ->
                val started = SystemClock.elapsedRealtimeNanos()
                val vector = embedder.embed(query)
                timings += elapsedMs(started)
                if (query == SEMANTIC_QUERY) semanticVector = vector
            }
            val top = SearchIndex.semanticSearch(app, semanticVector, limit = candidates.size, onlyIds = candidateIds).firstOrNull()
            UseBenchmarkResult(
                coldLoadMs = coldLoadMs,
                queryMs = timings,
                heapDeltaBytes = afterLoad.heapBytes - before.heapBytes,
                nativeHeapDeltaBytes = afterLoad.nativeBytes - before.nativeBytes,
                pssDeltaBytes = afterLoad.pssBytes - before.pssBytes,
                semanticQuery = SEMANTIC_QUERY,
                topId = top?.id,
                topScore = top?.semanticScore,
                expectedTopId = EXPECTED_ID,
                semanticPass = top?.id == EXPECTED_ID
            ).also { result ->
                val destination = File(app.filesDir, "context/use-benchmark.json")
                destination.parentFile?.mkdirs()
                destination.writeText(result.toJson().toString())
            }
        } finally {
            embedder.close()
        }
    }

    private data class MemorySnapshot(val heapBytes: Long, val nativeBytes: Long, val pssBytes: Long)

    private fun memorySnapshot(): MemorySnapshot {
        val runtime = Runtime.getRuntime()
        return MemorySnapshot(
            heapBytes = runtime.totalMemory() - runtime.freeMemory(),
            nativeBytes = Debug.getNativeHeapAllocatedSize(),
            pssBytes = Debug.getPss().toLong() * 1024L
        )
    }

    private fun elapsedMs(startNanos: Long): Long = ((SystemClock.elapsedRealtimeNanos() - startNanos) / 1_000_000.0).roundToLong()
}
