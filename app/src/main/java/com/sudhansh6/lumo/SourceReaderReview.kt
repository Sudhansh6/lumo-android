package com.sudhansh6.lumo

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Just another client of the same Mind reader and its existing config Preview/Apply/Undo. */
@Composable
internal fun SourceReaderReview(source: WebSource, onClose: () -> Unit) {
    val app = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val store = remember(app) { UiConfigStore.shared(app.filesDir) }
    var expected by remember(source.id, source.addedAt) { mutableStateOf<WebSource?>(null) }
    var edit by remember(source.id, source.addedAt) { mutableStateOf<AskEdit?>(null) }
    var message by remember(source.id, source.addedAt) { mutableStateOf("Lumo is checking how to read this page…") }
    var working by remember(source.id, source.addedAt) { mutableStateOf(false) }
    LaunchedEffect(app, source.id, source.addedAt) {
        val (proposal, preview) = withContext(Dispatchers.IO) {
            val base = store.load()
            val proposal = MindReaderAuthor.reviewSource(app, source, base)
            proposal to AskInterface.preview(proposal.reply, base)
        }
        expected = proposal.source
        edit = preview.second?.let { AskInterface.gate(it) }
        message = if (edit?.state == AskEditState.UNAVAILABLE) "Reader changes aren’t allowed in your current settings."
            else preview.first.text
    }

    AlertDialog(
        onDismissRequest = { if (!working) onClose() }, title = { Text("Review reader") },
        text = { Text(message) },
        confirmButton = {
            val current = edit
            when (current?.state) {
                AskEditState.PROPOSED -> LumoComponents.PillButton("Apply", LumoComponents.PillVariant.Primary,
                    enabled = !working, onClick = {
                        working = true
                        scope.launch {
                            val result = AskInterface.commit(current, store, locked = { app.phoneLocked() },
                                readerGuard = { before, after -> MindReaderAuthor.reviewedChange(app, before, after, expected) })
                            edit = result
                            message = if (result.state == AskEditState.APPLIED) {
                                ConnectorScheduler.syncNow(app, source.id)
                                "Reader saved. Lumo is checking the website with it."
                            } else if (result.state == AskEditState.PROPOSED) "Unlock the phone and try Apply again."
                            else "The source or its settings changed. Nothing was applied."
                            working = false
                        }
                    })
                AskEditState.APPLIED -> LumoComponents.PillButton("Done", LumoComponents.PillVariant.Primary,
                    enabled = !working, onClick = onClose)
                else -> LumoComponents.PillButton("Close", LumoComponents.PillVariant.Quiet,
                    enabled = !working, onClick = onClose)
            }
        },
        dismissButton = {
            val current = edit
            if (current?.state == AskEditState.APPLIED) LumoComponents.PillButton("Undo", LumoComponents.PillVariant.Quiet,
                enabled = !working, onClick = {
                    working = true
                    scope.launch {
                        val result = AskInterface.undo(current, store, locked = { app.phoneLocked() || FocusRuntime.active.value != null })
                        edit = result
                        message = if (result.state == AskEditState.UNDONE) "Reader change undone."
                            else "The reader couldn’t be undone from this review."
                        working = false
                    }
                })
            else if (current?.state == AskEditState.PROPOSED)
                LumoComponents.PillButton("Cancel", LumoComponents.PillVariant.Quiet, enabled = !working, onClick = onClose)
        },
    )
}
