@file:OptIn(ExperimentalFoundationApi::class)

package com.sudhansh6.lumo

import androidx.compose.ui.graphics.CompositingStrategy
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.DraggableAnchors
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.anchoredDraggable
import androidx.compose.foundation.gestures.animateTo
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChangeIgnoreConsumed
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Velocity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.abs

internal enum class ShadeSurface { NOTIFICATIONS, CONTROLS }

/** The strip's Controls button, as a fraction of the screen width (CC grows from it when tapped). */
private const val CONTROLS_BUTTON_X = 0.86f

/** One split for every downward pull (top strip and Home): left half NC, right half CC, like iOS. */
internal fun shadeFor(xFraction: Float): ShadeSurface = if (xFraction < 0.5f) ShadeSurface.NOTIFICATIONS else ShadeSurface.CONTROLS

/**
 * The NC/CC backdrop: Canvas, opaque when open (Q23: at 0.95 Notes' text still read through Control;
 * the S9 is API 29, no RenderEffect blur to hide it). Eased so it is already 0.75 at half pull, so
 * Home's rows stop competing with the cards early in the gesture. Opaque also keeps the top band blank:
 * Android 10's transient status bar, revealed by a pull that starts at the top edge, lands on an
 * empty band instead of over Lumo's strip (Q19/Q26).
 */
private const val SHADE_SCRIM_ALPHA = 1f

internal fun shadeScrimAlpha(progress: Float): Float {
    val p = progress.coerceIn(0f, 1f)
    return SHADE_SCRIM_ALPHA * (1f - (1f - p) * (1f - p))
}

/**
 * Notification Center / Control Center progress. The anchored offset runs from -height (closed) to
 * 0 (open) so a pull maps 1:1 to the finger; the surface renders it as the `shade` motion.
 */
@Stable
internal class ShadeHostState(density: Density, private val scope: CoroutineScope) {
    val anchored = lumoAnchoredState(SheetValue.CLOSED, density, positional = 0.3f, motion = GestureMotion.shade())
    private val fling = with(density) { LumoMotion.flingVelocityDpPerSecond.toPx() }
    var surface by mutableStateOf(ShadeSurface.NOTIFICATIONS)
        private set
    /** Where the pull started (fractions of the screen): Control Center scales in from here. */
    var origin by mutableStateOf(TransformOrigin(CONTROLS_BUTTON_X, 0.04f))
        private set
    private var height by mutableFloatStateOf(0f)
    private var job: Job? = null

    val offset: Float get() = anchored.offset.let { if (it.isNaN()) -height else it }
    val progress: Float get() = if (height <= 0f) 0f else (1f + offset / height).coerceIn(0f, 1f)
    val hasBounds: Boolean get() = height > 0f

    fun updateHeight(value: Float) {
        if (value == height) return
        height = value
        anchored.updateAnchors(DraggableAnchors {
            SheetValue.CLOSED at -value
            SheetValue.OPEN at 0f
        })
    }

    fun open(target: ShadeSurface) {
        if (progress == 0f) {
            surface = target
            // Opened by a button or banner: grow from the strip's Controls button.
            origin = TransformOrigin(CONTROLS_BUTTON_X, 0.04f)
        }
        animate(SheetValue.OPEN)
    }

    fun close() = animate(SheetValue.CLOSED)

    /** The open shade shows the other surface (Lumo Control ↔ Notification Center), no motion. */
    fun switchTo(target: ShadeSurface) { surface = target }

    fun pullStart(target: ShadeSurface, xFraction: Float, yFraction: Float) {
        job?.cancel()
        if (progress == 0f) {
            surface = target
            origin = TransformOrigin(xFraction.coerceIn(0f, 1f), yFraction.coerceIn(0f, 1f))
        }
    }

    fun pull(dy: Float) {
        anchored.dispatchRawDelta(dy)
    }

    fun release(velocityY: Float) {
        job?.cancel()
        // A fifth of the travel commits: a slow pull from mid-Home has only half the screen to travel.
        job = scope.launch { anchored.release(velocityY, fling, 0.2f, GestureMotion.shade()) }
    }

    /**
     * Swipe DOWN in Home's content: always Notification Center (QA Q6); it follows the finger. Control Center comes
     * only from the top pull zone's right half and the strip's Controls button, where the user aims for it.
     */
    val homePull: VerticalPull = object : VerticalPull {
        override fun start(xFraction: Float, yFraction: Float) = pullStart(ShadeSurface.NOTIFICATIONS, xFraction, yFraction)
        override fun drag(dy: Float) = pull(dy)
        override fun end(velocityY: Float) = release(velocityY)
    }

    private fun animate(target: SheetValue) {
        job?.cancel()
        job = scope.launch {
            // A request can arrive before first layout (e.g. a banner expanding into a cold start).
            snapshotFlow { hasBounds }.first { it }
            anchored.animateTo(target)
        }
    }
}

/**
 * Top pull zone: a downward drag starting in the top [zoneHeight] px opens Notification Center
 * (left half) or Control Center (right half), following the finger. Decided in the Initial pass so
 * taps and horizontal drags in the zone still reach the content below.
 */
internal fun Modifier.shadePullZone(state: ShadeHostState, zoneHeight: Float): Modifier =
    pointerInput(state, zoneHeight) {
        val slop = viewConfiguration.touchSlop
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            if (zoneHeight <= 0f || down.position.y > zoneHeight || state.progress > 0f) return@awaitEachGesture
            val surface = shadeFor(down.position.x / size.width)
            val tracker = VelocityTracker().apply { addPosition(down.uptimeMillis, down.position) }
            var claimed = false
            var totalX = 0f
            var totalY = 0f
            try {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                    val delta = change.positionChangeIgnoreConsumed()
                    tracker.addPosition(change.uptimeMillis, change.position)
                    if (claimed) {
                        state.pull(delta.y)
                    } else {
                        totalX += delta.x
                        totalY += delta.y
                        if (abs(totalX) > slop && abs(totalX) > abs(totalY)) return@awaitEachGesture
                        if (totalY < -slop) return@awaitEachGesture
                        if (totalY > slop) {
                            claimed = true
                            state.pullStart(surface, down.position.x / size.width, down.position.y / size.height)
                            state.pull(totalY - slop)
                        }
                    }
                    if (claimed) change.consume()
                    if (!change.pressed) break
                }
            } finally {
                if (claimed) state.release(tracker.calculateVelocity().y)
            }
        }
    }

/**
 * Scrim plus the active surface, translated by the shade offset. NC and CC states live as long as
 * the host so the list is ready the moment the pull starts. [onRoute] opens a Lumo route
 * ("settings", "apps") from a Control Center tile.
 */
@Composable
internal fun ShadeOverlay(
    state: ShadeHostState,
    notifications: NotificationCenterState,
    onRoute: (String) -> Unit,
    onAsk: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    CountRecompositions("Shade")
    val context = LocalContext.current
    val controls = remember { ControlCenterState(context) }
    DisposableEffect(Unit) { onDispose { controls.close() } }
    val visible by remember(state) { derivedStateOf { state.progress > 0f } }
    // Composing NC/CC at the start of every pull cost the first frames; once composed they stay,
    // parked off-screen while closed (a layer translation, so no layout pass and no hit-testing).
    var composedNc by remember { mutableStateOf(false) }
    var composedCc by remember { mutableStateOf(false) }
    LaunchedEffect(visible) {
        if (visible) {
            // Equal inboxes don't recompose (structural equality), so this refresh costs the pull nothing when nothing changed.
            if (state.surface == ShadeSurface.NOTIFICATIONS) { composedNc = true; notifications.refresh() } else {
                composedCc = true
                controls.beginMindSequence()
            }
            controls.refresh()
        } else {
            controls.endMindSequence()
            notifications.onClosed()
            notifications.list.scrollToItem(0)
        }
    }
    // NOTIF-3: while Notification Center is on screen a new post appears in it, so it doesn't also pop up as a banner.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val focused = androidx.compose.ui.platform.LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(focused, visible, state.surface) {
        if (focused && visible && state.surface == ShadeSurface.CONTROLS) controls.refreshLevels()
        else controls.endBrightnessDrag()
    }
    LaunchedEffect(state, lifecycle) {
        combine(snapshotFlow { visible && state.surface == ShadeSurface.NOTIFICATIONS }, lifecycle.currentStateFlow) { open, now ->
            open && now.isAtLeast(Lifecycle.State.RESUMED)
        }.collect { BannerOverlay.inboxVisible = it }
    }
    DisposableEffect(Unit) { onDispose { BannerOverlay.inboxVisible = false } }
    val closeOnScroll = remember(state) { shadeScrollConnection(state) }
    val drag = Modifier.anchoredDraggable(state.anchored, Orientation.Vertical)

    SnapTick(state.anchored)
    Box(modifier.fillMaxSize().onSizeChanged { state.updateHeight(it.height.toFloat()) }) {
        // Registered once, before the surfaces, so a page inside them (the Controls editor, NC history)
        // takes Back first; a conditional handler re-registered on each open would outrank them.
        BackHandler(enabled = visible, onBack = state::close)
        // Drawn straight into the frame (draw-phase read, no layer), so a full-screen scrim costs one rect.
        Box(Modifier.fillMaxSize().drawBehind { drawRect(LumoPalette.Canvas, alpha = shadeScrimAlpha(state.progress)) })
        if (composedNc || (visible && state.surface == ShadeSurface.NOTIFICATIONS)) {
            // `shade` for NC: no surface-wide fade or scale; Lumo Inbox's sentence and sections rise in order
            // under the pinned clock (docs/design/NOTIFICATION_CENTER.md).
            Box(Modifier.fillMaxSize().parkedUnless { state.surface == ShadeSurface.NOTIFICATIONS && state.progress > 0f }) {
                LumoInbox(notifications, progress = { state.progress }, onDismiss = state::close, modifier = Modifier.nestedScroll(closeOnScroll).then(drag))
            }
        }
        if (composedCc || (visible && state.surface == ShadeSurface.CONTROLS)) {
            // `shade` for CC: the grid scales 0.9 → 1 and fades in from the touch point.
            Box(Modifier.fillMaxSize().parkedUnless { state.surface == ShadeSurface.CONTROLS && state.progress > 0f }.graphicsLayer {
                val p = state.progress
                // Alpha per draw op: a fading full-screen layer cost an offscreen pass every frame.
                compositingStrategy = CompositingStrategy.ModulateAlpha
                alpha = p
                scaleX = GestureMotion.CONTROLS_START_SCALE + (1f - GestureMotion.CONTROLS_START_SCALE) * p
                scaleY = scaleX
                transformOrigin = state.origin
            }) {
                // Lumo Control (docs/design/CONTROL_CENTER.md) replaces the grid; same state, same surface motion.
                LumoControl(
                    controls,
                    progress = { state.progress },
                    onDismiss = state::close,
                    onRoute = { state.close(); onRoute(it) },
                    onAsk = { state.close(); onAsk(it) },
                    modifier = drag
                )
            }
        }
    }
}

/** Parks a composed surface one screen above when [active] is false: not drawn, not hit. Read per frame in the layer. */
private fun Modifier.parkedUnless(active: () -> Boolean): Modifier = graphicsLayer {
    val on = active()
    alpha = if (on) 1f else 0f
    translationY = if (on) 0f else -size.height * 2f
}

/** Lets the Notification Center list hand leftover upward scroll and flings to the shade. */
private fun shadeScrollConnection(state: ShadeHostState) = object : NestedScrollConnection {
    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset =
        if (source == NestedScrollSource.UserInput && available.y > 0f && state.offset < 0f) Offset(0f, state.anchored.dispatchRawDelta(available.y))
        else Offset.Zero

    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset =
        if (source == NestedScrollSource.UserInput && available.y < 0f) Offset(0f, state.anchored.dispatchRawDelta(available.y))
        else Offset.Zero

    override suspend fun onPreFling(available: Velocity): Velocity {
        if (state.offset >= 0f) return Velocity.Zero
        state.anchored.settle(available.y)
        return available
    }

    override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
        if (state.offset >= 0f) return Velocity.Zero
        state.anchored.settle(available.y)
        return available
    }
}
