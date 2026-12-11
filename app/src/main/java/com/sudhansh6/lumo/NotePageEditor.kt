package com.sudhansh6.lumo

import android.content.Context
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.exclude
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import java.util.concurrent.Executors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** The slash menu and toolbar belong to the focused run in the journal or a page. */
@Composable
internal fun EditorDock(actions: EditorActions?, slashQuery: String?, onSlashClosed: () -> Unit, pageParent: String? = null, personalDestinations: Boolean = true) {
    if (actions == null) return
    val context = LocalContext.current
    val newPage = LocalNewPage.current
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    Column(Modifier.fillMaxWidth()) {
        slashQuery?.let { query ->
            SlashMenu(query, allowed = { personalDestinations || it !in setOf(SlashCommand.VOICE, SlashCommand.VIDEO, SlashCommand.PAGE) }) { command ->
                actions.applySlash(command)
                onSlashClosed()
                when (command) {
                    SlashCommand.VOICE -> context.startActivity(Intent(context, VoiceNoteActivity::class.java))
                    SlashCommand.VIDEO -> context.startActivity(Intent(context, VideoNoteActivity::class.java))
                    SlashCommand.PAGE -> newPage?.invoke(pageParent) { page -> actions.insert(JournalPages.linkText(page)) }
                    else -> Unit
                }
            }
        }
        KeyboardToolbar(
            onBlocks = { actions.insert("/") },
            onChecklist = { actions.setLinePrefix("[] ") },
            onBullet = { actions.setLinePrefix("- ") },
            onIndent = { actions.indent(1) },
            onOutdent = { actions.indent(-1) },
            onMic = if (personalDestinations) ({ context.startActivity(Intent(context, VoiceNoteActivity::class.java)) }) else null,
            onHide = { keyboard?.hide(); focusManager.clearFocus() }
        )
    }
}

/** Hand off unsaved edits across a fast Back/reopen. Never let an outgoing route queue an older save last. */
internal class PageDraftWrites(private val writer: java.util.concurrent.Executor) {
    private val staged = mutableMapOf<String, PageBodyDocument>()
    private val queued = mutableMapOf<String, PageBodyDocument>()

    @Synchronized fun stage(id: String, doc: PageBodyDocument) { staged[id] = doc }
    @Synchronized fun pending(id: String) = staged[id]
    @Synchronized fun flush(id: String, doc: PageBodyDocument?, write: (String) -> Unit) {
        if (doc == null || staged[id] !== doc || queued[id] === doc) return
        queued[id] = doc
        writer.execute {
            try {
                write(doc.body)
                synchronized(this) { if (staged[id] === doc) staged.remove(id) }
            } finally {
                synchronized(this) { if (queued[id] === doc) queued.remove(id) }
            }
        }
    }
}

private val PageBodyWrites = PageDraftWrites(Executors.newSingleThreadExecutor())

/** Capture any outstanding write before the store read, even if the writer finishes before the UI receives it. */
internal fun loadPageForEditor(context: Context, id: String): NotePage? {
    val draft = PageBodyWrites.pending(id)
    val page = NoteStore.page(context, id) ?: return null
    return if (draft == null) page else page.copy(body = draft.body)
}

internal val LocalPageNetworkPreviews = staticCompositionLocalOf { true }
internal val LocalPageTree = staticCompositionLocalOf<NotePageTree?> { null }

/** Header, body slices, protected blocks and child links are siblings in one list, never one giant measured item. */
@Composable
internal fun PageEditorContent(
    page: NotePage, modifier: Modifier = Modifier, tree: NotePageTree? = null,
    header: @Composable () -> Unit, writeSpace: Boolean = false,
    footer: LazyListScope.(PageBodyDocument) -> Unit = {},
) {
    val id = page.id
    val context = LocalContext.current.applicationContext
    var document by remember(id) { mutableStateOf(PageBodyWrites.pending(id)) }
    var edited by remember(id) { mutableStateOf<PageBodyDocument?>(null) }
    var actions by remember(id) { mutableStateOf<EditorActions?>(null) }
    var focusedRow by remember(id) { mutableStateOf<Int?>(null) }
    var slashQuery by remember(id) { mutableStateOf<String?>(null) }
    var focusRequest by remember(id) { mutableIntStateOf(0) }
    LaunchedEffect(id, page.body) {
        if (edited == null) {
            val loaded = PageBodyWrites.pending(id) ?: withContext(Dispatchers.Default) { PageBodyDocument.parse(page.body) }
            if (edited == null) document = loaded
        }
    }
    fun flush(doc: PageBodyDocument?) = PageBodyWrites.flush(id, doc) { text -> NoteStore.savePageBody(context, id, text) }
    LaunchedEffect(id, edited) { edited?.let { delay(400); flush(it) } }
    DisposableEffect(id) { onDispose { flush(edited) } }
    BackHandler(enabled = slashQuery != null) { slashQuery = null }
    val imeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    val doc = document
    CompositionLocalProvider(LocalPageTree provides tree, LocalPageNetworkPreviews provides (page.privacy == NotePageFormat.PRIVACY_ALLOW)) {
        Column(modifier.fillMaxSize().windowInsetsPadding(WindowInsets.ime.exclude(WindowInsets.navigationBars))) {
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
                contentPadding = PaddingValues(start = NoteType.gutter, end = NoteType.gutter, bottom = NoteType.bottomClearance)) {
                item(key = "title") { Box(Modifier.widthIn(max = NoteType.readingWidth).fillMaxWidth()) { header() } }
                if (doc == null) return@LazyColumn
                items(doc.rows, key = { "body:${it.id}" }) { row ->
                    Box(Modifier.widthIn(max = NoteType.readingWidth).fillMaxWidth()) {
                        when {
                            row.block != null -> NoteBlockView(row.block)
                            row.verbatim -> Text(row.text, style = NoteType.body, color = LumoPalette.Label)
                            else -> JournalTextEditor(
                                key = row.id, text = row.text,
                                hint = if (row.text.isEmpty() && doc.rows.size == 1) "Write, or type / for blocks" else null,
                                focusRequest = if (row.id == doc.rows.last().id) focusRequest else 0,
                                onSliceEdit = { input ->
                                    val latest = checkNotNull(document)
                                    val (updated, field) = latest.edit(row.id, input)
                                    if (updated !== latest) {
                                        PageBodyWrites.stage(id, updated); edited = updated; document = updated
                                    }
                                    field
                                },
                                onSlash = { slashQuery = it },
                                onFocus = { focusedRow = row.id; actions = it },
                                onBlur = { if (focusedRow == row.id) { focusedRow = null; actions = null; slashQuery = null } },
                            )
                        }
                    }
                }
                if (writeSpace) item(key = "write") {
                    Spacer(Modifier.fillMaxWidth().heightIn(min = NoteType.editorMinHeight)
                        .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { focusRequest++ })
                }
                footer(doc)
            }
            if (imeVisible) EditorDock(actions, slashQuery, onSlashClosed = { slashQuery = null }, pageParent = id)
        }
    }
}

@Composable
fun NotePageTitle(title: String) {
    Text(title, style = LumoType.pageTitle, color = LumoPalette.Label, modifier = Modifier.padding(top = LumoSpace.small, bottom = LumoSpace.tight))
}
