@file:OptIn(ExperimentalFoundationApi::class)

package com.sudhansh6.lumo

import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.foundation.gestures.draggable
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.runtime.withFrameNanos
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.CompositionLocalProvider
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.activity.OnBackPressedDispatcherOwner
import androidx.activity.OnBackPressedDispatcher
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.DraggableAnchors
import androidx.compose.foundation.gestures.snapTo
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.mandatorySystemGestures
import androidx.compose.foundation.layout.systemGestures
import androidx.compose.material.icons.rounded.Search
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChangeIgnoreConsumed
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs
import kotlin.math.sign

/** Home's modes: Ask (the chat) and Search (results) open in place over Home; nothing is reached by swiping. */
internal enum class ShellPage { ASK, HOME, SEARCH }

private const val PAGER_POSITIONAL = 0.35f

/**
 * One page with two in-place modes (5 Dec: the Ask | Home | Search swipe is retired). The offset is the
 * motion's progress: positive reveals Ask (the chat), negative Search (results above Home's bar). Only
 * taps and routes move it ([animateTo]); there is no horizontal drag.
 */
@Stable
internal class ShellPagerState(density: Density, private val scope: CoroutineScope) {
    val anchored = lumoAnchoredState(ShellPage.HOME, density, positional = PAGER_POSITIONAL, motion = GestureMotion.page())
    val fling = with(density) { LumoMotion.flingVelocityDpPerSecond.toPx() }
    var dragging by mutableStateOf(false)
        private set
    private var settleJob: Job? = null

    val offset: Float get() = anchored.offset.let { if (it.isNaN()) 0f else it }
    val page: ShellPage get() = anchored.settledValue
    val width: Float get() = anchored.anchors.positionOf(ShellPage.ASK).let { if (it.isNaN()) 0f else it }

    /** 0 at Home → 1 with Ask fully revealed; follows the finger (read it in layer/draw lambdas). */
    val askProgress: Float get() = if (width <= 0f) 0f else (offset / width).coerceIn(0f, 1f)

    fun setWidth(width: Float) {
        anchored.updateAnchors(DraggableAnchors {
            ShellPage.ASK at width
            ShellPage.HOME at 0f
            ShellPage.SEARCH at -width
        })
    }

    /** A tap-driven turn (Search's bar, Close): the same `page` spring a release uses. */
    fun animateTo(target: ShellPage) {
        settleJob?.cancel()
        settleJob = scope.launch { anchored.settleTo(target, 0f, GestureMotion.page()) }
    }

    /**
     * An unseen turn: once [covered] (another surface fully over the pager, like the Notes sheet) the
     * pager jumps to [target] with no motion. If the cover never completes (cancelled) nothing turns.
     */
    fun turnWhenCovered(target: ShellPage, covered: () -> Boolean) {
        settleJob?.cancel()
        settleJob = scope.launch {
            withTimeoutOrNull(COVER_WAIT_MS) { snapshotFlow(covered).first { it } } ?: return@launch
            anchored.snapTo(target)
        }
    }

    fun beginDrag() {
        settleJob?.cancel()
        dragging = true
    }

    /** 1:1 with the finger, at most one page from where the drag began (pages turn one at a time). */
    fun drag(dx: Float) {
        val width = this.width
        if (width <= 0f) return
        val start = anchored.anchors.positionOf(anchored.settledValue)
        val next = (offset + dx).coerceIn(start - width, start + width)
        anchored.dispatchRawDelta(next - offset)
    }

    /** The finger lifted: [release] from the page the drag began on (fling, reversal, else 35% of the way). */
    fun endDrag(velocityX: Float) {
        dragging = false
        settleJob = scope.launch { anchored.release(velocityX, fling, PAGER_POSITIONAL, GestureMotion.page()) }
    }

    fun finishDrag(target: ShellPage = page, velocityX: Float = 0f) {
        dragging = false
        // A newer navigation request may already own the pager. Never fight it on cancellation.
        if (settleJob?.isActive != true && (page != target || offset != anchored.anchors.positionOf(target))) {
            settleJob = scope.launch { anchored.settleTo(target, velocityX, GestureMotion.page()) }
        }
    }

    private companion object {
        const val COVER_WAIT_MS = 1_500L
    }
}

/**
 * Home with a Search drawer and a full-screen Agent. Vertical gestures stay with their own surface.
 */
@Composable
internal fun ShellPager(
    state: ShellPagerState,
    modifier: Modifier = Modifier,
    /** Extra layer properties for Home only (it recedes under NC/CC and the Notes sheet). Runs per frame in the draw layer, never recomposes. */
    homeLayer: GraphicsLayerScope.() -> Unit = {},
    ask: @Composable () -> Unit,
    home: @Composable () -> Unit,
    search: @Composable () -> Unit
) {
    CountRecompositions("Pager")
    val density = LocalDensity.current
    // The page at rest, or null while one moves: only it takes Back, focus or the keyboard.
    val settled by remember(state) { derivedStateOf { if (state.dragging || state.anchored.isAnimationRunning) null else state.page } }
    // Side pages are composed once, a couple of frames after Home's first frame, and stay composed:
    // a swipe never composes (or reveals) anything, so nothing pops in and no frame pays for it.
    var warm by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { withFrameNanos {}; withFrameNanos {}; warm = true }
    val sides by remember(state) { derivedStateOf { warm || state.offset != 0f || state.page != ShellPage.HOME } }
    // Leaving a page drops its focus as the motion starts, so the keyboard never rides a transition.
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(state) {
        snapshotFlow { settled == null }.collect { moving -> if (moving) { focus.clearFocus(force = true); keyboard?.hide() } }
    }

    SnapTick(state.anchored)
    Box(
        modifier
            .fillMaxSize()
            .clipToBounds()
            .onSizeChanged { state.setWidth(it.width.toFloat()) }
    ) {
        // Search rises as a drawer; Agent uses the full window for its transcript.
        PageLayer(state, 0, active = settled == ShellPage.HOME, layer = homeLayer, content = home)
        if (sides) PageLayer(state, -1, active = settled == ShellPage.ASK) { AgentSurface(state, ask) }
        if (sides) PageLayer(state, 1, active = settled == ShellPage.SEARCH) { SearchDrawer(state, search) }
    }
}

/**
 * True for the page the pager rests on. A page may take focus or open the keyboard only while this
 * is true (Search focuses its field on tap; never on composition, since every page is pre-composed).
 */
internal val LocalPageActive = compositionLocalOf { true }

/**
 * The `breathe` phase (0 → 1 → 0, [periodMs] each way) for a looping accent, running only on the page
 * at rest. Every page is pre-composed, so an infinite transition on a hidden page would make the whole
 * window draw every vsync (19 Nov: idle Home drew 60 fps, 40% janky, from Ask's off-screen orb).
 * Off-page and mid-swipe it holds [rest] and requests no frames. Read `.value` at draw time.
 */
@Composable
internal fun pageBreath(periodMs: Int, rest: Float): State<Float> =
    if (LocalPageActive.current) {
        rememberInfiniteTransition(label = "pageBreath").animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(periodMs, easing = FastOutSlowInEasing), RepeatMode.Reverse),
            label = "pageBreathPhase"
        )
    } else {
        remember(rest) { mutableFloatStateOf(rest) }
    }

/**
 * How visible a mode is, 0..1, from the `page` spring's progress. Home is always under; Search and Ask are
 * sheets over it. Index -1 is Ask, 0 Home, 1 Search.
 */
internal fun pageReveal(index: Int, offset: Float, width: Float): Float {
    val p = if (width <= 0f) 0f else offset / width
    return when (index) {
        -1 -> p.coerceIn(0f, 1f)
        1 -> (-p).coerceIn(0f, 1f)
        else -> 1f
    }
}

/** Full-height Agent page, without the drawer grip, top spacer, or drag-to-dismiss scroll interception. */
@Composable
private fun AgentSurface(state: ShellPagerState, content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize().graphicsLayer {
        translationY = (1f - pageReveal(-1, state.offset, state.width)) * size.height
    }.background(LumoPalette.Canvas)) { content() }
}

/** Search remains a rounded bottom drawer. */
@Composable
private fun SearchDrawer(state: ShellPagerState, content: @Composable () -> Unit) {
    // Pull down to close: drags the content leaves unused (it is at its top, or doesn't scroll) move the sheet;
    // release past a quarter of the sheet or with a downward fling returns Home, otherwise it springs back.
    var pull by remember { mutableFloatStateOf(0f) }
    var height by remember { mutableFloatStateOf(1f) }
    val sheetScope = androidx.compose.runtime.rememberCoroutineScope()
    fun release(velocity: Float) {
        val close = pull > height * 0.25f || velocity > state.fling && pull > 0f
        if (close) state.animateTo(ShellPage.HOME)
        val from = pull
        sheetScope.launch {
            androidx.compose.animation.core.animate(from, 0f, animationSpec = tween(if (close) 320 else 200)) { v, _ -> pull = v }
        }
    }
    val connection = remember(state) {
        object : androidx.compose.ui.input.nestedscroll.NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: androidx.compose.ui.input.nestedscroll.NestedScrollSource): Offset {
                if (pull <= 0f || available.y >= 0f) return Offset.Zero
                val used = maxOf(available.y, -pull); pull += used; return Offset(0f, used)
            }
            override fun onPostScroll(consumed: Offset, available: Offset, source: androidx.compose.ui.input.nestedscroll.NestedScrollSource): Offset {
                if (available.y <= 0f || source != androidx.compose.ui.input.nestedscroll.NestedScrollSource.UserInput) return Offset.Zero
                pull += available.y; return Offset(0f, available.y)
            }
            override suspend fun onPreFling(available: androidx.compose.ui.unit.Velocity): androidx.compose.ui.unit.Velocity {
                if (pull <= 0f) return androidx.compose.ui.unit.Velocity.Zero
                release(available.y); return available
            }
        }
    }
    Box(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().drawBehind {
            drawRect(LumoPalette.Scrim, alpha = pageReveal(1, state.offset, state.width))
        })
        Column(
            Modifier.fillMaxSize().padding(top = LocalStatusInset.current)
                .graphicsLayer { height = size.height; translationY = (1f - pageReveal(1, state.offset, state.width)) * size.height + pull }
                .nestedScroll(connection)
                .draggable(androidx.compose.foundation.gestures.rememberDraggableState { pull = (pull + it).coerceAtLeast(0f) },
                    androidx.compose.foundation.gestures.Orientation.Vertical, onDragStopped = { release(it) })
                .clip(RoundedCornerShape(topStart = LumoRadii.sheet, topEnd = LumoRadii.sheet))
                .background(LumoPalette.Canvas)
        ) {
            Box(Modifier.fillMaxWidth().height(24.dp), contentAlignment = Alignment.Center) {
                Box(Modifier.size(GrabberSize).clip(CircleShape).background(LumoPalette.Label3))
            }
            Box(Modifier.fillMaxWidth().weight(1f)) { content() }
        }
    }
}

/**
 * A page nobody can see: Ask while Home hasn't moved right, Search while it hasn't moved in, Home
 * while a side page covers it fully. Hidden pages are parked outside the viewport at alpha 0: HWUI
 * skips them (no overdraw, no offscreen pass) and no tap can land on them through a transparent page.
 */
internal fun pageHidden(index: Int, offset: Float, width: Float): Boolean = when (index) {
    -1 -> offset <= 0.5f
    0 -> width > 0f && (offset >= width - 0.5f || offset <= -width + 0.5f)
    else -> offset >= -0.5f
}

@Composable
private fun PageLayer(state: ShellPagerState, index: Int, active: Boolean, layer: GraphicsLayerScope.() -> Unit = {}, content: @Composable () -> Unit) {
    CountRecompositions("Page$index")
    // Back belongs to the page at rest: an off-screen page's BackHandlers register with an inert
    // dispatcher, so a pre-composed Search or Ask can't take Back from Home.
    val real = LocalOnBackPressedDispatcherOwner.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val inert = remember(lifecycleOwner) { InertBackOwner(lifecycleOwner) }
    Box(Modifier.fillMaxSize().graphicsLayer {
        val width = size.width
        val offset = state.offset
        // Home never moves here; a mode's sheet does its own rise (ModeSheet).
        layer()
        if (pageHidden(index, offset, width)) {
            translationX = if (index < 0 || (index == 0 && offset < 0f)) -width else width
            alpha = 0f
        }
        clip = true
    }) {
        CompositionLocalProvider(
            LocalOnBackPressedDispatcherOwner provides (if (active) real ?: inert else inert),
            LocalPageActive provides active,
            content = content
        )
    }
}

private class InertBackOwner(owner: LifecycleOwner) : OnBackPressedDispatcherOwner {
    override val onBackPressedDispatcher = OnBackPressedDispatcher()
    override val lifecycle: Lifecycle = owner.lifecycle
}

/** A finger-tracked surface a vertical swipe can drive: it follows [drag] deltas and settles on [end]. */
internal interface VerticalPull {
    /** Where the finger went down, as fractions of the page: x 0 = left edge, y 0 = top. */
    fun start(xFraction: Float, yFraction: Float)
    fun drag(dy: Float)
    fun end(velocityY: Float)
}

/**
 * Swipe DOWN from anywhere in the Home content area → [down] (Notification Center), once the content under
 * the finger is at its top (a long Home scrolls first, like iOS). Swipe UP → [up] (Notes) only from the bottom
 * [upZone], the Write pill's band, however far Home can scroll: a plain upward swipe mid-Home is the content's
 * (QA Q40: it opened Notes by accident, with the keyboard up). Decided in the Initial pass like the pager.
 * Touches in the strip Android always takes are left to it. Cancellable: reversing the finger carries the
 * surface back, and a release below the threshold settles it closed.
 */
@Composable
internal fun Modifier.homePulls(enabled: () -> Boolean, down: VerticalPull, up: VerticalPull, upZone: Dp = 0.dp): Modifier {
    val view = LocalView.current
    val bottomStrip = WindowInsets.mandatorySystemGestures.getBottom(LocalDensity.current).toFloat()
    val zone = with(LocalDensity.current) { upZone.toPx() }
    val holder = remember { CoordinatesHolder() }
    val isEnabled by rememberUpdatedState(enabled)
    // [enabled] is read at touch-down, never as a key: the pull itself changes it, and restarting
    // pointerInput mid-gesture would drop the finger.
    return onGloballyPositioned { holder.coordinates = it }.pointerInput(down, up, bottomStrip, zone) {
        val slop = viewConfiguration.touchSlop
        awaitEachGesture {
            val first = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            if (!isEnabled() || first.position.y > size.height - bottomStrip) return@awaitEachGesture
            val inWindow = holder.coordinates?.takeIf { it.isAttached }?.localToWindow(first.position) ?: return@awaitEachGesture
            val inNotesZone = first.position.y >= size.height - zone
            val tracker = VelocityTracker().apply { addPosition(first.uptimeMillis, first.position) }
            var claimed: VerticalPull? = null
            var totalX = 0f
            var totalY = 0f
            try {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.firstOrNull { it.id == first.id } ?: break
                    // The pager (an ancestor) or the shade pull zone took it.
                    if (claimed == null && change.isConsumed) return@awaitEachGesture
                    val delta = change.positionChangeIgnoreConsumed()
                    tracker.addPosition(change.uptimeMillis, change.position)
                    val pull = claimed
                    if (pull != null) {
                        pull.drag(delta.y)
                        change.consume()
                    } else {
                        totalX += delta.x
                        totalY += delta.y
                        if (abs(totalX) > slop && abs(totalX) >= abs(totalY)) return@awaitEachGesture
                        if (abs(totalY) > slop && abs(totalY) > abs(totalX) * 1.2f) {
                            val downward = totalY > 0f
                            // Upward: only the Notes zone opens Notes. Downward: content that can still scroll up keeps it.
                            if (!downward && !inNotesZone) return@awaitEachGesture
                            if (downward && view.childCanScrollVerticallyAt(inWindow, -1)) return@awaitEachGesture
                            val target = if (downward) down else up
                            claimed = target
                            target.start(first.position.x / size.width, first.position.y / size.height)
                            target.drag(totalY - sign(totalY) * slop)
                            change.consume()
                        }
                    }
                    if (!change.pressed) break
                }
            } finally {
                claimed?.end(tracker.calculateVelocity().y)
            }
        }
    }
}

private class CoordinatesHolder { var coordinates: LayoutCoordinates? = null }

/**
 * True when a View under [point] (window coordinates) inside this Compose host, such as the GenUI
 * WebView, can scroll in [direction] (-1 up, 1 down). The host itself is skipped: Compose
 * scrollables on Home would consume their own drags first.
 */
private fun View.childCanScrollVerticallyAt(point: Offset, direction: Int): Boolean {
    if (this !is ViewGroup) return false
    val location = IntArray(2)
    for (i in childCount - 1 downTo 0) {
        val child = getChildAt(i)
        if (!child.isShown) continue
        child.getLocationInWindow(location)
        val inside = point.x >= location[0] && point.x < location[0] + child.width &&
            point.y >= location[1] && point.y < location[1] + child.height
        if (!inside) continue
        if (child.canScrollVertically(direction) || child.childCanScrollVerticallyAt(point, direction)) return true
    }
    return false
}
