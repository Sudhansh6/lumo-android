@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class, androidx.compose.foundation.ExperimentalFoundationApi::class)

package com.sudhansh6.lumo

import android.view.HapticFeedbackConstants
import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.DraggableAnchors
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.anchoredDraggable
import androidx.compose.foundation.gestures.animateTo
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import java.time.ZoneId
import kotlin.math.roundToInt

/** A bottom sheet over the inbox: Snooze choices or Teach options for what was swiped / long-pressed. */
private sealed interface InboxSheet {
    data class Snooze(val keys: List<String>, val label: String) : InboxSheet
    data class Teach(val title: String, val options: List<TeachRule>) : InboxSheet
    /** A row's "⋯": the actions that don't fit on its one line. */
    data class Actions(val title: String, val actions: List<RowAction>, val pick: (RowAction) -> Unit) : InboxSheet
}

/**
 * Lumo Inbox (docs/design/NOTIFICATION_CENTER.md): a summary sentence whose phrases are filters,
 * then Needs you (people across apps), In motion (one evolving typed card per thing), Codes, a
 * one-line-per-app Digest and a Held footer, with a DockedInput for a
 * reply. The clock above is the shell's [ShellClock] (pinned, then it scrolls with the first band).
 * Motion is Lumo Control's: [progress] is the shade's finger-tracked value, read only in layers.
 */
@Composable
internal fun LumoInbox(state: NotificationCenterState, progress: () -> Float, onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    CountRecompositions("NC")
    val now by rememberNow()
    // The minute tick rebuilds the inbox: codes hide after 10 min, ages move on.
    LaunchedEffect(now) { state.publish() }
    val zone = remember { ZoneId.systemDefault() }
    val frame = state.frame
    val inbox = frame.inbox
    val page = frame.page()
    // Observe actual half-visible rows, not refreshes or LazyColumn prefetch. Held/System are not cues.
    val cueRows = remember(inbox) { buildMap<String, List<String>> {
        inbox.needs.forEach { put("n:${it.id}", listOf(it.latest.key)) }
        inbox.motion.forEach { put("m:${it.id}", listOf(it.item.key)) }
        inbox.codes.forEach { put("c:${it.key}", listOf(it.key)) }
        inbox.digest.forEach { line ->
            put("d:${line.packageName}", listOf(line.latest.key))
            line.items.forEach { put("d:i:${it.key}", listOf(it.key)) }
        }
    } }
    LaunchedEffect(state, cueRows) {
        snapshotFlow {
            val info = state.list.layoutInfo
            if (progress() < .95f) emptyList() else info.visibleItemsInfo.filter { row ->
                minOf(row.offset + row.size, info.viewportEndOffset) - maxOf(row.offset, info.viewportStartOffset) >= row.size / 2
            }.flatMap { cueRows[it.key].orEmpty() }
        }.collect { state.shown(it) }
    }
    val scope = rememberCoroutineScope()
    var sheet by remember { mutableStateOf<InboxSheet?>(null) }
    // DES-7: the band the one shell clock lands in, sized from its own type at this font scale; the shell
    // clock rides the band's scroll ([NotificationCenterState.clockScroll]) until it is above the screen.
    val density = LocalDensity.current
    val listTop = StripTopRow
    val clockBand = InboxMetrics.clockBand(density.fontScale) + InboxMetrics.clockGap
    SideEffect {
        state.clockBandPx = with(density) { clockBand.toPx() }
        state.clockTopPx = with(density) { listTop.toPx() }
    }
    val sectionIndex = remember { HashMap<InboxSection, Int>() }
    val open = state::open

    fun point(section: InboxSection) {
        state.point(section)
        sectionIndex[section]?.let { scope.launch { state.list.animateScrollToItem(it) } }
    }

    fun teachRow(row: NeedsRow) = InboxSheet.Teach(
        row.name,
        listOfNotNull(
            TeachRule(TeachAction.ALWAYS_PERSON, row.name.norm(), row.name).takeIf { row.person },
            TeachRule(TeachAction.ALWAYS_APP, row.latest.packageName, row.latest.app).takeIf { !row.person },
            TeachRule(TeachAction.QUIET_APP, row.latest.packageName, row.latest.app),
            TeachRule(TeachAction.NEVER_APP, row.latest.packageName, row.latest.app)
        )
    )

    fun teachApp(pkg: String, app: String) = InboxSheet.Teach(app, listOf(
        TeachRule(TeachAction.ALWAYS_APP, pkg, app), TeachRule(TeachAction.QUIET_APP, pkg, app), TeachRule(TeachAction.NEVER_APP, pkg, app)
    ))

    Column(
        modifier.fillMaxSize().pointerInput(Unit) {
            detectTapGestures {
                when {
                    sheet != null -> sheet = null
                    else -> onDismiss()
                }
            }
        }
    ) {
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            // Center the short title/status pair near the viewing area's 40% line. On a short viewport
            // or at large font sizes the clock wins: keep at least one section of breathing room and scroll.
            val quietGap = (maxHeight * 0.40f - listTop - clockBand - LumoSpace.section).coerceAtLeast(LumoSpace.section)
            LazyColumn(
                Modifier.fillMaxSize(),
                state = state.list,
                contentPadding = PaddingValues(start = InboxMetrics.listInset, end = InboxMetrics.listInset, top = listTop, bottom = 16.dp)
            ) {
                var index = 0
                fun mark(section: InboxSection) { sectionIndex[section] = index }
                // Same height as the shell clock drawn over it, so the clock scrolls away with this band.
                item(key = "clock") { Spacer(Modifier.fillMaxWidth().height(clockBand)) }; index++
                item(key = "identity") {
                    InboxHeading(page, Modifier.fillMaxWidth().padding(horizontal = InboxMetrics.railInset)
                        .padding(top = if (page.quietCanvas) quietGap else LumoSpace.small).rise(progress, 0.04f))
                }; index++
                val phrases = InboxModel.sentence(inbox)
                if (phrases.isNotEmpty()) {
                    item(key = "sentence") { SummarySentence(phrases, progress, onPoint = ::point) }; index++
                }

                val offer = state.learning.suggestion(state.rules).takeIf { frame.phone == PhoneInboxSource.READY }
                if (offer != null) {
                    val (pkg, count) = offer
                    val app = state.label(pkg)
                    item(key = "learn:$pkg") {
                        QuietSuggestion(app, count, Modifier.padding(top = 12.dp).rise(progress, 0.14f),
                            onQuiet = { state.answerQuieting(pkg, app, quiet = true) },
                            onKeep = { state.answerQuieting(pkg, app, quiet = false) })
                    }; index++
                }

                var order = 0
                fun start() = (0.16f + 0.06f * order++).coerceAtMost(0.46f)

                if (inbox.needs.isNotEmpty()) {
                    mark(InboxSection.NEEDS)
                    val from = start()
                    item(key = "h:needs") { SectionHeader("Needs you", state.highlight == InboxSection.NEEDS, Modifier.rise(progress, from)) }; index++
                    inbox.needs.forEachIndexed { i, row ->
                        item(key = "n:${row.id}") {
                            SwipeRow(
                                shape = groupShape(i, inbox.needs.size),
                                // A person cleared is read, not unwanted: people never feed learned quieting.
                                onDone = { state.done(row.keys, row.name, learn = false) },
                                onSnooze = { sheet = InboxSheet.Snooze(row.keys, row.name) },
                                onView = { open(row.latest) },
                                modifier = Modifier.animateItem(placementSpec = GestureMotion.expand()).rise(progress, from),
                                divider = i > 0,
                                dividerStart = InboxMetrics.needsTextStart
                            ) {
                                val pick: (RowAction) -> Unit = { action ->
                                    when (action) {
                                        RowAction.Reply -> state.startReply(row)
                                        RowAction.CallBack -> { state.callBack(row); onDismiss() }
                                        RowAction.Done -> state.done(row.keys, row.name, learn = false)
                                        RowAction.Snooze -> { sheet = InboxSheet.Snooze(row.keys, row.name) }
                                        is RowAction.App -> state.action(row.latest, action.label)
                                        is RowAction.OpenProvider -> state.openProvider(row.latest)
                                    }
                                }
                                val actions = InboxModel.actionsFor(row)
                                NeedsRowView(
                                    row, now, zone,
                                    onOpen = { open(row.latest) },
                                    onLongPress = { sheet = teachRow(row) },
                                    actions = actions,
                                    onPick = pick,
                                    onMore = { sheet = InboxSheet.Actions(row.name, actions.more, pick) }
                                )
                            }
                        }; index++
                    }
                }

                if (inbox.motion.isNotEmpty()) {
                    mark(InboxSection.MOTION)
                    val from = start()
                    item(key = "h:motion") { SectionHeader("In motion", state.highlight == InboxSection.MOTION, Modifier.rise(progress, from)) }; index++
                    inbox.motion.forEach { card ->
                        item(key = "m:${card.id}") {
                            val pick: (RowAction) -> Unit = { action ->
                                when (action) {
                                    RowAction.Done -> state.done(card.keys, card.title)
                                    RowAction.Snooze -> { sheet = InboxSheet.Snooze(card.keys, card.title) }
                                    is RowAction.App -> state.action(card.item, action.label)
                                    is RowAction.OpenProvider -> state.openProvider(card.item)
                                    RowAction.Reply, RowAction.CallBack -> {}
                                }
                            }
                            val actions = InboxModel.actionsFor(card)
                            val body: @Composable () -> Unit = {
                                MotionCardView(
                                    card, now, zone, progress,
                                    onOpen = { open(card.item) },
                                    actions = actions,
                                    onPick = pick,
                                    onMore = { sheet = InboxSheet.Actions(card.title, actions.more, pick) },
                                    onLongPress = { sheet = teachApp(card.item.packageName, card.item.app) }
                                )
                            }
                            val placement = Modifier.padding(bottom = 8.dp).animateItem(placementSpec = GestureMotion.expand()).rise(progress, from)
                            // Ongoing notifications can't be cleared (Android ignores the cancel), so they don't swipe.
                            if (card.item.ongoing) Box(placement) { body() }
                            else SwipeRow(RoundedCornerShape(LumoRadii.insetGroup), onDone = { state.done(card.keys, card.title) }, onSnooze = { sheet = InboxSheet.Snooze(card.keys, card.title) }, onView = { open(card.item) }, modifier = placement) { body() }
                        }; index++
                    }
                }

                if (inbox.codes.isNotEmpty()) {
                    mark(InboxSection.CODES)
                    val from = start()
                    item(key = "h:codes") { SectionHeader("Codes", state.highlight == InboxSection.CODES, Modifier.rise(progress, from)) }; index++
                    inbox.codes.forEachIndexed { i, code ->
                        item(key = "c:${code.key}") {
                            SwipeRow(groupShape(i, inbox.codes.size), onDone = { state.done(listOf(code.key), "code", learn = false) }, onSnooze = null, onView = { state.openCode(code) }, modifier = Modifier.animateItem(placementSpec = GestureMotion.expand()).rise(progress, from), divider = i > 0, dividerStart = InboxMetrics.plainTextStart) {
                                CodeRow(code, now, zone, onOpen = { state.openCode(code) }, onCopy = { state.copy(code.code, "Code") })
                            }
                        }; index++
                    }
                }

                if (inbox.digest.isNotEmpty()) {
                    mark(InboxSection.DIGEST)
                    val from = start()
                    item(key = "h:digest") { SectionHeader("Digest", state.highlight == InboxSection.DIGEST, Modifier.rise(progress, from)) }; index++
                    index += digestLines(inbox.digest, "d", state, now, zone, open, onSnooze = { keys, label -> sheet = InboxSheet.Snooze(keys, label) }, onTeach = { line -> sheet = teachApp(line.packageName, line.app) }, reveal = { Modifier.rise(progress, from) })
                }

                if (inbox.held.isNotEmpty()) {
                    mark(InboxSection.HELD)
                    val from = start()
                    val shown = state.expanded == NotificationCenterState.HELD_GROUP || state.expanded in inbox.held.map { it.packageName }
                    item(key = "held") {
                        HeldFooter(inbox.heldCount, shown, state.highlight == InboxSection.HELD, Modifier.rise(progress, from)) {
                            state.showHeld(!shown)
                        }
                    }; index++
                    if (shown) index += digestLines(inbox.held.filterNot { it.packageName == " system" }, "q", state, now, zone, open, onSnooze = { keys, label -> sheet = InboxSheet.Snooze(keys, label) }, onTeach = { line -> sheet = teachApp(line.packageName, line.app) }, reveal = { Modifier.rise(progress, from) })
                }
                // Every row rises with the pull; one at full opacity mid-pull floats over Home like a stray banner.
                val systemFrom = start()
                index += digestLines(inbox.held.filter { it.packageName == " system" }, "system", state, now, zone, open,
                    onSnooze = { keys, label -> sheet = InboxSheet.Snooze(keys, label) }, onTeach = {}, reveal = { Modifier.rise(progress, systemFrom) })
            }

            val current = sheet
            if (current != null) {
                BackHandler { sheet = null }
                InboxSheetView(current, now, zone, Modifier.align(Alignment.BottomCenter), onClose = { sheet = null }, onSnooze = { keys, choice ->
                    sheet = null
                    state.snooze(keys, choice)
                }, onTeach = { rule ->
                    sheet = null
                    state.teach(rule)
                })
            }
        }

        NoticeLine(state)

    }
}

/** P7: the full destination label and exact text precede the one action that can leave the draft. */
@Composable
internal fun ReplyReview(draft: InboxReply, state: FocusedNotificationActivity, modifier: Modifier) {
    val edit = { state.editReply(draft, draft.text) }
    BackHandler { if (!state.confirmingReply) edit() }
    Column(modifier.fillMaxSize().navigationBarsPadding().padding(horizontal = LumoSpace.inset, vertical = LumoSpace.small)) {
        // Keep long messages readable at large font sizes without moving the confirmation off screen.
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.Bottom) {
            Text("Review reply", style = LumoType.title1, color = LumoPalette.Label)
            Spacer(Modifier.height(LumoSpace.small))
            Text(if (draft.web) "Intended chat · WhatsApp Web" else "To · ${draft.channel}", style = LumoType.footnote, color = LumoPalette.Label2)
            Text(draft.recipient, style = LumoType.headline, color = LumoPalette.Label)
            Spacer(Modifier.height(LumoSpace.small))
            Text("Your message", style = LumoType.footnote, color = LumoPalette.Label2)
            Text(draft.text, style = LumoType.body, color = LumoPalette.Label)
            if (draft.web) {
                Spacer(Modifier.height(LumoSpace.small))
                Text("Lumo can’t send from a preview. Copy this draft, then choose the right chat, paste and send in WhatsApp Web.", style = LumoType.subhead, color = LumoPalette.Label2)
            }
        }
        state.notice?.let { Text(it, Modifier.padding(top = LumoSpace.small), style = LumoType.subhead, color = LumoPalette.Label2) }
        LumoComponents.PillButton(if (draft.web) "Copy and open WhatsApp Web" else "Send reply", LumoComponents.PillVariant.Primary,
            { state.confirmReply(draft) }, modifier = Modifier.fillMaxWidth().padding(top = LumoSpace.small), enabled = !state.confirmingReply)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
            LumoComponents.PillButton("Edit", LumoComponents.PillVariant.Quiet, edit, enabled = !state.confirmingReply)
            LumoComponents.PillButton("Cancel", LumoComponents.PillVariant.Quiet, state::cancelReply, enabled = !state.confirmingReply)
        }
    }
}

/** Identity stays separate from the single source/status line. No second clock or synthetic notification. */
@Composable
private fun InboxHeading(page: InboxPage, modifier: Modifier) {
    Column(modifier, horizontalAlignment = if (page.quietCanvas) Alignment.CenterHorizontally else Alignment.Start) {
        Text(stringResource(R.string.inbox_title), Modifier.semantics { heading() }, style = LumoType.title2, color = LumoPalette.Label)
        val status = when (page) {
            InboxPage.EMPTY -> R.string.inbox_empty
            InboxPage.LOADING -> R.string.inbox_loading
            InboxPage.UNAVAILABLE -> R.string.inbox_unavailable
            InboxPage.ACCESS_OFF -> R.string.inbox_access_off
            InboxPage.WEB_ONLY -> R.string.inbox_web_only
            else -> null
        }
        if (status != null) Text(stringResource(status), Modifier.padding(top = LumoSpace.headerToGroup), style = LumoType.subhead,
            color = LumoPalette.Label2, textAlign = if (page.quietCanvas) TextAlign.Center else TextAlign.Start)
    }
}

// ---- 1. Summary sentence (P3): bold phrases are filters ----

@Composable
private fun SummarySentence(phrases: List<InboxPhrase>, progress: () -> Float, onPoint: (InboxSection) -> Unit) {
    val chunks: @Composable () -> Unit = {
        phrases.forEachIndexed { index, phrase ->
            val target = phrase.target
            Row(
                Modifier
                    .heightIn(min = 36.dp)
                    // Word by word, 20 ms apart at the shade's settle speed, like Lumo Control's sentence.
                    .rise(progress, start = (0.04f * index).coerceAtMost(0.24f))
                    .then(if (target != null) Modifier.combinedClickable(
                        interactionSource = remember { MutableInteractionSource() }, indication = null,
                        onClickLabel = "Show ${phrase.bold}", onClick = { onPoint(target) }
                    ) else Modifier),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(phrase.bold, style = LumoType.title2, color = LumoPalette.Label)
                if (phrase.tail.isNotEmpty()) Text(phrase.tail, style = LumoType.title2.copy(fontWeight = FontWeight.Normal), color = LumoPalette.Label3)
            }
        }
    }
    // One separator per gap; [InboxModel.sentenceLines] decides which gaps share a line (the rest aren't placed).
    val separators: @Composable () -> Unit = {
        repeat((phrases.size - 1).coerceAtLeast(0)) { gap ->
            Box(Modifier.heightIn(min = 36.dp).rise(progress, start = (0.04f * (gap + 1)).coerceAtMost(0.24f)), contentAlignment = Alignment.Center) {
                Text(" \u00b7 ", style = LumoType.title2.copy(fontWeight = FontWeight.Normal), color = LumoPalette.Label3)
            }
        }
    }
    // On NC's text rail (InboxMetrics.textRail): the clock above starts at the same x.
    Layout(listOf(chunks, separators), Modifier.fillMaxWidth().padding(horizontal = InboxMetrics.railInset, vertical = LumoSpace.tight)) { (items, gaps), constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val placed = items.map { it.measure(loose) }
        val seps = gaps.map { it.measure(loose) }
        val sepWidth = seps.firstOrNull()?.width ?: 0
        val width = if (constraints.hasBoundedWidth) constraints.maxWidth else placed.sumOf { it.width } + sepWidth * seps.size
        val lines = InboxModel.sentenceLines(placed.map { it.width }, sepWidth, width)
        val heights = lines.map { line -> line.maxOf { placed[it].height } }
        layout(width, heights.sum()) {
            var y = 0
            lines.forEachIndexed { l, line ->
                var x = 0
                line.forEachIndexed { j, i ->
                    if (j > 0) seps[i - 1].let { s -> s.place(x, y + (heights[l] - s.height) / 2); x += s.width }
                    placed[i].place(x, y + (heights[l] - placed[i].height) / 2); x += placed[i].width
                }
                y += heights[l]
            }
        }
    }
}

@Composable
private fun SectionHeader(title: String, highlighted: Boolean, modifier: Modifier) {
    val color by animateColorAsState(if (highlighted) LumoPalette.Tint else LumoPalette.Label3, label = "section")
    Text(title, modifier.padding(start = InboxMetrics.railInset, top = 20.dp, bottom = LumoSpace.headerToGroup), style = LumoType.sectionHeader, color = color)
}

/** Rows of one inset group: the first and last carry the group's corners. */
private fun groupShape(index: Int, count: Int): Shape {
    val r = LumoRadii.insetGroup
    return RoundedCornerShape(
        topStart = if (index == 0) r else 0.dp, topEnd = if (index == 0) r else 0.dp,
        bottomStart = if (index == count - 1) r else 0.dp, bottomEnd = if (index == count - 1) r else 0.dp
    )
}

// ---- 2. Needs you ----

@Composable
private fun NeedsRowView(
    row: NeedsRow,
    now: Long,
    zone: ZoneId,
    onOpen: () -> Unit,
    onLongPress: () -> Unit,
    actions: RowActions,
    onPick: (RowAction) -> Unit,
    onMore: () -> Unit
) {
    PressSurface(onClick = onOpen, onLongClick = onLongPress, shape = RoundedCornerShape(0.dp), color = LumoPalette.Group, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = InboxMetrics.rowInset, vertical = InboxMetrics.rowVertical), horizontalArrangement = Arrangement.spacedBy(InboxMetrics.gap)) {
            Box(Modifier.size(InboxMetrics.avatar).clip(CircleShape).background(LumoPalette.GroupPressed), contentAlignment = Alignment.Center) {
                if (row.person) Text(row.name.trim().firstOrNull { it.isLetterOrDigit() }?.uppercase() ?: "?", style = LumoType.headline, color = LumoPalette.Label)
                else AppIcon(row.latest.iconPackageName, Modifier.size(20.dp), monochrome = true)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(InboxMetrics.textGap)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(LumoSpace.compact)) {
                    // The name may use all the width the badges and time leave (a second weighted spacer
                    // used to cap it at half, cutting names that fit).
                    Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(LumoSpace.tight)) {
                        Text(row.name, Modifier.weight(1f, fill = false), style = LumoType.headline, color = LumoPalette.Label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (row.person) row.badges.take(3).forEach { AppIcon(it, Modifier.size(InboxMetrics.inlineBadge), monochrome = true) }
                    }
                    Text(NotificationGrouping.relativeTime(row.latest.postTime, now, zone), style = LumoType.footnote, color = LumoPalette.Label3, maxLines = 1)
                }
                // Subhead like every other Inbox and banner body: body at 1.5× leading made Needs rows the heaviest text on screen.
                Text(row.message, style = LumoType.subhead, color = LumoPalette.Label2, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (row.items.any { it.debugTest }) TestMark()
                ActionPills(actions, onPick, onMore, Modifier.padding(top = LumoSpace.compact))
            }
        }
    }
}

@Composable
internal fun TextPill(label: String, primary: Boolean = false, modifier: Modifier = Modifier, onClick: () -> Unit) {
    PressSurface(onClick = onClick, shape = RoundedCornerShape(LumoRadii.pill), color = if (primary) LumoPalette.TintFill else LumoPalette.GroupPressed, modifier = modifier.heightIn(min = InboxMetrics.pillHeight), contentAlignment = Alignment.Center) {
        Text(label, Modifier.padding(horizontal = InboxMetrics.pillHorizontal, vertical = LumoSpace.tight), style = LumoType.subhead, color = if (primary) LumoPalette.Tint else LumoPalette.Label, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/**
 * A row's actions on ONE line: the primary pill (it ellipsizes rather than wrap) and "⋯" for the
 * rest, which opens them in the Inbox sheet. Nothing when there's no action.
 */
@Composable
internal fun ActionPills(actions: RowActions, onPick: (RowAction) -> Unit, onMore: () -> Unit, modifier: Modifier = Modifier) {
    val primary = actions.primary ?: return
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(InboxMetrics.pillGap), verticalAlignment = Alignment.CenterVertically) {
        val target = if (primary == RowAction.Reply) Modifier.heightIn(min = LumoSpace.rowHeight) else Modifier
        TextPill(primary.label, primary = true, modifier = Modifier.weight(1f, fill = false).then(target)) { onPick(primary) }
        if (actions.more.isNotEmpty()) {
            PressSurface(onClick = onMore, shape = RoundedCornerShape(LumoRadii.pill), color = LumoPalette.GroupPressed, modifier = Modifier.size(width = InboxMetrics.moreWidth, height = InboxMetrics.pillHeight), contentAlignment = Alignment.Center) {
                Icon(LumoIcons.more, contentDescription = "More actions", modifier = Modifier.size(LumoSpace.iconRow), tint = LumoPalette.Label)
            }
        }
    }
}

/** Debug-posted notifications say so, so a screenshot can't pass a test for the user's real ones. */
@Composable
internal fun TestMark() {
    Text("Test notification", style = LumoType.caption, color = LumoPalette.Lilac)
}

// ---- 4. Codes ----

@Composable
private fun CodeRow(code: CodeItem, now: Long, zone: ZoneId, onOpen: () -> Unit, onCopy: () -> Unit) {
    Row(Modifier.fillMaxWidth().background(LumoPalette.Group).combinedClickable(onClick = onOpen).padding(horizontal = InboxMetrics.rowInset, vertical = InboxMetrics.rowVertical), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(InboxMetrics.gap)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(InboxMetrics.textGap)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(LumoSpace.tight)) {
                AppIcon(code.iconPackage, Modifier.size(InboxMetrics.inlineBadge), monochrome = true)
                Text("${code.app} \u00b7 ${NotificationGrouping.relativeTime(code.postTime, now, zone)}", style = LumoType.footnote, color = LumoPalette.Label2, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Text(code.code, style = InboxMetrics.digits.copy(letterSpacing = LumoType.title1.fontSize * 0.12f), color = LumoPalette.Label)
            Text("Hides at ${InboxModel.time(code.postTime + InboxModel.CODE_TTL_MS, zone)}", style = LumoType.caption, color = LumoPalette.Label3)
            if (code.test) TestMark()
        }
        TextPill("Copy", primary = true, onClick = onCopy)
    }
}

// ---- 5. Digest and 6. Held ----

/** One line per app; tap expands it in place; swiping the line clears that app. Returns the items added. */
private fun LazyListScope.digestLines(
    lines: List<DigestLine>,
    prefix: String,
    state: NotificationCenterState,
    now: Long,
    zone: ZoneId,
    open: (LumoNotificationItem) -> Unit,
    onSnooze: (List<String>, String) -> Unit,
    onTeach: (DigestLine) -> Unit,
    reveal: () -> Modifier
): Int {
    var added = 0
    val rows = lines.flatMap { line -> listOf<Any>(line) + if (state.expanded == line.packageName && line.items.size > 1) line.items else emptyList() }
    rows.forEachIndexed { i, row ->
        val shape = groupShape(i, rows.size)
        when (row) {
            is DigestLine -> item(key = "$prefix:${row.packageName}") {
                SwipeRow(shape, onDone = { state.done(row.keys, row.app) }, onSnooze = { onSnooze(row.keys, row.app) }, onView = { open(row.latest) }, modifier = Modifier.animateItem(placementSpec = GestureMotion.expand()).then(reveal()), divider = i > 0, dividerStart = InboxMetrics.digestTextStart) {
                    DigestLineView(row, expanded = state.expanded == row.packageName, now, zone,
                        onClick = { if (row.items.size > 1) state.toggle(row.packageName) else open(row.latest) },
                        onLongPress = { onTeach(row) })
                }
            }
            is LumoNotificationItem -> item(key = "$prefix:i:${row.key}") {
                SwipeRow(shape, onDone = { state.done(listOf(row.key), row.app) }, onSnooze = { onSnooze(listOf(row.key), row.app) }, onView = { open(row) }, modifier = Modifier.animateItem(placementSpec = GestureMotion.expand()).then(reveal()), divider = true, dividerStart = InboxMetrics.digestTextStart) {
                    DigestItemView(row, now, zone) { open(row) }
                }
            }
        }
        added++
    }
    return added
}

@Composable
private fun DigestLineView(line: DigestLine, expanded: Boolean, now: Long, zone: ZoneId, onClick: () -> Unit, onLongPress: () -> Unit) {
    PressSurface(onClick = onClick, onLongClick = onLongPress, shape = RoundedCornerShape(0.dp), color = LumoPalette.Group, modifier = Modifier.fillMaxWidth().heightIn(min = LumoSpace.rowHeight)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = InboxMetrics.rowInset, vertical = InboxMetrics.rowVertical), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(InboxMetrics.gap)) {
            AppIcon(line.iconPackage, Modifier.size(InboxMetrics.appGlyph), monochrome = true)
            Text(
                buildString {
                    append(line.app)
                    if (line.items.size > 1) append(" \u00b7 ${line.items.size}")
                    val preview = line.latest.title.ifBlank { line.latest.text }
                    if (preview.isNotBlank() && preview != line.app) append(" \u00b7 $preview")
                },
                Modifier.weight(1f), style = LumoType.subhead, color = LumoPalette.Label, maxLines = 1, overflow = TextOverflow.Ellipsis
            )
            if (line.items.any { it.debugTest }) Text("Test", style = LumoType.caption, color = LumoPalette.Lilac)
            Text(NotificationGrouping.relativeTime(line.latest.postTime, now, zone), style = LumoType.footnote, color = LumoPalette.Label3, maxLines = 1)
            if (line.items.size > 1) {
                // One glyph that turns with the expansion (draw phase only), not an up/down swap.
                val turn by animateFloatAsState(InboxMetrics.chevronDegrees(expanded), GestureMotion.expand(), label = "chevron")
                Icon(LumoIcons.chevron, contentDescription = if (expanded) "Collapse ${line.app}" else "Expand ${line.app}", Modifier.size(16.dp).graphicsLayer { rotationZ = turn }, tint = LumoPalette.Label3)
            }
        }
    }
}

@Composable
private fun DigestItemView(item: LumoNotificationItem, now: Long, zone: ZoneId, onClick: () -> Unit) {
    PressSurface(onClick = onClick, shape = RoundedCornerShape(0.dp), color = LumoPalette.Group, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().padding(start = InboxMetrics.digestTextStart, end = InboxMetrics.rowInset, top = LumoSpace.compact, bottom = LumoSpace.compact), verticalArrangement = Arrangement.spacedBy(InboxMetrics.textGap)) {
            Row {
                val title = item.title.ifBlank { item.app }
                val labelledTitle = title
                Text(labelledTitle, Modifier.weight(1f), style = LumoType.subhead, color = LumoPalette.Label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(NotificationGrouping.relativeTime(item.postTime, now, zone), style = LumoType.footnote, color = LumoPalette.Label3, maxLines = 1)
            }
            if (item.text.isNotBlank()) Text(item.text, style = LumoType.footnote, color = LumoPalette.Label2, maxLines = 3, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun HeldFooter(count: Int, shown: Boolean, highlighted: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val color by animateColorAsState(if (highlighted) LumoPalette.Tint else LumoPalette.Label2, label = "held")
    val action = stringResource(if (shown) R.string.inbox_held_collapse else R.string.inbox_held_expand)
    Row(
        modifier.fillMaxWidth().padding(top = LumoSpace.inset, bottom = if (shown) LumoSpace.headerToGroup else 0.dp)
            .combinedClickable(interactionSource = remember { MutableInteractionSource() }, indication = null, role = Role.Button, onClickLabel = action, onClick = onClick)
            .heightIn(min = LumoSpace.rowHeight).padding(horizontal = InboxMetrics.railInset),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(pluralStringResource(R.plurals.inbox_held_count, count, count), Modifier.weight(1f), style = LumoType.subhead, color = color)
        Text(stringResource(if (shown) R.string.inbox_held_hide else R.string.inbox_held_show), style = LumoType.subhead, color = LumoPalette.Tint)
    }
}

// ---- Learned quieting (suggest, don't act) ----

@Composable
private fun QuietSuggestion(app: String, count: Int, modifier: Modifier, onQuiet: () -> Unit, onKeep: () -> Unit) {
    Column(modifier.fillMaxWidth().clip(RoundedCornerShape(LumoRadii.insetGroup)).background(LumoPalette.Group).padding(InboxMetrics.rowInset), verticalArrangement = Arrangement.spacedBy(LumoSpace.compact)) {
        Text("Suggestion", style = LumoType.caption, color = LumoPalette.Label3)
        Text("Quiet $app? You've cleared $count without opening.", style = LumoType.body, color = LumoPalette.Label)
        Row(horizontalArrangement = Arrangement.spacedBy(InboxMetrics.pillGap)) {
            TextPill("Quiet", primary = true, onClick = onQuiet)
            TextPill("Keep", onClick = onKeep)
        }
    }
}

// ---- Gestures: swipe right Done; swipe left reveals View and Snooze (neutral: nothing happens until a tap) ----

private enum class RowSwipe { TRAY, REST, DONE }

private val TrayButton = 84.dp

/**
 * Finger-tracked and reversible: right past half (or a fling) is Done. Left settles open on a tray of
 * View (opens it, keeps it here) and Snooze; tapping the row or swiping back closes the tray.
 * A haptic tick marks each threshold. [onSnooze] null = View only.
 */
@Composable
private fun SwipeRow(
    shape: Shape,
    onDone: () -> Unit,
    onSnooze: (() -> Unit)?,
    onView: () -> Unit,
    modifier: Modifier = Modifier,
    divider: Boolean = false,
    dividerStart: Dp = InboxMetrics.plainTextStart,
    content: @Composable () -> Unit
) {
    val density = LocalDensity.current
    val view = LocalView.current
    val swipe = remember { lumoAnchoredState(RowSwipe.REST, density, positional = 0.45f, motion = GestureMotion.expand()) }
    val buttons = if (onSnooze != null) 2 else 1
    val trayPx = with(density) { (TrayButton * buttons).toPx() }
    val done by rememberUpdatedState(onDone)
    val scope = rememberCoroutineScope()
    fun close(then: () -> Unit = {}) { scope.launch { swipe.animateTo(RowSwipe.REST) }; then() }
    LaunchedEffect(swipe) {
        snapshotFlow { swipe.targetValue }.drop(1).collect { view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) }
    }
    LaunchedEffect(swipe) {
        snapshotFlow { swipe.settledValue }.collect { value ->
            when (value) {
                RowSwipe.DONE -> done()
                RowSwipe.TRAY, RowSwipe.REST -> {}
            }
        }
    }
    Box(modifier.fillMaxWidth().clip(shape).onSizeChanged { size ->
        swipe.updateAnchors(DraggableAnchors {
            RowSwipe.TRAY at -trayPx
            RowSwipe.REST at 0f
            RowSwipe.DONE at size.width.toFloat()
        })
    }) {
        // What the swipe will do, under the row; drawn only while the row is moved.
        Row(
            Modifier.matchParentSize().background(LumoPalette.GroupPressed).graphicsLayer {
                compositingStrategy = CompositingStrategy.ModulateAlpha
                alpha = if (swipe.offset.orZero() == 0f) 0f else 1f
            }.padding(horizontal = 20.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Done", style = LumoType.subhead, color = LumoPalette.Tint)
            Spacer(Modifier.weight(1f))
        }
        // The tray: real buttons at the right edge, uncovered as the row moves left.
        Row(Modifier.align(Alignment.CenterEnd).matchParentSize().graphicsLayer { alpha = if (swipe.offset.orZero() < 0f) 1f else 0f }) {
            Spacer(Modifier.weight(1f))
            TrayAction("View", LumoPalette.Tint) { close(onView) }
            if (onSnooze != null) TrayAction("Snooze", LumoPalette.Amber) { close(onSnooze) }
        }
        Box(Modifier.offset { IntOffset(swipe.offset.orZero().roundToInt(), 0) }.anchoredDraggable(swipe, Orientation.Horizontal)) {
            Column {
                // Starts at the row's text column (InboxMetrics), like LumoComponents.ListRow.
                if (divider) Box(Modifier.fillMaxWidth().background(LumoPalette.Group).padding(start = dividerStart).height(LumoSpace.hairline).background(LumoPalette.Separator))
                content()
            }
            // While the tray is open, a tap on the row closes it instead of opening the row.
            if (swipe.settledValue == RowSwipe.TRAY) Box(Modifier.matchParentSize().pointerInput(Unit) { detectTapGestures { close() } })
        }
    }
}

@Composable
private fun TrayAction(label: String, color: androidx.compose.ui.graphics.Color, onClick: () -> Unit) {
    Box(Modifier.width(TrayButton).fillMaxHeight().background(LumoPalette.GroupPressed).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
        Text(label, style = LumoType.subhead, color = color)
    }
}

private fun Float.orZero(): Float = if (isNaN()) 0f else this

// ---- Sheets: Snooze and Teach ----

@Composable
private fun InboxSheetView(
    sheet: InboxSheet,
    now: Long,
    zone: ZoneId,
    modifier: Modifier,
    onClose: () -> Unit,
    onSnooze: (List<String>, InboxModel.SnoozeChoice) -> Unit,
    onTeach: (TeachRule) -> Unit
) {
    Column(
        modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp)
            .clip(RoundedCornerShape(LumoRadii.sheet)).background(LumoPalette.Elevated)
            .pointerInput(Unit) { detectTapGestures { } } // taps inside don't fall through to dismiss
            .padding(vertical = 8.dp)
    ) {
        val title = when (sheet) {
            is InboxSheet.Snooze -> "Snooze ${sheet.label.take(32)}"
            is InboxSheet.Teach -> "Teach Lumo about ${sheet.title.take(32)}"
            is InboxSheet.Actions -> sheet.title.take(40)
        }
        Text(title, Modifier.padding(horizontal = 20.dp, vertical = LumoSpace.small), style = LumoType.headline, color = LumoPalette.Label, maxLines = 1, overflow = TextOverflow.Ellipsis)
        when (sheet) {
            is InboxSheet.Snooze -> InboxModel.snoozeChoices(now, zone).forEach { choice ->
                SheetRow(choice.label, InboxModel.time(choice.untilMillis, zone)) { onSnooze(sheet.keys, choice) }
            }
            is InboxSheet.Teach -> sheet.options.forEach { rule ->
                SheetRow(
                    when (rule.action) {
                        TeachAction.ALWAYS_PERSON, TeachAction.ALWAYS_APP -> "Always show ${rule.label}"
                        TeachAction.QUIET_APP -> "Quiet ${rule.label}"
                        TeachAction.NEVER_APP -> "Never show ${rule.label}"
                    },
                    when (rule.action) {
                        TeachAction.ALWAYS_PERSON -> "Never held"
                        TeachAction.ALWAYS_APP -> "Never held"
                        TeachAction.QUIET_APP -> "Goes to Held"
                        TeachAction.NEVER_APP -> "Only in History"
                    }
                ) { onTeach(rule) }
            }
            // Close first: Snooze… then opens its own sheet in the same slot.
            is InboxSheet.Actions -> sheet.actions.forEach { action -> SheetRow(action.label, "") { onClose(); sheet.pick(action) } }
        }
        SheetRow("Cancel", "", onClick = onClose)
    }
}

@Composable
private fun SheetRow(label: String, detail: String, onClick: () -> Unit) {
    PressSurface(onClick = onClick, shape = RoundedCornerShape(0.dp), color = LumoPalette.Elevated, modifier = Modifier.fillMaxWidth().heightIn(min = LumoSpace.rowHeight)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(label, Modifier.weight(1f), style = LumoType.body, color = if (label == "Cancel") LumoPalette.Label2 else LumoPalette.Label)
            if (detail.isNotEmpty()) Text(detail, style = LumoType.footnote, color = LumoPalette.Label3)
        }
    }
}

/** What just happened (Done, Snoozed, Sent), with Undo during its 4 s window. */
@Composable
private fun NoticeLine(state: NotificationCenterState) {
    val notice = state.notice
    LaunchedEffect(notice) {
        if (notice != null) {
            delay(if (notice.undo != null) NotificationCenterState.UNDO_MS else 3_000L)
            state.clearNotice(notice)
        }
    }
    if (notice == null) return
    Row(Modifier.fillMaxWidth().heightIn(min = LumoSpace.rowHeight).padding(horizontal = InboxMetrics.textRail), verticalAlignment = Alignment.CenterVertically) {
        Text(notice.text, Modifier.weight(1f), style = LumoType.footnote, color = LumoPalette.Label2, maxLines = 1, overflow = TextOverflow.Ellipsis)
        val undo = notice.undo
        if (undo != null) TextPill("Undo", modifier = Modifier.heightIn(min = LumoSpace.rowHeight), onClick = undo)
    }
}
