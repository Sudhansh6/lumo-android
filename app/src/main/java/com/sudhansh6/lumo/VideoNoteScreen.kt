package com.sudhansh6.lumo

import android.view.Gravity
import android.widget.FrameLayout
import android.widget.VideoView
import androidx.camera.view.PreviewView
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cameraswitch
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FlashOff
import androidx.compose.material.icons.rounded.FlashOn
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import java.io.File

/** Everything the camera screen can ask for; the activity implements it. */
interface VideoNoteActions {
    fun preview(view: PreviewView)
    fun record()
    fun flip()
    fun torch()
    fun close()
    fun keep()
    fun discardTake()
    fun samsung()
    fun save()
    fun discardClip()
    fun done()
}

/** Lumo's camera (iOS Camera-style, video only) and, after a take, its review card. Pure UI. */
@Composable
fun VideoNoteScreen(state: VideoNoteState, actions: VideoNoteActions) {
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        val clip = state.clip
        if (clip != null) Review(state, clip, actions) else Camera(state, actions)
    }
}

@Composable
private fun Camera(state: VideoNoteState, actions: VideoNoteActions) {
    val recording = state.phase == VideoNoteState.Phase.RECORDING
    Box(Modifier.fillMaxSize()) {
        AndroidView(
            factory = { context -> PreviewView(context).apply {
                scaleType = PreviewView.ScaleType.FILL_CENTER
                // Use a TextureView so the Compose overlay composites above the preview on all devices.
                implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            }.also(actions::preview) },
            modifier = Modifier.fillMaxSize()
        )
        if (state.phase == VideoNoteState.Phase.BUSY) {
            Text("Camera is in use", style = LumoType.body, color = LumoPalette.Label, modifier = Modifier.align(Alignment.Center))
        }
        Row(
            Modifier.align(Alignment.TopCenter).fillMaxWidth()
                .background(Brush.verticalGradient(listOf(LumoPalette.Scrim, Color.Transparent)))
                .statusBarsPadding().padding(horizontal = 12.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            RoundIcon(Icons.Rounded.Close, "Cancel", onClick = actions::close)
            Spacer(Modifier.weight(1f))
            Text(
                VideoNoteState.clock(state.elapsedMs),
                style = LumoType.footnote.copy(fontFeatureSettings = "tnum"),
                color = if (recording) LumoPalette.Canvas else LumoPalette.Label,
                modifier = Modifier
                    .background(if (recording) LumoPalette.Danger else Color.Transparent, RoundedCornerShape(6.dp))
                    .padding(horizontal = 8.dp, vertical = 2.dp)
            )
            Spacer(Modifier.weight(1f))
            if (state.hasFlash) {
                RoundIcon(
                    if (state.torch) Icons.Rounded.FlashOn else Icons.Rounded.FlashOff,
                    if (state.torch) "Light off" else "Light on",
                    tint = if (state.torch) LumoPalette.Tint else LumoPalette.Label,
                    onClick = actions::torch
                )
            } else Spacer(Modifier.size(44.dp))
        }
        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                .background(Brush.verticalGradient(listOf(Color.Transparent, LumoPalette.Scrim)))
                .navigationBarsPadding().padding(top = LumoSpace.inset, bottom = LumoSpace.section)
        ) {
            if (recording && !state.confirmingCancel) {
                CaptureCaptions(
                    state.liveText,
                    Modifier.padding(start = LumoSpace.inset, end = LumoSpace.inset, bottom = LumoSpace.small)
                        .background(LumoPalette.Canvas.copy(alpha = .85f), RoundedCornerShape(LumoRadii.insetGroup))
                        .padding(horizontal = LumoSpace.small, vertical = LumoSpace.compact)
                )
            }
            if (state.confirmingCancel) {
                DiscardConfirm("Discard this video?", actions::keep, actions::discardTake)
            } else {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 24.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(Modifier.width(96.dp)) {
                        if (!recording) {
                            Text(
                                "Samsung camera",
                                style = LumoType.footnote,
                                color = LumoPalette.Label2,
                                modifier = Modifier.clickable(onClick = actions::samsung).padding(vertical = 12.dp)
                            )
                        }
                    }
                    RecordButton(
                        recording,
                        enabled = state.phase == VideoNoteState.Phase.PREVIEW || recording,
                        onClick = actions::record
                    )
                    Box(Modifier.width(96.dp), contentAlignment = Alignment.CenterEnd) {
                        if (!recording) {
                            RoundIcon(Icons.Rounded.Cameraswitch, "Flip camera", enabled = state.phase == VideoNoteState.Phase.PREVIEW, onClick = actions::flip)
                        }
                    }
                }
            }
        }
    }
}

/** The iOS shutter: a ring around a red disc that becomes a rounded square while recording. */
@Composable
private fun RecordButton(recording: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val inner by animateDpAsState(if (recording) 30.dp else 60.dp, tween(LumoMotion.contentFadeMs), label = "shutter-size")
    val corner by animateDpAsState(if (recording) 8.dp else 30.dp, tween(LumoMotion.contentFadeMs), label = "shutter-corner")
    Box(
        Modifier.size(76.dp)
            .border(4.dp, if (enabled) LumoPalette.Label else LumoPalette.Label3, CircleShape)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Box(Modifier.size(inner).background(if (enabled) LumoPalette.Danger else LumoPalette.Label3, RoundedCornerShape(corner)))
    }
}

@Composable
private fun RoundIcon(icon: ImageVector, description: String, enabled: Boolean = true, tint: Color = LumoPalette.Label, onClick: () -> Unit) {
    Box(
        Modifier.size(44.dp).background(LumoPalette.Scrim, CircleShape).clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(icon, contentDescription = description, tint = if (enabled) tint else LumoPalette.Label3, modifier = Modifier.size(24.dp))
    }
}

@Composable
private fun Review(state: VideoNoteState, clip: File, actions: VideoNoteActions) {
    Box(Modifier.fillMaxSize()) {
        AndroidView(
            factory = { context ->
                FrameLayout(context).apply {
                    addView(
                        VideoView(context).apply {
                            setVideoPath(clip.absolutePath)
                            setOnPreparedListener { player -> player.isLooping = true; start() }
                        },
                        FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER)
                    )
                }
            },
            onRelease = { frame -> (frame.getChildAt(0) as? VideoView)?.stopPlayback() },
            modifier = Modifier.fillMaxSize()
        )
        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                .background(LumoPalette.Elevated, RoundedCornerShape(topStart = LumoRadii.sheet, topEnd = LumoRadii.sheet))
                .navigationBarsPadding()
                .padding(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 20.dp)
        ) {
            // P9 receipt glyph: a small tint check once saved, no acknowledgment text.
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Video note", style = LumoType.headline, color = LumoPalette.Label)
                if (state.saved) {
                    Icon(Icons.Rounded.Check, contentDescription = "Saved", tint = LumoPalette.Tint, modifier = Modifier.padding(start = 6.dp).size(18.dp))
                }
            }
            Text(VideoNoteState.clock(state.elapsedMs), style = LumoType.footnote, color = LumoPalette.Label2)
            // The transcript appears when the pipeline reports it; no placeholder while waiting.
            if (state.transcript.isNotEmpty()) {
                Text(
                    state.transcript,
                    style = LumoType.body,
                    color = LumoPalette.Label,
                    modifier = Modifier.padding(top = 12.dp).heightIn(max = 160.dp).verticalScroll(rememberScrollState())
                )
            }
            Spacer(Modifier.height(16.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                val closing = state.phase == VideoNoteState.Phase.CLOSING
                if (state.saved) {
                    Spacer(Modifier.weight(1f))
                    TextAction("Done", LumoPalette.Tint, Modifier.weight(1f), TextAlign.End, actions::done)
                } else {
                    TextAction("Discard", LumoPalette.Danger, Modifier.weight(1f), TextAlign.Start, actions::discardClip.takeUnless { closing })
                    TextAction("Save", LumoPalette.Tint, Modifier.weight(1f), TextAlign.End, actions::save.takeUnless { closing })
                }
            }
        }
    }
}
