@file:OptIn(ExperimentalFoundationApi::class)

package com.sudhansh6.lumo

import androidx.compose.ui.unit.DpSize
import kotlin.math.sqrt
import kotlin.math.abs
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.FloatSpringSpec
import androidx.compose.animation.core.FloatAnimationSpec
import androidx.compose.animation.core.AnimationSpec
import android.view.HapticFeedbackConstants
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.TweenSpec
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.AnchoredDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Density
import kotlinx.coroutines.flow.drop

/**
 * The named motion catalogue from docs/DESIGN_TOKENS.md (Motion → Motion catalogue). Every
 * transition in F's surfaces uses one of these; nothing else invents springs or durations.
 * Compose scales all of them by the system animator scale (0 → instant).
 */
internal object GestureMotion {
    /**
     * `page`: Search ← Home → Ask. Finger-following 1:1; the covered/uncovered neighbour parallaxes
     * 30%; no fade, no scale. Release settles on a critically damped spring carrying the fling.
     */
    fun page(): FloatAnimationSpec = CriticalSpring(LumoMotion.sheetStiffness)
    const val PAGE_PARALLAX = 0.3f

    /** `sheet`: Notes and other bottom sheets. Scrim fades 0 → 55% (the `scrim` token) with progress. */
    fun sheet(): FloatAnimationSpec = CriticalSpring(LumoMotion.sheetStiffness)

    /**
     * `shade`: Notification/Control Center, finger-tracked; release settles by velocity on this spring.
     * The clock + date stay pinned (one shared element with Home's). Home recedes: scale 1 → 0.96,
     * fades, and blurs where the OS can (API 31+). NC cards drop in from behind the clock, staggered
     * by [staggered]; CC scales 0.9 → 1 from the touch point.
     */
    fun shade(): FloatAnimationSpec = CriticalSpring(LumoMotion.sheetStiffness)
    const val SHADE_START_SCALE = 0.96f
    const val CONTROLS_START_SCALE = 0.9f
    /** Home under a surface: scale 1 → 0.96 (NC, CC and the Notes sheet). */
    const val RECEDE_SCALE = 0.96f
    /** Progress lag between consecutive NC cards (≈ 30 ms of a 360 ms settle). */
    const val STAGGER_STEP = 0.08f
    const val STAGGER_MAX = 5

    /**
     * Per-card progress for a staggered drop-in: card [index] starts [STAGGER_STEP] later than the
     * one above it, and all cards finish at 1. Driven by the shade's progress, so it tracks the
     * finger, reverses with it and rides the release spring.
     */
    fun staggered(progress: Float, index: Int): Float {
        val i = index.coerceIn(0, STAGGER_MAX)
        return ((progress - i * STAGGER_STEP) / (1f - STAGGER_MAX * STAGGER_STEP)).coerceIn(0f, 1f)
    }

    /** `expand`: notification stack expand; siblings move with item placement on the same spring. */
    fun <T> expand(): SpringSpec<T> = spring(dampingRatio = 0.9f, stiffness = 500f)

    /** `banner`: drops from the top, auto-hides after 4 s, swipe up dismisses, swipe down expands into NC. */
    fun <T> banner(): SpringSpec<T> = spring(dampingRatio = 0.8f, stiffness = 420f)
    const val BANNER_HIDE_MS = 4_000L

    /** `reveal`: content appearing, 220 ms fade + 8 dp rise. */
    fun <T> reveal(): TweenSpec<T> = tween(LumoMotion.contentFadeMs, easing = LumoMotion.contentEasing)

    /** `unlock`: lock surface → Home, 180 ms crossfade; Home scales 0.98 → 1. */
    fun <T> unlock(): TweenSpec<T> = tween(UNLOCK_MS, easing = LumoMotion.contentEasing)
    const val UNLOCK_MS = 180
    const val UNLOCK_START_SCALE = 0.98f

    /** `press`: scale 0.97 + `groupPressed`, 90 ms in / 160 ms out. */
    fun <T> press(pressed: Boolean): TweenSpec<T> = tween(if (pressed) LumoMotion.pressMs else PRESS_OUT_MS)
    const val PRESS_OUT_MS = 160

    /** `reveal` as an enter transition (fade + 8 dp rise); exits are instant so nothing lingers mid-gesture. */
    fun revealIn(density: Density): EnterTransition =
        fadeIn(reveal()) + slideInVertically(reveal()) { with(density) { LumoMotion.contentOffset.roundToPx() } }

    fun revealOut(): ExitTransition = fadeOut(reveal())
}

/**
 * Tappable object (card, tile, pill) with the `press` motion. No ripple: Lumo surfaces respond by
 * depth, not ink.
 */
@Composable
internal fun PressSurface(
    onClick: () -> Unit,
    shape: Shape,
    modifier: Modifier = Modifier,
    color: Color = LumoPalette.Group,
    onLongClick: (() -> Unit)? = null,
    contentAlignment: Alignment = Alignment.TopStart,
    content: @Composable BoxScope.() -> Unit
) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) LumoMotion.pressScale else 1f, GestureMotion.press(pressed), label = "press")
    Box(
        modifier
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(shape)
            .background(if (pressed) LumoPalette.GroupPressed else color)
            .combinedClickable(interactionSource = source, indication = null, onLongClick = onLongClick, onClick = onClick),
        contentAlignment = contentAlignment,
        content = content
    )
}

/** Two-stop surfaces: the Notes sheet, the shade and the lock surface. */
internal enum class SheetValue { CLOSED, OPEN }

/** One factory so pager, sheets, shade and swipe rows share thresholds; [motion] is the named settle spring. */
internal fun <T> lumoAnchoredState(initial: T, density: Density, positional: Float, motion: AnimationSpec<Float>): AnchoredDraggableState<T> =
    AnchoredDraggableState(
        initialValue = initial,
        positionalThreshold = { distance -> distance * positional },
        velocityThreshold = { with(density) { LumoMotion.flingVelocityDpPerSecond.toPx() } },
        snapAnimationSpec = motion,
        // High friction keeps the projected decay short of the next anchor, so every release settles
        // with the spring (carrying the fling velocity) instead of decaying into a hard stop.
        decayAnimationSpec = exponentialDecay(frictionMultiplier = 50f)
    )

/**
 * The release rule for every finger-tracked surface Lumo settles itself (pager, Home's pulls, the top
 * pull), in anchor positions. [start] is where the gesture began (the settled stop), [below]/[above]
 * its neighbouring stops (null at an end). The surface follows the finger's intent:
 * - a fling ([fling] px/s or more) goes the way it points: on to the neighbour, or back to [start];
 * - a release while the finger is still moving back toward [start] ([REVERSE_FRACTION] of a fling)
 *   cancels, however far it had come, so reversing the finger always reverses the surface;
 * - otherwise it's positional: past [positional] of the way to the neighbour it turns, else it returns.
 * The result is one of [start], [below], [above]: a release never skips a stop.
 */
internal fun releaseTarget(start: Float, offset: Float, below: Float?, above: Float?, velocity: Float, fling: Float, positional: Float): Float {
    val d = offset - start
    fun toward(direction: Float) = (if (direction > 0f) above else below) ?: start
    return when {
        abs(velocity) >= fling -> if (velocity * d >= 0f) toward(velocity) else start
        velocity * d < 0f && abs(velocity) >= fling * REVERSE_FRACTION -> start
        d == 0f -> start
        else -> toward(d).let { next -> if (abs(d) >= positional * abs(next - start)) next else start }
    }
}

/** A release moving back toward the start faster than this share of [LumoMotion.flingVelocityDpPerSecond] cancels. */
internal const val REVERSE_FRACTION = 0.25f

/** Settles a released drag by [releaseTarget] from the settled stop, on [spec] carrying [velocity]. */
internal suspend fun <T> AnchoredDraggableState<T>.release(velocity: Float, fling: Float, positional: Float, spec: AnimationSpec<Float>) {
    val start = anchors.positionOf(settledValue)
    val at = offset
    if (start.isNaN() || at.isNaN()) return
    val above = anchors.closestAnchor(start + 1f, searchUpwards = true)?.let(anchors::positionOf)?.takeIf { it > start }
    val below = anchors.closestAnchor(start - 1f, searchUpwards = false)?.let(anchors::positionOf)?.takeIf { it < start }
    val target = anchors.closestAnchor(releaseTarget(start, at, below, above, velocity, fling, positional)) ?: return
    settleTo(target, velocity, spec)
}

/**
 * One settle to [target] on [spec], starting at the current offset with [velocity]: no snap, no
 * second animation. Interrupting it (a new drag or settle) stops it where it is.
 */
internal suspend fun <T> AnchoredDraggableState<T>.settleTo(target: T, velocity: Float, spec: AnimationSpec<Float>) {
    anchoredDrag(target) { anchors, latest ->
        val to = anchors.positionOf(latest)
        val from = offset
        if (to.isNaN() || from.isNaN()) return@anchoredDrag
        animate(from, to, velocity, spec) { value, v -> dragTo(value, v) }
    }
}

/** The one grabber (the pill that says "this pulls"): Home's Notes handle, the Notes sheet and the lock screen. */
internal val GrabberSize = DpSize(36.dp, 5.dp)

/** Tokens → Haptics: a CLOCK_TICK when a pager or sheet snaps to a new stop. Nothing else vibrates. */
@Composable
internal fun <T> SnapTick(state: AnchoredDraggableState<T>) {
    val view = LocalView.current
    LaunchedEffect(state) {
        snapshotFlow { state.settledValue }.drop(1).collect { view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) }
    }
}

/**
 * The finger-tracked surfaces' settle: a critically damped spring (damping ratio 1, so it never
 * bounces) that carries the release velocity. A critically damped spring can still cross its target
 * when it starts moving at it fast: with x0 the distance left and ω = √stiffness, x(t) =
 * (x0 + (v0 + ω·x0)·t)·e^(−ωt) crosses zero only if v0 points at the target faster than ω·|x0|. So
 * the velocity toward the target is capped at exactly ω·|x0|, the fastest settle that lands without
 * overshoot; a fling away from the target (a cancel) keeps its full velocity.
 */
internal class CriticalSpring(stiffness: Float) : FloatAnimationSpec {
    private val spring = FloatSpringSpec(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = stiffness)
    private val omega = sqrt(stiffness)

    fun launchVelocity(initialValue: Float, targetValue: Float, initialVelocity: Float): Float =
        noOvershootVelocity(initialVelocity, targetValue - initialValue, omega)

    override fun getValueFromNanos(playTimeNanos: Long, initialValue: Float, targetValue: Float, initialVelocity: Float): Float =
        spring.getValueFromNanos(playTimeNanos, initialValue, targetValue, launchVelocity(initialValue, targetValue, initialVelocity))

    override fun getVelocityFromNanos(playTimeNanos: Long, initialValue: Float, targetValue: Float, initialVelocity: Float): Float =
        spring.getVelocityFromNanos(playTimeNanos, initialValue, targetValue, launchVelocity(initialValue, targetValue, initialVelocity))

    override fun getEndVelocity(initialValue: Float, targetValue: Float, initialVelocity: Float): Float = 0f

    override fun getDurationNanos(initialValue: Float, targetValue: Float, initialVelocity: Float): Long =
        spring.getDurationNanos(initialValue, targetValue, launchVelocity(initialValue, targetValue, initialVelocity))
}

/** [velocity] capped to ω·|[remaining]| when it points at the target (see [CriticalSpring]). */
internal fun noOvershootVelocity(velocity: Float, remaining: Float, omega: Float): Float {
    // Already on the target: any velocity would leave it and come back.
    if (remaining == 0f) return 0f
    if (velocity * remaining < 0f) return velocity
    val limit = omega * abs(remaining)
    return velocity.coerceIn(-limit, limit)
}
