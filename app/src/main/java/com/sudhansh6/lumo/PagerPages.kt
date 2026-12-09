package com.sudhansh6.lumo

import androidx.compose.ui.draw.drawWithCache
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.dp
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity

/** The dock, its grabber band, and the same bottom edge cleared by the other inputs. */
internal val WritePillInset: androidx.compose.ui.unit.Dp
    @Composable get() = LumoSpace.actionHeight + LumoSpace.inset +
        BottomEdge.union(WindowInsets(bottom = LumoSpace.inputBottomMargin)).asPaddingValues().calculateBottomPadding()

/**
 * The canvas glow from the tokens: one soft radial gradient at the top centre, as ONE full-screen
 * pass (the clamped gradient already fills the rest with Canvas). The shell root draws it once
 * under everything; a page draws its own only when it must be opaque.
 */
internal fun Modifier.glowBackground(visible: () -> Boolean = { true }): Modifier = drawWithCache {
    val brush = Brush.radialGradient(listOf(LumoPalette.CanvasGlow, LumoPalette.Canvas), center = Offset(size.width / 2f, 0f), radius = size.width * 0.8f)
    onDrawBehind { if (visible()) drawRect(brush) }
}

/**
 * Home: the generated view (GenerativeSurface is the only renderer), with the Write pill floating at
 * the bottom. [pulls] carries the vertical half of the gesture map (up → Notes, down → NC).
 */
@Composable
internal fun HomePage(
    notes: NotesSheetState,
    onSearch: () -> Unit,
    onHold: () -> Unit,
    pulls: Modifier = Modifier,
    opaque: () -> Boolean = { true },
    cueVisible: () -> Boolean = { true }
) {
    CountRecompositions("Home")
    val context = androidx.compose.ui.platform.LocalContext.current
    val dockInset = WritePillInset
    val dockBottom = dockInset - LumoSpace.actionHeight - LumoSpace.inset
    // Home is transparent over the shell's glow (the WebView is transparent too), so at rest and under
    // the shade every pixel is drawn twice, not five times. [opaque] (read at draw time) paints Home's
    // own glow only while a swipe uncovers the page beneath it.
    Box(Modifier.fillMaxSize().glowBackground(opaque).then(pulls)) {
        // One clock: the status strip's (H, 19 Nov first-principles brief). Home opens with its one-sentence
        // header right below the strip; Notification Center's pinned clock fades in with its pull.
        Column(Modifier.fillMaxSize().padding(top = LocalStatusInset.current, bottom = dockInset)) {
            GenerativeSurface(Modifier.weight(1f), homeVisible = cueVisible)
            // Registered after the page's own Back (an open GenUI page closes first), so on a scoped Home
            // Back always leaves the Focus. Overlays (Notes, shade, routes, editor) compose later and still win.
            val focusScope by FocusRuntime.active.collectAsState()
            BackHandler(enabled = focusScope != null && !GenerativeState.pageOpen) { FocusRuntime.exit() }
            // Reserve the retry line's own space; it must not overlap a native rule cue.
            HomeCloudLine()
        }
        // Notes' always-available entry: swipe up from the bar's band (homePulls upZone); the grabber says so. A tap on the bar is Search.
        Box(
            Modifier.align(Alignment.BottomCenter).padding(bottom = dockInset - LumoSpace.compact).size(GrabberSize)
                .graphicsLayer { alpha = 1f - notes.progress }.background(LumoPalette.Label3, CircleShape)
        )
        WritePill(notes, onSearch, onHold, onMic = { context.startActivity(android.content.Intent(context, VoiceNoteActivity::class.java)) }, modifier = Modifier.align(Alignment.BottomCenter).padding(start = LumoSpace.inset, end = LumoSpace.inset, bottom = dockBottom))
        // Home's one-field edits (HomeEditorDock) are drawn by the shell over whichever screen asked (ShellNav).
    }
}

/**
 * The right page is K's [AskScreen]: one continuous text + voice thread, and the only Ask surface.
 * AskScreen draws its own empty state (the breathing orb + example prompts above the docked field);
 * the shell adds only a fixed Activity button level with the title. AskScreen pads for the system status height, so
 * the host adds only the difference to sit below Lumo's taller orb strip.
 */
@Composable
internal fun AskPage(session: AskSession, onTalk: () -> Unit) {
    Box(Modifier.fillMaxSize().background(LumoPalette.Canvas)) {
        AskScreen(session, onTalk = onTalk, onHistory = { session.historyOpen = true })
        // The saved chats open over the thread; their PageBar's Back (composed later) closes them first.
        if (session.historyOpen) Box(Modifier.fillMaxSize().background(LumoPalette.Canvas)) { AskHistory(session) { session.historyOpen = false } }
    }
}

