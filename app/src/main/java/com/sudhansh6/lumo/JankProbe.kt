package com.sudhansh6.lumo

import android.app.Activity
import android.os.Handler
import android.os.HandlerThread
import android.view.FrameMetrics
import androidx.compose.runtime.Composable
import androidx.compose.runtime.NonRestartableComposable
import androidx.compose.runtime.SideEffect

/**
 * Debug-only jank probe. `dumpsys gfxinfo framestats` keeps only ~2 frames on the S9's Android 10
 * build and Layout Inspector isn't available, so this logs, once a second while frames are drawn:
 * the frame count, janky frames (> 16.67 ms total, gfxinfo's rule), median/p90 per FrameMetrics
 * phase, and how often each shell composable recomposed. Read it with `adb logcat -s LumoJank`.
 * Release builds never attach it (BuildConfig.DEBUG gates both entry points).
 */
internal object JankProbe {
    private const val TAG = "LumoJank"
    private const val FRAME_NS = 16_666_667L
    private val phases = listOf(
        "input" to FrameMetrics.INPUT_HANDLING_DURATION,
        "anim" to FrameMetrics.ANIMATION_DURATION,
        "layout" to FrameMetrics.LAYOUT_MEASURE_DURATION,
        "draw" to FrameMetrics.DRAW_DURATION,
        "sync" to FrameMetrics.SYNC_DURATION,
        "issue" to FrameMetrics.COMMAND_ISSUE_DURATION,
        "swap" to FrameMetrics.SWAP_BUFFERS_DURATION,
        "delay" to FrameMetrics.UNKNOWN_DELAY_DURATION,
        "total" to FrameMetrics.TOTAL_DURATION
    )
    private val lock = Any()
    private val frames = ArrayList<LongArray>()
    private val recompositions = HashMap<String, Int>()
    private var handler: Handler? = null

    fun recomposed(tag: String) {
        synchronized(lock) { recompositions[tag] = (recompositions[tag] ?: 0) + 1 }
    }

    fun attach(activity: Activity) {
        if (!BuildConfig.DEBUG) return
        val h = handler ?: Handler(HandlerThread(TAG).apply { start() }.looper).also { started ->
            handler = started
            started.postDelayed(object : Runnable {
                override fun run() { flush(); started.postDelayed(this, 1_000L) }
            }, 1_000L)
        }
        activity.window.addOnFrameMetricsAvailableListener({ _, metrics, _ ->
            if (metrics.getMetric(FrameMetrics.FIRST_DRAW_FRAME) == 1L) return@addOnFrameMetricsAvailableListener
            val row = LongArray(phases.size) { metrics.getMetric(phases[it].second) }
            synchronized(lock) { frames += row }
        }, h)
    }

    private fun flush() {
        val (rows, counts) = synchronized(lock) {
            val r = frames.toList().also { frames.clear() }
            val c = recompositions.toMap().also { recompositions.clear() }
            r to c
        }
        if (rows.isEmpty()) return
        val total = phases.lastIndex
        val janky = rows.count { it[total] > FRAME_NS }
        val breakdown = phases.indices.joinToString(" ") { i ->
            val sorted = rows.map { it[i] }.sorted()
            "${phases[i].first}=${ms(sorted[sorted.size / 2])}/${ms(sorted[(sorted.size * 9) / 10])}"
        }
        val recompose = counts.entries.sortedByDescending { it.value }.joinToString(",") { "${it.key}:${it.value}" }
        // Never logged: the per-phase breakdown stays in memory for a debugger.
        lastSummary = "frames=${rows.size} janky=$janky med/p90ms $breakdown recompose=[$recompose]"
    }

    /** Latest window's summary, readable from a debugger; never logged. */
    @Volatile var lastSummary: String = ""
        private set

    private fun ms(ns: Long) = "%.1f".format(ns / 1_000_000.0)
}

/** Counts every composition of the calling scope (non-restartable, so it is never skipped). Debug only. */
@Composable
@NonRestartableComposable
internal fun CountRecompositions(tag: String) {
    if (BuildConfig.DEBUG) SideEffect { JankProbe.recomposed(tag) }
}
