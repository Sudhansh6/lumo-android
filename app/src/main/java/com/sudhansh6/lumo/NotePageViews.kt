package com.sudhansh6.lumo

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/* U28 page views: a Space's tree, the page route (breadcrumbs, title, body in N's editor, child pages), the overflow menu and "Move to…". Hosted by NotesScreen (NotesPages.kt). */

/** A Space: its title (tap = the Space's own page) and its page tree; chevrons expand children inline. */
@Composable
internal fun SpaceTab(space: NoteSpace, revision: Int, hidden: Set<String>, actions: PageActions) {
    val context = LocalContext.current
    var tree by remember(space.id) { mutableStateOf<NotePageTree?>(null) }
    var expanded by remember(space.id) { mutableStateOf(setOf<String>()) }
    LaunchedEffect(space.id, revision, hidden) {
        tree = withContext(Dispatchers.IO) { NoteStore.navigationTree(context, space.id, hidden) }
    }
    val current = tree
    val (icon, title) = NotePageTree.iconAndTitle(space.title)
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = NoteType.gutter, end = LumoSpace.compact, bottom = NoteType.bottomClearance)) {
        item(key = "title") {
            Row(Modifier.fillMaxWidth().padding(top = LumoSpace.small, bottom = LumoSpace.compact), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    listOfNotNull(icon, title).joinToString(" "), style = LumoType.pageTitle, color = LumoPalette.Label, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).clickable { actions.control(NotesControl.SpaceTitle(space.id)) }
                )
                PageMenu(space.id, space.title, isSpace = true, actions)
            }
        }
        val rows = current?.rows(expanded).orEmpty()
        if (current != null && rows.isEmpty()) item(key = "empty") {
            Column(Modifier.padding(vertical = LumoSpace.small), verticalArrangement = Arrangement.spacedBy(LumoSpace.compact)) {
                Text("No pages yet", style = LumoType.body, color = LumoPalette.Label2)
                Text("New page", style = LumoType.headline, color = LumoPalette.Tint, modifier = Modifier.clickable { actions.newPage(space.id) }.padding(vertical = LumoSpace.compact))
            }
        }
        items(rows, key = { it.page.id }) { row ->
            PageTreeRow(row, onToggle = { expanded = toggled(expanded, row.page.id, actions) }, onOpen = { actions.open(row.page.id) })
        }
    }
}

/** A chevron's one action: [id] expands or collapses in place (through [NotesControls], never a navigation). */
internal fun toggled(expanded: Set<String>, id: String, actions: PageActions): Set<String> =
    if (actions.control(NotesControl.Chevron(id)) is NotesEffect.ToggleRow) { if (id in expanded) expanded - id else expanded + id } else expanded

/** A page row: the row opens the page; the chevron (only with [onToggle]) expands it in place. */
@Composable
internal fun PageTreeRow(row: PageRow, onToggle: (() -> Unit)?, onOpen: () -> Unit) {
    val turn by animateFloatAsState(if (row.expanded) 90f else 0f, GestureMotion.reveal(), label = "chevron")
    val (icon, title) = NotePageTree.iconAndTitle(row.page.title)
    Row(
        Modifier.fillMaxWidth().heightIn(min = LumoSpace.rowHeight).clickable(onClick = onOpen).padding(start = LumoSpace.inset * row.depth.coerceAtMost(NotePageTree.MAX_VISUAL_INDENT)),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // 44 dp target for the chevron; leaves keep the space so titles line up.
        val expandable = row.childCount > 0 && onToggle != null
        Box(Modifier.size(LumoSpace.rowHeight).then(if (expandable && onToggle != null) Modifier.clickable(onClick = onToggle) else Modifier), contentAlignment = Alignment.Center) {
            if (expandable) Icon(
                LumoIcons.chevron, contentDescription = if (row.expanded) "Collapse" else "Expand",
                tint = LumoPalette.Label3, modifier = Modifier.size(LumoSpace.iconRow).rotate(turn)
            )
        }
        PageIcon(icon)
        Spacer(Modifier.width(LumoSpace.small))
        Text(title, style = LumoType.body, color = LumoPalette.Label, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        if (row.childCount > 0) Text("${row.childCount}", style = LumoType.footnote, color = LumoPalette.Label3, modifier = Modifier.padding(horizontal = LumoSpace.small))
    }
}

@Composable
private fun PageIcon(emoji: String?) {
    Box(Modifier.size(LumoSpace.iconTile), contentAlignment = Alignment.Center) {
        if (emoji != null) Text(emoji, style = LumoType.body)
        else Icon(LumoIcons.page, contentDescription = null, tint = LumoPalette.Label2, modifier = Modifier.size(LumoSpace.iconRow))
    }
}

/** The overflow menu: New subpage, Rename, Move, Delete (a Space can't move). */
@Composable
private fun PageMenu(id: String, title: String, isSpace: Boolean, actions: PageActions) {
    var open by remember { mutableStateOf(false) }
    Box {
        Box(Modifier.size(LumoSpace.rowHeight).clip(CircleShape).clickable { open = true }, contentAlignment = Alignment.Center) {
            Icon(LumoIcons.more, contentDescription = "Page options", tint = LumoPalette.Label2, modifier = Modifier.size(LumoSpace.iconRow))
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(text = { Text(if (isSpace) "New page" else "New subpage") }, onClick = { open = false; actions.newPage(id) })
            DropdownMenuItem(text = { Text("Rename") }, onClick = { open = false; actions.rename(id, title) })
            if (!isSpace) DropdownMenuItem(text = { Text("Move") }, onClick = { open = false; actions.move(id) })
            DropdownMenuItem(text = { Text(if (isSpace) "Delete Space" else "Delete", color = LumoPalette.Danger) }, onClick = { open = false; actions.delete(id, title) })
        }
    }
}

/**
 * The page route: breadcrumbs (tap any crumb), the title, the body in N's editor (saved through NoteStore),
 * then the child pages. Back goes up one level; from a Space's own page it returns to the tabs.
 */
@Composable
internal fun SavedChatsRoute(revision: Int, hidden: Set<String>, actions: PageActions) {
    val context = LocalContext.current
    var chats by remember { mutableStateOf<List<Pair<String, String>>?>(null) }
    LaunchedEffect(revision, hidden) {
        chats = withContext(Dispatchers.IO) {
            AskArchive.list(context).filter { AskArchive.isChat(it) && it.id !in hidden }
                .map { it.id to it.title }
        }
    }
    BackHandler { actions.control(NotesControl.Back) }
    Column(Modifier.fillMaxSize().background(LumoPalette.Canvas)) {
        Crumbs(listOf(NotesCrumb("Saved chats", NotesView.SavedChats)),
            onBack = { actions.control(NotesControl.Back) }, onOpen = {}) {}
        val saved = chats
        if (saved != null && saved.isEmpty()) {
            LumoComponents.EmptyState("No saved chats", "Saved conversations appear here.", Modifier.padding(NoteType.gutter))
        } else if (saved != null) {
            LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(
                start = NoteType.gutter, end = NoteType.gutter, bottom = NoteType.bottomClearance
            )) {
                items(saved, key = { it.first }) { (id, title) ->
                    LumoComponents.ListRow(title.ifBlank { "Untitled" }, leadingIcon = LumoIcons.note, chevron = true,
                        onClick = { actions.open(id) })
                }
            }
        }
    }
}

@Composable
internal fun PageRoute(id: String, revision: Int, hidden: Set<String>, actions: PageActions, journalIds: Set<String>) {
    val context = LocalContext.current
    var loaded by remember(id) { mutableStateOf<Pair<NotePage, NotePageTree>?>(null) }
    var missing by remember(id) { mutableStateOf(false) }
    LaunchedEffect(id, revision, hidden) {
        loaded = withContext(Dispatchers.IO) {
            loadPageForEditor(context, id)?.let { it to NoteStore.navigationTree(context, it.space, hidden) }
        }
        missing = loaded == null
    }
    BackHandler { actions.control(NotesControl.Back) }
    val current = loaded?.first
    val tree = loaded?.second
    val journal = current?.space in journalIds
    Column(Modifier.fillMaxSize().background(LumoPalette.Canvas)) {
        val savedChat = current?.takeIf(AskArchive::isChat)
        val crumbs = remember(tree, id, journal, savedChat) {
            if (savedChat != null) listOf(
                NotesCrumb("Saved chats", NotesView.SavedChats),
                NotesCrumb(crumbTitle(savedChat), NotesView.Page(id))
            ) else tree?.let { NotesHierarchy.crumbs(it, id, journal, ::crumbTitle) }.orEmpty()
        }
        Crumbs(crumbs, onBack = { actions.control(NotesControl.Back) }, onOpen = { actions.control(NotesControl.Crumb(it)) }) {
            current?.let { PageMenu(it.id, it.title, isSpace = it.parent == null, actions) }
        }
        if (missing) Text("This page was deleted or moved out of Notes.", style = LumoType.body, color = LumoPalette.Label2, modifier = Modifier.padding(horizontal = NoteType.gutter))
        if (savedChat != null) SavedChatJournal(savedChat, Modifier.weight(1f))
        else if (current != null && tree != null) PageEditorContent(current, Modifier.weight(1f), tree, header = {
            NotePageTitle(crumbTitle(current))
        }) { doc ->
            val children = NotesHierarchy.visibleChildren(tree, current, journal, doc.linkedIds)
            if (children.isNotEmpty()) item(key = "pages") { LumoComponents.SectionHeader("Pages", Modifier.padding(top = LumoSpace.section, bottom = LumoSpace.headerToGroup)) }
            items(children, key = { "child:${it.id}" }) { child ->
                PageTreeRow(PageRow(child, 0, tree.childCount(child.id), false), onToggle = null, onOpen = { actions.open(child.id) })
            }
            item(key = "new") {
                Text("New subpage", style = LumoType.body, color = LumoPalette.Tint,
                    modifier = Modifier.fillMaxWidth().clickable { actions.newPage(id) }.padding(vertical = LumoSpace.small))
            }
        }
    }
}

private fun crumbTitle(page: NotePage): String = NotePageTree.iconAndTitle(page.title).let { (icon, title) -> listOfNotNull(icon, title).joinToString(" ") }

/** Back chevron (back to where you came from) + the path above the page; every crumb opens what it names. */
@Composable
private fun Crumbs(path: List<NotesCrumb>, onBack: () -> Unit, onOpen: (NotesView) -> Unit, trailing: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = LumoSpace.tight, end = LumoSpace.compact), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(LumoSpace.rowHeight).clip(CircleShape).clickable(onClick = onBack), contentAlignment = Alignment.Center) {
            Icon(NoteIcons.back, contentDescription = "Back", tint = LumoPalette.Tint, modifier = Modifier.size(LumoSpace.iconTile))
        }
        val scroll = rememberLazyListState()
        LaunchedEffect(path) { if (path.isNotEmpty()) scroll.scrollToItem(path.lastIndex) }
        LazyRow(Modifier.weight(1f), state = scroll, verticalAlignment = Alignment.CenterVertically) {
            itemsIndexed(path) { index, crumb ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (index > 0) Icon(LumoIcons.chevron, null, tint = LumoPalette.Label3, modifier = Modifier.padding(horizontal = LumoSpace.tight).size(NoteType.glyphSmall))
                    Text(crumb.label, style = LumoType.subhead, color = LumoPalette.Tint, maxLines = 1,
                        modifier = Modifier.clip(RoundedCornerShape(LumoRadii.pill)).clickable { onOpen(crumb.view) }.padding(horizontal = LumoSpace.tight, vertical = LumoSpace.small))
                }
            }
        }
        trailing()
    }
}

/** "Move to…": every page in the Space outside the moved page's own subtree, indented by depth. */
@Composable
internal fun MovePicker(id: String, journalIds: Set<String>, onDone: () -> Unit, onCancel: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var state by remember { mutableStateOf<Pair<NotePage, NotePageTree>?>(null) }
    LaunchedEffect(id) {
        state = withContext(Dispatchers.IO) { NoteStore.page(context, id)?.let { it to NoteStore.navigationTree(context, it.space) } }
    }
    BackHandler(onBack = onCancel)
    val loaded = state
    if (loaded == null) {
        Box(Modifier.fillMaxSize().background(LumoPalette.Canvas))
        return
    }
    val (page, tree) = loaded
    val journal = page.space in journalIds
    // In the journal the month pages aren't places of their own: a page under a month sits "in the Journal".
    val parentId = tree.parent(id)
    val current = if (journal && parentId in NotesHierarchy.monthIds(tree)) tree.rootId else parentId
    LazyColumn(Modifier.fillMaxSize().background(LumoPalette.Canvas), contentPadding = PaddingValues(start = NoteType.gutter, end = NoteType.gutter, bottom = NoteType.bottomClearance)) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(LumoSpace.rowHeight).clip(CircleShape).clickable(onClick = onCancel), contentAlignment = Alignment.Center) {
                    Icon(NoteIcons.back, contentDescription = "Cancel", tint = LumoPalette.Tint, modifier = Modifier.size(LumoSpace.iconTile))
                }
            }
            Text("Move “${NotePageTree.iconAndTitle(page.title).second}” to", style = LumoType.title2, color = LumoPalette.Label, modifier = Modifier.padding(vertical = LumoSpace.small))
        }
        items(NotesHierarchy.moveTargets(tree, id, journal), key = { it.page.id }) { row ->
            val (icon, title) = NotePageTree.iconAndTitle(row.page.title).let { if (journal && row.page.id == tree.rootId) null to "Journal" else it }
            val here = row.page.id == current
            Row(
                Modifier.fillMaxWidth().heightIn(min = LumoSpace.rowHeight)
                    .then(if (here) Modifier else Modifier.clickable {
                        val parent = NotesHierarchy.moveParent(tree, id, row.page.id, journal)
                        scope.launch { withContext(Dispatchers.IO) { NoteStore.movePage(context, id, parent) }; onDone() }
                    })
                    .padding(start = LumoSpace.inset * row.depth.coerceAtMost(NotePageTree.MAX_VISUAL_INDENT)),
                verticalAlignment = Alignment.CenterVertically
            ) {
                PageIcon(icon)
                Spacer(Modifier.width(LumoSpace.small))
                Text(title, style = LumoType.body, color = if (here) LumoPalette.Label3 else LumoPalette.Label, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                if (here) Icon(LumoIcons.check, contentDescription = "Current place", tint = LumoPalette.Label3, modifier = Modifier.size(LumoSpace.iconRow))
            }
        }
    }
}
