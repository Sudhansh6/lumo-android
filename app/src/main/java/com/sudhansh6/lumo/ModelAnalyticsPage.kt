package com.sudhansh6.lumo

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.text.NumberFormat
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private enum class Breakdown(val title: String) { FEATURE("Feature"), ORIGIN("Trigger"), PROVIDER("Provider"), MODEL("Model") }
private fun number(value: Long): String = NumberFormat.getIntegerInstance().format(value)
private val clock = DateTimeFormatter.ofPattern("d MMM, HH:mm:ss")
private fun timeOf(at: Long) = clock.format(Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()))
private fun duration(ms: Long) = if (ms < 1_000) "$ms ms" else "${NumberFormat.getNumberInstance().apply { maximumFractionDigits = 1 }.format(ms / 1000.0)} s"
private fun CallSummary.failureLabel(): String =
    failureRate?.let {
        val rate = NumberFormat.getPercentInstance().apply { maximumFractionDigits = 1 }.format(it)
        "${number(failures.toLong())} of ${number(knownOutcomes.toLong())} failed ($rate)"
    } ?: "No completed or failed calls"

private fun ReportedCount.line(n: Int): String = amount?.let {
    number(it) + if (reports < n) " · $reports of $n calls" else ""
} ?: "Not reported"

@Composable
internal fun ModelAnalyticsPage() {
    val view by ModelAnalytics.book.state.collectAsStateWithLifecycle()
    var details by rememberSaveable { mutableStateOf(false) }
    var dimension by rememberSaveable { mutableStateOf(Breakdown.FEATURE) }
    val running = remember(view.calls) { view.calls.filter { it.outcome == CallOutcome.RUNNING } }
    val totals = remember(view.calls) { CallSummary(view.calls) }
    val home by BrainRunner.state.collectAsStateWithLifecycle()
    if (home.phase.running && running.none { it.tag.feature == UsageFeature.HOME }) {
        SettingsFootnote("Home is refreshing on this phone. No Home provider call is running.")
    }
    if (view.storageIssue) SettingsFootnote("Saved history is unavailable or may be incomplete.", LumoPalette.Label2)
    if (running.isNotEmpty()) SettingsSection("Running now") {
        running.forEachIndexed { i, call ->
            LumoComponents.ListRow(call.tag.feature.label, subtitle = "${call.provider.label} · ${call.model} · ${call.tag.origin.label} · Started ${timeOf(call.at)}", divider = i < running.lastIndex)
        }
    }
    if (totals.count == 0) {
        SettingsFootnote(if (view.loaded) "No finished calls recorded yet." else "Reading usage history…")
    } else {
        SettingsSection("Cloud call outcomes") {
            LumoComponents.ListRow("Failure rate", subtitle = totals.failureLabel(), divider = true)
            SettingActionRow("Completed", number(totals.completed.toLong()))
            SettingDivider(); SettingActionRow("Stopped", number(totals.stopped.toLong()))
            SettingDivider(); SettingActionRow("Interrupted by restart", number(totals.interrupted.toLong()))
            SettingDivider(); SettingActionRow("Average measured duration", totals.meanMs?.let(::duration) ?: "Not recorded")
        }
        SettingsFootnote("The failure rate uses only completed and failed calls. It excludes stopped and interrupted calls, and does not tell you whether Lumo finished the task.", LumoPalette.Label2)
        val groups = remember(totals, dimension) {
            totals.finished.groupBy { when (dimension) {
                Breakdown.FEATURE -> it.tag.feature.label
                Breakdown.ORIGIN -> it.tag.origin.label
                Breakdown.PROVIDER -> it.provider.label
                Breakdown.MODEL -> "${it.provider.label} · ${it.model}"
            } }.entries.sortedWith(compareByDescending<Map.Entry<String, List<ModelCall>>> { it.value.size }.thenBy { it.key })
        }
        SettingsSection("Breakdown") {
            SettingMenuRow("Group by", dimension.title, Breakdown.entries.toList(), Breakdown::title) { dimension = it }
            groups.forEach { (name, rows) ->
                val g = CallSummary(rows)
                SettingDivider()
                LumoComponents.ListRow(name, subtitle = buildList {
                    add(g.failureLabel())
                    if (g.stopped != 0) add("${g.stopped} stopped")
                    if (g.interrupted != 0) add("${g.interrupted} interrupted")
                    g.meanMs?.let { add("${duration(it)} avg") }
                }.joinToString(" · "))
            }
        }
        SettingsSection("Reported usage") {
            SettingActionRow("Input", totals.count(AiUsage::promptTokens).line(totals.count))
            SettingDivider(); SettingActionRow("Output", totals.count(AiUsage::outputTokens).line(totals.count))
            SettingDivider(); SettingActionRow("Reasoning", totals.count(AiUsage::thoughtTokens).line(totals.count))
            SettingDivider(); SettingActionRow("Total", totals.count(AiUsage::totalTokens).line(totals.count))
        }
        SettingsSection("Recent activity") {
            SettingActionRow("Last calls", if (details) "Hide" else "Show", onClick = { details = !details })
            if (details) totals.finished.take(12).forEach { call ->
                SettingDivider()
                LumoComponents.ListRow("${call.tag.feature.label} · ${call.outcome.label}", subtitle = buildList {
                    add(timeOf(call.at)); add(call.tag.origin.label); add("${call.provider.label} · ${call.model}")
                    call.ms?.let { add(duration(it)) }; add("Input: ${call.usage.promptTokens ?: "not reported"}"); add("output: ${call.usage.outputTokens ?: "not reported"}")
                }.joinToString(" · "))
            }
        }
    }
    SettingsFootnote("Up to ${CallBook.LIMIT} recent finished cloud calls on this phone, including retries. Token totals include only provider reports; missing counts are not zero. Live counts observed responses, timed from acknowledgement or first output. Local processing, voice transcription and model discovery aren’t counted.", LumoPalette.Label2)
}
