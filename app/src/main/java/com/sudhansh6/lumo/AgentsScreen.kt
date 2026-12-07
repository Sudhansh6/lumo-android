package com.sudhansh6.lumo

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject

private data class AgentsSnapshot(
    val runs: List<JSONObject>,
    val events: List<JSONObject>,
    val proposals: List<JSONObject>,
    val outcomes: List<JSONObject>
)

private data class OutcomeGroup(
    val key: String,
    val title: String,
    val summary: String,
    val at: Long,
    val count: Int,
    val undoId: String?
)

@Composable
fun AgentsScreen(onClose: () -> Unit) {
    val context = LocalContext.current
    var revision by remember { mutableStateOf(0) }
    var logExpanded by remember { mutableStateOf(false) }
    val snapshot by produceState<AgentsSnapshot?>(null, context, revision) {
        while (true) {
            value = withContext(Dispatchers.IO) {
                AgentsSnapshot(
                    OrchestratorStore.runs(context.filesDir, limit = 100),
                    OrchestratorStore.events(context.filesDir, limit = 250),
                    OrchestratorStore.proposals(context.filesDir).filter { it.optString("status") == "pending" },
                    AgentOutcomeStore.recent(context.filesDir)
                )
            }
            delay(1800)
        }
    }
    val runs = snapshot?.runs.orEmpty()
    val events = snapshot?.events.orEmpty()
    val proposals = snapshot?.proposals.orEmpty()
    val running = activeActivityRuns(runs.map { ActivityRunRecord(it.optString("id"), it.optString("skill"), it.optString("status"), it.optLong("at")) })
    val signals = remember(events) { activitySignalGroups(events.map { it.optString("type") }) }
    val outcomes = remember(snapshot?.outcomes) { groupOutcomes(snapshot?.outcomes.orEmpty()) }

    LumoPage("Activity", onBack = onClose) {
        if (proposals.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                SectionLabel("Needs you")
                proposals.forEach { proposal ->
                    ApprovalRow(proposal) { revision++ }
                }
            }
        }

        if (running.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                SectionLabel("In progress")
                running.forEach { run ->
                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(run.title, style = MaterialTheme.typography.titleSmall, color = LumoPalette.Text)
                        Text(run.status, style = MaterialTheme.typography.bodySmall, color = LumoPalette.TextMuted)
                    }
                }
            }
        } else if (snapshot != null && proposals.isEmpty() && outcomes.isEmpty()) {
            Text("Nothing running", style = MaterialTheme.typography.bodyMedium, color = LumoPalette.TextMuted)
        }

        if (outcomes.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                SectionLabel("Done recently")
                outcomes.take(5).forEach { outcome ->
                    OutcomeRow(outcome) {
                        outcome.undoId?.let { AgentOutcomeStore.undo(context.filesDir, it) }
                        revision++
                    }
                }
            }
        }

        if (signals.isNotEmpty()) {
            Surface(color = LumoPalette.InkRaised, shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
                Column {
                    Row(
                        Modifier.fillMaxWidth().clickable(role = Role.Button) { logExpanded = !logExpanded }.padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("System signals", style = MaterialTheme.typography.titleSmall, color = LumoPalette.Text, modifier = Modifier.weight(1f))
                        Text(if (logExpanded) "Hide" else "Show", style = MaterialTheme.typography.bodySmall, color = LumoPalette.Jade)
                    }
                    if (logExpanded) {
                        Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            signals.forEach { (name, count) ->
                                Row(Modifier.fillMaxWidth()) {
                                    Text(name, style = MaterialTheme.typography.bodySmall, color = LumoPalette.TextMuted, modifier = Modifier.weight(1f))
                                    Text(count.toString(), style = MaterialTheme.typography.bodySmall, color = LumoPalette.TextQuiet)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium, color = LumoPalette.Text)
}

@Composable
private fun ApprovalRow(proposal: JSONObject, onChanged: () -> Unit) {
    val context = LocalContext.current
    Surface(color = LumoPalette.Surface, shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(proposal.optString("title", "Action needs approval"), style = MaterialTheme.typography.titleSmall, color = LumoPalette.Text)
            Text(proposal.optString("body"), style = MaterialTheme.typography.bodyMedium, color = LumoPalette.TextMuted)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(onClick = { OrchestratorStore.decide(context.filesDir, proposal.optString("id"), true); onChanged() }) { Text("Approve") }
                OutlinedButton(onClick = { OrchestratorStore.decide(context.filesDir, proposal.optString("id"), false); onChanged() }) { Text("Not now") }
            }
        }
    }
}

@Composable
private fun OutcomeRow(outcome: OutcomeGroup, onUndo: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(outcome.title, style = MaterialTheme.typography.titleSmall, color = LumoPalette.Text, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (outcome.summary.isNotBlank()) Text(outcome.summary, style = MaterialTheme.typography.bodySmall, color = LumoPalette.TextMuted, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(relativeTime(outcome.at), style = MaterialTheme.typography.labelSmall, color = LumoPalette.TextQuiet)
        }
        if (outcome.undoId != null) TextButton(onClick = onUndo) { Text("Undo", color = LumoPalette.Jade) }
    }
}

internal data class ActivityRunRecord(val id: String, val skill: String, val status: String, val at: Long)
internal data class ActivityRun(val title: String, val status: String)
private val activityBudgets = AgentSkillRegistry.skills.associate { it.name to it.budgetMillis }

/** Runs arrive newest first. A terminal row supersedes its older start. */
internal fun activeActivityRuns(rows: List<ActivityRunRecord>, now: Long = System.currentTimeMillis()): List<ActivityRun> =
    rows.filter { it.id.isNotBlank() }.distinctBy { it.id }.mapNotNull { row ->
        if (row.status != "running") return@mapNotNull null
        val budget = activityBudgets[row.skill] ?: return@mapNotNull null
        // A process killed during a run may never write a terminal row.
        if (row.at !in (now - budget - 10_000L)..now) return@mapNotNull null
        when (row.skill) {
            "TranscribeSkill" -> ActivityRun("Transcribing a note", "If speech is found, the transcript goes in the note.")
            "TripPlannerSkill" -> ActivityRun("Checking travel details", "Lumo is looking for bookings or trip dates.")
            "InboxTriageSkill" -> ActivityRun("Sorting a notification", "Lumo is checking whether it needs your attention.")
            "CalendarPrepSkill" -> ActivityRun("Reviewing your calendar", "Lumo is checking which events are coming up.")
            "MemorySkill" -> ActivityRun("Reviewing a note", "Lumo is checking for details worth remembering.")
            "ViewComposer" -> ActivityRun("Updating Home", "Home will refresh when the new view is ready.")
            else -> null
        }
    }

internal fun activitySignalGroups(topics: List<String>): List<Pair<String, Int>> = topics.mapNotNull { topic ->
    when (topic) {
        "battery.changed", "ringer.changed", "connectivity.changed", "apps.changed" -> "Device changes"
        "screen.changed", "screen.on", "screen.off", "time.tick" -> "Screen and clock"
        "calendar.changed", "notification.posted", "notification.removed", "context.web", "note.saved", "note.edited" -> "Source updates"
        else -> null
    }
}.groupingBy { it }.eachCount().entries.sortedBy { it.key }.map { it.key to it.value }

private fun groupOutcomes(rows: List<JSONObject>): List<OutcomeGroup> = rows
    .filterNot { it.optBoolean("undone") }
    .groupBy { it.optString("groupKey").ifBlank { it.optString("id") } }
    .mapNotNull { (key, items) ->
        val latest = items.maxByOrNull { it.optLong("at") } ?: return@mapNotNull null
        val count = items.size
        val title = when {
            key == "notification-triage" -> "Sorted $count ${if (count == 1) "notification" else "notifications"}"
            key.startsWith("transcription:voice") -> "Transcribed $count ${if (count == 1) "voice note" else "voice notes"}"
            key.startsWith("transcription:video") -> "Transcribed $count ${if (count == 1) "video" else "videos"}"
            else -> latest.optString("title", "Completed")
        }
        OutcomeGroup(key, title, latest.optString("summary"), latest.optLong("at"), count, latest.optString("id").takeIf { latest.optBoolean("undoAvailable") })
    }
    .sortedByDescending { it.at }

private fun relativeTime(at: Long): String {
    val elapsed = (System.currentTimeMillis() - at).coerceAtLeast(0L)
    val minutes = elapsed / 60_000L
    return when {
        minutes < 1 -> "Just now"
        minutes < 60 -> "${minutes}m ago"
        minutes < 24 * 60 -> "${minutes / 60}h ago"
        minutes < 7 * 24 * 60 -> "${minutes / (24 * 60)}d ago"
        else -> "A while ago"
    }
}
