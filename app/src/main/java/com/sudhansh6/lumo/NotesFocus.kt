package com.sudhansh6.lumo

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** A note filed in a Focus: a chat started there, or a page or note it keeps. */
internal data class FocusNote(val id: String, val title: String, val chat: Boolean)

/**
 * R11: Notes for the Focus open on Home — its chats and kept pages (old generated Focuses can still open their saved page).
 * The Journal is Home's notes; swiping sideways in Notes moves between the Journal and each Focus.
 */
@Composable
internal fun FocusNotes(focus: Focus, revision: Int, onPage: (String) -> Unit, onWorkNotes: () -> Unit, onJournal: () -> Unit) {
    val context = LocalContext.current
    var notes by remember(focus.id) { mutableStateOf<List<FocusNote>?>(null) }
    LaunchedEffect(focus.id, revision) {
        notes = withContext(Dispatchers.IO) {
            // The same question asked again ("what should I focus on this week") shows once, as its newest chat; Past chats keeps all.
            val chats = AskArchive.inFocus(context, focus.id).distinctBy { it.title.trim().lowercase() }.map { FocusNote(it.id, it.title, chat = true) }
            val kept = FocusRuntime.items(context, focus.title)?.items.orEmpty()
                .filter { it.kind == FocusKind.PAGE || it.kind == FocusKind.NOTE }
                .mapNotNull { item -> PageLinks.id(item.target.replaceFirst(Regex("^lumo-page:"), "lumo://page/"))?.let { FocusNote(it, item.title, item.source == "ask") } }
            (chats + kept).distinctBy { it.id }
        }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Column(Modifier.fillMaxWidth().padding(horizontal = NoteType.gutter).padding(top = LumoSpace.small, bottom = LumoSpace.compact),
            verticalArrangement = Arrangement.spacedBy(LumoSpace.tight)) {
            Text(focus.title, style = LumoType.pageTitle, color = LumoPalette.Label)
            androidx.compose.material3.TextButton(onClick = onJournal) { Text("Back to journal") }
        }
        val work = focus.id == FocusStore.LEGACY_WORK_ID
        val list = notes
        Column(Modifier.padding(horizontal = LumoSpace.inset), verticalArrangement = Arrangement.spacedBy(LumoSpace.small)) {
            if (work) LumoComponents.InsetGroup {
                LumoComponents.ListRow("Saved Notion page", subtitle = "Read-only copy on this device", leadingIcon = LumoIcons.page, chevron = true, onClick = onWorkNotes)
            }
            when {
                list == null -> Unit
                list.isEmpty() && !work -> LumoComponents.EmptyState("Nothing filed here yet",
                    "Chats you start in ${focus.title} and pages it keeps show up here.", Modifier.padding(top = LumoSpace.section))
                list.isNotEmpty() -> {
                    list.groupBy { it.chat }.toSortedMap(compareBy { it }).forEach { (chat, rows) ->
                        LumoComponents.SectionHeader(if (chat) "Chats" else "Pages", Modifier.padding(top = LumoSpace.small, start = LumoSpace.tight))
                        LumoComponents.InsetGroup {
                            rows.forEachIndexed { i, note ->
                                LumoComponents.ListRow(note.title.ifBlank { "Untitled" }, leadingIcon = if (chat) LumoIcons.note else LumoIcons.page,
                                    divider = i < rows.lastIndex, onClick = { onPage(note.id) })
                            }
                        }
                    }
                }
            }
        }
    }
}
