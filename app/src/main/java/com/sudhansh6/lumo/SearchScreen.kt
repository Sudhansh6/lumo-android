package com.sudhansh6.lumo

import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.key
import java.time.Instant
import androidx.compose.runtime.setValue
import java.time.LocalDate
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.style.TextAlign
import android.Manifest
import android.content.Intent
import android.provider.AlarmClock
import android.widget.ImageView
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

private data class SearchFrame(
    val plan: SearchPlan, val apps: List<SearchHit>, val hits: List<SearchHit>, val answer: InstantAnswer?,
    val indexed: Boolean = false,
)

/**
 * Search: the input docks at the bottom (DESIGN_TOKENS "Inputs dock at the bottom") and everything grows
 * upward from it, nearest the thumb first. Before typing it shows local suggestions only: apps from Lumo's
 * launch log, quick actions, recent searches. Empty groups hide.
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun SearchScreen(
    initialQuery: String,
    onClose: () -> Unit,
    onOpenSettings: () -> Unit = {},
    onNewNote: () -> Unit = {},
    /** Ask's saved chats, reachable without asking anything first. */
    onPastChats: () -> Unit = {},
    /**
     * Focused (keyboard up) on arrival only when the user tapped an input to get here (Home's bar); a swipe
     * arrives unfocused. Read once per visit, when the page first becomes active (the shell re-keys Search
     * on the way back Home, so each visit decides afresh).
     */
    initialFocus: Boolean = false,
    /** H: the "New note: '<text>'" row. */
    onNoteWith: (String) -> Unit = {}
) {
    val context = LocalContext.current
    val focusRequester = remember { FocusRequester() }
    val input = rememberDockedInputState()
    var permissionVersion by remember { mutableStateOf(0) }
    var appVersion by remember { mutableStateOf(0) }
    var indexVersion by remember { mutableStateOf(0) }
    val permissionRequest = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { permissionVersion++ }
    val focusId by FocusRuntime.active.collectAsState()
    // Losing or switching Focus should not silently rerun a private query in a different scope.
    var query by remember(focusId) { mutableStateOf(initialQuery) }
    var composing by remember(focusId) { mutableStateOf(false) }
    var explicitSearch by remember(focusId) { mutableStateOf<SearchTyping.ExplicitSearch?>(null) }
    val focusModels by FocusRuntime.models.collectAsState()
    val focusModel = focusId?.let { focusModels[it] }
    val focusTitle = focusModel?.focus?.title
    var allSources by remember(focusId) { mutableStateOf(false) }
    val scoped = focusId != null && !allSources
    // Resolve source grants once per collection revision, not once per keystroke.
    var focusIds by remember(focusId, focusModel, scoped, permissionVersion) {
        mutableStateOf<Set<String>?>(null)
    }
    LaunchedEffect(focusId, focusModel, scoped, permissionVersion) {
        val id = focusId ?: return@LaunchedEffect
        if (scoped) focusIds = withContext(Dispatchers.IO) {
            FocusSearch.indexIds(FocusSearch.items(context, id))
        }
    }
    val answerRates by AnswerRates.table.collectAsState()
    var answerZonesReady by remember { mutableStateOf(false) }
    val list = rememberLazyListState()
    var frame by remember { mutableStateOf<SearchFrame?>(null) }
    var positioned by remember { mutableStateOf<Triple<String, String?, Boolean>?>(null) }
    var answerNow by remember { mutableStateOf(LumoTime.now().toInstant()) }
    var suggestedApps by remember { mutableStateOf<List<SearchHit>>(emptyList()) }
    var recents by remember { mutableStateOf<List<String>>(emptyList()) }
    val scope = rememberCoroutineScope()

    BackHandler(onBack = onClose)

    // Search opens on its zero state with the bar unfocused: no keyboard until the user taps the bar. Never on
    // composition (F: the shell pre-composes Search off-screen). [initialFocus] is decided once, on arrival.
    val keyboard = LocalSoftwareKeyboardController.current
    val pageActive = LocalPageActive.current
    val draftWork = SearchTyping.work(query, composing, explicitSearch)
    val plan = if (!pageActive || draftWork == SearchTyping.Work.HOLD || (scoped && focusIds == null)) null else SearchPlan(
        query.trim(), focusId, focusIds.takeIf { scoped }, scoped, permissionVersion, indexVersion, appVersion, draftWork,
        explicitSearch?.takeIf { it.text == query.trim() }?.revision ?: 0,
    )
    val currentPlan by rememberUpdatedState(plan)
    val visibleFrame = frame?.takeIf { result -> plan != null && result.plan.sameScopeAndDraft(plan) }
    val answer = visibleFrame?.answer
    val focusOnArrival by rememberUpdatedState(initialFocus)
    var arrived by remember { mutableStateOf(false) }
    // R16: the keyboard takes the first Back for itself. When it goes down while Search is still the page at rest and
    // Lumo is in front, and Lumo didn't hide it (a tap or a drag on the results), that was Back: close Search too.
    val imeUp = WindowInsets.isImeVisible
    val stillHere by rememberUpdatedState(pageActive)
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    var imeWasUp by remember { mutableStateOf(false) }
    LaunchedEffect(imeUp) {
        if (imeUp) { imeWasUp = true; return@LaunchedEffect }
        if (!imeWasUp) return@LaunchedEffect
        imeWasUp = false
        kotlinx.coroutines.delay(200)
        val lumoHid = android.os.SystemClock.uptimeMillis() - input.dismissedAt < 1_000
        if (!lumoHid && stillHere && lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) onClose()
    }
    LaunchedEffect(pageActive) {
        if (!pageActive || arrived) return@LaunchedEffect
        arrived = true
        if (focusOnArrival) {
            runCatching { focusRequester.requestFocus() }
            keyboard?.show()
        }
    }
    LaunchedEffect(Unit) {
        withContext(Dispatchers.Default) { AnswerTime.prepare() }
        answerZonesReady = true
        withContext(Dispatchers.IO) {
            AnswerRates.prepare(context.applicationContext)
            SearchIndex.catchUp(context)
            SearchIndex.ensurePeriodicCatchUp(context)
        }
    }

    LaunchedEffect(appVersion) {
        withContext(Dispatchers.IO) { SearchRepository.preloadApps(context) }
        suggestedApps = withContext(Dispatchers.IO) { SearchRepository.suggestedApps(context) }
        recents = withContext(Dispatchers.IO) { SearchSuggestions.recents(context) }
    }

    LaunchedEffect(plan, answerRates, answerZonesReady) {
        val request = plan ?: return@LaunchedEffect
        if (request.explicitRevision == 0) delay(SearchTyping.DEBOUNCE_MS)
        val localAnswer = if (request.scoped) null else withContext(Dispatchers.Default) {
            SearchRepository.instantAnswer(request.text, answerRates)
        }
        fun publish(result: SearchFrame) {
            ensureActive()
            if (result.plan.canPublish(currentPlan)) frame = result
        }
        if (request.work == SearchTyping.Work.ANSWER_ONLY) {
            // Exact local calculations remain available even when the draft does not touch the index.
            if (localAnswer != null) publish(SearchFrame(request, emptyList(), emptyList(), localAnswer))
            return@LaunchedEffect
        }
        val previous = frame?.takeIf { it.plan.sameScopeAndDraft(request) }
        val apps = if (request.scoped) emptyList() else withContext(Dispatchers.IO) {
            SearchRepository.instantApps(context, request.text, limit = 4)
        }
        val appOrder = SearchTyping.stableHits(previous?.apps.orEmpty(), apps, keepMissing = false, limit = 4)
        if (previous == null && (appOrder.isNotEmpty() || localAnswer != null)) {
            publish(SearchFrame(request, appOrder, emptyList(), localAnswer))
        }
        val lexical = withContext(Dispatchers.IO) {
            SearchRepository.search(context, request.text, includeApps = false, onlyIds = request.onlyIds)
        }
        val stable = SearchTyping.stableHits(emptyList(), lexical, keepMissing = false)
        // Same-draft refresh waits for its merge; semantic-only rows don't flash out between stages.
        if (previous?.indexed != true) publish(SearchFrame(request, appOrder, stable, localAnswer, indexed = true))
        val semantic = SearchRepository.withMeaning(context, request.text, lexical, onlyIds = request.onlyIds)
        val combined = SearchTyping.stableHits(stable, semantic, keepMissing = true)
        val ordered = SearchTyping.stableHits(previous?.hits.orEmpty(), combined, keepMissing = false)
        publish(SearchFrame(request, appOrder, ordered, localAnswer, indexed = true))
    }

    LaunchedEffect(Unit) {
        LumoBus.events.collect { event ->
            when {
                event.type == "time.tick" || event.type == "clock.changed" -> answerNow = LumoTime.now().toInstant()
                event.type == "apps.changed" -> appVersion++
                event.type == WEB_SOURCES_EVENT -> permissionVersion++
                event.type == "calendar.changed" -> indexVersion++
                event.type.startsWith("note.") || event.type == "transcript.ready" -> {
                    val id = event.payload["id"]
                    if (id != null) {
                        withContext(Dispatchers.IO) { NoteStore.loadBlock(context, id)?.let { SearchIndex.upsert(context, it) } }
                        indexVersion++
                    }
                }
                event.type.startsWith("context.") || event.type.startsWith("memory.") ||
                    event.type == "notes.synced" || event.type == "notes.imported" -> {
                    withContext(Dispatchers.IO) { SearchIndex.catchUp(context) }
                    indexVersion++
                }
            }
        }
    }

    val appHits = visibleFrame?.apps.orEmpty()
    val otherHits = PhoneSearch.withoutRepeatedApps(visibleFrame?.hits.orEmpty().filterNot { it.source == "apps" }, appHits)
    // Anchor only the first shown frame, not a late app/answer/semantic update.
    LaunchedEffect(visibleFrame?.plan?.anchor) {
        val anchor = visibleFrame?.plan?.anchor ?: return@LaunchedEffect
        if (positioned != anchor) { list.scrollToItem(0); positioned = anchor }
    }

    fun keepRecent(q: String) {
        if (focusId != null) return
        SearchSuggestions.recordSearch(context, q)
        recents = SearchSuggestions.withRecent(recents, q)
    }

    // Notes and journal results open in Notes (page, or the journal at that day); media stays in Lumo's player.
    fun openAvailable(hit: SearchHit) {
        fun rememberQuery() { if (query.isNotBlank()) keepRecent(query) }
        when {
            SearchOpen.isPage(hit) && NotesRoute.open(hit.id) -> { rememberQuery(); onClose() }
            SearchOpen.isJournal(hit) -> scope.launch {
                rememberQuery()
                val day = withContext(Dispatchers.IO) { SearchOpen.day(hit, { id -> NoteStore.loadBlock(context, id)?.createdAt }) }
                NotesRoute.openDay(day ?: LocalDate.now())
                onClose()
            }
            else -> if (SearchRepository.launch(context, hit)) rememberQuery()
                    else Toast.makeText(context, "Couldn't open this result.", Toast.LENGTH_SHORT).show()
        }
    }

    fun open(hit: SearchHit) {
        input.dismiss() // the opened page (Settings, a note, an app) never inherits Search's keyboard
        val id = focusId
        if (!scoped || id == null) {
            openAvailable(hit)
            return
        }
        scope.launch {
            val present = withContext(Dispatchers.IO) {
                hit.id in FocusSearch.indexIds(FocusSearch.items(context, id))
            }
            if (FocusRuntime.active.value != id) return@launch
            if (present) openAvailable(hit)
            else Toast.makeText(context, "This result is no longer available in this Focus.", Toast.LENGTH_SHORT).show()
        }
    }

    fun current(result: SearchPlan): Boolean =
        !composing && result.permissions == permissionVersion && result.text == query.trim() &&
            result.focusId == FocusRuntime.active.value && result.scoped == (result.focusId != null && !allSources)

    fun ask(q: String) {
        if (q.isBlank() || composing) return
        input.dismiss()
        keepRecent(q)
        LumoBus.publish("ask", "text" to q)
    }

    fun search() {
        if (query.isBlank()) { input.dismiss(); return }
        explicitSearch = SearchTyping.explicitSearch(query, composing, explicitSearch) ?: return
        input.dismiss()
    }

    Column(Modifier.fillMaxSize()) {
        // reverseLayout: the first item sits directly above the input; later items stack upward.
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth().dismissesDockedInput(input),
            state = list,
            reverseLayout = true,
            contentPadding = PaddingValues(horizontal = LumoSpace.inset, vertical = LumoSpace.compact),
            // Bottom: a short result list packs against the field. spacedBy's default (Top) put it at
            // the top of the screen, far from the field and off-screen while the window panned (QA Q1).
            verticalArrangement = Arrangement.spacedBy(LumoSpace.small, Alignment.Bottom)
        ) {
            if (query.isBlank()) {
                if (!scoped && suggestedApps.isNotEmpty()) item(key = "zero-apps") { AppsRow(suggestedApps, appVersion, ::open) }
                if (!scoped && recents.isNotEmpty()) item(key = "zero-recents") {
                    RecentSearches(
                        recents,
                        onPick = { query = it },
                        onClear = { SearchSuggestions.clearRecents(context); recents = emptyList() }
                    )
                }
            } else if (visibleFrame != null) {
                if (!scoped) answer?.let { value -> item(key = "instant-answer") { key(query) { AnswerView(value, answerRates, answerNow) } } }
                if (appHits.isNotEmpty()) item(key = "apps-row") {
                    AppsRow(appHits, appVersion) { if (current(visibleFrame.plan)) open(it) }
                }
                items(otherHits, key = { it.id }) { hit ->
                    SearchResultRow(hit, visibleFrame.plan.text) { if (current(visibleFrame.plan)) open(hit) }
                }
                if (visibleFrame.indexed && (scoped || answer == null) && otherHits.isEmpty() && appHits.isEmpty()) item(key = "empty") {
                    LumoComponents.EmptyState(
                        when {
                            !scoped -> "No results for \u201c${query.trim()}\u201d"
                            focusModel == null || focusModel.gathering -> "Still gathering items for this Focus"
                            focusModel.unavailable -> "Couldn’t load items for this Focus"
                            else -> "No matches in ${focusTitle ?: "this Focus"}"
                        },
                        modifier = Modifier.padding(vertical = LumoSpace.inset),
                        icon = LumoIcons.search
                    )
                }
                if (visibleFrame.indexed && !scoped && needsPermission(context)) item(key = "permission") {
                    LumoComponents.InsetGroup {
                        LumoComponents.ListRow("Enable calendar, contacts and file search", leadingIcon = LumoIcons.calendar, chevron = true, onClick = {
                            permissionRequest.launch(arrayOf(Manifest.permission.READ_CALENDAR, Manifest.permission.READ_CONTACTS, Manifest.permission.READ_EXTERNAL_STORAGE))
                        })
                    }
                }
                // The demo's Web group: the query as a web search in the default browser (nothing leaves through Lumo).
                if (visibleFrame.indexed && !scoped) item(key = "web") {
                    val browser = remember { WebSearch.browserName(context) }
                    Column {
                        LumoComponents.SectionHeader("Web", Modifier.padding(start = LumoSpace.tight))
                        LumoComponents.InsetGroup {
                            LumoComponents.ListRow("Search the web for \u201c${query.trim()}\u201d", subtitle = "Opens in ${browser ?: "your browser"}",
                                leadingIcon = LumoIcons.search, onClick = {
                                    if (current(visibleFrame.plan)) {
                                        val text = visibleFrame.plan.text
                                        if (WebSearch.open(context, text)) keepRecent(text)
                                        else Toast.makeText(context, "No browser to open this in.", Toast.LENGTH_SHORT).show()
                                    }
                                })
                        }
                    }
                }
                if (visibleFrame.indexed && !scoped) item(key = "query-note") {
                    LumoComponents.ListRow("New note with this text", leadingIcon = LumoIcons.note, onClick = {
                        if (current(visibleFrame.plan)) { input.dismiss(); onNoteWith(visibleFrame.plan.text) }
                    })
                }
            }
        }
        if (focusId != null) Row(
            Modifier.fillMaxWidth().padding(horizontal = LumoSpace.inset),
            verticalAlignment = Alignment.CenterVertically
        ) {
            LumoComponents.SectionHeader(
                if (scoped) "Scope · ${focusTitle ?: "this Focus"}" else "Scope · all sources",
                Modifier.weight(1f)
            )
            LumoComponents.PillButton(
                if (scoped) "Search everywhere" else "Back to Focus",
                LumoComponents.PillVariant.Quiet,
                onClick = { allSources = !allSources }
            )
        }
        // Keep the drawer controls immediately above the field in its own compact row, not several
        // screens above it in the reversed results list. The same dock raises them above the IME.
        if (query.isBlank() && !scoped) {
            SearchQuickActions(
                onSettings = { input.dismiss(); onOpenSettings() },
                onNote = { input.dismiss(); onNewNote() },
                onHistory = { input.dismiss(); onPastChats() },
                onTimer = {
                    input.dismiss()
                    runCatching { context.startActivity(Intent(AlarmClock.ACTION_SET_TIMER).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                },
            )
        }
        if (query.isNotBlank()) {
            val emphasizeAgent = SearchTyping.looksLikeRequest(query)
            Row(Modifier.fillMaxWidth().padding(horizontal = LumoSpace.inset),
                horizontalArrangement = Arrangement.spacedBy(LumoSpace.compact, Alignment.End)) {
                LumoComponents.PillButton("Search", LumoComponents.PillVariant.Secondary, ::search, enabled = !composing)
                LumoComponents.PillButton("Ask Agent",
                    if (emphasizeAgent) LumoComponents.PillVariant.Primary else LumoComponents.PillVariant.Quiet,
                    { ask(query.trim()) }, enabled = !composing)
            }
        }
        DockedInput(
            value = query,
            onValueChange = { value ->
                query = value
                if (explicitSearch?.text != value.trim()) explicitSearch = null
            },
            // IME Search performs a local lookup. Only the labelled Agent button submits a prompt.
            onSubmit = ::search,
            placeholder = "Search or ask",
            state = input,
            leading = { Icon(LumoIcons.search, null, tint = LumoPalette.Label3, modifier = Modifier.size(LumoSpace.iconRow)) },
            imeAction = ImeAction.Search,
            focusRequester = focusRequester,
            maxLines = 3,
            inputLabel = "Search or ask",
            onImeComposition = { composing = it },
        )
    }
}

@Composable
private fun SearchQuickActions(
    onSettings: () -> Unit,
    onNote: () -> Unit,
    onHistory: () -> Unit,
    onTimer: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = LumoSpace.inset),
        horizontalArrangement = Arrangement.spacedBy(LumoSpace.tight)
    ) {
        SearchQuickAction("Settings", "Lumo settings", LumoIcons.settings, Modifier.weight(1f), onSettings)
        SearchQuickAction("New note", "New note", LumoIcons.note, Modifier.weight(1f), onNote)
        SearchQuickAction("Past chats", "Past chats", AskIcons.history, Modifier.weight(1f), onHistory)
        SearchQuickAction("Timer", "Set a timer", LumoIcons.timer, Modifier.weight(1f), onTimer)
    }
}

@Composable
private fun SearchQuickAction(label: String, action: String, icon: ImageVector, modifier: Modifier, onClick: () -> Unit) {
    androidx.compose.material3.Surface(
        modifier.heightIn(min = LumoSpace.rowHeight)
            .clip(RoundedCornerShape(LumoRadii.insetGroup))
            .clickable(role = Role.Button, onClickLabel = action, onClick = onClick),
        shape = RoundedCornerShape(LumoRadii.insetGroup),
        color = LumoPalette.Group,
        contentColor = LumoPalette.Label
    ) {
        Column(
            Modifier.padding(horizontal = LumoSpace.tight, vertical = LumoSpace.compact),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(LumoSpace.tight, Alignment.CenterVertically)
        ) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
            Text(label, style = LumoType.caption, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun AppsRow(apps: List<SearchHit>, iconVersion: Int, onOpen: (SearchHit) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = LumoSpace.compact), horizontalArrangement = Arrangement.SpaceEvenly) {
        apps.forEach { hit -> SearchAppTile(hit, iconVersion) { onOpen(hit) } }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RecentSearches(recents: List<String>, onPick: (String) -> Unit, onClear: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = LumoSpace.compact), verticalArrangement = Arrangement.spacedBy(LumoSpace.headerToGroup)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            LumoComponents.SectionHeader("Recent", Modifier.weight(1f).padding(start = LumoSpace.tight))
            LumoComponents.PillButton("Clear all", LumoComponents.PillVariant.Quiet, onClear)
        }
        // Chips wrap to the next row (FlowRow).
        FlowRow(horizontalArrangement = Arrangement.spacedBy(LumoSpace.compact), verticalArrangement = Arrangement.spacedBy(LumoSpace.compact)) {
            recents.forEach { recent -> LumoComponents.FilterChip(recent, selected = false, onClick = { onPick(recent) }, icon = LumoIcons.search) }
        }
    }
}

@Composable
private fun SearchAppTile(hit: SearchHit, iconVersion: Int, onClick: () -> Unit) {
    val context = LocalContext.current
    val icon = remember(context, hit.path, iconVersion) {
        runCatching {
            val component = SearchRepository.appComponent(hit) ?: return@runCatching null
            context.packageManager.getActivityIcon(component)
        }.getOrNull()
    }
    Column(
        Modifier.width(76.dp).clip(RoundedCornerShape(LumoRadii.insetGroup)).clickable(onClick = onClick).padding(vertical = LumoSpace.small),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(Modifier.size(52.dp), contentAlignment = Alignment.Center) {
            if (icon != null) {
                AndroidView(
                    factory = { ImageView(it).apply { scaleType = ImageView.ScaleType.FIT_CENTER } },
                    update = { it.setImageDrawable(icon) },
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Text(hit.title.take(1), style = LumoType.headline, color = LumoPalette.Label2)
            }
        }
        Text(hit.title, Modifier.padding(top = LumoSpace.tight), style = LumoType.caption, color = LumoPalette.Label, textAlign = TextAlign.Center, minLines = 2)
    }
}

@Composable
private fun SearchResultRow(hit: SearchHit, query: String, onClick: () -> Unit) {
    // Note rows (lexical or semantic) are shown as plain text, never Markdown. The title wraps; the body is an excerpt.
    val title = if (hit.source == "notes") NoteText.inline(hit.title) else hit.title
    val body = remember(hit.body, query) {
        val plain = if (hit.source == "notes") NoteText.plain(hit.body.take(20_000)) else hit.body.replace("mime:", "")
        excerpt(plain.replace('\n', ' '), query = query)
    }
    LumoComponents.ListRow(
        title.ifBlank { hit.source },
        subtitle = body.ifBlank { null },
        trailingValue = sourceLabel(hit.source),
        trailingColor = LumoPalette.Label3,
        onClick = onClick,
        horizontalPadding = LumoSpace.tight
    )
}

/** About two lines of footnote text: cut at a word, with an ellipsis; around the first typed word it contains, like the demo. */
internal fun excerpt(text: String, max: Int = 140, query: String = ""): String {
    val whole = text.trim().replace(Regex("\\s+"), " ")
    val hit = query.lowercase().split(Regex("\\W+")).filter { it.length >= 3 }
        .mapNotNull { word -> whole.indexOf(word, ignoreCase = true).takeIf { it >= 0 } }.minOrNull()
    val clean = if (hit == null || hit < max / 3) whole
        else "\u2026" + whole.substring(whole.lastIndexOf(' ', hit - max / 4).coerceAtLeast(0)).trimStart()
    if (clean.length <= max) return clean
    val cut = clean.take(max).substringBeforeLast(' ').ifBlank { clean.take(max) }
    return cut.trimEnd(',', ';', ':', '.', ' ') + "\u2026"
}

private fun sourceLabel(source: String): String = when (source) {
    "notes" -> "Note"; "contacts" -> "Contact"; "calendar" -> "Event"; "files" -> "File"
    "settings" -> "Setting"; "context" -> "Message"; "apps" -> "App"; "web" -> "Website"; "email" -> "Email"
    "app_session" -> "App use"
    else -> source.replace('_', ' ').replaceFirstChar(Char::uppercase)
}

private fun needsPermission(context: android.content.Context): Boolean =
    !SearchRepository.hasPermission(context, Manifest.permission.READ_CALENDAR) ||
        !SearchRepository.hasPermission(context, Manifest.permission.READ_CONTACTS) ||
        !SearchRepository.hasPermission(context, Manifest.permission.READ_EXTERNAL_STORAGE)

