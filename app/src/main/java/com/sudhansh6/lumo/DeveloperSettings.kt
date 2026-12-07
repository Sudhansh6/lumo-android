package com.sudhansh6.lumo

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * SET-1: Settings › Developer. What Lumo's model calls used, counted on this phone from each response's own
 * usage report (today, 7 and 30 days, per model, the last calls), next to which keys are set. The keys
 * themselves are edited in the AI provider tabs.
 */
@Composable
internal fun DeveloperSettingsSection(modelKeySet: Boolean, decisionsKeySet: Boolean) {
    val context = LocalContext.current
    LaunchedEffect(Unit) { withContext(Dispatchers.IO) { TokenUsage.load(context) } }
    val ledger by TokenUsage.ledger.collectAsState()
    val today = remember(ledger) { LocalDate.now() }
    var showRecent by remember { mutableStateOf(false) }
    var confirmReset by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxWidth().padding(vertical = 14.dp)) {
        Text("Developer", Modifier.padding(start = 16.dp, bottom = LumoSpace.headerToGroup), style = LumoType.sectionHeader, color = LumoPalette.Label3)
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(LumoRadii.insetGroup)).background(LumoPalette.Group)) {
            DevRow("API keys", "Model ${if (modelKeySet) "set" else "not set"} · Decisions ${if (decisionsKeySet) "set" else "not set"}")
            DevDivider()
            DevRow("Today", UsageText.summary(ledger.total(today, 1)))
            DevDivider()
            DevRow("Last 7 days", UsageText.summary(ledger.total(today, 7)))
            DevDivider()
            DevRow("Last 30 days", UsageText.summary(ledger.total(today, UsageLedger.KEEP_DAYS)))
            ledger.byModel(today, 7).forEach { (model, week) ->
                DevDivider()
                val todayCalls = ledger.byModel(today, 1).firstOrNull { it.first == model }?.second?.requests ?: 0
                DevRow(
                    model,
                    "${UsageText.calls(week.requests)} · ${UsageText.tokens(week.tokens)} tokens",
                    detail = buildList {
                        add("7 days · ${UsageText.tokens(week.promptTokens)} in · ${UsageText.tokens(week.completionTokens)} out")
                        if (week.failures > 0) add("${week.failures} failed")
                        add("today ${UsageText.calls(todayCalls)}")
                    }.joinToString(" · ")
                )
            }
            DevDivider()
            DevRow("Recent calls", if (ledger.recent.isEmpty()) "None yet" else if (showRecent) "Hide" else "Show",
                onClick = if (ledger.recent.isEmpty()) null else ({ showRecent = !showRecent }))
            if (showRecent) ledger.recent.forEach { call ->
                DevDivider()
                DevRow(
                    "${clock(call.atMillis)}  ${call.operation}",
                    UsageText.call(call),
                    detail = call.model,
                    valueColor = if (call.ok) null else LumoPalette.Danger
                )
            }
            DevDivider()
            DevRow("Reset usage", if (confirmReset) "Tap again to reset" else "Reset", valueColor = LumoPalette.Danger, onClick = {
                if (confirmReset) { TokenUsage.reset(); confirmReset = false; showRecent = false } else confirmReset = true
            })
        }
        Text(
            "Counted on this phone from each response's usage report; prompts, replies and keys are never kept. Embeddings don't report tokens. Lumo's cap is its own daily guardrail, not your provider's quota.",
            Modifier.padding(horizontal = 16.dp, vertical = LumoSpace.small), style = LumoType.footnote, color = LumoPalette.Label3
        )
    }
}

private val clockFormat = DateTimeFormatter.ofPattern("d MMM HH:mm")

private fun clock(millis: Long): String = clockFormat.format(Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()))

@Composable
private fun DevRow(label: String, value: String, detail: String? = null, valueColor: Color? = null, onClick: (() -> Unit)? = null) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = LumoSpace.rowHeight)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(label, style = LumoType.body, color = LumoPalette.Label, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (detail != null) Text(detail, style = LumoType.footnote, color = LumoPalette.Label3, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Text(
            value,
            Modifier.weight(1f, fill = false),
            style = LumoType.subhead,
            color = valueColor ?: if (onClick != null) LumoPalette.Tint else LumoPalette.Label2,
            maxLines = 2
        )
    }
}

@Composable
private fun DevDivider() {
    Box(Modifier.padding(start = 16.dp).fillMaxWidth().height(LumoSpace.hairline).background(LumoPalette.Separator))
}
