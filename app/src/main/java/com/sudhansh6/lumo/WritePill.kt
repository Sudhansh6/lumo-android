@file:OptIn(ExperimentalFoundationApi::class)

package com.sudhansh6.lumo

import kotlinx.coroutines.flow.drop
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.DraggableAnchors
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.anchoredDraggable
import androidx.compose.foundation.gestures.animateTo
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.clickable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.Role
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** The Notes sheet. Offset is the sheet's y translation: 0 = open (just below the status row), height = closed. */
@Stable
internal class NotesSheetState(density: Density, private val scope: CoroutineScope) {
    val anchored = lumoAnchoredState(SheetValue.CLOSED, density, positional = 0.3f, motion = GestureMotion.sheet())
    private val fling = with(density) { LumoMotion.flingVelocityDpPerSecond.toPx() }
    /** Shared by the pill and the sheet grabber so either drag counts as "finger down". */
    val dragSource = MutableInteractionSource()
    private var height by mutableFloatStateOf(0f)
    private var job: Job? = null

    val offset: Float get() = anchored.offset.let { if (it.isNaN()) height else it }
    val progress: Float get() = if (height <= 0f) 0f else (1f - offset / height).coerceIn(0f, 1f)

    val isVisible: Boolean get() = progress > 0f || anchored.targetValue == SheetValue.OPEN

    fun updateHeight(value: Float) {
        if (value == height) return
        height = value
        anchored.updateAnchors(DraggableAnchors {
            SheetValue.CLOSED at value
            SheetValue.OPEN at 0f
        })
    }

    fun open() {
        writeGate.otherOpen()
        animate(SheetValue.OPEN)
    }
    fun close() = animate(SheetValue.CLOSED)

    /**
     * Bumped each time the sheet settles open from a Write-pill tap or swipe (NOTE-6): the journal
     * then puts the cursor at the end of today with the keyboard up. Other opens (Home cards, page
     * links, a mid-Home swipe) don't focus (QA Q40).
     */
    var writeIntent by mutableIntStateOf(0)
        private set
    internal val writeGate = WriteIntentGate()

    /** Pill tap: open to write. */
    fun openToWrite() {
        writeGate.tapped()
        animate(SheetValue.OPEN)
    }

    internal fun settled(value: SheetValue) {
        if (writeGate.settled(open = value == SheetValue.OPEN)) writeIntent++
    }

    /** Swipe UP from the middle of Home: the sheet rises under the finger (an upward dy opens it). */
    val homePull: VerticalPull = object : VerticalPull {
        private var drag: DragInteraction.Start? = null
        override fun start(xFraction: Float, yFraction: Float) {
            job?.cancel()
            // Counts as "finger down" so NotesScreen (and the keyboard) wait for the release.
            drag = DragInteraction.Start().also { dragSource.tryEmit(it) }
        }
        override fun drag(dy: Float) {
            anchored.dispatchRawDelta(dy)
        }
        override fun end(velocityY: Float) {
            drag?.let { dragSource.tryEmit(DragInteraction.Stop(it)) }
            drag = null
            job = scope.launch { anchored.release(velocityY, fling, 0.3f, GestureMotion.sheet()) }
        }
    }

    private fun animate(target: SheetValue) {
        job?.cancel()
        job = scope.launch { anchored.animateTo(target) }
    }
}

/**
 * Home's bottom bar: it looks like a text field, so it is one — "Search or ask" (docs/SPEC.md: one input,
 * one meaning). A tap opens Search with its field focused ([onTap]); the mic starts a voice note ([onMic]);
 * press and hold opens Live; a swipe up
 * from it still raises the Notes sheet under the finger (Notes' entry gesture, with the grabber above). It
 * fades as the sheet rises.
 */
@Composable
internal fun WritePill(state: NotesSheetState, onTap: () -> Unit, onHold: () -> Unit, onMic: () -> Unit, modifier: Modifier = Modifier) {
    PressSurface(
        onClick = onTap,
        onLongClick = onHold,
        shape = CircleShape,
        modifier = modifier
            .fillMaxWidth()
            .height(LumoSpace.actionHeight)
            // Observed, never consumed: whether a finger is on the pill right now, so a sheet drag that
            // starts with it counts as a Write-pill swipe (WriteIntentGate).
            .pointerInput(state) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    state.writeGate.fingerOnPill = true
                    try {
                        do {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                        } while (event.changes.any { it.id == down.id && it.pressed })
                    } finally {
                        state.writeGate.fingerOnPill = false
                    }
                }
            }
            .graphicsLayer { compositingStrategy = CompositingStrategy.ModulateAlpha; alpha = 1f - state.progress }
            .anchoredDraggable(state.anchored, Orientation.Vertical, interactionSource = state.dragSource),
        contentAlignment = Alignment.CenterStart
    ) {
        Row(Modifier.fillMaxWidth().padding(start = NoteType.gutter, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Search or ask", Modifier.weight(1f), style = LumoType.body, color = LumoPalette.Label3)
            Box(Modifier.size(LumoSpace.actionHeight).clip(CircleShape).clickable(onClickLabel = "Voice note", onClick = onMic), contentAlignment = Alignment.Center) {
                Icon(LumoIcons.mic, contentDescription = "Voice note", modifier = Modifier.size(LumoSpace.iconRow), tint = LumoPalette.Label2)
            }
        }
    }
}

/**
 * Full-height sheet holding NotesScreen. The journal is ALWAYS composed (closed = translated below the
 * screen and not drawn), so no gesture timing can show the sheet without its content. Only what
 * depends on being open is gated: Back handling and the journal reload (NotesScreen `active`).
 */
@Composable
internal fun NotesSheet(state: NotesSheetState, modifier: Modifier = Modifier) {
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    val visible by remember(state) { derivedStateOf { state.isVisible } }
    val density = LocalDensity.current
    val systemTop = with(density) { WindowInsets.statusBars.getTop(this).toDp() }
    // Leave the real Android shade alone. Start the in-app handle below both status rows.
    val sheetTop = maxOf(LocalStatusInset.current, systemTop + LumoSpace.tight)
    val pullToClose = remember(state) { sheetScrollConnection(state) }
    SnapTick(state.anchored)
    LaunchedEffect(state) {
        snapshotFlow { state.anchored.targetValue }.collect { if (it == SheetValue.CLOSED) { focus.clearFocus(); keyboard?.hide() } }
    }
    LaunchedEffect(state) { snapshotFlow { state.anchored.settledValue }.drop(1).collect(state::settled) }
    // Every sheet drag (the Home swipe, the pill's own drag, the grabber) starts here.
    LaunchedEffect(state) { state.dragSource.interactions.collect { if (it is DragInteraction.Start) state.writeGate.dragStarted() } }

    Box(modifier.fillMaxSize()) {
        // The scrim is one rect drawn with alpha in the draw phase: a fading full-screen layer cost an
        // offscreen pass per frame.
        if (visible) Box(Modifier.fillMaxSize().drawBehind { drawRect(LumoPalette.Scrim, alpha = state.progress) })
        Box(Modifier.fillMaxSize().padding(top = sheetTop).onSizeChanged { state.updateHeight(it.height.toFloat()) }) {
            run {
                Column(
                    Modifier
                        .fillMaxSize()
                        .graphicsLayer { translationY = state.offset; alpha = if (visible) 1f else 0f }
                        .clip(RoundedCornerShape(topStart = LumoRadii.sheet, topEnd = LumoRadii.sheet))
                        .background(LumoPalette.Canvas)
                        .nestedScroll(pullToClose)
                ) {
                    Box(
                        Modifier.fillMaxWidth().height(LumoSpace.actionHeight)
                            .anchoredDraggable(state.anchored, Orientation.Vertical, interactionSource = state.dragSource)
                            .clickable(enabled = visible, role = Role.Button, onClick = state::close),
                        contentAlignment = Alignment.Center
                    ) {
                        Box(
                            Modifier.align(Alignment.TopCenter).padding(top = LumoSpace.tight)
                                .size(GrabberSize).clip(CircleShape).background(LumoPalette.Label3)
                        )
                        Text("Back to Home", style = LumoType.body, color = LumoPalette.Label)
                    }
                    Box(Modifier.fillMaxWidth().weight(1f)) {
                        CompositionLocalProvider(LocalNotesWriteIntent provides state.writeIntent) { NotesScreen(onClose = state::close, active = visible) }
                    }
                }
            }
        }
    }
}

/** Pulling down past the top of the journal moves the sheet; a fling past the threshold closes it. */
private fun sheetScrollConnection(state: NotesSheetState) = object : NestedScrollConnection {
    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset =
        if (source == NestedScrollSource.UserInput && available.y < 0f && state.offset > 0f) Offset(0f, state.anchored.dispatchRawDelta(available.y))
        else Offset.Zero

    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset =
        if (source == NestedScrollSource.UserInput && available.y > 0f) Offset(0f, state.anchored.dispatchRawDelta(available.y))
        else Offset.Zero

    override suspend fun onPreFling(available: Velocity): Velocity {
        if (state.offset <= 0f) return Velocity.Zero
        state.anchored.settle(available.y)
        return available
    }

    override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
        if (state.offset <= 0f) return Velocity.Zero
        state.anchored.settle(available.y)
        return available
    }
}

/** NotesSheetState.writeIntent for the journal inside the sheet (0 = no Write-pill open yet). */
internal val LocalNotesWriteIntent = compositionLocalOf { 0 }

/**
 * Whether a Notes open is a Write-pill open (NOTE-6), decided by the gesture itself, never by time:
 * a pill tap, or a sheet drag that starts while the finger is on the pill. Anything else (a mid-Home
 * swipe, a card, a page link) opens without focus.
 */
internal class WriteIntentGate {
    /** A finger is down on the Write pill (set by the pill's observer). */
    @Volatile var fingerOnPill = false
    private var armed = false

    fun tapped() { armed = true }
    fun dragStarted() { armed = fingerOnPill }
    fun otherOpen() { armed = false }

    /** On each settle: true when this one is a Write-pill open. Always disarms. */
    fun settled(open: Boolean): Boolean = (open && armed).also { armed = false }
}
