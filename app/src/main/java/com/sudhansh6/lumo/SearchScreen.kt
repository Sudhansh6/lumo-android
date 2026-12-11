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
import kotlinx.coroutines.withContext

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
    val permissionRequest = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { permissionVersion++ }
    val focusId by FocusRuntime.active.collectAsState()
    // Losing or switching Focus should not silently rerun a private query in a different scope.
    var query by remember(focusId) { mutableStateOf(initialQuery) }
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
    // Not reset per keystroke: re-inserting the item at index 0 of the reversed list would land it under the field,
    // below the hits LazyColumn keeps anchored. The effect replaces it (or clears it) a moment later.
    var answer by remember { mutableStateOf<InstantAnswer?>(null) }
    val list = rememberLazyListState()
    LaunchedEffect(query, answerRates, answerZonesReady, scoped) {
        answer = if (scoped) null else withContext(Dispatchers.Default) { SearchRepository.instantAnswer(query, answerRates) }
    }
    var answerNow by remember(query) { mutableStateOf(LumoTime.now().toInstant()) }
    // Hybrid search, two stages. Apps come from memory on every keystroke (AppMatcher, no debounce); content
    // (index, calendar, contacts, files, then on-device meaning) follows after a short debounce.
    var appsReady by remember { mutableStateOf(false) }
    val instantApps = remember(query, appVersion, appsReady, scoped) {
        if (scoped || query.isBlank() || !appsReady) emptyList() else SearchRepository.instantApps(context, query, limit = 4)
    }
    var hits by remember(query, focusId, scoped, focusIds) { mutableStateOf<List<SearchHit>>(emptyList()) }
    var contentDone by remember(query, focusId, scoped, focusIds) { mutableStateOf(false) }
    var suggestedApps by remember { mutableStateOf<List<SearchHit>>(emptyList()) }
    var recents by remember { mutableStateOf<List<String>>(emptyList()) }
    val scope = rememberCoroutineScope()

    BackHandler(onBack = onClose)

    // Search opens on its zero state with the bar unfocused: no keyboard until the user taps the bar. Never on
    // composition (F: the shell pre-composes Search off-screen). [initialFocus] is decided once, on arrival.
    val keyboard = LocalSoftwareKeyboardController.current
    val pageActive = LocalPageActive.current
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
        appsReady = true
        suggestedApps = withContext(Dispatchers.IO) { SearchRepository.suggestedApps(context) }
        recents = withContext(Dispatchers.IO) { SearchSuggestions.recents(context) }
    }

    LaunchedEffect(query, permissionVersion, appVersion, focusId, scoped, focusIds) {
        if (query.isBlank()) {
            hits = emptyList()
            return@LaunchedEffect
        }
        delay(100)
        val text = query
        val onlyIds = if (scoped) focusIds ?: return@LaunchedEffect else null
        val lexical = withContext(Dispatchers.IO) {
            SearchRepository.search(context, text, includeApps = false, onlyIds = onlyIds)
        }
        hits = lexical
        contentDone = true
        hits = SearchRepository.withMeaning(context, text, lexical, onlyIds = onlyIds)
    }

    LaunchedEffect(Unit) {
        LumoBus.events.collect { event ->
            when {
                event.type == "time.tick" || event.type == "clock.changed" -> answerNow = LumoTime.now().toInstant()
                event.type == "apps.changed" -> appVersion++
                event.type.startsWith("note.") || event.type == "transcript.ready" -> {
                    val id = event.payload["id"]
                    if (id != null) withContext(Dispatchers.IO) { NoteStore.loadBlock(context, id)?.let { SearchIndex.upsert(context, it) } }
                }
                event.type.startsWith("notification.") || event.type.startsWith("context.") || event.type.startsWith("memory.") ->
                    withContext(Dispatchers.IO) { SearchIndex.catchUp(context) }
            }
            if (query.isNotBlank()) permissionVersion++
        }
    }

    val appHits = instantApps
    val otherHits = PhoneSearch.withoutRepeatedApps(hits.filterNot { it.source == "apps" }, appHits)
    // The best result (the Answer, else the first hit) is the one directly above the field. Hits arrive after the
    // debounce, and LazyColumn keeps the first visible key ("web") anchored, so re-anchor when the top result changes.
    LaunchedEffect(query, answer != null, otherHits.firstOrNull()?.id, appHits.firstOrNull()?.id) { list.scrollToItem(0) }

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

    fun ask(q: String) {
        keepRecent(q)
        LumoBus.publish("ask", "text" to q)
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
            } else {
                if (!scoped) answer?.let { value -> item(key = "instant-answer") { key(query) { AnswerView(value, answerRates, answerNow) } } }
                if (appHits.isNotEmpty()) item(key = "apps-row") { AppsRow(appHits, appVersion, ::open) }
                items(otherHits, key = { it.id }) { hit -> SearchResultRow(hit, query) { open(hit) } }
                if (contentDone && (scoped || answer == null) && otherHits.isEmpty() && appHits.isEmpty()) item(key = "empty") {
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
                if (!scoped && needsPermission(context)) item(key = "permission") {
                    LumoComponents.InsetGroup {
                        LumoComponents.ListRow("Enable calendar, contacts and file search", leadingIcon = LumoIcons.calendar, chevron = true, onClick = {
                            permissionRequest.launch(arrayOf(Manifest.permission.READ_CALENDAR, Manifest.permission.READ_CONTACTS, Manifest.permission.READ_EXTERNAL_STORAGE))
                        })
                    }
                }
                // The demo's Web group: the query as a web search in the default browser (nothing leaves through Lumo).
                if (!scoped) item(key = "web") {
                    val browser = remember { WebSearch.browserName(context) }
                    Column {
                        LumoComponents.SectionHeader("Web", Modifier.padding(start = LumoSpace.tight))
                        LumoComponents.InsetGroup {
                            LumoComponents.ListRow("Search the web for \u201c${query.trim()}\u201d", subtitle = "Opens in ${browser ?: "your browser"}",
                                leadingIcon = LumoIcons.search, onClick = {
                                    if (WebSearch.open(context, query)) keepRecent(query)
                                    else Toast.makeText(context, "No browser to open this in.", Toast.LENGTH_SHORT).show()
                                })
                        }
                    }
                }
                // Ask is the explicit row (never a silent hand-off); H: writing stays one tap away (docs/SPEC.md).
                item(key = "query-actions") {
                    LumoComponents.InsetGroup {
                        if (!scoped) LumoComponents.ListRow("New note: \u201c${query.trim()}\u201d", leadingIcon = LumoIcons.note, onClick = { onNoteWith(query.trim()) }, divider = true)
                        // The AI marker (A2's AiDot) trails only the Ask row: the one action here that goes to Lumo's AI.
                        LumoComponents.ListRow(
                            if (focusId != null) "Ask Agent in ${focusTitle ?: "this Focus"}" else "Ask Agent about \u201c${query.trim()}\u201d",
                            leadingIcon = LumoIcons.ask, onClick = { ask(query.trim()) },
                            trailing = { LumoComponents.AiDot(label = "Uses Lumo AI") }
                        )
                    }
                }
            }
        }
        if (focusId != null) Row(
            Modifier.fillMaxWidth().padding(horizontal = LumoSpace.inset),
            verticalAlignment = Alignment.CenterVertically
        ) {
            LumoComponents.SectionHeader(
                if (scoped) "Searching ${focusTitle ?: "this Focus"}" else "Searching everywhere",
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
        LumoComponents.DockedInput(
            value = query,
            onValueChange = { query = it },
            // One bar for search and AI (5 Dec): results appear as you type; sending asks Lumo, and the chat
            // opens in place on this page. Sending never opens a result.
            onSubmit = { if (query.isNotBlank()) { input.dismiss(); ask(query.trim()) } else input.dismiss() },
            placeholder = "Search or ask",
            state = input,
            leading = { Icon(LumoIcons.search, null, tint = LumoPalette.Label3, modifier = Modifier.size(LumoSpace.iconRow)) },
            trailing = {
                if (query.isNotBlank()) DockedInputButton(LumoIcons.ask, "Ask Agent", fill = LumoPalette.Tint, tint = LumoPalette.Canvas) {
                    input.dismiss(); ask(query.trim())
                }
            },
            imeAction = ImeAction.Send,
            focusRequester = focusRequester,
            maxLines = 3 // the whole query stays visible (and its entity chips line up), like the demo's bar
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

