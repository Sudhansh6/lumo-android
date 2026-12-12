package com.sudhansh6.lumo

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.sudhansh6.lumo.SourceProfileProbe.Lifecycle as PracticeAction
import com.sudhansh6.lumo.SourceProfileProbe.LinkView as PracticeStatus

/** An explicitly labeled test source; it cannot add a URL or access other connections. */
@Composable
internal fun PracticeSourceGroup(adding: Boolean, onMessage: (String) -> Unit) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf<PracticeStatus?>(null) }
    var loaded by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var confirmUnlink by remember { mutableStateOf(false) }
    suspend fun refresh() {
        status = withContext(Dispatchers.IO) { SourceProfileProbe.linkView(context) }
        loaded = !context.phoneLocked()
    }
    fun run(action: PracticeAction) {
        if (busy || context.phoneLocked()) return
        busy = true
        scope.launch {
            try {
                onMessage(SourceProfileProbe.lifecycle(context, action))
                refresh()
            } finally { busy = false }
        }
    }
    LaunchedEffect(owner) { owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { refresh() } }
    LaunchedEffect(Unit) {
        LumoBus.events.collect { if (it.type == SourceProfileProbe.LIFECYCLE_UPDATED) refresh() }
    }
    val shown = status
    if (!loaded || adding == (shown != null)) return
    if (shown == null) {
        LumoComponents.InsetGroup {
            LumoComponents.ListRow(PracticeAction.LINK.label, subtitle = "Test an isolated browser with invented records. No account required.",
                enabled = !busy, onClick = { run(PracticeAction.LINK) })
        }
    } else {
        val actions = when (shown) {
            PracticeStatus.LINKED -> listOf(PracticeAction.REVIEW)
            PracticeStatus.REVIEW -> listOf(PracticeAction.APPLY, PracticeAction.UNDO)
            PracticeStatus.APPLIED -> listOf(PracticeAction.REFRESH, PracticeAction.UNDO)
            PracticeStatus.CLEANUP -> emptyList()
        }
        LumoComponents.InsetGroup {
            val subtitle = when (shown) {
                PracticeStatus.LINKED -> "Isolated browser linked. No reader applied."
                PracticeStatus.REVIEW -> "Review: 3 records found and 4 new ones verified. Apply enables the read-only reader for this practice site."
                PracticeStatus.APPLIED -> "Reader applied to this practice site only."
                PracticeStatus.CLEANUP -> "Check interrupted. Unlink to clear this practice site’s storage."
            }
            LumoComponents.ListRow("Practice site", subtitle = subtitle)
            (actions + PracticeAction.UNLINK).forEach { action ->
                LumoComponents.ListRow(action.label, divider = true, enabled = !busy,
                    onClick = if (action == PracticeAction.UNLINK) ({ confirmUnlink = true }) else ({ run(action) }))
            }
        }
    }
    if (confirmUnlink) AlertDialog(
        onDismissRequest = { confirmUnlink = false },
        title = { Text("Unlink practice site?") },
        text = { Text("This removes only the practice reader and its isolated test browser storage.") },
        confirmButton = { TextButton(onClick = { confirmUnlink = false; run(PracticeAction.UNLINK) }) { Text("Unlink") } },
        dismissButton = { TextButton(onClick = { confirmUnlink = false }) { Text("Cancel") } },
    )
}
