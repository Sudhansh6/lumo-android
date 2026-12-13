package com.sudhansh6.lumo

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.exclude
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.ui.platform.LocalDensity
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

private data class TextRunKey(val date: LocalDate, val afterEmbedPath: String?)

/** Stable composition keys for one day's parts; repeated media paths get an occurrence suffix so keys never collide. */
private fun keyedParts(parts: List<JournalPart>): List<Pair<String, JournalPart>> {
    val seen = HashMap<String, Int>()
    return parts.map { part ->
        val base = when (part) {
            is JournalPart.Text -> "text:${part.afterEmbedPath}"
            is JournalPart.Media -> "media:${part.embed.path}"
            is JournalPart.Block -> "block:${part.span.key}"
        }
        val occurrence = (seen[base] ?: 0) + 1
        seen[base] = occurrence
        "$base#$occurrence" to part
    }
}

/** One lazy row of the feed: a day's sticky heading, one of its parts (a long text run is several chunks), or today's write space. */
private sealed interface FeedRow {
    val key: Any
    val date: LocalDate
    data class Gap(override val date: LocalDate) : FeedRow { override val key get() = "gap:$date" }
    data class Heading(override val date: LocalDate) : FeedRow { override val key get() = date }
    data class Part(
        override val date: LocalDate, val partKey: String, val index: Int, val part: JournalPart,
        val chunk: Int = 0, val chunkText: String = "", val writing: Boolean = false
    ) : FeedRow { override val key get() = "part:$date:$partKey:$chunk" }
    data class WriteSpace(override val date: LocalDate) : FeedRow { override val key get() = "write:$date" }
}

/**
 * The journal (NOTE-2, NOTE-5, NOTE-9): one continuous feed, newest day first. It opens at today's latest
 * note, scrolls through earlier days with each date sticky at the top, loads days a page at a time, and a
 * Today chip returns from anywhere. The first tab of Notes (U28's [NotesScreen] hosts it beside the Spaces).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun JournalTab(onClose: () -> Unit, active: Boolean = true, sheetOpen: Boolean = active,
                        focus: Focus? = null, header: (@Composable () -> Unit)? = null, onChats: (() -> Unit)? = null) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val list = rememberLazyListState()
    val focusManager = LocalFocusManager.current
    var journal by remember { mutableStateOf(Journal()) }
    var index by remember { mutableStateOf<List<JournalDayInfo>>(emptyList()) }
    var loadedCount by remember { mutableIntStateOf(JournalDays.PAGE_DAYS) }
    var ready by remember { mutableStateOf(false) }
    var focusRequest by remember { mutableIntStateOf(0) }
    var activeKey by remember { mutableStateOf<Pair<TextRunKey, Int>?>(null) }
    var activeActions by remember { mutableStateOf<EditorActions?>(null) }
    var slashQuery by remember { mutableStateOf<String?>(null) }
    var mediaRefresh by remember { mutableIntStateOf(0) }
    var pendingDelete by remember { mutableStateOf<JournalEmbed?>(null) }
    val pendingEdits = remember { mutableMapOf<TextRunKey, String>() }
    val saveJobs = remember { mutableMapOf<TextRunKey, Job>() }
    // A long run keeps the chunk split it was shown with while it's edited, so typing never moves a boundary.
    val chunkPlans = remember { mutableMapOf<TextRunKey, List<String>>() }
    var deleteJob by remember { mutableStateOf<Job?>(null) }
    var thisMonthOnly by remember { mutableStateOf(false) }
    val visible by rememberUpdatedState(active)
    val loadLock = remember { Mutex() }

    val today = LocalDate.now()
    val days = JournalDays.days(index, today, thisMonthOnly)
    val loadedDays = days.take(loadedCount)

    // A drag that starts on text belongs to the text (selection, caret, scrolling the page), never to the
    // sheet: its leftover downward pull is swallowed here before the sheet's pull-to-close sees it.
    val pressOnText = remember { booleanArrayOf(false) }
    val textOwnsDrag = remember {
        object : NestedScrollConnection {
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource) =
                if (pressOnText[0]) available else Offset.Zero
            override suspend fun onPostFling(consumed: Velocity, available: Velocity) =
                if (pressOnText[0]) available else Velocity.Zero
        }
    }
    // Always composed under the sheet; Back belongs to Notes only while the sheet is open.
    BackHandler(enabled = active, onBack = onClose)
    // Registered later, so it wins: Back first closes the "/" menu, then the sheet.
    BackHandler(enabled = active && slashQuery != null) { slashQuery = null }

    fun mergePending(source: Journal): Journal = pendingEdits.entries.fold(source) { current, (key, text) ->
        current.replaceTextRun(key.date, key.afterEmbedPath, text)
    }
    /** The loaded page of a whole document the store handed back. */
    fun page(source: Journal): Journal = mergePending(source.only(JournalDays.days(index, LocalDate.now(), false).take(loadedCount).toSet()))

    // The month filter only changes which of the loaded days are shown. An interrupted jump must
    // never leave newly unfiltered headings on screen without their bodies. Paging and jumps share
    // one monotonically growing window so a slower page load cannot replace a newer jump's rows.
    fun persistText(key: TextRunKey, text: String): Journal = if (focus == null)
        NoteStore.saveTextRun(context, key.date, key.afterEmbedPath, text)
    else FocusJournalStore.save(context.filesDir, focus.id, key.date, key.afterEmbedPath, text)
    fun persistDates(date: LocalDate): Journal = if (focus == null) NoteStore.promoteDates(context, date)
    else FocusJournalStore.promote(context.filesDir, focus.id, date, LocalDate.now())

    suspend fun reload(fresh: Boolean, minimumCount: Int = loadedCount) = loadLock.withLock {
        val count = maxOf(loadedCount, minimumCount)
        val (newIndex, loaded) = withContext(Dispatchers.IO) {
            if (focus != null) {
                val source = FocusJournalStore.read(context.filesDir, focus.id, LocalDate.now())
                val days = JournalDays.index(source)
                return@withContext days to source.only(JournalDays.days(days, LocalDate.now(), thisMonth = false).take(count).toSet())
            }
            if (fresh) NoteStore.ensureToday(context, LocalDate.now()).also { runCatching { NoteStore.reindexPlainOnce(context.applicationContext) } }
            val dayIndex = NoteStore.journalDays(context)
            val dates = JournalDays.days(dayIndex, LocalDate.now(), thisMonth = false).take(count).toSet()
            dayIndex to NoteStore.readDays(context, dates)
        }
        index = newIndex
        journal = mergePending(loaded)
        loadedCount = count
    }

    fun commitDelete(embed: JournalEmbed) {
        // Outlives this screen on purpose: a delete the user didn't undo must complete.
        CoroutineScope(Dispatchers.IO).launch {
            val updated = NoteStore.deleteMedia(context.applicationContext, embed)
            withContext(Dispatchers.Main) { journal = page(updated) }
        }
    }

    fun requestDelete(embed: JournalEmbed) {
        pendingDelete?.let { previous -> deleteJob?.cancel(); commitDelete(previous) }
        pendingDelete = embed
        deleteJob = scope.launch {
            delay(5_000)
            if (pendingDelete == embed) { pendingDelete = null; commitDelete(embed) }
        }
    }

    fun saveText(key: TextRunKey, text: String) {
        journal = journal.replaceTextRun(key.date, key.afterEmbedPath, text)
        pendingEdits[key] = text
        saveJobs[key]?.cancel()
        saveJobs[key] = scope.launch {
            delay(350)
            val saved = withContext(Dispatchers.IO) { persistText(key, text) }
            if (pendingEdits[key] == text) {
                pendingEdits.remove(key)
                saveJobs.remove(key)
                journal = page(saved)
            }
        }
    }

    /** NOTE-3: once a run is left, its date-only lines become @date markers (never mid-typing, so the caret stays put). */
    fun promoteDates(key: TextRunKey, text: String) {
        if (text.lineSequence().none { JournalDates.line(it, LocalDate.now()) != null }) return
        scope.launch {
            saveJobs[key]?.join()
            val before = journal
            val promoted = withContext(Dispatchers.IO) { persistDates(key.date) }
            if (promoted.only(setOf(key.date)) != before.only(setOf(key.date))) { chunkPlans.clear(); reload(fresh = false) }
        }
    }

    fun chunksFor(key: TextRunKey, text: String): List<String> {
        chunkPlans[key]?.takeIf { it.joinToString("\n") == text }?.let { return it }
        return JournalDays.chunks(text).also { chunkPlans[key] = it }
    }

    // The feed: each loaded day newest first; today's last text run is where writing continues.
    val rows = buildList {
        for (date in loadedDays) {
            // Today always has a line to type on, even before its @date marker exists (NOTE-3).
            val parts = journal.parts(date).ifEmpty { if (date == today) listOf(JournalPart.Text(today, null, "", 0, 0)) else emptyList() }
            val writingKey = if (date == today) parts.filterIsInstance<JournalPart.Text>().lastOrNull()?.let { TextRunKey(it.date, it.afterEmbedPath) } else null
            add(FeedRow.Gap(date)) // Section spacing scrolls off; it is not part of the pinned heading.
            add(FeedRow.Heading(date))
            keyedParts(parts).forEachIndexed { i, (partKey, part) ->
                if (part is JournalPart.Text) {
                    val runKey = TextRunKey(part.date, part.afterEmbedPath)
                    val writing = runKey == writingKey
                    if (part.text.isEmpty() && !writing) return@forEachIndexed
                    val chunks = chunksFor(runKey, part.text)
                    chunks.forEachIndexed { c, text -> add(FeedRow.Part(date, partKey, i, part, c, text, writing && c == chunks.lastIndex)) }
                } else add(FeedRow.Part(date, partKey, i, part))
            }
            if (date == today) add(FeedRow.WriteSpace(date))
        }
    }
    val currentRows by rememberUpdatedState(rows)
    val renderedJournal by rememberUpdatedState(journal)
    val renderedDays by rememberUpdatedState(loadedDays)
    val minClearance = with(LocalDensity.current) { NoteType.bottomClearance.roundToPx() }
    val lastDay = days.lastOrNull()?.takeIf { days.size > 1 && it == loadedDays.lastOrNull() }
    val renderedLastDay by rememberUpdatedState(lastDay)
    val bottomPx by remember(list, lastDay, minClearance) {
        derivedStateOf { journalEndClearance(list.layoutInfo, lastDay, minClearance) }
    }

    /** Today's latest note in view: the journal opens here and the Today chip returns here. */
    suspend fun showToday(animated: Boolean) {
        if (animated) list.animateScrollToItem(0) else list.scrollToItem(0)
        val latest = currentRows.indexOfLast { it.date == today && it is FeedRow.Part }
        val lastVisible = list.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: return
        if (latest > lastVisible) {
            list.scrollToItem(latest)
            list.scrollBy(-list.layoutInfo.viewportSize.height / 2f)
        }
    }

    /** [date]'s heading in view (or the nearest older day; the oldest when it predates the journal). */
    suspend fun showDay(date: LocalDate) {
        thisMonthOnly = false
        // Wait for the rendered rows, not an arbitrary frame. Resolve the target from that same
        // feed so an edit that removes or moves a day during the jump cannot strand the request.
        suspend fun landing(): IndexedValue<LocalDate> {
            while (true) {
                val all = snapshotFlow {
                    JournalDays.days(index, LocalDate.now(), thisMonthOnly).takeIf {
                        renderedJournal == journal && renderedDays == it.take(loadedCount)
                    }
                }.filterNotNull().first()
                val count = JournalDays.loadedFor(all, date, loadedCount)
                if (count > loadedCount) { reload(fresh = false, minimumCount = count); continue }
                val target = all.firstOrNull { it <= date } ?: all.last()
                return IndexedValue(currentRows.indexOfFirst { it.key == target }, target)
            }
        }
        val at = landing()
        list.scrollToItem(at.index)
        // A distant jump can be the first measure of a short final day. Allow its new end inset to
        // be applied before positioning the requested heading again.
        if (journalPinnedDay(list.layoutInfo) != at.value) {
            snapshotFlow {
                val layout = list.layoutInfo
                layout.afterContentPadding >= journalEndClearance(layout, renderedLastDay, minClearance)
            }.first { it }
            list.scrollToItem(landing().index)
        }
    }

    val control = LocalNotesControl.current
    val dayRequest by NotesRoute.days.collectAsState()
    // One consumer, after the visit's reload. Covering the journal with a page is not a new sheet
    // visit. Leave a request pending until its scroll completes; a newer request cancels the old one.
    LaunchedEffect(sheetOpen) {
        if (!sheetOpen && ready) return@LaunchedEffect
        reload(fresh = true)
        ready = true
        if (!sheetOpen) return@LaunchedEffect
        landJournalVisit(snapshotFlow { visible to dayRequest.takeIf { focus == null } }, ::showDay, NotesRoute::consumeDay) {
            withFrameNanos { }
            showToday(animated = false)
        }
    }

    // NOTE-6: a Write-pill open lands on today with the cursor at its end and the keyboard up.
    val writeIntent = LocalNotesWriteIntent.current
    LaunchedEffect(writeIntent) {
        if (writeIntent == 0 || !active) return@LaunchedEffect
        snapshotFlow { ready }.first { it }
        showToday(animated = false)
        withFrameNanos { }
        focusRequest++
    }

    // NOTE-5: the next page of days loads as the reader nears the end of the loaded ones.
    LaunchedEffect(list) {
        snapshotFlow { list.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }.collect { last ->
            val total = JournalDays.days(index, LocalDate.now(), thisMonthOnly).size
            if (ready && last >= currentRows.size - 6 && loadedCount < total) {
                reload(fresh = false, minimumCount = loadedCount + JournalDays.PAGE_DAYS)
            }
        }
    }

    LaunchedEffect(ready) {
        if (!ready || focus != null) return@LaunchedEffect
        LumoBus.events.collect { event ->
            when (event.type) {
                "note.saved" -> { reload(fresh = true); mediaRefresh++ }
                "transcript.ready" -> {
                    val path = event.payload["path"].orEmpty()
                    val text = event.payload["text"].orEmpty()
                    if (path.isNotBlank()) {
                        val latest = withContext(Dispatchers.IO) { NoteStore.transcriptReady(context, path, text) }
                        journal = page(latest)
                    }
                    mediaRefresh++
                }
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            saveJobs.values.forEach(Job::cancel); saveJobs.clear()
            // The pager can dispose the journal mid-typing: save what the debounce hadn't, instead of dropping it.
            val unsaved = pendingEdits.toMap()
            pendingEdits.clear()
            if (unsaved.isNotEmpty()) CoroutineScope(Dispatchers.IO).launch {
                unsaved.forEach { (key, text) -> persistText(key, text) }
                unsaved.keys.map { it.date }.distinct().forEach { persistDates(it) }
            }
            pendingDelete?.let { deleteJob?.cancel(); commitDelete(it) }
        }
    }

    // The month at the top of the feed (the month chip shows it); the Today chip once today has scrolled away.
    val topDate by remember(list, today) { derivedStateOf { journalPinnedDay(list.layoutInfo) ?: today } }
    val awayFromToday = topDate != today
    // Edge-to-edge window: the IME inset already counts the navigation bar this sheet extends under.
    // SRCH-8: the one IME source (adjustResize, no fullscreen flag), applied once here.
    val imeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0

    Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.ime.exclude(WindowInsets.navigationBars))) {
        Column(Modifier.fillMaxSize()) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = NoteType.gutter).padding(top = LumoSpace.small, bottom = LumoSpace.tight),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(focus?.title ?: "Journal", style = LumoType.pageTitle, color = LumoPalette.Label, modifier = Modifier.weight(1f), maxLines = 1)
                if (onChats != null) androidx.compose.material3.TextButton(onClick = onChats) { Text("Chats") }
                if (ready) MonthChip(
                    current = YearMonth.from(topDate),
                    months = JournalDays.months(index),
                    thisMonthOnly = thisMonthOnly,
                    onThisMonth = { on ->
                        if (control(NotesControl.ThisMonth) == NotesEffect.ToggleThisMonth) {
                            thisMonthOnly = on; scope.launch { showToday(animated = false) }
                        }
                    },
                    // Every month does the same thing: the journal scrolls to its latest day (never a month page).
                    onPick = { month -> if (focus == null) control(NotesControl.Month(month.month, month.latest)) else scope.launch { showDay(month.latest) } }
                )
            }
            header?.invoke()
            Box(Modifier.weight(1f).fillMaxWidth()) {
                if (ready) JournalFeed(
                    rows = rows,
                    list = list,
                    bottomPadding = with(LocalDensity.current) { bottomPx.toDp() },
                    modifier = Modifier.fillMaxSize().observePress { pressOnText[0] = false }.nestedScroll(textOwnsDrag)
                ) { row ->
                    when (row) {
                        is FeedRow.Gap -> Spacer(Modifier.height(LumoSpace.section))
                        is FeedRow.Heading -> DateHeading(row.date, today)
                        is FeedRow.WriteSpace -> Spacer(
                            // Tapping the empty page below today's last line keeps writing, like a paper page.
                            Modifier.fillMaxWidth().heightIn(min = NoteType.editorMinHeight)
                                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { focusRequest++ }
                        )
                        is FeedRow.Part -> when (val part = row.part) {
                            is JournalPart.Text -> {
                                val runKey = TextRunKey(part.date, part.afterEmbedPath)
                                val editorKey = runKey to row.chunk
                                val pending = pendingDelete
                                if (pending != null && part.afterEmbedPath == pending.path) {
                                    // Undo window: the deleted note's transcript goes with it; the rest of this
                                    // run stays visible but read-only until the delete commits or is undone.
                                    if (row.chunk == 0) withoutLeadingTranscript(part.text).takeIf(String::isNotBlank)?.let { ReadOnlyBody(JournalParser.splitLines(it)) }
                                } else JournalTextEditor(
                                    key = editorKey,
                                    text = row.chunkText,
                                    hint = if (row.writing) "Write, or type / for blocks" else null,
                                    focusRequest = if (row.writing) focusRequest else 0,
                                    onTextChange = { text ->
                                        val plan = (chunkPlans[runKey] ?: listOf(part.text)).toMutableList()
                                        if (row.chunk < plan.size) plan[row.chunk] = text
                                        chunkPlans[runKey] = plan
                                        saveText(runKey, plan.joinToString("\n"))
                                    },
                                    onSlash = { slashQuery = it },
                                    onFocus = { actions -> activeKey = editorKey; activeActions = actions },
                                    onBlur = {
                                        if (activeKey == editorKey) { activeKey = null; activeActions = null; slashQuery = null }
                                        promoteDates(runKey, journal.parts(runKey.date).filterIsInstance<JournalPart.Text>().firstOrNull { it.afterEmbedPath == runKey.afterEmbedPath }?.text.orEmpty())
                                    },
                                    onPress = { pressOnText[0] = true }
                                )
                            }
                            is JournalPart.Media -> if (part.embed != pendingDelete) {
                                val next = journal.parts(row.date).getOrNull(row.index + 1) as? JournalPart.Text
                                val hasTranscript = next?.afterEmbedPath == part.embed.path &&
                                    next.text.lineSequence().firstOrNull().orEmpty().isNotBlank()
                                when (part.embed.kind) {
                                    NoteKind.VOICE -> VoiceBlock(part.embed, hasTranscript, mediaRefresh) { requestDelete(part.embed) }
                                    NoteKind.VIDEO -> VideoBlock(part.embed, hasTranscript, mediaRefresh) { requestDelete(part.embed) }
                                    NoteKind.TEXT -> Unit
                                }
                            }
                            is JournalPart.Block -> NoteBlockView(part.span.block)
                        }
                    }
                }
                // Away from today (scrolled or jumped to an earlier day): one tap back to today's latest note.
                androidx.compose.animation.AnimatedVisibility(
                    visible = ready && awayFromToday,
                    modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = LumoSpace.inset),
                    enter = fadeIn(tween(LumoMotion.contentFadeMs)),
                    exit = fadeOut(tween(LumoMotion.contentFadeMs))
                ) {
                    TodayChip {
                        if (control(NotesControl.Today) == NotesEffect.ScrollToToday) { focusManager.clearFocus(); scope.launch { showToday(animated = true) } }
                    }
                }
            }
            if (imeVisible) EditorDock(activeActions, slashQuery, onSlashClosed = { slashQuery = null }, personalDestinations = focus == null)
        }
        AnimatedVisibility(
            visible = pendingDelete != null,
            modifier = Modifier.align(Alignment.BottomCenter).padding(LumoSpace.inset),
            enter = fadeIn(tween(LumoMotion.contentFadeMs)) + slideInVertically(tween(LumoMotion.contentFadeMs)) { it / 2 },
            exit = fadeOut(tween(160)) + slideOutVertically(tween(160)) { it / 2 }
        ) {
            UndoBar(
                label = if (pendingDelete?.kind == NoteKind.VIDEO) "Video note deleted" else "Voice note deleted",
                onUndo = { deleteJob?.cancel(); pendingDelete = null }
            )
        }
    }
}

/** One initial landing per sheet visit, not per foreground page; only acknowledge a completed jump. */
internal suspend fun landJournalVisit(
    requests: Flow<Pair<Boolean, LocalDate?>>, showDay: suspend (LocalDate) -> Unit,
    consume: (LocalDate) -> Unit, showToday: suspend () -> Unit
) {
    var landOnOpen = true
    requests.collectLatest { (visible, day) ->
        if (!visible) return@collectLatest
        if (day != null) {
            showDay(day)
            landOnOpen = false
            consume(day)
        } else if (landOnOpen) {
            showToday()
            landOnOpen = false
        }
    }
}

/** Read the very header Compose placed at the pin line, not an index into a potentially newer row list. */
internal fun journalPinnedDay(layout: LazyListLayoutInfo): LocalDate? = layout.visibleItemsInfo.firstOrNull {
    it.key is LocalDate && it.offset <= layout.viewportStartOffset && it.offset + it.size > layout.viewportStartOffset
}?.key as? LocalDate

/** Leave just enough runway to pin a short final day. Never estimate offscreen rows or their heights. */
internal fun journalEndClearance(layout: LazyListLayoutInfo, lastDay: LocalDate?, minimum: Int): Int {
    if (lastDay == null) return minimum
    val visible = layout.visibleItemsInfo
    val start = visible.indexOfFirst { it.key == lastDay }
    if (start < 0 || visible.size - start != layout.totalItemsCount - visible[start].index) return minimum
    var height = 0
    for (i in start until visible.size) height += visible[i].size
    return maxOf(minimum, layout.viewportSize.height - height)
}

/** The lazy feed: day headings stick while their day scrolls under them; content keeps a 640 dp measure. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun JournalFeed(rows: List<FeedRow>, list: LazyListState, bottomPadding: Dp, modifier: Modifier, row: @Composable ColumnScope.(FeedRow) -> Unit) {
    LazyColumn(modifier, state = list, contentPadding = PaddingValues(bottom = bottomPadding)) {
        rows.forEach { item ->
            if (item is FeedRow.Heading) stickyHeader(key = item.key, contentType = "head") { Measure(Modifier.background(LumoPalette.Canvas)) { row(item) } }
            else item(key = item.key, contentType = if (item is FeedRow.Part) item.part::class.simpleName else item::class.simpleName) { Measure { row(item) } }
        }
    }
}

@Composable
private fun Measure(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Box(modifier.fillMaxWidth().padding(horizontal = NoteType.gutter), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = NoteType.readingWidth).fillMaxWidth(), content = content)
    }
}

@Composable
private fun DateHeading(date: LocalDate, today: LocalDate) {
    val days = ChronoUnit.DAYS.between(date, today)
    val primary = when {
        days == 0L -> "Today"
        days == 1L -> "Yesterday"
        days in 2..6 -> date.format(DateTimeFormatter.ofPattern("EEEE", Locale.getDefault()))
        date.year == today.year -> date.format(DateTimeFormatter.ofPattern("MMMM d", Locale.getDefault()))
        else -> date.format(DateTimeFormatter.ofPattern("MMMM d, yyyy", Locale.getDefault()))
    }
    val secondary = if (days in 0..1) date.format(DateTimeFormatter.ofPattern("EEE, MMM d", Locale.getDefault())) else null
    // The 28 dp before this heading belongs to the scrolling section gap, not the pinned surface.
    Column(Modifier.fillMaxWidth().padding(bottom = LumoSpace.headerToGroup)) {
        Row {
            Text(primary, Modifier.alignByBaseline(), style = LumoType.title1, color = LumoPalette.Label2)
            if (secondary != null) Text(
                secondary,
                Modifier.alignByBaseline().padding(start = LumoSpace.compact).weight(1f, fill = false),
                style = LumoType.footnote, color = LumoPalette.Label3
            )
        }
        Box(Modifier.padding(top = LumoSpace.compact).fillMaxWidth().height(LumoSpace.hairline).background(LumoPalette.Separator))
    }
}

@Composable
internal fun UndoBar(label: String, onUndo: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(LumoRadii.insetGroup)).background(LumoPalette.Elevated)
            .padding(start = LumoSpace.inset, end = LumoSpace.tight),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        // The label wraps (weight) so a long one never pushes Undo off-screen at large font scales.
        Text(label, Modifier.weight(1f).padding(vertical = LumoSpace.small), style = LumoType.callout, color = LumoPalette.Label)
        LumoComponents.PillButton("Undo", LumoComponents.PillVariant.Quiet, onUndo)
    }
}

/** "Today" pill shown once today has scrolled away; tap returns to today's latest note. */
@Composable
private fun TodayChip(onClick: () -> Unit) {
    // The shared Secondary pill; it floats over journal text, so its translucent fill sits on an opaque base.
    LumoComponents.PillButton(
        "Today", LumoComponents.PillVariant.Secondary, onClick,
        Modifier.clip(CircleShape).background(LumoPalette.Elevated),
        leadingIcon = NoteIcons.up
    )
}
