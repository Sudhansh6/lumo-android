package com.sudhansh6.lumo

import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.widget.VideoView
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** One active player across the journal: starting a note stops the previous one. */
private object JournalPlayback {
    var stopCurrent: (() -> Unit)? = null
    fun claim(stop: () -> Unit) { stopCurrent?.invoke(); stopCurrent = stop }
    fun release(stop: () -> Unit) { if (stopCurrent === stop) stopCurrent = null }
}

private data class MediaInfo(val durationMs: Long, val recordedAt: String, val state: TranscriptionState?, val exists: Boolean)

private suspend fun readMediaInfo(file: File?): MediaInfo = withContext(Dispatchers.IO) {
    if (file == null || !file.isFile) return@withContext MediaInfo(0, "", null, false)
    val retriever = MediaMetadataRetriever()
    val duration = try {
        retriever.setDataSource(file.absolutePath)
        retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
    } catch (_: Exception) { 0L } finally { runCatching { retriever.release() } }
    val time = DateTimeFormatter.ofPattern("h:mm a", Locale.getDefault())
        .format(Instant.ofEpochMilli(file.lastModified()).atZone(ZoneId.systemDefault())).lowercase(Locale.getDefault())
    MediaInfo(duration, time, TranscriptionStateStore.read(file), true)
}

/** Plain-language transcript status; null once the transcript is in the journal (it renders as text below). */
private fun transcriptStatus(info: MediaInfo, hasTranscript: Boolean): String? = when {
    hasTranscript -> null
    !info.exists -> "File missing"
    info.durationMs in 1 until TranscriptionStateMachine.MIN_DURATION_MS -> "Too short to transcribe"
    info.state?.status == TranscriptionStateMachine.NO_SPEECH -> "No speech detected"
    info.state?.status == TranscriptionStateMachine.DONE -> null
    info.state?.status == TranscriptionStateMachine.FAILED && info.state.lastError == "quota_wait" -> "Transcript pending"
    info.state?.status == TranscriptionStateMachine.FAILED && info.state.attempts >= TranscriptionStateMachine.MAX_ATTEMPTS -> "Couldn't transcribe"
    else -> "Transcribing…"
}

@Composable
internal fun VoiceBlock(embed: JournalEmbed, hasTranscript: Boolean, refreshKey: Int, onDelete: () -> Unit) {
    val context = LocalContext.current
    val file = remember(embed.path) { NoteStore.resolveMedia(context, embed) }
    var info by remember(embed.path) { mutableStateOf(MediaInfo(0, "", null, true)) }
    var player by remember(embed.path) { mutableStateOf<MediaPlayer?>(null) }
    var playing by remember(embed.path) { mutableStateOf(false) }
    var position by remember(embed.path) { mutableLongStateOf(0L) }
    LaunchedEffect(file, refreshKey) { info = readMediaInfo(file) }
    val stop = remember(embed.path) {
        { runCatching { player?.release() }; player = null; playing = false; position = 0L }
    }
    DisposableEffect(embed.path) { onDispose { stop(); JournalPlayback.release(stop) } }
    LaunchedEffect(playing) {
        while (playing) { position = runCatching { player?.currentPosition?.toLong() }.getOrNull() ?: position; delay(120) }
    }
    val playable = info.exists && info.durationMs >= 300
    fun toggle() {
        val active = player
        when {
            !playable -> Unit
            playing -> { runCatching { active?.pause() }; playing = false }
            active != null -> { JournalPlayback.claim(stop); runCatching { active.start() }; playing = true }
            file != null -> runCatching {
                JournalPlayback.claim(stop)
                MediaPlayer().also { created ->
                    player = created
                    created.setDataSource(file.absolutePath)
                    created.setOnPreparedListener { it.start(); playing = true }
                    created.setOnCompletionListener { stop(); JournalPlayback.release(stop) }
                    created.prepareAsync()
                }
            }.onFailure { stop() }
        }
    }
    val total = info.durationMs
    val fraction = if (total > 0) (position.toFloat() / total).coerceIn(0f, 1f) else 0f
    MediaFrame(onDelete = { stop(); onDelete() }, deleteLabel = "Delete voice note") {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(
                Modifier.size(40.dp).clip(CircleShape)
                    .background(if (playable) LumoPalette.TintFill else LumoPalette.Elevated)
                    .clickable(enabled = playable) { toggle() },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    if (playing) "Pause voice note" else "Play voice note",
                    tint = if (playable) LumoPalette.Tint else LumoPalette.Label3,
                    modifier = Modifier.size(22.dp)
                )
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                MediaTitle("Voice note", info.recordedAt)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    ProgressTrack(fraction, Modifier.weight(1f))
                    Text(
                        if (playing || position > 0) "${clock(position)} / ${clock(total)}" else clock(total),
                        style = LumoType.footnote.copy(fontFeatureSettings = "tnum"), color = LumoPalette.Label2
                    )
                }
                transcriptStatus(info, hasTranscript)?.let { Text(it, style = LumoType.footnote, color = LumoPalette.Label3) }
            }
        }
    }
}

@Composable
internal fun VideoBlock(embed: JournalEmbed, hasTranscript: Boolean, refreshKey: Int, onDelete: () -> Unit) {
    val context = LocalContext.current
    val file = remember(embed.path) { NoteStore.resolveMedia(context, embed) }
    var info by remember(embed.path) { mutableStateOf(MediaInfo(0, "", null, true)) }
    var thumbnail by remember(embed.path) { mutableStateOf<android.graphics.Bitmap?>(null) }
    var playing by remember(embed.path) { mutableStateOf(false) }
    LaunchedEffect(file, refreshKey) {
        info = readMediaInfo(file)
        if (thumbnail == null && file?.isFile == true) thumbnail = withContext(Dispatchers.IO) {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(file.absolutePath)
                retriever.getScaledFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 720, 405)
            } catch (_: Exception) { null } finally { runCatching { retriever.release() } }
        }
    }
    val stop = remember(embed.path) { { playing = false } }
    DisposableEffect(embed.path) { onDispose { JournalPlayback.release(stop) } }
    MediaFrame(onDelete = { playing = false; onDelete() }, deleteLabel = "Delete video note", padded = false) {
        Column {
            Box(
                Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(topStart = 14.dp, topEnd = 14.dp))
                    .background(LumoPalette.Elevated)
                    .clickable(enabled = info.exists && !playing) { JournalPlayback.claim(stop); playing = true },
                contentAlignment = Alignment.Center
            ) {
                if (playing && file != null) {
                    AndroidView(
                        factory = { viewContext ->
                            VideoView(viewContext).apply {
                                setVideoPath(file.absolutePath)
                                setOnCompletionListener { playing = false; JournalPlayback.release(stop) }
                                setOnClickListener { if (isPlaying) pause() else start() }
                                start()
                            }
                        },
                        onRelease = { it.stopPlayback() },
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    thumbnail?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
                    Box(Modifier.size(52.dp).clip(CircleShape).background(LumoPalette.Scrim), contentAlignment = Alignment.Center) {
                        Icon(Icons.Rounded.PlayArrow, "Play video note", tint = LumoPalette.Label, modifier = Modifier.size(28.dp))
                    }
                    if (info.durationMs > 0) Text(
                        clock(info.durationMs),
                        style = LumoType.caption.copy(fontFeatureSettings = "tnum"), color = LumoPalette.Label,
                        modifier = Modifier.align(Alignment.BottomStart).padding(10.dp)
                            .clip(RoundedCornerShape(6.dp)).background(LumoPalette.Scrim).padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
            }
            Column(Modifier.padding(start = 14.dp, end = 48.dp, top = 10.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                MediaTitle("Video note", info.recordedAt)
                transcriptStatus(info, hasTranscript)?.let { Text(it, style = LumoType.footnote, color = LumoPalette.Label3) }
            }
        }
    }
}

/** Shared block chrome: grouped surface + an overflow menu pinned top-right. */
@Composable
private fun MediaFrame(onDelete: () -> Unit, deleteLabel: String, padded: Boolean = true, content: @Composable () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Box(
        Modifier.fillMaxWidth().padding(vertical = 6.dp).clip(RoundedCornerShape(14.dp)).background(LumoPalette.Group)
    ) {
        Box(if (padded) Modifier.padding(start = 12.dp, top = 12.dp, bottom = 12.dp, end = 44.dp) else Modifier) { content() }
        Box(Modifier.align(if (padded) Alignment.CenterEnd else Alignment.BottomEnd)) {
            IconButton(onClick = { menu = true }) {
                Icon(Icons.Rounded.MoreHoriz, "More", tint = LumoPalette.Label3, modifier = Modifier.size(20.dp))
            }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }, containerColor = LumoPalette.Elevated) {
                DropdownMenuItem(
                    text = { Text(deleteLabel, style = LumoType.callout, color = LumoPalette.Danger) },
                    onClick = { menu = false; onDelete() }
                )
            }
        }
    }
}

@Composable
private fun MediaTitle(kind: String, time: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(kind, style = LumoType.subhead, color = LumoPalette.Label)
        if (time.isNotBlank()) Text("  ·  $time", style = LumoType.subhead, color = LumoPalette.Label3)
    }
}

@Composable
private fun ProgressTrack(fraction: Float, modifier: Modifier = Modifier) {
    val clamped by remember(fraction) { mutableFloatStateOf(fraction) }
    Box(modifier.height(3.dp).clip(CircleShape).background(LumoPalette.Separator)) {
        Box(Modifier.fillMaxWidth(clamped).height(3.dp).background(LumoPalette.Tint))
    }
}

private fun clock(milliseconds: Long): String {
    val seconds = milliseconds.coerceAtLeast(0) / 1_000
    return "%d:%02d".format(Locale.getDefault(), seconds / 60, seconds % 60)
}
