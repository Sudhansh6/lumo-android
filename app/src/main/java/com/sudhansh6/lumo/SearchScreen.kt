package com.sudhansh6.lumo

import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.style.TextAlign
import android.content.Intent
import android.provider.AlarmClock
import android.widget.ImageView
import androidx.activity.compose.BackHandler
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Launcher entry to the same submitted search and conversation shown in Agent. No draft lookup. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun SearchScreen(
    initialQuery: String,
    onClose: () -> Unit,
    onOpenSettings: () -> Unit = {},
    onNewNote: () -> Unit = {},
    onPastChats: () -> Unit = {},
    onSubmitQuery: (AskDraft, Boolean) -> Boolean,
    initialFocus: Boolean = false,
) {
    val context = LocalContext.current
    val focusRequester = remember { FocusRequester() }
    val input = rememberDockedInputState()
    val focusId by FocusRuntime.active.collectAsState()
    val models by FocusRuntime.models.collectAsState()
    val focusTitle = focusId?.let { models[it]?.focus?.title }
    var draft by remember(focusId) { mutableStateOf(AskDraft().edited(initialQuery)) }
    var composing by remember(focusId) { mutableStateOf(false) }
    var allSources by remember(focusId) { mutableStateOf(false) }
    val scoped = focusId != null && !allSources
    val list = rememberLazyListState()
    var suggestedApps by remember { mutableStateOf<List<SearchHit>>(emptyList()) }
    var recents by remember { mutableStateOf<List<String>>(emptyList()) }
    val appVersion by SearchRepository.appChanges.collectAsState()
    val keyboard = LocalSoftwareKeyboardController.current
    val pageActive = LocalPageActive.current
    var arrived by remember { mutableStateOf(false) }
    val focusOnArrival by rememberUpdatedState(initialFocus)
    BackHandler(onBack = onClose)

    LaunchedEffect(pageActive) {
        if (!pageActive || arrived) return@LaunchedEffect
        arrived = true
        if (focusOnArrival) {
            runCatching { focusRequester.requestFocus() }
            keyboard?.show()
        }
    }
    LaunchedEffect(pageActive) {
        if (pageActive) withContext(Dispatchers.IO) { SearchIndex.catchUp(context) }
    }
    LaunchedEffect(pageActive, scoped, appVersion) {
        if (!pageActive || scoped) return@LaunchedEffect
        withContext(Dispatchers.IO) {
            SearchRepository.preloadApps(context)
            SearchRepository.suggestedApps(context) to SearchSuggestions.recents(context)
        }.let { (apps, recent) -> suggestedApps = apps; recents = recent }
    }

    val imeUp = WindowInsets.isImeVisible
    val stillHere by rememberUpdatedState(pageActive)
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    var imeWasUp by remember { mutableStateOf(false) }
    LaunchedEffect(imeUp) {
        if (imeUp) { imeWasUp = true; return@LaunchedEffect }
        if (!imeWasUp) return@LaunchedEffect
        imeWasUp = false
        delay(200)
        val lumoHid = android.os.SystemClock.uptimeMillis() - input.dismissedAt < 1_000
        if (!lumoHid && stillHere && lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) onClose()
    }

    fun submit() {
        if (!pageActive || draft.text.isBlank() || composing) return
        if (onSubmitQuery(draft, allSources)) {
            input.dismiss()
            draft = AskDraft()
        }
    }

    Column(Modifier.fillMaxSize()) {
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth().dismissesDockedInput(input),
            state = list,
            reverseLayout = true,
            contentPadding = PaddingValues(horizontal = LumoSpace.inset, vertical = LumoSpace.compact),
            verticalArrangement = Arrangement.spacedBy(LumoSpace.small, Alignment.Bottom)
        ) {
            if (draft.text.isBlank() && !scoped) {
                if (suggestedApps.isNotEmpty()) item(key = "zero-apps") {
                    AppsRow(suggestedApps, appVersion) { hit -> input.dismiss(); SearchRepository.launch(context, hit) }
                }
                if (recents.isNotEmpty()) item(key = "zero-recents") {
                    RecentSearches(recents, onPick = { draft = draft.edited(it) },
                        onClear = { SearchSuggestions.clearRecents(context); recents = emptyList() })
                }
            }
        }
        if (focusId != null) Row(
            Modifier.fillMaxWidth().padding(horizontal = LumoSpace.inset),
            verticalAlignment = Alignment.CenterVertically
        ) {
            LumoComponents.SectionHeader(if (scoped) "Scope · ${focusTitle ?: "this Focus"}" else "Scope · all sources", Modifier.weight(1f))
            LumoComponents.PillButton(if (scoped) "Search everywhere" else "Back to Focus",
                LumoComponents.PillVariant.Quiet, onClick = { allSources = !allSources })
        }
        if (draft.text.isBlank() && !scoped) SearchQuickActions(
            onSettings = { input.dismiss(); onOpenSettings() },
            onNote = { input.dismiss(); onNewNote() },
            onHistory = { input.dismiss(); onPastChats() },
            onTimer = {
                input.dismiss()
                runCatching { context.startActivity(Intent(AlarmClock.ACTION_SET_TIMER).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            },
        )
        DockedInput(
            value = draft.text,
            onValueChange = { draft = draft.edited(it) },
            onSubmit = ::submit,
            placeholder = "Search or ask",
            state = input,
            leading = { Icon(LumoIcons.search, null, tint = LumoPalette.Label3, modifier = Modifier.size(LumoSpace.iconRow)) },
            trailing = {
                if (draft.text.isNotBlank() && !composing) DockedInputButton(AskIcons.send, "Send",
                    LumoPalette.Tint, LumoPalette.Canvas, ::submit)
            },
            focusRequester = focusRequester,
            maxLines = 3,
            inputLabel = "Search or ask",
            onImeComposition = { composing = it },
            enterSubmits = true,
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
internal fun SearchResultRow(hit: SearchHit, query: String, onClick: () -> Unit) {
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
