package com.sudhansh6.lumo

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun NotionSpacePicker(onDismiss: () -> Unit, onMessage: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var options by remember { mutableStateOf<NotionSpaceChoices?>(null) }
    var selected by remember { mutableStateOf(emptySet<String>()) }
    var problem by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    var reload by remember { mutableIntStateOf(0) }
    LaunchedEffect(reload) {
        problem = null
        try {
            val result = NotionSyncRunner.spaces(context)
            options = result
            selected = result.selected
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { problem = "Couldn’t load shared Notion pages. Check the connection and try again." }
    }
    val current = options
    AlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        containerColor = LumoPalette.Elevated,
        title = { Text("Choose Notion spaces", style = LumoType.headline, color = LumoPalette.Label) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(LumoSpace.compact)) {
                Text("Choose pages to use as spaces. Their subpages stay nested inside them. Turning a space off keeps its Notes copy.",
                    style = LumoType.footnote, color = LumoPalette.Label2)
                val rows = current?.let { list ->
                    val visible = list.rows.mapTo(hashSetOf()) { it.id }
                    list.rows + (list.selected - visible).map { NotionSpaceChoice(it, "Previously selected page", "No longer shared") }
                }.orEmpty()
                val status = problem ?: when {
                    current == null -> "Loading shared pages…"
                    rows.isEmpty() -> "No pages are shared with this Notion integration. Add it under Connections on the page in Notion."
                    else -> null
                }
                status?.let { Text(it, style = LumoType.subhead, color = LumoPalette.Label2) }
                val parents = current?.rows.orEmpty().associate { it.id to it.parentId }
                if (rows.isNotEmpty()) LazyColumn(Modifier.fillMaxWidth().heightIn(max = 340.dp)) {
                    items(rows, key = { it.id }) { row ->
                        row.parentTitle?.let { Text(it, style = LumoType.caption, color = LumoPalette.Label2) }
                        val included = row.id !in selected && row.id !in NotionSyncEngine.rootSelection(selected + row.id, parents)
                        if (included) LumoComponents.ListRow(row.title, subtitle = "Included in selected space")
                        else SettingSwitch(row.title, row.id in selected) { on ->
                            if (!saving) selected = NotionSyncEngine.rootSelection(if (on) selected + row.id else selected - row.id, parents)
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (current == null && problem != null) LumoComponents.PillButton("Try again", LumoComponents.PillVariant.Quiet, onClick = { reload++ })
            else LumoComponents.PillButton(if (saving) "Saving…" else if (selected.isEmpty()) "Pause sync" else "Sync spaces", LumoComponents.PillVariant.Quiet,
                enabled = current != null && !saving && selected != current.selected, onClick = {
                    val choice = options ?: return@PillButton
                    val requested = selected
                    saving = true
                    problem = null
                    scope.launch {
                        try {
                            if (NotionSyncRunner.chooseSpaces(context, choice, requested)) {
                                if (requested.isNotEmpty()) NotionScheduler.syncNow(context)
                                onMessage(if (requested.isEmpty()) "Notion sync is paused. Your Notes copies are unchanged." else "Syncing the selected Notion spaces.")
                                onDismiss()
                            } else problem = "The Notion connection changed. Close and reopen the picker."
                        } catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { problem = "Couldn’t save the selection. Try again." }
                        finally { saving = false }
                    }
                })
        },
        dismissButton = { LumoComponents.PillButton("Cancel", LumoComponents.PillVariant.Quiet, enabled = !saving, onClick = onDismiss) },
    )
}
