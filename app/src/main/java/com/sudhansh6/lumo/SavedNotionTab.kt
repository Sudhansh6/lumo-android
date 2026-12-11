package com.sudhansh6.lumo

import android.content.Context
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private class LocalMarkdown : ActivityResultContracts.OpenDocument() {
    override fun createIntent(context: Context, input: Array<String>): Intent =
        super.createIntent(context, input).putExtra(Intent.EXTRA_LOCAL_ONLY, true)
}

/** Only composed while the tab is actually selected. Loading never reveals the page in a status check. */
@Composable
internal fun SavedNotionTab() {
    val generation by SavedNotionStore.generation.collectAsState()
    key(generation) { SavedNotionPanel(generation) }
}

@Composable
private fun SavedNotionPanel(generation: Long) {
    val host = LocalContext.current
    val context = host.applicationContext
    val scope = rememberCoroutineScope()
    var state by remember { mutableStateOf<WorkState?>(null) }
    var linked by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var title by remember { mutableStateOf("") }
    var submittedTitle by remember { mutableStateOf<String?>(null) }
    var reading by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        val (connection, saved) = withContext(Dispatchers.IO) {
            synchronized(NotionStore) { NotionStore.workLinked(context) to SavedNotionStore.status(context) }
        }
        linked = connection; state = saved
    }
    fun request(action: () -> WorkState) {
        if (busy) return
        busy = true; reading = false
        scope.launch {
            try { state = withContext(Dispatchers.IO) { action() } } finally { busy = false }
        }
    }
    val picker = rememberLauncherForActivityResult(remember { LocalMarkdown() }) { uri ->
        if (picking && uri != null) request { SavedNotionStore.importDocument(context, generation, uri) }
        picking = false
    }
    fun chooseFile() {
        val blocked = SavedNotionStore.blocked(context)
        if (blocked != null) { state = blocked; return }
        picking = true
        try { picker.launch(arrayOf("text/markdown", "text/plain", "text/x-markdown", "application/octet-stream")) }
        catch (_: android.content.ActivityNotFoundException) { picking = false; state = WorkState.Failed }
    }
    val visit by NotesRoute.workVisits.collectAsState()
    LaunchedEffect(visit, state != null) {
        val current = visit ?: return@LaunchedEffect
        if (state == null) return@LaunchedEffect
        NotesRoute.consumeWork(current)
        if (current.generation != generation || SavedNotionStore.blocked(context) != null) return@LaunchedEffect
        when (current.destination) {
            WorkDestination.LOAD -> if (linked) request { SavedNotionStore.pull(context, generation) }
            WorkDestination.REVIEW -> if (linked) state = WorkState.Ambiguous(current.candidates)
            WorkDestination.FILE -> if (!linked) chooseFile()
            else -> Unit
        }
    }
    BackHandler(enabled = reading) { reading = false }
    val saved = (state as? WorkState.Saved)
    Column(Modifier.fillMaxSize().padding(horizontal = NoteType.gutter, vertical = LumoSpace.small),
        verticalArrangement = Arrangement.spacedBy(LumoSpace.compact)) {
        Text(saved?.page?.title ?: "Saved page", style = LumoType.pageTitle, color = LumoPalette.Label)
        if (reading && saved != null) {
            val chunks = remember(saved) { JournalDays.chunks(saved.page.body) }
            LazyColumn(Modifier.weight(1f)) { items(chunks.size) { Text(chunks[it], style = NoteType.body, color = LumoPalette.Label) } }
            WorkButton("Close page") { reading = false }
        } else {
            val status = when (val current = state) {
                null -> "Checking this device…"
                WorkState.Disconnected -> "Connect Notion to read this page, or choose its Markdown export from your device."
                WorkState.Locked -> WorkReply.from(WorkState.Locked, generation).text
                WorkState.Disabled -> WorkReply.from(WorkState.Disabled, generation).text
                WorkState.NotLoaded, WorkState.NeedsTitle -> "Enter the exact title of a page your Notion connection can read."
                WorkState.NotFound -> "No shared page has this title. Check its name and access in Notion."
                WorkState.Mismatch -> if (linked) "The page changed or is no longer shared. Find it again to re-link." else "That file doesn’t match. Choose the Markdown export of this page."
                WorkState.AccessLost -> "Notion no longer allows access. Check the connection before trying again."
                WorkState.Failed -> "The page couldn’t be loaded."
                is WorkState.Ambiguous -> "More than one shared page has this title. Match the end of its Notion page link below."
                is WorkState.Saved -> when {
                    current.page.body.isBlank() -> "The page has no readable text."
                    current.offline -> "Notion couldn’t be reached. Your saved copy is available."
                    !linked -> "A read-only Markdown copy is saved on this device."
                    else -> "A read-only copy is saved on this device."
                }
            }
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(LumoSpace.compact)) {
                item { Text(if (busy) "Loading page…" else status, style = LumoType.subhead, color = LumoPalette.Label2) }
                val choices = (state as? WorkState.Ambiguous)?.ids.orEmpty()
                if (!busy) items(choices, key = { it }) { id ->
                    val suffix = id.takeLast(8)
                    val label = if (choices.count { it.endsWith(suffix) } == 1) suffix else id
                    WorkButton("Page ending in $label") { request { SavedNotionStore.pull(context, generation, id, submittedTitle) } }
                }
            }
            if (!busy && state != null && state != WorkState.Locked && state != WorkState.Disabled) {
                if (saved != null && saved.page.body.isNotBlank()) WorkButton("Read saved page") {
                    val blocked = SavedNotionStore.blocked(context)
                    if (blocked == null) reading = true else state = blocked
                }
                if (linked && saved == null) {
                    OutlinedTextField(title, {
                        title = it.take(200)
                        if (state is WorkState.Ambiguous) state = WorkState.NeedsTitle
                    }, label = { Text("Exact Notion page title") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    if (SavedNotionPage.cleanTitle(title) != null) WorkButton("Load page") {
                        val choice = SavedNotionPage.cleanTitle(title)
                        submittedTitle = choice
                        request { SavedNotionStore.pull(context, generation, requestedTitle = choice) }
                    }
                } else if (linked) WorkButton("Refresh saved page") {
                    request { SavedNotionStore.pull(context, generation) }
                } else WorkButton("Choose Markdown file", ::chooseFile)
                if (!linked || state == WorkState.AccessLost || state == WorkState.NotFound || state == WorkState.Mismatch) {
                    WorkButton(if (linked) "Check Notion access" else "Connect Notion") {
                        if (SavedNotionStore.blocked(context) == null) host.startActivity(ConnectorsActivity.workIntent(host))
                    }
                }
                if (saved != null) WorkButton("Forget saved page") { request { SavedNotionStore.forgetIfCurrent(context, generation) } }
            }
        }
    }
}

@Composable
private fun WorkButton(label: String, click: () -> Unit) =
    LumoComponents.PillButton(label, LumoComponents.PillVariant.Quiet, onClick = click)
