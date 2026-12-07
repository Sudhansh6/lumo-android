package com.sudhansh6.lumo

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Journal → Pages: every journal page once, under its month's heading (a label, not a level); chevrons expand
 * subpages in place, rows open the page. The root and month pages stay storage, except a "notes" row when one
 * holds writing of its own (Notion's loose text).
 */
@Composable
internal fun JournalTreeRoute(space: NoteSpace?, revision: Int, hidden: Set<String>, actions: PageActions, others: List<NoteSpace> = emptyList()) {
    val context = LocalContext.current
    var loaded by remember { mutableStateOf<Pair<NotePageTree, NotePage>?>(null) }
    var expanded by remember(space?.id) { mutableStateOf(setOf<String>()) }
    BackHandler { actions.control(NotesControl.Back) }
    LaunchedEffect(space?.id, revision, hidden) {
        loaded = space?.let { s ->
            withContext(Dispatchers.IO) {
                val tree = NoteStore.navigationTree(context, s.id, hidden, journalList = true)
                tree.root?.let { tree to it }
            }
        }
    }
    Column(Modifier.fillMaxSize().background(LumoPalette.Canvas)) {
        Row(Modifier.fillMaxWidth().padding(start = LumoSpace.compact, end = NoteType.gutter, top = LumoSpace.tight), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(LumoSpace.rowHeight).clip(CircleShape).clickable { actions.control(NotesControl.Back) }, contentAlignment = Alignment.Center) {
                Icon(NoteIcons.back, contentDescription = "Back", tint = LumoPalette.Label, modifier = Modifier.size(LumoSpace.iconRow))
            }
            Text("Journal pages", style = LumoType.headline, color = LumoPalette.Label, modifier = Modifier.weight(1f).padding(start = LumoSpace.tight))
        }
        val current = loaded
        val items = current?.let { (tree, root) -> NotesHierarchy.journalList(tree, root, expanded) }.orEmpty()
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(start = NoteType.gutter, end = LumoSpace.compact, bottom = NoteType.bottomClearance)) {
            if (items.isEmpty()) item(key = "empty") {
                Column(Modifier.padding(vertical = LumoSpace.small), verticalArrangement = Arrangement.spacedBy(LumoSpace.compact)) {
                    Text("No journal pages yet. Type / → Page in a day to add one.", style = LumoType.body, color = LumoPalette.Label2)
                    Text(
                        "New page", style = LumoType.headline, color = LumoPalette.Tint,
                        modifier = Modifier.clickable { actions.control(NotesControl.Name(NameKind.SUBPAGE, null)) }.padding(vertical = LumoSpace.compact)
                    )
                }
            }
            items(items, key = { it.key }) { item ->
                when (item) {
                    is JournalListItem.Section -> Text(
                        item.label, style = LumoType.sectionHeader, color = LumoPalette.Label3,
                        modifier = Modifier.padding(top = LumoSpace.section, bottom = LumoSpace.headerToGroup)
                    )
                    is JournalListItem.Notes -> Text(
                        item.label, style = LumoType.body, color = LumoPalette.Label,
                        modifier = Modifier.fillMaxWidth().heightIn(min = LumoSpace.rowHeight).clickable { actions.open(item.page.id) }
                            .padding(start = LumoSpace.rowHeight, top = LumoSpace.small, bottom = LumoSpace.small)
                    )
                    is JournalListItem.Row -> PageTreeRow(item.row, onToggle = { expanded = toggled(expanded, item.row.page.id, actions) }, onOpen = { actions.open(item.row.page.id) })
                }
            }
            // Notes has no tabs: every other Space (imports, Notion spaces) is one row here.
            if (others.isNotEmpty()) item(key = "others") {
                Text("Other notes", style = LumoType.sectionHeader, color = LumoPalette.Label3,
                    modifier = Modifier.padding(top = LumoSpace.section, bottom = LumoSpace.headerToGroup))
            }
            items(others, key = { "space:${it.id}" }) { other ->
                Text(NotePageTree.iconAndTitle(other.title).second, style = LumoType.body, color = LumoPalette.Label,
                    modifier = Modifier.fillMaxWidth().heightIn(min = LumoSpace.rowHeight).clickable { actions.open(other.id) }
                        .padding(start = LumoSpace.rowHeight, top = LumoSpace.small, bottom = LumoSpace.small))
            }
        }
    }
}
