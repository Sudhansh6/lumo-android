@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class, androidx.compose.foundation.ExperimentalFoundationApi::class)

package com.sudhansh6.lumo

import androidx.compose.ui.draw.clipToBounds
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.SignalCellularAlt
import androidx.compose.material.icons.rounded.WifiTethering
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.ui.graphics.CompositingStrategy
import android.view.HapticFeedbackConstants
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Alarm
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material.icons.rounded.Widgets
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.Image
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap
import android.content.Context

/**
 * Lumo Control (docs/design/CONTROL_CENTER.md, binding): the phone's state as a sentence you can
 * touch, modes that bundle intent, live things, at most two offers, physical Light/Sound fields in
 * thumb reach, labeled utilities and one "Change something…" input. It replaces the iOS grid and
 * reads/acts only through [ControlCenterState]; utilities come from G's UiConfig (live via
 * UiConfigStore). [progress] is the shade's 0..1 pull, read only in layer lambdas for the reveal.
 */
@Composable
internal fun LumoControl(
    state: ControlCenterState,
    progress: () -> Float,
    onDismiss: () -> Unit,
    onRoute: (String) -> Unit,
    onAsk: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    CountRecompositions("Control")
    val context = LocalContext.current
    val store = remember { UiConfigStore.shared(context.filesDir) }
    val ui by store.state.collectAsState()
    LaunchedEffect(store) { store.load() }
    val now by rememberNow()
    val facts = state.facts(now)
    var dismissed by remember { mutableStateOf(emptySet<String>()) }
    // P17 hold for options: long-pressing "Bluetooth" opens its device list in place, no new screen.
    var deviceList by remember { mutableStateOf(false) }
    val input = rememberDockedInputState()
    var text by remember { mutableStateOf("") }
    var appHits by remember { mutableStateOf<List<SearchHit>>(emptyList()) }
    val appVersion by SearchRepository.appChanges.collectAsState()
    LaunchedEffect(text, appVersion) {
        appHits = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { SearchRepository.instantApps(context, text, limit = 3) }
    }
    var editing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val focused = LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(focused) { if (focused) state.refresh() }

    fun edit(transform: (List<UiTile>) -> List<UiTile>, summary: String) {
        scope.launch {
            try {
                val saved = store.update { it.copy(controlCenter = transform(it.controlCenter)) } ?: return@launch
                state.noteChange(summary) { scope.launch {
                    try {
                        if (store.undo(expectedRevision = saved.revision) == null) state.noteChange("Controls changed since then. Nothing undone.", null)
                    } catch (_: java.io.IOException) { state.noteChange("Couldn't undo. Try again.", null) }
                } }
            } catch (_: java.io.IOException) {
                state.noteChange("Couldn't save controls. Try again.", null)
            }
        }
    }

    fun submit() {
        val typed = text.trim()
        if (typed.isEmpty()) return
        text = ""
        input.dismiss()
        onAsk(typed)
    }

    Column(
        modifier.fillMaxSize().pointerInput(Unit) {
            // A tap on empty space hides the keyboard first, then dismisses (not while editing: Back leaves the editor).
            detectTapGestures { if (input.focused) input.dismiss() else if (!editing) onDismiss() }
        }
    ) {
        if (editing) {
            LumoControlEditor(ui.config.controlCenter, input, onChange = ::edit, onClose = { editing = false }, footer = { ChangeLine(state) }, modifier = Modifier.weight(1f))
        } else {
            // One vertical rhythm: every section is ControlRhythm apart, with no per-row paddings. The dock below brings
            // its own compact top, so the bottom pad tops that up to the same gap.
            Column(
                Modifier.weight(1f).fillMaxWidth().padding(top = LocalStatusInset.current, bottom = ControlRhythm - LumoSpace.compact),
                verticalArrangement = Arrangement.spacedBy(ControlRhythm)
            ) {
                if (text.isNotBlank()) {
                    val hits = rememberLazyListState()
                    DismissDockedInputOnDrag(input, hits.interactionSource)
                    LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = hits, reverseLayout = true) {
                        items(appHits, key = { it.id }) { app ->
                            LumoComponents.ListRow(app.title, subtitle = "App", onClick = {
                                if (SearchRepository.launch(context, app)) onDismiss()
                            })
                        }
                    }
                } else FitColumn(Modifier.weight(1f).fillMaxWidth().clipToBounds()) {
                    StateSentence(ControlSentence.phrases(facts), state, progress, onLongPress = { action ->
                        if (action == PhraseAction.BLUETOOTH) deviceList = !deviceList else longPress(action, state)
                    })
                    if (deviceList) DeviceList(state.pairedDevices(), connected = state.bluetoothDevice, onOpen = state::openBluetooth, onClose = { deviceList = false })
                    Modes(facts, state, progress)
                    LiveStrip(facts, state, progress)
                    Suggestions(ControlSuggestions.pick(facts, dismissed).take(ControlSuggestions.MAX), state, progress, onDismissSuggestion = { dismissed = dismissed + it })
                }
                if (text.isBlank()) {
                PhysicalField(
                    label = "Light", icon = LumoIcons.brightness, value = state.brightness, fill = LumoPalette.Amber.copy(alpha = 0.42f),
                    progress = progress, order = 0, onChange = state::setBrightnessLevel,
                    onDrag = state::previewBrightness
                )
                PhysicalField(
                    label = "Sound", icon = LumoIcons.volume, value = state.volume, fill = LumoPalette.Label.copy(alpha = 0.22f),
                    progress = progress, order = 1, onChange = state::setVolumeLevel, onDrag = {}
                )
                Utilities(ui.config.controlCenter, state, progress, onRoute, onEdit = { input.dismiss(); editing = true })
                }
                ChangeLine(state)
            }
        }
        if (!editing) DockedInput(
            value = text,
            onValueChange = { text = it },
            onSubmit = ::submit,
            placeholder = "Change something\u2026",
            state = input,
            trailing = {
                if (text.isNotBlank()) DockedInputButton(Icons.Rounded.ArrowUpward, "Apply", fill = LumoPalette.Tint, tint = LumoPalette.Canvas, onClick = ::submit)
            },
            maxLines = 2
        )
    }
}

/** 0..1 for an element that starts revealing at [start] of the pull; finishes with the pull. */
internal fun revealAt(progress: Float, start: Float): Float = ((progress - start) / (1f - start)).coerceIn(0f, 1f)

/** Opacity + a 4 dp rise, finger-tracked. Layer-only: no recomposition or layout during the pull. */
internal fun Modifier.rise(progress: () -> Float, start: Float): Modifier = graphicsLayer {
    val t = revealAt(progress(), start)
    compositingStrategy = CompositingStrategy.ModulateAlpha
    alpha = t
    translationY = (1f - t) * 4.dp.toPx()
}

// ---- 1. State sentence (P3 header sentence; facts, so unmarked per P10) ----

@Composable
private fun StateSentence(phrases: List<Phrase>, state: ControlCenterState, progress: () -> Float, onLongPress: (PhraseAction) -> Unit) {
    // Each phrase is one pill (glyph + short label), so the line wraps only between phrases and no
    // separator can strand at a line's start or end.
    FlowRow(
        Modifier.fillMaxWidth().padding(horizontal = LumoSpace.inset),
        horizontalArrangement = Arrangement.spacedBy(LumoSpace.compact),
        verticalArrangement = Arrangement.spacedBy(LumoSpace.compact)
    ) {
        phrases.forEachIndexed { index, phrase ->
            ControlPill(
                icon = phraseIcon(phrase.icon),
                label = phrase.label,
                tint = if (phrase.on) LumoPalette.Label else LumoPalette.Label3,
                style = LumoType.headline,
                external = phrase.panel,
                // Word by word: 20 ms apart at the shade's settle speed (\u2248 0.04 of the pull).
                modifier = Modifier.rise(progress, start = (0.04f * index).coerceAtMost(0.24f)),
                onLongClick = { onLongPress(phrase.action) },
                onClick = { tap(phrase.action, state) }
            )
        }
    }
}

/**
 * Lumo Control's one pill: the state line's phrases and the live strip's chips share it, so every
 * pill has the same height, padding, glyph size and shape; only the text style carries the hierarchy
 * (the state line is `headline`, live chips `subhead`). [external] adds the small "opens Android" glyph.
 */
@Composable
private fun ControlPill(
    icon: ImageVector,
    label: String,
    tint: Color,
    style: androidx.compose.ui.text.TextStyle,
    modifier: Modifier = Modifier,
    external: Boolean = false,
    maxLabel: androidx.compose.ui.unit.Dp = androidx.compose.ui.unit.Dp.Unspecified,
    onLongClick: (() -> Unit)? = null,
    onClick: () -> Unit
) {
    Row(
        modifier
            .clip(CircleShape)
            .background(LumoPalette.Group)
            .combinedClickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClickLabel = label,
                onLongClick = onLongClick,
                onClick = onClick
            )
            .heightIn(min = ControlMetrics.pillHeight)
            .padding(horizontal = LumoSpace.small),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(ControlMetrics.glyph), tint = tint)
        Text(label, Modifier.padding(start = LumoSpace.compact).widthIn(max = maxLabel), style = style, color = tint, maxLines = 1, overflow = TextOverflow.Ellipsis)
        // Leaves Lumo for Android's panel: a small external glyph, never a text arrow.
        if (external) Icon(Icons.Rounded.OpenInNew, contentDescription = "Opens Android's panel", modifier = Modifier.padding(start = LumoSpace.tight).size(ControlMetrics.smallGlyph), tint = LumoPalette.Label3)
    }
}

/** Lumo Control's sizes beyond the shared spacing tokens; one place, so pills, rows and cards agree. */
internal object ControlMetrics {
    /** Pills, chips and round buttons: the touch target. */
    val pillHeight = 44.dp
    /** Glyphs in pills, chips and round buttons. */
    val glyph = 20.dp
    /** The trailing "opens Android" glyph. */
    val smallGlyph = 16.dp
    /** Mode cards: the least height (title, two lines); they grow together with the font scale. */
    val modeCardMinHeight = 112.dp
    /** The mode card's mark slot ("Likely"), kept even when empty so every title lines up. */
    val markRow = 16.dp
    val fieldMinHeight = 72.dp
}

private fun phraseIcon(icon: PhraseIcon): ImageVector = when (icon) {
    PhraseIcon.AIRPLANE -> LumoIcons.flight
    PhraseIcon.DND -> LumoIcons.dnd
    PhraseIcon.SILENT -> LumoIcons.silent
    PhraseIcon.RINGER -> LumoIcons.ringer
    PhraseIcon.WIFI -> LumoIcons.wifi3
    PhraseIcon.MOBILE -> Icons.Rounded.SignalCellularAlt
    PhraseIcon.OFFLINE -> LumoIcons.wifiOff
    PhraseIcon.HEADPHONES -> Icons.Rounded.Headphones
    PhraseIcon.BLUETOOTH -> LumoIcons.bluetooth
    PhraseIcon.BLUETOOTH_OFF -> LumoIcons.bluetoothOff
    PhraseIcon.CHARGING -> LumoIcons.batteryCharging
    PhraseIcon.BATTERY -> LumoIcons.battery100
    PhraseIcon.BATTERY_LOW -> LumoIcons.battery25
}

private fun tap(action: PhraseAction, state: ControlCenterState) {
    when (action) {
        PhraseAction.QUIET -> when {
            state.activeMode != null && state.dnd -> state.endMode()
            state.dnd -> state.toggleDnd()
            else -> state.toggleSilent()
        }
        PhraseAction.NETWORK -> if (state.wifi || !state.mobile) state.openWifi() else state.openMobile()
        PhraseAction.BLUETOOTH -> state.toggleBluetooth()
        PhraseAction.BATTERY -> state.openBattery()
        PhraseAction.AIRPLANE -> state.openAirplane()
    }
}

/** Long-press opens the detail: Android's own lists (networks, devices, sound), honestly a system screen. */
private fun longPress(action: PhraseAction, state: ControlCenterState) {
    when (action) {
        PhraseAction.QUIET -> state.openSound()
        PhraseAction.NETWORK -> state.openWifiSettings()
        PhraseAction.BLUETOOTH -> state.openBluetooth()
        PhraseAction.BATTERY -> state.openBattery()
        PhraseAction.AIRPLANE -> state.openAirplane()
    }
}

/**
 * Bluetooth's detail list: paired devices, the connected one marked. Android 10 has no public API
 * to connect a device, so a row opens Android's Bluetooth list (and says so with the arrow).
 */
@Composable
private fun DeviceList(devices: List<String>, connected: String?, onOpen: () -> Unit, onClose: () -> Unit) {
    Column(Modifier.padding(horizontal = LumoSpace.inset).fillMaxWidth().clip(RoundedCornerShape(LumoRadii.controlTile)).background(LumoPalette.Group)) {
        Row(Modifier.fillMaxWidth().padding(start = LumoSpace.inset), verticalAlignment = Alignment.CenterVertically) {
            Text("Paired devices", Modifier.weight(1f), style = LumoType.footnote, color = LumoPalette.Label2)
            PressSurface(onClick = onClose, shape = CircleShape, color = Color.Transparent, modifier = Modifier.size(ControlMetrics.pillHeight), contentAlignment = Alignment.Center) {
                Icon(LumoIcons.close, contentDescription = "Close", modifier = Modifier.size(ControlMetrics.glyph), tint = LumoPalette.Label3)
            }
        }
        val rows = devices.ifEmpty { listOf("No paired devices") }
        rows.forEach { name ->
            PressSurface(onClick = onOpen, shape = RoundedCornerShape(0.dp), color = Color.Transparent, modifier = Modifier.fillMaxWidth().heightIn(min = LumoSpace.rowHeight), contentAlignment = Alignment.CenterStart) {
                Row(Modifier.fillMaxWidth().padding(horizontal = LumoSpace.inset, vertical = LumoSpace.small), verticalAlignment = Alignment.CenterVertically) {
                    Text(name, Modifier.weight(1f), style = LumoType.body, color = LumoPalette.Label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (name == connected) Text("Connected", style = LumoType.footnote, color = LumoPalette.Tint)
                    else Icon(Icons.Rounded.OpenInNew, contentDescription = "Opens Android's Bluetooth list", modifier = Modifier.size(ControlMetrics.smallGlyph), tint = LumoPalette.Label3)
                }
            }
        }
    }
}

// ---- 2. Modes (the hero): context-ranked; the inferred leader carries P10's mark ----

private val ControlCardShape = RoundedCornerShape(LumoRadii.controlTile)

@Composable
private fun Modes(facts: ControlFacts, state: ControlCenterState, progress: () -> Float) {
    val ranked = ControlModes.rank(facts)
    val reason = ControlModes.reason(facts)
    // Equal cards, 2.5 in view: the half card says "scroll", and no card is cut mid-text by surprise.
    BoxWithConstraints(Modifier.fillMaxWidth().rise(progress, start = 0.2f)) {
        val gap = LumoSpace.compact
        val cardWidth = (maxWidth - LumoSpace.inset - gap * 2) / 2.5f
        // Equal heights that grow with the font scale: the row is as tall as its tallest card.
        Row(
            Modifier.fillMaxWidth().height(IntrinsicSize.Min).horizontalScroll(rememberScrollState()).padding(horizontal = LumoSpace.inset),
            horizontalArrangement = Arrangement.spacedBy(gap)
        ) {
            ranked.forEachIndexed { index, mode ->
                val active = state.activeMode == mode
                val until = ControlModes.until(mode, facts)
                val line = if (active) state.modeUntil?.let { "On until ${facts.time(it)}" } ?: "On \u00b7 tap to end" else ControlModes.line(mode, facts)
                PressSurface(
                    onClick = {
                        state.toggleMode(mode, until, "${mode.title} on" + (until?.let { " until ${facts.time(it)}" } ?: ""))
                    },
                    shape = ControlCardShape,
                    color = LumoPalette.Group,
                    modifier = Modifier
                        .width(cardWidth)
                        .fillMaxHeight()
                        .heightIn(min = ControlMetrics.modeCardMinHeight)
                        .then(if (active) Modifier.drawBehind { modeGlow() }.border(1.dp, LumoPalette.Amber.copy(alpha = 0.7f), ControlCardShape) else Modifier)
                ) {
                    // Fixed slots, top-aligned: mark row, title, two subtitle lines. Every card lines up.
                    Column(Modifier.fillMaxSize().padding(horizontal = LumoSpace.small, vertical = LumoSpace.small)) {
                        Box(Modifier.fillMaxWidth().heightIn(min = ControlMetrics.markRow), contentAlignment = Alignment.CenterStart) {
                            if (index == 0 && reason != null) InferenceMark("Likely")
                        }
                        Spacer(Modifier.height(LumoSpace.tight))
                        Text(mode.title, style = LumoType.headline, color = if (active) LumoPalette.Amber else LumoPalette.Label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(line, style = LumoType.footnote, color = LumoPalette.Label2, minLines = 2, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.modeGlow() {
    drawRoundRect(LumoPalette.Amber.copy(alpha = 0.10f), cornerRadius = CornerRadius(LumoRadii.controlTile.toPx()))
}

/** P10 inference mark: a lilac dot + "Likely"/source. Facts never carry it. */
@Composable
internal fun InferenceMark(text: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(LumoSpace.inferenceDot).clip(CircleShape).background(LumoPalette.Lilac))
        Text(text, Modifier.padding(start = LumoSpace.inferenceDot), style = LumoType.caption, color = LumoPalette.Lilac, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

// ---- 3. Live strip: only when something is live ----

@Composable
private fun LiveStrip(facts: ControlFacts, state: ControlCenterState, progress: () -> Float) {
    val media = state.media
    val alarm = facts.nextAlarmMillis?.takeIf { it - facts.nowMillis in 0..(12 * 3_600_000L) }
    val drive = state.activeMode == ControlMode.DRIVE
    if (media == null && alarm == null && !drive) return
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = LumoSpace.inset).rise(progress, start = 0.3f),
        horizontalArrangement = Arrangement.spacedBy(LumoSpace.compact)
    ) {
        if (media != null) LiveChip(if (media.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, listOfNotNull(media.title, media.subtitle).joinToString(" \u00b7 "), state::togglePlayback)
        if (alarm != null) LiveChip(Icons.Rounded.Alarm, "Alarm ${facts.time(alarm)} \u00b7 in ${span(alarm - facts.nowMillis)}", state::openAlarms)
        if (drive) LiveChip(LumoIcons.drive, "Maps") { state.openDirections("") }
    }
}

private fun span(millis: Long): String {
    val minutes = (millis / 60_000L).coerceAtLeast(0L)
    return if (minutes >= 60) "${minutes / 60} h ${minutes % 60} m" else "$minutes m"
}

@Composable
private fun LiveChip(icon: ImageVector, label: String, onClick: () -> Unit) =
    ControlPill(icon, label, LumoPalette.Label, LumoType.subhead, maxLabel = 220.dp, onClick = onClick)

private val SuggestionRow = 56.dp
private val ChangeLineHeight = 36.dp

// ---- 4. Suggestions: at most two (P12 one proposal, each with its reason; P18 quiet: only when actionable) ----

@Composable
private fun Suggestions(items: List<ControlSuggestion>, state: ControlCenterState, progress: () -> Float, onDismissSuggestion: (String) -> Unit) {
    // Rows go straight into FitColumn, which drops the ones that don't fit (Optional).
    items.forEach { item ->
            PressSurface(
                onClick = {
                    when (item) {
                        is ControlSuggestion.SilenceUntil -> state.toggleMode(ControlMode.FOCUS, item.untilMillis, item.label)
                    }
                    onDismissSuggestion(item.id)
                },
                shape = RoundedCornerShape(LumoRadii.controlTile),
                color = LumoPalette.Group,
                modifier = Modifier.layoutId(Optional).padding(horizontal = LumoSpace.inset).fillMaxWidth().heightIn(min = SuggestionRow).rise(progress, start = 0.35f),
                contentAlignment = Alignment.CenterStart
            ) {
                Row(Modifier.fillMaxWidth().padding(start = LumoSpace.small), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).padding(vertical = LumoSpace.compact)) {
                        Text(item.label, style = LumoType.callout, color = LumoPalette.Label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        InferenceMark(item.reason)
                    }
                    PressSurface(onClick = { onDismissSuggestion(item.id) }, shape = CircleShape, color = Color.Transparent, modifier = Modifier.size(ControlMetrics.pillHeight), contentAlignment = Alignment.Center) {
                        Icon(LumoIcons.close, contentDescription = "Not now", modifier = Modifier.size(ControlMetrics.glyph), tint = LumoPalette.Label3)
                    }
                }
            }
    }
}

/** Control Center's one vertical rhythm, between every section. */
private val ControlRhythm = LumoSpace.small

/** A row the flexible part may drop when it doesn't fit (suggestions). */
private object Optional

/**
 * The flexible part: children stack ControlRhythm apart, anchored to the bottom (right above Light), so leftover
 * height sits under the header instead of opening uneven gaps. [Optional] rows that don't fit are dropped, in rank
 * order; if the rest still overflows, the top clips, never the fields below.
 */
@Composable
private fun FitColumn(modifier: Modifier, content: @Composable () -> Unit) = Layout(content, modifier) { measurables, constraints ->
    val gap = ControlRhythm.roundToPx()
    val loose = constraints.copy(minWidth = 0, minHeight = 0, maxHeight = Constraints.Infinity)
    val all = measurables.map { it.layoutId to it.measure(loose) }
    var total = -gap
    all.forEach { (id, p) -> if (id != Optional) total += gap + p.height }
    val shown = all.filter { (id, p) -> id != Optional || (total + gap + p.height <= constraints.maxHeight).also { fits -> if (fits) total += gap + p.height } }
    layout(constraints.maxWidth, constraints.maxHeight) {
        var y = constraints.maxHeight - maxOf(total, 0)
        shown.forEach { (_, p) -> p.place(0, y); y += p.height + gap }
    }
}

// ---- 5. Physical fields: drag anywhere, big value while dragging, ticks at quarters ----

private val FieldShape = RoundedCornerShape(LumoRadii.controlTile)

@Composable
private fun PhysicalField(
    label: String,
    icon: ImageVector,
    value: Float?,
    fill: Color,
    progress: () -> Float,
    order: Int,
    onChange: (Float?) -> Unit,
    onDrag: (Float) -> Unit
) {
    val view = LocalView.current
    val latest by rememberUpdatedState(value)
    val change by rememberUpdatedState(onChange)
    val drag by rememberUpdatedState(onDrag)
    var preview by remember { mutableStateOf<Float?>(null) }
    val shown = preview ?: value
    val percent = shown?.let { "${(it * 100).roundToInt()} %" } ?: "—"
    Box(
        Modifier
            .padding(horizontal = LumoSpace.inset)
            .fillMaxWidth()
            .heightIn(min = ControlMetrics.fieldMinHeight)
            .rise(progress, start = 0.25f + 0.05f * order)
            .clip(FieldShape)
            .background(LumoPalette.Group)
            // The fill "fills with light" as the shade opens: its width follows the pull, then the value.
            .drawBehind {
                val t = revealAt(progress(), 0.25f + 0.05f * order)
                drawRoundRect(fill, size = Size(size.width * (shown ?: 0f).coerceIn(0f, 1f) * t, size.height), cornerRadius = CornerRadius(LumoRadii.controlTile.toPx()))
            }
            .pointerInput(Unit) {
                detectHorizontalDragGestures(
                    onDragStart = { preview = latest; latest?.let(drag) },
                    onDragEnd = { change(preview); preview = null; drag(-1f) },
                    onDragCancel = { preview = null; drag(-1f) }
                ) { pointer, dx ->
                    pointer.consume()
                    val current = preview ?: return@detectHorizontalDragGestures
                    val next = (current + dx / size.width).coerceIn(0f, 1f)
                    // Haptic ticks at 0/25/50/75/100.
                    if ((current * 4).toInt() != (next * 4).toInt() || (next == 0f && current > 0f) || (next == 1f && current < 1f)) {
                        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    }
                    preview = next
                    drag(next)
                }
            },
        contentAlignment = Alignment.CenterStart
    ) {
        // Icon, label and value share the label's baseline (the icon's glyph bottom sits on it), so the
        // big value while dragging grows upward instead of re-centering the row.
        Row(Modifier.fillMaxWidth().padding(horizontal = LumoSpace.inset, vertical = LumoSpace.small)) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(LumoSpace.iconTile).alignBy { it.measuredHeight * 5 / 6 }, tint = LumoPalette.Label)
            Text(label, Modifier.padding(start = LumoSpace.small).weight(1f).alignByBaseline(), style = LumoType.headline, color = LumoPalette.Label)
            Text(
                percent,
                Modifier.alignByBaseline(),
                style = if (preview != null) LumoType.title1 else LumoType.headline,
                color = if (preview != null) LumoPalette.Label else LumoPalette.Label2
            )
        }
    }
}

// ---- 6. Utilities: labeled glyphs from G's UiConfig + Lumo's fixed routes; Edit (or hold) to arrange ----


/** Only saved shortcuts: removing a tile must not resurrect a synthetic default. */
/** The shortcut row's tiles, once each: a repeated id, or the same control under another id (two Rotates), shows once. */
internal fun utilityTiles(config: List<UiTile>): List<UiTile> = config.filter { ControlPlacement.slot(it.kind) == ControlSlot.SHORTCUT }
    .distinctBy { it.id }.distinctBy { listOf(it.kind, it.packageName, it.url, it.actionId, it.seconds) }

@Composable
private fun Utilities(config: List<UiTile>, state: ControlCenterState, progress: () -> Float, onRoute: (String) -> Unit, onEdit: () -> Unit) {
    val items = remember(config) { utilityTiles(config) }
    val route: (UiDestination) -> Unit = { onRoute(it.name.lowercase()) }
    // App shortcuts show the app's own name and icon (as the launcher does), not a package fragment.
    val context = LocalContext.current
    val apps = remember(items) { appGlyphs(context, items) }
    fun label(tile: UiTile) = utilityLabel(tile, tile.appPackage()?.let { apps[it]?.label })

    // Two sections of the panel's one rhythm: the text row, then the circles (no wrapper, no paddings of their own).
    Row(Modifier.fillMaxWidth().padding(horizontal = LumoSpace.inset).rise(progress, start = 0.4f), horizontalArrangement = Arrangement.spacedBy(LumoSpace.compact)) {
            ArrangeAction("Settings") { onRoute("settings") }
            ArrangeAction("Apps") { onRoute("apps") }
            Spacer(Modifier.weight(1f))
            ArrangeAction("Edit", onEdit)
        }
        // Q21: slots share the measured width (six fit at 57 dp on a 360 dp phone). Only when more than
        // fit at UtilityMinSlot does the row scroll, and then a half slot peeks so it reads as scrollable.
        BoxWithConstraints(Modifier.fillMaxWidth().rise(progress, start = 0.4f)) {
        val avail = maxWidth - LumoSpace.inset
        val fits = (avail / UtilityMinSlot).toInt().coerceAtLeast(1)
        val scrolls = items.size > fits
        val slot = if (scrolls) avail / (fits - 0.5f).coerceAtLeast(1f) else avail / items.size.coerceAtLeast(1)
        Row(Modifier.fillMaxWidth().then(if (scrolls) Modifier.horizontalScroll(rememberScrollState()) else Modifier).padding(horizontal = LumoSpace.compact)) {
            items.forEach { item ->
                val status = when (item.kind) {
                    UiTileKind.HOTSPOT -> state.hotspot
                    UiTileKind.MOBILE_DATA -> state.mobileData
                    UiTileKind.AIRPLANE -> state.airplane
                    UiTileKind.FLASHLIGHT -> state.flashlight
                    UiTileKind.ROTATION_LOCK -> state.rotationLocked
                    else -> null
                }
                val active = status == true
                Column(
                    Modifier
                        .width(slot)
                        .semantics { if (status != null) stateDescription = if (status) "On" else "Off" }
                        .combinedClickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClickLabel = label(item),
                            // Hold opens the editor, as on Android's Quick Settings.
                            onLongClick = onEdit,
                            onClick = { state.activateTile(item, route) }
                        ),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    UtilityGlyph(item, item.appPackage()?.let { apps[it] }, label(item), active)
                }
            }
        }
    }
}

/** One utility as the panel and its editor draw it: the circle glyph (the app's own icon for an app) and its caption. */
@Composable
internal fun UtilityGlyph(tile: UiTile, app: AppGlyph?, label: String, active: Boolean = false) {
    Box(Modifier.size(UtilityCircle).clip(CircleShape).background(if (active) LumoPalette.Tint else LumoPalette.Group), contentAlignment = Alignment.Center) {
        if (app?.icon != null) Image(app.icon, contentDescription = null, modifier = Modifier.size(LumoSpace.appIcon))
        else Icon(utilityIcon(tile), contentDescription = null, modifier = Modifier.size(LumoSpace.iconRow), tint = if (active) LumoPalette.Canvas else LumoPalette.Label)
    }
    // The slot's width less a tight inset each side: neighbours' labels keep an 8 dp gap and ellipsize inside it.
    Text(label, Modifier.padding(start = LumoSpace.tight, end = LumoSpace.tight, top = LumoSpace.tight), style = LumoType.caption, color = LumoPalette.Label2,
        maxLines = 1, overflow = TextOverflow.Ellipsis)
}

internal val UtilityCircle = LumoSpace.rowHeight
/** The narrowest utility slot: the circle plus 8 dp, so labels like "Settings" never touch. */
private val UtilityMinSlot = UtilityCircle + LumoSpace.compact

internal class AppGlyph(val label: String, val icon: ImageBitmap?)

internal fun UiTile.appPackage(): String? = packageName?.takeIf { kind == UiTileKind.APP_SHORTCUT }

/** Each app shortcut's launcher label and icon; an app that's gone is absent (its tile shows the package fallback). */
internal fun appGlyphs(context: Context, tiles: List<UiTile>): Map<String, AppGlyph> =
    tiles.mapNotNull { it.appPackage() }.distinct().mapNotNull { pkg -> appGlyph(context, pkg)?.let { pkg to it } }.toMap()

private fun appGlyph(context: Context, pkg: String): AppGlyph? = runCatching {
    val pm = context.packageManager
    val info = pm.getApplicationInfo(pkg, 0)
    AppGlyph(pm.getApplicationLabel(info).toString(), runCatching { pm.getApplicationIcon(info).toBitmap(96, 96).asImageBitmap() }.getOrNull())
}.getOrNull()

@Composable
internal fun ArrangeAction(label: String, onClick: () -> Unit) {
    PressSurface(onClick = onClick, shape = CircleShape, color = LumoPalette.Group, modifier = Modifier.heightIn(min = ControlMetrics.pillHeight), contentAlignment = Alignment.Center) {
        Text(label, Modifier.padding(horizontal = LumoSpace.small, vertical = LumoSpace.tight), style = LumoType.caption, color = LumoPalette.Label, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

internal fun utilityLabel(tile: UiTile, appLabel: String? = null): String = when (tile.kind) {
    UiTileKind.TIMER -> tile.seconds?.takeIf { it != DEFAULT_TIMER_SECONDS }?.let { if (it % 60 == 0) "${it / 60} min" else "$it s" } ?: "Timer"
    UiTileKind.APP_SHORTCUT -> appLabel?.takeIf { it.isNotBlank() } ?: tile.packageName?.substringAfterLast('.')?.replaceFirstChar { it.uppercase() } ?: "App"
    UiTileKind.WEB_SHORTCUT -> tile.url?.removePrefix("https://")?.removePrefix("www.")?.substringBefore('/') ?: "Web"
    UiTileKind.LUMO_ACTION -> tile.actionId?.name?.lowercase()?.replace('_', ' ')?.replaceFirstChar { it.uppercase() } ?: "Lumo"
    else -> InterfaceTileCatalog[tile.kind].short
}

private fun utilityIcon(tile: UiTile): ImageVector = when (tile.kind) {
    UiTileKind.HOTSPOT -> Icons.Rounded.WifiTethering
    UiTileKind.MOBILE_DATA -> Icons.Rounded.SignalCellularAlt
    UiTileKind.AIRPLANE -> LumoIcons.flight
    UiTileKind.FLASHLIGHT -> LumoIcons.torch
    UiTileKind.ROTATION_LOCK -> LumoIcons.rotate
    UiTileKind.TIMER -> LumoIcons.timer
    UiTileKind.CAMERA -> LumoIcons.camera
    UiTileKind.VOICE_NOTE -> LumoIcons.mic
    UiTileKind.VIDEO_NOTE -> Icons.Rounded.Videocam
    UiTileKind.APP_SHORTCUT -> Icons.Rounded.OpenInNew
    UiTileKind.WEB_SHORTCUT -> LumoIcons.link
    UiTileKind.LUMO_ACTION -> when (tile.actionId) {
        UiDestination.SETTINGS -> LumoIcons.settings
        UiDestination.APPS -> LumoIcons.apps
        else -> Icons.Rounded.Widgets
    }
    else -> Icons.Rounded.Widgets
}

// ---- 7. The change line above the input: "Light 30 % · Undo", or what Android needs ----

@Composable
private fun ChangeLine(state: ControlCenterState) {
    val change = state.lastChange
    LaunchedEffect(change) {
        if (change != null) {
            delay(8_000L)
            state.clearChange(change)
        }
    }
    val line = change?.summary ?: state.caption
    // Nothing to say: no empty band above the field; the flexible part above takes the room.
    if (line.isBlank() && state.levelSettings == null && change?.undo == null) return
    // The same 16 dp inset as every other row, so the line and Undo align with the fields above.
    Row(Modifier.fillMaxWidth().heightIn(min = ChangeLineHeight).padding(horizontal = LumoSpace.inset), verticalAlignment = Alignment.CenterVertically) {
        Text(line, Modifier.weight(1f), style = LumoType.footnote, color = LumoPalette.Label2, maxLines = 1, overflow = TextOverflow.Ellipsis)
        state.levelSettings?.takeIf { change == null }?.let { target ->
            LumoComponents.PillButton(target.button, LumoComponents.PillVariant.Quiet, state::openLevelSettings)
        }
        val undo = change?.undo
        if (undo != null) {
            PressSurface(onClick = undo, shape = CircleShape, color = LumoPalette.Group, modifier = Modifier.heightIn(min = 32.dp), contentAlignment = Alignment.Center) {
                Text("Undo", Modifier.padding(horizontal = LumoSpace.small, vertical = LumoSpace.tight), style = LumoType.caption, color = LumoPalette.Tint, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}
