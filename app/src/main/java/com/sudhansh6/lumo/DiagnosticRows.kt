package com.sudhansh6.lumo

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val diagnosticClock = DateTimeFormatter.ofPattern("d MMM HH:mm:ss")
private fun diagnosticTime(ms: Long) = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).format(diagnosticClock)

@Composable
internal fun DiagnosticRows() {
    val history by LumoLog.diagnostics.view.collectAsStateWithLifecycle(initialValue = null)
    val errors = history?.rows.orEmpty()
    var showErrors by remember { mutableStateOf(false) }
    var showDevice by remember { mutableStateOf(false) }
    SettingsSection("Lumo errors") {
        SettingActionRow("Last hour", history?.rows?.size?.toString() ?: "—", onClick = { showErrors = true })
        SettingsFootnote(if (history?.durable == false) "Saved history is unavailable. Only unsaved errors from this process are shown."
            else "Up to ${DiagnosticHistory.LIMIT} recent Lumo errors, saved on this device across app restarts.")
    }
    SettingsSection("Android log") {
        SettingActionRow("Device log snapshot", "View", onClick = { showDevice = true })
    }
    if (showErrors) DiagnosticDialog("Errors in the last hour", errors,
        when {
            history == null -> "Reading saved errors…"
            history?.durable == false -> "Saved history is unavailable. Only unsaved errors from this process are shown."
            errors.isEmpty() -> "No Lumo errors recorded in the last hour."
            else -> null
        },
        onDismiss = { showErrors = false })
    if (showDevice) DeviceLogDialog { showDevice = false }
}

/** A separate, explicitly requested snapshot. Never put raw logcat lines, labels or identifiers in UI state. */
@Composable
private fun DeviceLogDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var revision by remember { mutableIntStateOf(0) }
    val view by produceState<DeviceLogView?>(null, context, lifecycle, revision) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            value = null
            value = runInterruptible(Dispatchers.IO) {
                DeviceLogView.from(SystemLog.read(context), System.currentTimeMillis(), ZoneId.systemDefault())
            }
        }
    }
    val snapshot = view
    DiagnosticDialog("Device log snapshot", snapshot?.rows.orEmpty(), when {
        snapshot == null -> "Reading Android’s log…"
        !snapshot.readable -> "System log access is not granted."
        !snapshot.available -> "Could not read Android’s log."
        else -> "At ${diagnosticTime(snapshot.at)}: ${snapshot.problemCount} crashes or freezes today; ${snapshot.errorCount} recent errors in the last hour. Android’s buffer may be incomplete."
    }, onDismiss, onRefresh = { revision++ })
}

@Composable
private fun DiagnosticDialog(title: String, rows: List<DiagnosticEntry>, note: String?, onDismiss: () -> Unit, onRefresh: (() -> Unit)? = null) {
    AlertDialog(onDismissRequest = onDismiss,
        title = { Text(title, style = LumoType.title2, color = LumoPalette.Label) },
        text = {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(LumoSpace.compact)) {
                if (note != null) item { Text(note, style = LumoType.footnote, color = LumoPalette.Label2) }
                items(rows) { entry ->
                    Column {
                        Text("${diagnosticTime(entry.at)} · ${entry.component}", style = LumoType.footnote, color = LumoPalette.Label)
                        Text(entry.reason, style = LumoType.subhead, color = LumoPalette.Label2)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done", color = LumoPalette.Tint) } },
        dismissButton = if (onRefresh == null) null else ({ TextButton(onClick = onRefresh) { Text("Refresh", color = LumoPalette.Tint) } }))
}
