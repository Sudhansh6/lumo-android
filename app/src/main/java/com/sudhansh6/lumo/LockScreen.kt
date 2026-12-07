@file:OptIn(ExperimentalFoundationApi::class)

package com.sudhansh6.lumo

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.DraggableAnchors
import androidx.compose.foundation.gestures.anchoredDraggable
import androidx.compose.foundation.gestures.animateTo
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChatBubble
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.MonitorHeart
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/** The unlock stop sits this fraction of the height above rest; content fades out over that distance. */
private const val UNLOCK_TRAVEL = 0.35f
/** A release past half the travel (or a fling) commits; F's shared threshold factory. */
private const val UNLOCK_POSITIONAL = 0.5f
private const val HINT_VISIBLE_MS = 2_000L

/**
 * The lock surface (PATTERNS §4 Lock, P2, P3, P10, P17): date + huge clock, one header sentence, the live slot,
 * at most three lock-safe rows, and one capture affordance. Swipe up anywhere follows the finger on F's two-stop
 * sheet state (OPEN = lock, CLOSED = unlocking) and hands over to the keyguard. Pure UI: [model] is lock-safe.
 */
@Composable
fun LockScreen(
    model: LockModel,
    resetToken: Int,
    onUnlock: () -> Unit,
    onCapture: () -> Unit,
    onHideLive: (String) -> Unit,
    onTitles: (Boolean) -> Unit,
    onOpenLine: (LockLine) -> Unit = {}
) {
    val density = LocalDensity.current
    val swipe = remember { lumoAnchoredState(SheetValue.OPEN, density, positional = UNLOCK_POSITIONAL, motion = GestureMotion.sheet()) }
    val unlock by rememberUpdatedState(onUnlock)
    var height by remember { mutableFloatStateOf(1f) }
    var hintToken by remember { mutableIntStateOf(0) }
    var hint by remember { mutableStateOf(false) }
    SnapTick(swipe)
    LaunchedEffect(swipe) { snapshotFlow { swipe.settledValue }.collect { if (it == SheetValue.CLOSED) unlock() } }
    LaunchedEffect(resetToken) { if (swipe.currentValue != SheetValue.OPEN) swipe.animateTo(SheetValue.OPEN) }
    LaunchedEffect(hintToken) {
        if (hintToken == 0) return@LaunchedEffect
        hint = true
        delay(HINT_VISIBLE_MS)
        hint = false
    }
    val hintAlpha by animateFloatAsState(if (hint) 1f else 0f, GestureMotion.reveal(), label = "hint")

    Box(
        Modifier
            .fillMaxSize()
            .drawBehind {
                drawRect(LumoPalette.Canvas)
                drawRect(Brush.radialGradient(listOf(LumoPalette.CanvasGlow, LumoPalette.Canvas), Offset(size.width / 2f, 0f), size.width * 0.8f))
            }
            .onSizeChanged { size ->
                height = size.height.toFloat().coerceAtLeast(1f)
                swipe.updateAnchors(DraggableAnchors {
                    SheetValue.OPEN at 0f
                    SheetValue.CLOSED at -height * UNLOCK_TRAVEL
                })
            }
            .pointerInput(Unit) { detectTapGestures(onTap = { hintToken++ }) }
            .anchoredDraggable(swipe, Orientation.Vertical)
    ) {
        // Read only inside graphicsLayer blocks, so a drag redraws layers without recomposing (transform/alpha only).
        val drag = { swipe.offset.let { if (it.isNaN()) 0f else it } }
        val visible = { 1f - (-drag() / (height * UNLOCK_TRAVEL)).coerceIn(0f, 1f) }
        Column(
            Modifier
                .fillMaxSize()
                .graphicsLayer { translationY = drag(); alpha = visible() }
                .padding(horizontal = LumoSpace.inset),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Spacer(Modifier.height(LumoSpace.statusHeight * 2))
            LockClock()
            Spacer(Modifier.height(LumoSpace.small))
            HeaderSentence(model.header)
            Spacer(Modifier.weight(1f))
            model.live?.let { live ->
                LiveSlot(live, model.titlesAllowed, onHide = { onHideLive(live.key) }, onTitles = onTitles)
                Spacer(Modifier.height(LumoSpace.small))
            }
            if (model.lines.isNotEmpty()) LockLines(model.lines, onOpenLine)
            Spacer(Modifier.height(LumoSpace.section * 4))
        }
        Text(
            "Swipe up to open",
            Modifier.align(Alignment.BottomCenter).padding(bottom = LumoSpace.section + LumoSpace.compact).graphicsLayer { alpha = hintAlpha * visible() },
            style = LumoType.footnote,
            color = LumoPalette.Label3
        )
        Box(
            Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = LumoSpace.compact)
                .size(GrabberSize)
                .graphicsLayer { alpha = visible() }
                .clip(CircleShape)
                .background(LumoPalette.Label3)
        )
        CaptureButton(
            Modifier.align(Alignment.BottomEnd).padding(end = LumoSpace.section - LumoSpace.compact, bottom = LumoSpace.section).graphicsLayer { alpha = visible() },
            onCapture
        )
    }
}

/** Home's and Notification Center's clock face (ShadeClock), at the lock size; same labels and minute tick. */
@Composable
private fun LockClock() {
    val context = LocalContext.current
    val now by rememberNow()
    Text(ShadeClock.date(now), style = LumoType.subhead, color = LumoPalette.Label2)
    ClockFace(ShadeClock.time(context, now), style = LumoType.lockClock)
}

/** P3: one title2 sentence; only the count is bold. */
@Composable
private fun HeaderSentence(header: LockHeader) {
    val text = buildAnnotatedString {
        append(header.before)
        withStyle(SpanStyle(color = LumoPalette.Label, fontWeight = FontWeight.Bold)) { append(header.bold) }
        append(header.after)
    }
    Text(text, style = LumoType.title2, color = LumoPalette.Label2, textAlign = TextAlign.Center)
}

/** P2 live slot: object, hero number, two labeled facts, one place chip. Long-press opens in-place options (P17). */
@Composable
private fun LiveSlot(live: LockLive, titlesAllowed: Boolean, onHide: () -> Unit, onTitles: (Boolean) -> Unit) {
    var menu by remember(live.key) { mutableStateOf(false) }
    PressSurface(
        onClick = { menu = false },
        onLongClick = { menu = !menu },
        shape = RoundedCornerShape(LumoRadii.notificationCard),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.fillMaxWidth().padding(LumoSpace.inset)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(LumoIcons.calendar, contentDescription = null, tint = LumoPalette.Label2, modifier = Modifier.size(LumoSpace.iconRow))
                Spacer(Modifier.width(LumoSpace.compact))
                Text(live.title, Modifier.weight(1f), style = LumoType.headline, color = LumoPalette.Label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                live.place?.let { place ->
                    Text(
                        place,
                        Modifier.clip(RoundedCornerShape(LumoRadii.pill)).background(LumoPalette.GroupPressed).padding(horizontal = LumoSpace.small, vertical = LumoSpace.tight),
                        style = LumoType.footnote,
                        color = if (live.soon) LumoPalette.Amber else LumoPalette.Label2,
                        maxLines = 1
                    )
                }
            }
            Spacer(Modifier.height(LumoSpace.small))
            Row(verticalAlignment = Alignment.Bottom) {
                Column(Modifier.weight(1f)) {
                    Text(live.heroLabel, style = LumoType.footnote, color = LumoPalette.Label3)
                    Text(live.hero, style = LumoType.title1.copy(fontFeatureSettings = "tnum"), color = if (live.soon) LumoPalette.Amber else LumoPalette.Label)
                }
                live.facts.forEach { fact ->
                    Column(Modifier.padding(start = LumoSpace.section - LumoSpace.compact), horizontalAlignment = Alignment.End) {
                        Text(fact.label, style = LumoType.footnote, color = LumoPalette.Label3)
                        Text(fact.value, style = LumoType.headline.copy(fontFeatureSettings = "tnum"), color = LumoPalette.Label)
                    }
                }
            }
            if (menu) {
                Spacer(Modifier.height(LumoSpace.small))
                MenuRow("Hide") { menu = false; onHide() }
                MenuRow(if (titlesAllowed) "Hide event titles" else "Show event titles") { menu = false; onTitles(!titlesAllowed) }
            }
        }
    }
}

@Composable
private fun MenuRow(label: String, onClick: () -> Unit) {
    Box(Modifier.fillMaxWidth().height(LumoSpace.hairline).background(LumoPalette.Separator))
    PressSurface(onClick = onClick, shape = RectangleShape, modifier = Modifier.fillMaxWidth().heightIn(min = LumoSpace.rowHeight), contentAlignment = Alignment.CenterStart) {
        Text(label, style = LumoType.body, color = LumoPalette.Tint)
    }
}

/**
 * At most three rows in one inset group; P10 marks classifier guesses with [InferenceMark] ("Likely").
 * Each row is an action item: tapping it unlocks and opens where it's acted on (NAV-6).
 */
@Composable
private fun LockLines(lines: List<LockLine>, onOpen: (LockLine) -> Unit) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(LumoRadii.insetGroup)).background(LumoPalette.Group)) {
        lines.forEachIndexed { index, line ->
            if (index > 0) Box(Modifier.padding(start = LumoSpace.inset + LumoSpace.iconRow + LumoSpace.small).fillMaxWidth().height(LumoSpace.hairline).background(LumoPalette.Separator))
            // Lumo's press (a dim + scale, like the menu rows), not Material's ripple.
            PressSurface(onClick = { onOpen(line) }, shape = RectangleShape, color = Color.Transparent, modifier = Modifier.fillMaxWidth()) {
                Row(
                    Modifier.fillMaxWidth().heightIn(min = LumoSpace.rowHeight).padding(horizontal = LumoSpace.inset, vertical = LumoSpace.small),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(LumoSpace.small)
                ) {
                    Icon(glyph(line.kind), contentDescription = null, tint = LumoPalette.Label2, modifier = Modifier.size(LumoSpace.iconRow))
                    Text(line.text, Modifier.weight(1f), style = LumoType.callout, color = LumoPalette.Label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    // The same P10 mark Lumo Control uses, so a guess reads the same everywhere.
                    if (line.inferred) InferenceMark("Likely")
                    Text(
                        line.trailing, Modifier.widthIn(max = LumoSpace.trailingValueMaxWidth),
                        style = LumoType.footnote, color = LumoPalette.Label3, maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

private fun glyph(kind: LockKind): ImageVector = when (kind) {
    LockKind.SECURITY -> Icons.Rounded.Shield
    LockKind.EVENT -> LumoIcons.calendar
    LockKind.TRAVEL -> LumoIcons.flight
    LockKind.DELIVERY -> LumoIcons.packageBox
    LockKind.MONEY -> LumoIcons.payment
    LockKind.HEALTH -> Icons.Rounded.MonitorHeart
    LockKind.MESSAGE -> Icons.Rounded.ChatBubble
    LockKind.PRIVATE -> Icons.Rounded.Lock
    LockKind.OTHER, LockKind.HIDDEN -> Icons.Rounded.Notifications
}

/** The one capture affordance: a voice note, which already works over the keyguard (CAP-11). */
@Composable
private fun CaptureButton(modifier: Modifier, onCapture: () -> Unit) {
    PressSurface(onClick = onCapture, shape = CircleShape, modifier = modifier.size(LumoSpace.actionHeight), contentAlignment = Alignment.Center) {
        Icon(LumoIcons.mic, contentDescription = "Voice note", tint = LumoPalette.Label, modifier = Modifier.size(LumoSpace.iconTile))
    }
}
