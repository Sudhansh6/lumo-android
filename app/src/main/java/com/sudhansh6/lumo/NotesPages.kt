package com.sudhansh6.lumo

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf

/** Opens `lumo://page/<id>` (or `lumo-page:<id>`) from anywhere: the shell opens the Notes sheet, Notes shows the page. */
object NotesRoute {
    /**
     * A page (or [JOURNAL] at [day]) to show; [outside]: asked while Notes wasn't showing (Search, Ask, a card),
     * so Back leaves Notes.
     */
    data class Request(val id: String, val outside: Boolean, val day: LocalDate? = null)

    private val pending = MutableStateFlow<Request?>(null)
    val requests: StateFlow<Request?> = pending

    /** Set by NotesScreen while the sheet shows: a request then is a tap inside Notes (an inline link, a preview). */
    @Volatile internal var showing = false

    /** True when [uri] named a page and was routed. Safe from any thread. */
    fun open(uri: String): Boolean {
        val id = PageLinks.id(uri) ?: uri.removePrefix("page:").takeIf(NotePageFormat::validId) ?: return false
        pending.value = Request(id, outside = !showing)
        return true
    }

    internal fun consume(request: Request) { pending.compareAndSet(request, null) }

    internal const val WORK = ":saved-notion-page"
    internal class WorkVisit(val destination: WorkDestination, val generation: Long, val candidates: List<String>)
    private val pendingWork = MutableStateFlow<WorkVisit?>(null)
    internal val workVisits: StateFlow<WorkVisit?> = pendingWork
    internal fun openWork(destination: WorkDestination, generation: Long, candidates: List<String>) {
        pendingWork.value = WorkVisit(destination, generation, candidates)
        pending.value = Request(WORK, outside = !showing)
    }
    internal fun consumeWork(visit: WorkVisit) { pendingWork.compareAndSet(visit, null) }
    /** Show the saved Notion page only when the user asks to open it. */
    internal fun openWorkNotes() { pending.value = Request(WORK, outside = !showing) }

    private val pendingDay = MutableStateFlow<LocalDate?>(null)
    /** A day the journal should show; the journal consumes it. */
    val days: StateFlow<LocalDate?> = pendingDay
    /** Not a page id (ids never hold ':'): the journal itself (the request that opens the sheet for [openDay]). */
    internal const val JOURNAL = ":journal"
    /** Opens Notes (the shell opens the sheet on any request) on the journal at [date]; Notes scrolls it there once. */
    fun openDay(date: LocalDate) { pending.value = Request(JOURNAL, outside = !showing, day = date) }
    /** The journal's one scroll-to-day (NotesScreen's ScrollToDay effect). */
    internal fun showDay(date: LocalDate) { pendingDay.value = date }
    internal fun consumeDay(date: LocalDate) { pendingDay.compareAndSet(date, null) }
}

/** Sends a tap through [NotesControls]; returns the effect the caller performs locally (the journal's scrolls). */
internal val LocalNotesControl = staticCompositionLocalOf<(NotesControl) -> NotesEffect> { { NotesControls.reduce(NotesNav(), it).effect } }

/** "/" → Page: asks for the name, files the page under the parent (null = the journal's current month), then hands it back. */
internal val LocalNewPage = staticCompositionLocalOf<((parent: String?, onCreated: (NotePage) -> Unit) -> Unit)?> { null }

/** The bottom-docked name field: a new Space, a new subpage, or a rename. */
private sealed interface Naming {
    val initial: String
    val placeholder: String
    data object NewSpace : Naming { override val initial = ""; override val placeholder = "Name the new Space" }
    data class NewPage(val parent: String) : Naming { override val initial = ""; override val placeholder = "Name the new page" }
    /** Journal → Pages "New page": filed under today's month. */
    data object JournalPage : Naming { override val initial = ""; override val placeholder = "Name the new page" }
    data class Rename(val id: String, override val initial: String) : Naming { override val placeholder = "Page name" }
    /** From the editor's "/" menu: the link goes back into the text that asked. */
    class Linked(val parent: String?, val onCreated: (NotePage) -> Unit) : Naming { override val initial = ""; override val placeholder = "Name the new page" }
}

private data class PendingDelete(val ids: Set<String>, val label: String)

/**
 * Notes hosts the shared Journal across Home and each Focus, with the page route above it. Other Spaces are listed under Journal → Pages;
 * A saved Notion page shows here only when asked for ([NotesRoute.WORK]), with its own Back. The journal itself is N's [JournalTab]; the page body uses N's editor.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun NotesScreen(onClose: () -> Unit, active: Boolean = true) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var spaces by remember { mutableStateOf<List<NoteSpace>>(emptyList()) }
    // The Journal's own Spaces ("Daily Journal"): its page tree, never a tab.
    var journalIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var journalSpace by remember { mutableStateOf<NoteSpace?>(null) }
    var revision by remember { mutableIntStateOf(0) }
    var nav by remember { mutableStateOf(NotesNav()) }
    val overlay = nav.overlay
    var moving by remember { mutableStateOf<String?>(null) }
    var naming by remember { mutableStateOf<Naming?>(null) }
    var pendingDelete by remember { mutableStateOf<PendingDelete?>(null) }
    var deleteJob by remember { mutableStateOf<Job?>(null) }
    val hidden = pendingDelete?.ids.orEmpty()
    val tabs = spaces.filter { it.id !in hidden && it.id !in journalIds }

    suspend fun reloadSpaces() {
        val (all, journal) = withContext(Dispatchers.IO) { NoteStore.spaces(context) to JournalPages.space(context) }
        journalSpace = journal
        journalIds = JournalPages.journalSpaceIds(all, journal?.id)
        spaces = all
    }
    LaunchedEffect(active, revision) { if (active) reloadSpaces() }
    LaunchedEffect(Unit) {
        LumoBus.events.collect {
            when (it.type) {
                "notes.imported", "notes.synced" -> revision++
                // "page.open" has one owner, ShellScaffold (always composed): a second NotesRoute.open here
                // could re-open a page already consumed (a second navigation).
            }
        }
    }
    // The saved page, shown in place of the Journal only when asked for; Back returns (or leaves, when it came from outside).
    var work by remember { mutableStateOf<Boolean?>(null) }
    // A date link can show the common Journal temporarily without selecting a different Home tab.
    var directJournal by remember { mutableStateOf(false) }
    val tabFlow = remember(context) { FocusRuntime.tabs(context) }
    val focusTabs by tabFlow.collectAsState(initial = FocusTabs.Snapshot())
    val focuses = focusTabs.focuses
    // Over a page (or the journal tree) nothing of the journal keeps focus: no keyboard, caret or "/" menu.
    val focusManager = LocalFocusManager.current
    LaunchedEffect(overlay) { if (overlay != null) focusManager.clearFocus(force = true) }
    // A pushed journal (the "Journal" crumb, a day from a page) shows on the journal tab.
    LaunchedEffect(nav.top) { if (nav.top is NotesView.Journal) work = null }
    DisposableEffect(active) {
        NotesRoute.showing = active
        onDispose { NotesRoute.showing = false }
    }
    // Leaving Notes ends a visit that came from outside: the next open starts at the journal.
    LaunchedEffect(active) { if (!active && nav.outside) nav = NotesNav() }
    LaunchedEffect(active) { if (!active) directJournal = false }
    // The eager two-way workspace poll belongs to editable Spaces, never to opening the Journal
    // on the way to the saved page. Existing edit pushes, explicit sync and scheduled polls are unchanged.
    val request by NotesRoute.requests.collectAsState()
    val editableSpaceOpen = active && work == null && overlay is NotesView.Page && overlay.id !in journalIds
    LaunchedEffect(editableSpaceOpen) { if (editableSpaceOpen) NotionScheduler.whileNotesOpen(context) }
    val shownPage = (nav.overlay as? NotesView.Page)?.id?.takeIf { active }
    LaunchedEffect(shownPage) {
        val closed = NotesShown.page
        NotesShown.page = shownPage
        if (closed != null && closed != shownPage && NotionStore.linked(context)) NotionScheduler.pushSoon(context)
    }

    /** Every tap's one action: the stack changes here, screen effects run here, journal scrolls return to the caller. */
    fun dispatch(control: NotesControl, fromOutside: Boolean = false): NotesEffect {
        val outcome = NotesControls.reduce(nav, control, fromOutside)
        nav = outcome.nav
        when (val effect = outcome.effect) {
            NotesEffect.Leave -> onClose()
            is NotesEffect.AskName -> when (effect.kind) {
                NameKind.SPACE -> naming = Naming.NewSpace
                NameKind.SUBPAGE -> naming = effect.target?.let { Naming.NewPage(it) } ?: Naming.JournalPage
                NameKind.RENAME, NameKind.SLASH_PAGE -> Unit // the caller sets the field (it holds the title or the callback)
            }
            is NotesEffect.PickMove -> moving = effect.id
            is NotesEffect.ScrollToDay -> { NotesRoute.showDay(effect.day); work = null }
            NotesEffect.WriteToday -> { moving = null; work = null }
            else -> Unit
        }
        return outcome.effect
    }

    val writeIntent = LocalNotesWriteIntent.current
    LaunchedEffect(writeIntent) { if (writeIntent != 0) dispatch(NotesControl.Write) }

    // Consumed only once the sheet is opening, so the shell sees the request and opens the sheet first.
    LaunchedEffect(request, active) {
        val current = request ?: return@LaunchedEffect
        if (!active) return@LaunchedEffect
        moving = null
        directJournal = current.id == NotesRoute.JOURNAL
        if (current.id == NotesRoute.WORK) {
            nav = NotesNav()
            work = current.outside
            NotesRoute.consume(current)
            return@LaunchedEffect
        }
        NotesRoute.consume(current)
        // A day (Search's journal hits) shows on the journal tab; a page id is one push (an inline link, a preview,
        // a Search/Ask hit), never two: NotesNav.push drops a repeat of the top.
        if (current.id == NotesRoute.JOURNAL) dispatch(NotesControl.ShowDay(current.day ?: LocalDate.now()), current.outside)
        else dispatch(NotesControl.PageLink(current.id), current.outside)
    }
    BackHandler(enabled = active && overlay == null && work != null) { if (work == true) onClose(); work = null }

    fun commitDelete(pending: PendingDelete) {
        // Outlives the screen: a delete the user didn't undo must complete.
        CoroutineScope(Dispatchers.IO).launch {
            NoteStore.deletePages(context.applicationContext, pending.ids)
            withContext(Dispatchers.Main) { revision++ }
        }
    }

    fun requestDelete(id: String, label: String) = scope.launch {
        val ids = withContext(Dispatchers.IO) { NoteStore.subtreeIds(context, id) }
        if (ids.isEmpty()) return@launch
        pendingDelete?.let { previous -> deleteJob?.cancel(); commitDelete(previous) }
        val pending = PendingDelete(ids, label)
        pendingDelete = pending
        dispatch(NotesControl.Delete(ids))
        deleteJob = scope.launch {
            delay(5_000)
            if (pendingDelete == pending) { pendingDelete = null; commitDelete(pending) }
        }
    }
    DisposableEffect(Unit) { onDispose { pendingDelete?.let { deleteJob?.cancel(); commitDelete(it) } } }

    fun submitName(naming: Naming, text: String) = scope.launch {
        val created: NotePage? = withContext(Dispatchers.IO) {
            when (naming) {
                Naming.NewSpace -> NoteStore.createSpace(context, text)
                is Naming.NewPage -> NoteStore.createSubpage(context, naming.parent, text)
                Naming.JournalPage -> JournalPages.createPage(context, text)
                is Naming.Rename -> { NoteStore.renamePage(context, naming.id, text); null }
                is Naming.Linked -> naming.parent?.let { NoteStore.createSubpage(context, it, text) } ?: JournalPages.createPage(context, text)
            }
        }
        revision++
        if (created == null) return@launch
        val kind = when (naming) {
            Naming.NewSpace -> NameKind.SPACE
            is Naming.Linked -> NameKind.SLASH_PAGE
            is Naming.Rename -> NameKind.RENAME
            is Naming.NewPage, Naming.JournalPage -> NameKind.SUBPAGE
        }
        // "/" → Page puts the link in the text and stays there; a new page or subpage opens; a new Space opens as a page.
        when (val effect = dispatch(NotesControl.Created(kind, created.id))) {
            is NotesEffect.InsertLink -> (naming as? Naming.Linked)?.onCreated?.invoke(created)
            is NotesEffect.ShowSpace -> { reloadSpaces(); dispatch(NotesControl.PageLink(effect.id)) }
            else -> Unit
        }
    }

    val actions = PageActions(
        open = { dispatch(NotesControl.PageRow(it)) },
        newPage = { dispatch(NotesControl.Name(NameKind.SUBPAGE, it)) },
        rename = { id, title -> dispatch(NotesControl.Name(NameKind.RENAME, id)); naming = Naming.Rename(id, title) },
        move = { dispatch(NotesControl.Move(it)) },
        delete = { id, title -> requestDelete(id, title) },
        control = { dispatch(it) }
    )

    val newPage: (String?, (NotePage) -> Unit) -> Unit = { parent, onCreated ->
        dispatch(NotesControl.Name(NameKind.SLASH_PAGE, parent)); naming = Naming.Linked(parent, onCreated)
    }
    val control: (NotesControl) -> NotesEffect = { dispatch(it) }
    CompositionLocalProvider(LocalNewPage provides newPage, LocalNotesControl provides control) {
    Box(Modifier.fillMaxSize()) {
        val stops = focusTabs.stops
        val target = stops.indexOf(if (directJournal) null else focusTabs.selected).coerceAtLeast(0)
        val pager = rememberPagerState(initialPage = target) { stops.size }
        LaunchedEffect(active, target, stops) {
            if (active && pager.settledPage != target) pager.scrollToPage(target)
        }
        val canSwipe = active && overlay == null && work == null && moving == null
        // Only a completed user drag changes the shared selection; a programmatic pager update,
        // route to a journal date, or Focus deletion must never write an index back into it.
        LaunchedEffect(pager, stops, canSwipe) {
            if (!canSwipe) return@LaunchedEffect
            var gesture: DragInteraction.Start? = null
            var startPage = 0
            var selectedAtStart: String? = null
            var settleJob: Job? = null
            pager.interactionSource.interactions.collect { interaction ->
                when (interaction) {
                    is DragInteraction.Start -> {
                        settleJob?.cancel()
                        gesture = interaction
                        startPage = pager.settledPage
                        selectedAtStart = FocusRuntime.active.value
                    }
                    is DragInteraction.Stop -> if (interaction.start == gesture) {
                        val start = startPage
                        val previous = selectedAtStart
                        gesture = null
                        settleJob = launch {
                            withFrameNanos { }
                            snapshotFlow { !pager.isScrollInProgress && kotlin.math.abs(pager.currentPageOffsetFraction) < .001f }.first { it }
                            val selected = FocusRuntime.active.value
                            if (selected != previous) return@launch
                            val current = FocusTabs.snapshot(FocusStore.list(context), selected)
                            val result = FocusTabs.settle(stops, current.stops, start, pager.settledPage) ?: return@launch
                            if (FocusRuntime.select(context, result.selected)) {
                                focusManager.clearFocus(force = true)
                                directJournal = false
                            }
                        }
                    }
                    is DragInteraction.Cancel -> if (interaction.start == gesture) gesture = null
                    else -> Unit
                }
            }
        }
        when (work) {
            null -> HorizontalPager(
                state = pager, modifier = Modifier.fillMaxSize(), beyondViewportPageCount = 1,
                userScrollEnabled = canSwipe,
                key = { i -> stops[i]?.let { "focus:$it" } ?: "home" }
            ) { i ->
                val focus = focuses.firstOrNull { it.id == stops.getOrNull(i) }
                val selected = active && overlay == null && pager.settledPage == i
                var filed by remember { mutableStateOf(false) }
                BackHandler(enabled = selected && filed) { filed = false }
                if (filed && focus != null) FocusNotes(
                    focus, revision, onPage = { dispatch(NotesControl.PageLink(it)) },
                    onWorkNotes = { work = false }, onJournal = { filed = false }
                ) else JournalTab(
                    onClose = { dispatch(NotesControl.Back) }, active = selected, sheetOpen = active,
                    onChats = if (focus == null) ({ dispatch(NotesControl.Crumb(NotesView.SavedChats)); Unit }) else null,
                    focus = focus, header = if (focus == null) null else ({
                        androidx.compose.material3.TextButton(
                            onClick = { focusManager.clearFocus(force = true); filed = true },
                            modifier = Modifier.padding(horizontal = LumoSpace.compact)
                        ) { Text("Filed items") }
                    })
                )
            }
            else -> if (active && overlay == null) Column(Modifier.fillMaxSize()) {
                Row(Modifier.fillMaxWidth().padding(start = LumoSpace.compact, top = LumoSpace.tight), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(LumoSpace.rowHeight).clip(CircleShape).clickable { if (work == true) onClose(); work = null }, contentAlignment = Alignment.Center) {
                        Icon(NoteIcons.back, contentDescription = "Back", tint = LumoPalette.Label, modifier = Modifier.size(LumoSpace.iconRow))
                    }
                    Text("Work notes", style = LumoType.headline, color = LumoPalette.Label, modifier = Modifier.padding(start = LumoSpace.tight))
                }
                Box(Modifier.weight(1f)) { SavedNotionTab() }
            }
        }

        val shown = overlay ?: moving
        val density = LocalDensity.current
        AnimatedContent(
            targetState = overlay to moving,
            transitionSpec = { GestureMotion.revealIn(density) togetherWith GestureMotion.revealOut() },
            label = "page",
            modifier = if (shown != null) Modifier.fillMaxSize() else Modifier
        ) { (page, move) ->
            when {
                move != null -> MovePicker(move, journalIds, onDone = { moving = null; revision++ }, onCancel = { moving = null })
                page == NotesView.JournalPages -> JournalTreeRoute(journalSpace, revision, hidden, actions, others = tabs)
                page == NotesView.SavedChats -> SavedChatsRoute(revision, hidden, actions)
                page is NotesView.Page -> key(page.id) { PageRoute(page.id, revision, hidden, actions, journalIds) }
            }
        }

        naming?.let { current ->
            NameInput(current, onDone = { text -> naming = null; if (text.isNotBlank()) submitName(current, text) }, onCancel = { naming = null })
        }

        AnimatedVisibility(
            visible = pendingDelete != null,
            modifier = Modifier.align(Alignment.BottomCenter).padding(LumoSpace.inset),
            enter = fadeIn(tween(LumoMotion.contentFadeMs)) + slideInVertically(tween(LumoMotion.contentFadeMs)) { it / 2 },
            exit = fadeOut(tween(160)) + slideOutVertically(tween(160)) { it / 2 }
        ) {
            UndoBar(label = "“${pendingDelete?.label.orEmpty()}” deleted", onUndo = { deleteJob?.cancel(); pendingDelete = null })
        }
    }
    }
}

/** The page views' taps, each one [NotesControl] (see NotesScreen's dispatch). */
internal class PageActions(
    val open: (String) -> Unit,
    val newPage: (String) -> Unit,
    val rename: (String, String) -> Unit,
    val move: (String) -> Unit,
    val delete: (String, String) -> Unit,
    val control: (NotesControl) -> NotesEffect = { NotesControls.reduce(NotesNav(), it).effect }
)

/** The bottom-docked name field (Inputs dock at the bottom), riding the keyboard. */
@Composable
private fun NameInput(naming: Naming, onDone: (String) -> Unit, onCancel: () -> Unit) {
    var text by remember(naming) { mutableStateOf(naming.initial) }
    val focus = remember { FocusRequester() }
    BackHandler(onBack = onCancel)
    LaunchedEffect(naming) {
        delay(32) // after the field is attached
        runCatching { focus.requestFocus() }
    }
    Box(Modifier.fillMaxSize().background(LumoPalette.Scrim).clickable(onClick = onCancel), contentAlignment = Alignment.BottomCenter) {
        DockedInput(
            value = text,
            onValueChange = { text = it.replace('\n', ' ') },
            onSubmit = { onDone(text) },
            placeholder = naming.placeholder,
            imeAction = ImeAction.Done,
            focusRequester = focus,
            maxLines = 1,
            trailing = { DockedInputButton(Icons.Rounded.Check, "Done", LumoPalette.Tint, LumoPalette.Canvas) { onDone(text) } }
        )
    }
}
