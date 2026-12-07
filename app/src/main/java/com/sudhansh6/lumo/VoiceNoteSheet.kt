package com.sudhansh6.lumo

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** P2 live slot: the hero number is `title1` with tabular figures. */
internal val CaptureTimer = LumoType.title1.copy(fontFeatureSettings = "tnum")

/** iOS Voice Memos-style recording sheet over a dimmed scrim. Pure UI: all actions go to the activity. */
@Composable
fun VoiceNoteSheet(
    state: VoiceNoteState,
    onPauseResume: () -> Unit,
    onCancel: () -> Unit,
    onKeep: () -> Unit,
    onDiscard: () -> Unit,
    onDone: () -> Unit,
    onGone: () -> Unit,
    onLive: (() -> Unit)? = null,
    /** The Video pill: switch this note to a video take. */
    onVideo: (() -> Unit)? = null
) {
    val density = LocalDensity.current
    val screen = with(density) { LocalConfiguration.current.screenHeightDp.dp.toPx() }
    val offset = remember { Animatable(screen) }
    var sheetHeight by remember { mutableFloatStateOf(screen) }
    val scope = rememberCoroutineScope()
    val settle = spring<Float>(dampingRatio = LumoMotion.sheetDampingRatio, stiffness = LumoMotion.sheetStiffness)

    LaunchedEffect(state.phase == VoiceNoteState.Phase.CLOSING) {
        if (state.phase == VoiceNoteState.Phase.CLOSING) {
            offset.animateTo(sheetHeight, tween(LumoMotion.contentFadeMs, easing = LumoMotion.contentEasing))
            onGone()
        } else offset.animateTo(0f, settle)
    }
    val drag = rememberDraggableState { delta -> scope.launch { offset.snapTo((offset.value + delta).coerceAtLeast(0f)) } }
    val flingPx = with(density) { LumoMotion.flingVelocityDpPerSecond.toPx() }

    Box(Modifier.fillMaxSize()) {
        val canSwitch = onVideo != null && state.active && !state.confirmingCancel
        Box(
            Modifier.fillMaxSize()
                .graphicsLayer { alpha = (1f - offset.value / sheetHeight.coerceAtLeast(1f)).coerceIn(0f, 1f) }
                .background(LumoPalette.Scrim)
        )
        Column(
            Modifier.align(Alignment.BottomCenter)
                .fillMaxWidth()
                .offset { IntOffset(0, offset.value.roundToInt()) }
                .onSizeChanged { sheetHeight = it.height.toFloat() }
                .background(LumoPalette.Elevated, RoundedCornerShape(topStart = LumoRadii.sheet, topEnd = LumoRadii.sheet))
                .navigationBarsPadding()
                .padding(bottom = 24.dp)
        ) {
            // The handle region (grabber, title, waveform, timer) is the only drag target; the transcript scrolls.
            Column(
                Modifier.fillMaxWidth().draggable(
                    drag, Orientation.Vertical,
                    enabled = state.phase != VoiceNoteState.Phase.CLOSING,
                    onDragStopped = { velocity ->
                        if (velocity > flingPx || offset.value > sheetHeight * 0.3f) onDone() else offset.animateTo(0f, settle)
                    }
                ),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Box(Modifier.padding(top = 8.dp).size(36.dp, 5.dp).background(LumoPalette.Label3, CircleShape))
                Spacer(Modifier.height(16.dp))
                Text("Voice note", style = LumoType.headline, color = LumoPalette.Label)
                Spacer(Modifier.height(20.dp))
                Waveform(state.levels, if (state.phase == VoiceNoteState.Phase.RECORDING) LumoPalette.Label else LumoPalette.Label3)
                Spacer(Modifier.height(12.dp))
                if (state.phase == VoiceNoteState.Phase.UNAVAILABLE) {
                    Text("Microphone is in use", style = LumoType.body, color = LumoPalette.Label2, modifier = Modifier.height(32.dp))
                } else {
                    Text(
                        VoiceNoteState.format(state.elapsedMs),
                        style = CaptureTimer,
                        color = if (state.phase == VoiceNoteState.Phase.PAUSED) LumoPalette.Label3 else LumoPalette.Label
                    )
                }
            }
            CaptureCaptions(state.liveText, Modifier.padding(top = 20.dp, start = 20.dp, end = 20.dp), lines = 6)
            // The two other ways to capture, side by side: talk with Lumo live, or switch this note to video.
            if ((onLive != null || canSwitch) && state.active && !state.confirmingCancel) {
                Row(Modifier.align(Alignment.CenterHorizontally), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (onLive != null) androidx.compose.material3.OutlinedButton(onClick = onLive) {
                        Text("Live", style = LumoType.subhead, color = LumoPalette.Label)
                    }
                    if (canSwitch) androidx.compose.material3.OutlinedButton(onClick = { onVideo?.invoke() }) {
                        Icon(Icons.Rounded.Videocam, contentDescription = null, tint = LumoPalette.Label, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Video", style = LumoType.subhead, color = LumoPalette.Label)
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
            AnimatedContent(
                targetState = state.confirmingCancel,
                transitionSpec = { fadeIn(tween(LumoMotion.contentFadeMs)) togetherWith fadeOut(tween(LumoMotion.contentFadeMs)) },
                label = "voice-controls"
            ) { confirming ->
                if (confirming) DiscardConfirm("Discard this recording?", onKeep, onDiscard)
                else Controls(state, onPauseResume, onCancel, onDone)
            }
        }
    }
}

@Composable
private fun Waveform(levels: List<Float>, color: Color) {
    Canvas(Modifier.fillMaxWidth().height(72.dp).padding(horizontal = 20.dp)) {
        val bar = 3.dp.toPx()
        val step = bar + 2.dp.toPx()
        val minHeight = 2.dp.toPx()
        val count = (size.width / step).toInt()
        levels.takeLast(count).asReversed().forEachIndexed { index, level ->
            val h = (minHeight + level * (size.height - minHeight)).coerceAtMost(size.height)
            val x = size.width - (index + 1) * step
            drawRoundRect(color, Offset(x, (size.height - h) / 2), Size(bar, h), CornerRadius(bar / 2))
        }
    }
}

@Composable
private fun Controls(state: VoiceNoteState, onPauseResume: () -> Unit, onCancel: () -> Unit, onDone: () -> Unit) {
    val canSave = state.active && state.elapsedMs > 0
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        TextAction("Cancel", LumoPalette.Label2, Modifier.weight(1f), TextAlign.Start, onCancel)
        Box(
            Modifier.size(64.dp)
                .background(if (state.active) LumoPalette.Label else LumoPalette.Label3, CircleShape)
                .clickable(enabled = state.active, onClick = onPauseResume),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                if (state.phase == VoiceNoteState.Phase.PAUSED) Icons.Rounded.Mic else Icons.Rounded.Pause,
                contentDescription = if (state.phase == VoiceNoteState.Phase.PAUSED) "Resume" else "Pause",
                tint = LumoPalette.Canvas,
                modifier = Modifier.size(28.dp)
            )
        }
        TextAction("Done", if (canSave) LumoPalette.Tint else LumoPalette.Label3, Modifier.weight(1f), TextAlign.End, onDone.takeIf { canSave })
    }
}

/** Shared by voice and video: replaces the controls row in place, same 64 dp height. */
@Composable
internal fun DiscardConfirm(prompt: String, onKeep: () -> Unit, onDiscard: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(prompt, style = LumoType.footnote, color = LumoPalette.Label2)
        Row(Modifier.fillMaxWidth().height(46.dp), verticalAlignment = Alignment.CenterVertically) {
            TextAction("Keep recording", LumoPalette.Label, Modifier.weight(1f), TextAlign.Start, onKeep)
            Spacer(Modifier.width(16.dp))
            TextAction("Discard", LumoPalette.Danger, Modifier.weight(1f), TextAlign.End, onDiscard)
        }
    }
}

@Composable
internal fun TextAction(label: String, color: Color, modifier: Modifier, align: TextAlign, onClick: (() -> Unit)?) {
    Box(
        modifier.height(44.dp).clickable(enabled = onClick != null) { onClick?.invoke() },
        contentAlignment = if (align == TextAlign.End) Alignment.CenterEnd else Alignment.CenterStart
    ) {
        Text(label, style = LumoType.headline, color = color, textAlign = align, modifier = Modifier.padding(horizontal = 8.dp))
    }
}

