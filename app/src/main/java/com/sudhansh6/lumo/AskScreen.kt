package com.sudhansh6.lumo

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import android.view.WindowManager
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.material3.Icon
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.core.graphics.drawable.toBitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp

private val BubbleRadius = 18.dp
private val Touch = 44.dp

/** Empty-state prompts: one lookup, one scoped import and one interface edit. */
internal val AskExamples = listOf(
    "Find my passport renewal in Notes and email",
    AskWorkImport.EXAMPLE,
    "Move Coming up first on Home"
)

/** The shell keeps one session for the app's lifetime; Ask pages come and go. */
@Composable
fun rememberAskSession(): AskSession {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    return remember { AskSession(context, scope, threadStore = AskThreadStore(context.applicationContext)) }
}

/**
 * Ask: one continuous conversation. User turns are right-aligned bubbles; Lumo replies as plain
 * reading text plus at most one GenUI card (an interface edit previews as that card, with Apply / Undo).
 * Empty, it shows the breathing orb (tap → Live) and three example prompts just above the field.
 *
 * Input: the shared [DockedInput] (DESIGN_TOKENS "Inputs dock at the bottom"); a tap on the thread or
 * empty state, or a drag of the thread, hides the keyboard. The host draws the canvas.
 */
@Composable
fun AskScreen(session: AskSession, onTalk: () -> Unit, onHistory: () -> Unit, onClose: () -> Unit, modifier: Modifier = Modifier) {
    val turns = session.turns
    val focus = session.focusScope
    val title = focus?.title ?: "Agent"
    val list = rememberLazyListState()
    val lastCardId = turns.lastOrNull { it.card != null }?.id
    val input = rememberDockedInputState()
    val search = session.submittedSearch?.takeIf { it.focusId == focus?.id }
    var composing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    var draft by rememberSaveable(stateSaver = listSaver<AskDraft, Any>(
        save = { draft -> listOf(draft.savable().text) }, restore = { AskDraft(it[0] as String) }
    )) { mutableStateOf(AskDraft()) }
    val fieldFocus = remember { FocusRequester() }
    val active = LocalPageActive.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val context = LocalContext.current
    LaunchedEffect(active, search?.turnId) {
        if (active && search != null && !session.historyOpen) {
            withFrameNanos { }
            session.searchShown(search.turnId)
        }
    }
    val shield = active && (draft.privatePhone || turns.any { it.phonePrivate })
    // Like the keypad, do not leave an Android task snapshot of a contact/number. Respect existing window policy.
    DisposableEffect(context, shield) {
        val window = if (shield) context.askActivity()?.window else null
        val flag = WindowManager.LayoutParams.FLAG_SECURE
        val added = window != null && window.attributes.flags and flag == 0
        if (added) window?.addFlags(flag)
        onDispose { if (added) window?.clearFlags(flag) }
    }
    DisposableEffect(session, context, active, lifecycle) {
        fun leave() { session.closePhoneReview(); if (draft.privatePhone) draft = AskDraft() }
        if (!active) leave()
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_PAUSE) leave() }
        lifecycle.addObserver(observer)
        val screenOff = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action == Intent.ACTION_SCREEN_OFF) { session.hideSubmittedSearch(); leave() }
            }
        }
        if (active) ContextCompat.registerReceiver(context, screenOff, IntentFilter(Intent.ACTION_SCREEN_OFF), ContextCompat.RECEIVER_NOT_EXPORTED)
        onDispose {
            if (active) context.unregisterReceiver(screenOff)
            lifecycle.removeObserver(observer); leave()
        }
    }
    // Long-press on a card item (Brain's Anything to Anything): the follow-up starts in the field.
    LaunchedEffect(session.followUp) {
        val subject = session.followUp ?: return@LaunchedEffect
        session.followUp = null
        session.historyOpen = false
        draft = AskDraft.cardFollowUp(subject).copy(privatePhone = turns.any { it.phonePrivate } || AskPhoneParser.privateText(subject))
        runCatching { fieldFocus.requestFocus() }
    }
    val submit = {
        if (active && session.threadReady && draft.text.isNotBlank() && !composing && !session.busy && !session.saving) {
            input.dismiss()
            session.historyOpen = false
            session.sendDraft(draft)
            draft = AskDraft()
        }
    }
    DismissDockedInputOnDrag(input, list.interactionSource)
    LaunchedEffect(session.historyOpen, turns.lastOrNull()?.id, turns.size) {
        if (!session.historyOpen && turns.isNotEmpty()) list.animateScrollToItem(turns.lastIndex)
    }
    Column(modifier.fillMaxSize()) {
        if (session.historyOpen) {
            AskHistory(session, onClose = { input.dismiss(); session.historyOpen = false }, modifier = Modifier.weight(1f))
        } else {
            // Agent's sole header: Back, title, saved chats, and the chat's ⋮ whenever there is one.
            PageBar({ input.dismiss(); onClose() }, title = title) {
                DockedInputButton(AskIcons.history, "Chats", Color.Transparent, LumoPalette.Label2) { input.dismiss(); onHistory() }
                if (turns.isNotEmpty() || focus != null) ChatMenu(session, onClear = { draft = AskDraft(); session.reset() })
            }
            if (turns.isEmpty()) {
                // ASK-6: the orb and the examples are one group centred between the header and the field, so the page
                // has no empty middle. With the keyboard up the orb steps aside and the examples sit just above the field.
                Column(Modifier.weight(1f).fillMaxWidth().dismissesDockedInput(input), horizontalAlignment = Alignment.CenterHorizontally) {
                    Spacer(Modifier.weight(1f))
                    if (focus == null && !input.focused) {
                        PressSurface(onClick = { input.dismiss(); onTalk() }, shape = CircleShape, modifier = Modifier.size(LumoSpace.actionHeight), color = Color.Transparent, contentAlignment = Alignment.Center) {
                            LumoComponents.AiDot(label = "Talk to Lumo", size = LumoComponents.AiDotSize.Presence)
                        }
                        Spacer(Modifier.size(LumoSpace.section))
                    }
                    val examples = if (focus == null) AskExamples else listOf("What’s in this focus?", "What’s left to do?", "Show bookings")
                    Examples(examples, onPick = { input.dismiss(); session.send(it) })
                    if (!input.focused) Spacer(Modifier.weight(1f))
                }
            } else {
                LazyColumn(
                    Modifier.weight(1f).fillMaxWidth().dismissesDockedInput(input),
                    state = list,
                    contentPadding = PaddingValues(top = LumoSpace.compact, bottom = LumoSpace.small),
                    verticalArrangement = Arrangement.spacedBy(LumoSpace.small)
                ) {
                    items(turns, key = { it.id }) { turn ->
                        when (turn.role) {
                            AskRole.USER -> Column {
                                UserTurn(turn.text)
                                if (search?.turnId != turn.id) turn.archivedSearch?.let { SavedSearchView(it) }
                                if (search?.turnId == turn.id) SubmittedSearchView(search, turn.text) { hit ->
                                    input.dismiss()
                                    scope.launch {
                                        if (context.phoneLocked() || session.submittedSearch !== search ||
                                            session.focusScope?.id != search.focusId) return@launch
                                        val allowed = search.focusId?.let { id -> withContext(Dispatchers.IO) {
                                            hit.id in FocusSearch.indexIds(FocusSearch.items(context, id))
                                        } } ?: true
                                        if (!allowed || context.phoneLocked() || session.submittedSearch !== search ||
                                            session.focusScope?.id != search.focusId) return@launch
                                        when {
                                            SearchOpen.isPage(hit) -> NotesRoute.open(hit.id)
                                            SearchOpen.isJournal(hit) -> {
                                                val day = withContext(Dispatchers.IO) {
                                                    SearchOpen.day(hit, { id -> NoteStore.loadBlock(context, id)?.createdAt })
                                                }
                                                if (!context.phoneLocked() && session.submittedSearch === search &&
                                                    session.focusScope?.id == search.focusId) NotesRoute.openDay(day ?: LocalDate.now())
                                            }
                                            else -> SearchRepository.launch(context, hit)
                                        }
                                    }
                                }
                            }
                            AskRole.LUMO -> LumoTurn(turn, showCard = turn.id == lastCardId || turn.card?.typed == null && turn.edit == null, session = session)
                        }
                    }
                }
            }
        }
        session.saveError?.let { Text(it, Modifier.padding(horizontal = LumoSpace.inset), style = LumoType.footnote, color = LumoPalette.Label2) }
        DockedInput(
            value = draft.text,
            onValueChange = {
                session.historyOpen = false
                draft = draft.edited(it, phoneReview = turns.lastOrNull()?.let { t -> session.phoneAction(t.id) } != null)
            },
            onSubmit = submit,
            placeholder = if (focus == null) "Search or ask" else "Search or ask about this Focus",
            inputLabel = "Search or ask",
            onImeComposition = { composing = it },
            enterSubmits = true,
            state = input,
            focusRequester = fieldFocus,
            trailing = {
                when {
                    session.saving -> Unit
                    session.busy -> DockedInputButton(AskIcons.stop, "Stop", LumoPalette.TintFill, LumoPalette.Tint, session::stop)
                    draft.text.isNotBlank() && !composing -> DockedInputButton(AskIcons.send, "Send", LumoPalette.Tint, LumoPalette.Canvas, submit)
                    focus == null -> DockedInputButton(LumoIcons.mic, "Talk to Lumo", Color.Transparent, LumoPalette.Label2) {
                        input.dismiss()
                        session.historyOpen = false
                        onTalk()
                    }
                    else -> Unit
                }
            }
        )
    }
}

@Composable
internal fun SavedSearchView(search: ArchivedSearch) {
    Column(Modifier.fillMaxWidth().padding(horizontal = LumoSpace.inset, vertical = LumoSpace.small)) {
        LumoComponents.SectionHeader("Saved search results")
        if (search.rows.isNotEmpty()) LumoComponents.InsetGroup {
            search.rows.forEach { row ->
                LumoComponents.ListRow(row.title, subtitle = row.subtitle.ifBlank { null },
                    trailingValue = if (row.source == "apps") "App" else "Setting")
            }
        }
        val note = when {
            search.unavailable -> "Local search wasn’t available at the time."
            search.omitted -> "Personal results aren’t saved in chat history."
            search.rows.isEmpty() -> "No local matches at the time."
            else -> null
        }
        note?.let { Text(it, style = LumoType.footnote, color = LumoPalette.Label2) }
    }
}

@Composable
internal fun SavedChatJournal(page: NotePage, modifier: Modifier = Modifier) {
    val turns = remember(page.body) { AskArchive.turns(page.body, 0L) }
    LazyColumn(modifier.fillMaxWidth(), contentPadding = PaddingValues(bottom = LumoSpace.small),
        verticalArrangement = Arrangement.spacedBy(LumoSpace.inset)) {
        item {
            Column(Modifier.fillMaxWidth().padding(horizontal = LumoSpace.inset)) {
                Text(page.title, style = LumoType.headline, color = LumoPalette.Label)
                Text("Saved conversation", style = LumoType.footnote, color = LumoPalette.Label2)
            }
        }
        items(turns, key = { it.id }) { turn ->
            if (turn.role == AskRole.USER) Column {
                UserTurn(turn.text)
                turn.archivedSearch?.let { SavedSearchView(it) }
            } else Column {
                if (turn.text.isNotBlank()) Text(AskText.format(turn.text), Modifier.padding(horizontal = LumoSpace.inset),
                    style = LumoType.body, color = LumoPalette.Label)
                if (turn.ui.isNotBlank()) OpenUiSurface(turn.ui, Modifier.padding(vertical = LumoSpace.compact), readOnly = true)
                turn.archivedAppCue?.let {
                    Text(it.label, Modifier.padding(horizontal = LumoSpace.inset), style = LumoType.footnote, color = LumoPalette.Label2)
                }
            }
        }
    }
}

@Composable
private fun SubmittedSearchView(result: SubmittedSearch.Result, query: String, onOpen: (SearchHit) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = LumoSpace.inset, vertical = LumoSpace.small)) {
        LumoComponents.SectionHeader("Search results")
        if (result.hits.isEmpty()) Text(if (result.unavailable) "Local search wasn’t available." else "No local matches.",
            style = LumoType.footnote, color = LumoPalette.Label2)
        else LumoComponents.InsetGroup {
            result.hits.forEach { hit -> SearchResultRow(hit, query) { onOpen(hit) } }
        }
    }
}

private tailrec fun Context.askActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext?.askActivity()
    else -> null
}

@Composable
private fun ChatMenu(session: AskSession, onClear: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        DockedInputButton(LumoIcons.more, "Chat options", Color.Transparent, LumoPalette.Label2) { open = true }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }, containerColor = LumoPalette.Elevated,
            shape = RoundedCornerShape(LumoRadii.insetGroup), shadowElevation = 0.dp) {
            if (session.focusScope != null) DropdownMenuItem(
                text = { Text("Exit focus", style = LumoType.callout, color = LumoPalette.Label) },
                onClick = { open = false; session.detachFocus() }
            )
            if (session.turns.isNotEmpty()) {
                DropdownMenuItem(text = { Text("Save to Notes and clear", style = LumoType.callout, color = LumoPalette.Label) },
                    enabled = !session.busy && !session.saving && session.turns.any { it.role == AskRole.USER && !it.phonePrivate },
                    onClick = { open = false; session.saveThenClear() })
                DropdownMenuItem(text = { Text("Clear chat", style = LumoType.callout, color = LumoPalette.Danger) },
                    enabled = !session.saving, onClick = { open = false; onClear() })
            }
        }
    }
}

/** Three tappable prompts in one inset group; tapping sends it as the first message. */
@Composable
private fun Examples(examples: List<String>, onPick: (String) -> Unit) {
    LumoComponents.InsetGroup(Modifier.padding(horizontal = LumoSpace.inset)) {
        examples.forEachIndexed { index, prompt ->
            LumoComponents.ListRow(prompt, onClick = { onPick(prompt) }, divider = index < examples.lastIndex)
        }
    }
}

@Composable
private fun UserTurn(text: String) {
    val maxWidth = (LocalConfiguration.current.screenWidthDp * 0.8f).dp
    Row(Modifier.fillMaxWidth().padding(horizontal = LumoSpace.inset), horizontalArrangement = Arrangement.End) {
        Text(
            text,
            Modifier.widthIn(max = maxWidth)
                .background(LumoPalette.Group, RoundedCornerShape(BubbleRadius))
                .padding(horizontal = LumoSpace.inset, vertical = LumoSpace.small),
            style = LumoType.body,
            color = LumoPalette.Label
        )
    }
}

@Composable
private fun LumoTurn(turn: AskTurn, showCard: Boolean, session: AskSession) {
    when (turn.state) {
        AskTurnState.PENDING -> BreathingDot(Modifier.padding(horizontal = LumoSpace.inset, vertical = LumoSpace.compact))
        AskTurnState.NO_MODEL -> Text(
            "Set an OpenRouter key and choose a model in Settings → AI to use Agent.",
            Modifier.padding(horizontal = LumoSpace.inset),
            style = LumoType.body,
            color = LumoPalette.Label2
        )
        AskTurnState.STREAMING, AskTurnState.FAILED, AskTurnState.DONE -> Column {
            turn.notice?.let { notice ->
                Row(Modifier.padding(horizontal = LumoSpace.inset, vertical = LumoSpace.small), verticalAlignment = Alignment.CenterVertically) {
                    Text(notice, Modifier.weight(1f, fill = false), style = LumoType.footnote, color = LumoPalette.Label2)
                    if (turn.state != AskTurnState.FAILED) turn.allow?.let { kind -> QuietPill("Allow ${kind.label}", { session.allow(kind) }) }
                }
            }
            if (turn.steps.isNotEmpty()) {
                // Tap a step to see what that read returned; tap again to fold it.
                var open by remember(turn.id) { mutableStateOf(emptySet<Int>()) }
                turn.steps.forEachIndexed { i, step ->
                    val canOpen = step.detail.isNotEmpty()
                    Text("↳ ${step.label}" + if (!canOpen) "" else if (i in open) "  ⌃" else "  ⌄",
                        Modifier.fillMaxWidth().then(if (canOpen) Modifier.clickable { open = if (i in open) open - i else open + i } else Modifier)
                            .padding(horizontal = LumoSpace.inset, vertical = 4.dp), style = LumoType.footnote, color = LumoPalette.Label2)
                    if (i in open) step.detail.forEach { line ->
                        Text(line, Modifier.padding(start = LumoSpace.inset + 16.dp, end = LumoSpace.inset, top = 1.dp, bottom = 1.dp),
                            style = LumoType.footnote, color = LumoPalette.Label3)
                    }
                }
                Spacer(Modifier.size(LumoSpace.small))
            }
            if (turn.thinking.isNotBlank()) ThinkingLine(turn)
            if (turn.text.isNotBlank()) Text(AskText.format(turn.text), Modifier.padding(horizontal = LumoSpace.inset), style = LumoType.body, color = LumoPalette.Label)
            else if (turn.state == AskTurnState.STREAMING && turn.thinking.isBlank()) BreathingDot(Modifier.padding(horizontal = LumoSpace.inset, vertical = LumoSpace.compact))
            if (turn.stopped) Text("Stopped", Modifier.padding(horizontal = LumoSpace.inset, vertical = LumoSpace.small), style = LumoType.footnote, color = LumoPalette.Label2)
            if (turn.state == AskTurnState.FAILED) Row(Modifier.padding(horizontal = LumoSpace.inset), verticalAlignment = Alignment.CenterVertically) {
                Text(turn.error ?: "Lumo couldn't answer just now.", Modifier.weight(1f, fill = false), style = LumoType.body, color = LumoPalette.Label2)
                Spacer(Modifier.size(LumoSpace.compact))
                turn.allow?.let { kind -> QuietPill("Allow ${kind.label}", { session.allow(kind) }) } ?: QuietPill("Try again", session::retry)
            }
            if (turn.state == AskTurnState.DONE) DoneExtras(turn, showCard, session)
            if (session.canAskHarder(turn.id)) QuietPill("Ask harder", { session.askHarder(turn.id) },
                Modifier.padding(start = LumoSpace.inset))
        }
    }
}

/**
 * The quiet Thinking line: while the model thinks, "Thinking…" with its latest thought-summary heading, live; after,
 * "Thought" — a tap shows the full summaries. The same secondary line as "Stopped" and the notices (footnote, Label2,
 * on the reading inset), led by the shared AI dot, which moves only while it is live.
 */
@Composable
private fun ThinkingLine(turn: AskTurn) {
    var open by remember(turn.id) { mutableStateOf(false) }
    val live = !turn.thinkingDone
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().heightIn(min = LumoSpace.rowHeight).clickable(onClickLabel = if (open) "Hide thinking" else "Show thinking") { open = !open }
            .padding(horizontal = LumoSpace.inset), verticalAlignment = Alignment.CenterVertically) {
            LumoComponents.AiDot(Modifier.padding(end = LumoSpace.compact), label = "AI reasoning", active = live)
            Text(if (live) "Thinking…" else "Thought", style = LumoType.footnote, color = LumoPalette.Label2)
            val line = AskStreamReducer.liveThought(turn.thinking)
            if (live && line.isNotEmpty() && !open) Text("  $line", Modifier.weight(1f, fill = false), style = LumoType.footnote, color = LumoPalette.Label3, maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            Icon(LumoIcons.chevron, contentDescription = null,
                Modifier.padding(start = LumoSpace.tight).size(16.dp).graphicsLayer { rotationZ = if (open) -90f else 90f }, tint = LumoPalette.Label2)
        }
        if (open) Text(turn.thinking.replace("**", "").trim(), Modifier.padding(start = LumoSpace.inset, end = LumoSpace.inset, bottom = LumoSpace.compact),
            style = LumoType.footnote, color = LumoPalette.Label2)
    }
}

@Composable
private fun DoneExtras(turn: AskTurn, showCard: Boolean, session: AskSession) {
    Column {
        // Earlier reading rows stay in the transcript. Only current cards expose typed actions.
        if (showCard) turn.card?.let { card -> AskCardView(card, Modifier.padding(horizontal = LumoSpace.inset, vertical = LumoSpace.compact)) }
        if (turn.ui.isNotEmpty()) {
            OpenUiSurface(turn.ui, Modifier.padding(vertical = LumoSpace.compact), readOnly = turn.archived)
            if (turn.archived) Text("Saved preview", Modifier.padding(horizontal = LumoSpace.inset),
                style = LumoType.footnote, color = LumoPalette.Label2)
        }
        // The Done card carries Undo while it's the visible card; otherwise the row does.
        val doneShown = showCard && turn.card?.typed is TypedCard.Done
        turn.edit?.takeUnless { it.state == AskEditState.APPLIED && doneShown }?.let { edit ->
            var sample by remember(turn.id) { mutableStateOf<LauncherProjectSample?>(null) }
            var preview by remember(edit) { mutableStateOf<LauncherProjectSample?>(null) }
            LaunchedEffect(edit, showCard) { preview = if (showCard) session.launcherPreview(edit) else null }
            preview?.let { current ->
                QuietPill(current.title, { sample = current }, Modifier.padding(horizontal = LumoSpace.inset))
                sample?.let { LauncherProjectPreviewDialog(it) { sample = null } }
            }
            EditBar(edit, onApply = { session.applyEdit(turn.id) }, onDismiss = { session.dismissEdit(turn.id) }, onUndo = { session.undoEdit(turn.id) })
        }
        session.noteWrites.at(turn.id)?.let { AskNoteReviewBar(it, { session.applyNote(turn.id) }, { session.cancelNote(turn.id) }) }
        session.phoneAction(turn.id)?.let { step ->
            Column(Modifier.padding(horizontal = LumoSpace.inset)) {
                when (step) {
                    is AskPhoneStep.Choose -> LumoComponents.InsetGroup {
                        step.rows.forEachIndexed { index, row ->
                            LumoComponents.ListRow(row.name, subtitle = row.number, divider = index < step.rows.lastIndex,
                                onClick = { session.choosePhone(turn.id, index) })
                        }
                    }
                    is AskPhoneStep.Review -> {
                        step.row?.let { Text(it.name, style = LumoType.headline, color = LumoPalette.Label) }
                        Text(step.number, style = LumoType.body, color = LumoPalette.Label)
                    }
                    else -> Unit
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (step is AskPhoneStep.Review || step is AskPhoneStep.Keypad)
                        LumoComponents.PillButton(if (step is AskPhoneStep.Review) "Call" else "Open Phone", LumoComponents.PillVariant.Primary,
                            { if (step is AskPhoneStep.Review) session.confirmPhone(turn.id) else session.openPhone(turn.id) })
                    QuietPill("Cancel", { session.cancelPhone(turn.id) })
                }
            }
        }
        session.levelAction(turn.id)?.let { plan ->
            val verb = plan.review?.kind?.let { if (it == PhoneLevel.LIGHT) "Set brightness" else "Set volume" } ?: plan.settings?.button
            if (verb != null) Row(Modifier.padding(horizontal = LumoSpace.inset), verticalAlignment = Alignment.CenterVertically) {
                LumoComponents.PillButton(verb, LumoComponents.PillVariant.Primary, { session.finishLevel(turn.id, true) })
                QuietPill("Not now", { session.finishLevel(turn.id, false) })
            }
        }
        val context = LocalContext.current
        session.workReply(turn.id)?.destinations?.forEach { destination ->
            QuietPill(destination.label, {
                val reply = session.workReply(turn.id)
                if (reply != null && destination in reply.destinations && SavedNotionStore.blocked(context) == null) {
                    if (destination == WorkDestination.CONNECT || destination == WorkDestination.REPAIR) {
                        context.startActivity(ConnectorsActivity.workIntent(context))
                    } else NotesRoute.openWork(destination, reply.generation, reply.matches)
                }
            }, Modifier.padding(horizontal = LumoSpace.inset))
        }
        AskFocusCard(turn.id, session)
        turn.cue?.let { CueRow(it) }
        turn.archivedAppCue?.let { ArchivedCueRow(it) }
        if (turn.needsCloud) {
            // QA Q18: the label lines up with the reply text, and the tap opens the Cloud AI review right here.
            var review by remember { mutableStateOf(false) }
            QuietPill("Allow cloud AI…", { review = true }, Modifier.padding(start = LumoSpace.inset))
            if (review) CloudAiConsentDialog { review = false }
        }
    }
}

/**
 * U21/U22 AppCue: the real app icon, "Open in <App>" and why. It is resolved here (installed app, else
 * the web fallback) and started only by this tap; Lumo never opens an app on its own.
 */
@Composable
private fun CueRow(action: MomentAction) {
    val context = LocalContext.current
    val cue = remember(action) { AskLocal.resolve(context, action) } ?: return
    CueSurface(cue.label, (action as? MomentAction.AppCue)?.reason, cue.icon) { AskLocal.open(context, cue) }
}

@Composable
private fun CueSurface(label: String, reason: String?, drawable: android.graphics.drawable.Drawable?, onTap: () -> Unit) {
    val icon = remember(drawable) { drawable?.let { runCatching { it.toBitmap(96, 96).asImageBitmap() }.getOrNull() } }
    Column(Modifier.fillMaxWidth().padding(horizontal = LumoSpace.inset), verticalArrangement = Arrangement.spacedBy(LumoSpace.tight)) {
        PressSurface(onClick = onTap, shape = CircleShape, color = LumoPalette.Group) {
            Row(Modifier.heightIn(min = Touch).padding(start = LumoSpace.small, end = LumoSpace.inset), verticalAlignment = Alignment.CenterVertically) {
                if (icon != null) Image(icon, contentDescription = null, modifier = Modifier.size(LumoSpace.iconRow))
                else Icon(LumoIcons.link, contentDescription = null, modifier = Modifier.size(LumoSpace.iconRow), tint = LumoPalette.Tint)
                Spacer(Modifier.size(LumoSpace.compact))
                Text(label, style = LumoType.body, color = LumoPalette.Label)
            }
        }
        if (reason != null) Text(reason, Modifier.padding(horizontal = LumoSpace.small), style = LumoType.footnote, color = LumoPalette.Label2)
    }
}

/** A reopened app suggestion never restores a running intent or arbitrary URL. */
@Composable
private fun ArchivedCueRow(cue: ArchivedAppCue) {
    val activity = LocalContext.current.askActivity()
    val app = remember(activity, cue) {
        activity?.let { host ->
            cue.resolve(host)?.component?.let { component ->
                runCatching {
                    val pm = host.packageManager
                    val info = pm.getActivityInfo(component, 0)
                    info.loadLabel(pm).toString() to runCatching { info.loadIcon(pm) }.getOrNull()
                }.getOrNull()
            }
        }
    }
    var unavailable by remember(cue) { mutableStateOf(app == null) }
    if (unavailable || app == null) {
        Text("${cue.label} · App unavailable", Modifier.padding(horizontal = LumoSpace.inset),
            style = LumoType.footnote, color = LumoPalette.Label2)
    } else {
        CueSurface("Open ${app.first}", "Opens the currently installed app on tap.", app.second) {
            unavailable = activity?.let(cue::open) != true
        }
    }
}

/** P7 approval row under an interface preview: Apply (the screen's one primary) / Not now, then the result with Undo. */
@Composable
private fun EditBar(edit: AskEdit, onApply: () -> Unit, onDismiss: () -> Unit, onUndo: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = LumoSpace.inset), verticalAlignment = Alignment.CenterVertically) {
        when (edit.state) {
            AskEditState.PROPOSED -> {
                LumoComponents.PillButton("Apply", LumoComponents.PillVariant.Primary, onApply)
                Spacer(Modifier.size(LumoSpace.compact))
                QuietPill("Not now", onDismiss)
            }
            AskEditState.APPLYING -> BreathingDot(Modifier.padding(horizontal = LumoSpace.tight))
            AskEditState.APPLIED -> {
                Status(edit.summary, Modifier.weight(1f, fill = false))
                QuietPill("Undo", onUndo)
            }
            AskEditState.UNDONE -> Status("Undone. Your layout is back as it was.")
            AskEditState.STALE -> Status("Your layout changed since this preview, so nothing was applied. Ask again.")
            AskEditState.FAILED -> Status("Lumo couldn't save that change. Nothing changed.")
            AskEditState.DISMISSED -> Status("Not applied.")
            AskEditState.UNAVAILABLE -> Status("Lumo can't change the interface through Agent yet. Nothing changed.")
        }
    }
}

@Composable
private fun Status(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier.padding(horizontal = LumoSpace.tight, vertical = LumoSpace.small), style = LumoType.subhead, color = LumoPalette.Label2)
}

/** A quiet text pill (tint label, no fill): Ask's secondary actions. */
@Composable
private fun QuietPill(label: String, onClick: () -> Unit, modifier: Modifier = Modifier) =
    LumoComponents.PillButton(label, LumoComponents.PillVariant.Quiet, onClick, modifier)

/** Pending replies and Applying use the shared active AI orb; Thinking uses it while live. */
@Composable
private fun BreathingDot(modifier: Modifier = Modifier) {
    Box(modifier.height(LumoSpace.iconTile), contentAlignment = Alignment.CenterStart) {
        LumoComponents.AiDot(label = "Lumo is working", active = true)
    }
}

/** Ask's glyphs missing from LumoIcons (send, stop, saved chats), drawn on the same 24dp grid and 1.75dp round stroke. */
internal object AskIcons {
    val history by lazy { lumoStrokeVector("AskHistory") { strokeCircle(12f, 12f, 8f); strokeLine(12f, 8f, 12f, 12f); strokeLine(12f, 12f, 15f, 14f) } }
    val send by lazy { lumoStrokeVector("AskSend") { strokeLine(12f, 19f, 12f, 5.5f); moveTo(6.5f, 11f); lineTo(12f, 5.5f); lineTo(17.5f, 11f) } }
    val stop by lazy { lumoStrokeVector("AskStop") { strokeRoundRect(7f, 7f, 17f, 17f, 2.5f) } }
}
