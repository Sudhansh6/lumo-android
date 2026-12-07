package com.sudhansh6.lumo

import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.text.format.DateFormat
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Clock labels for Notification Center and the lock surface. */
internal object ShadeClock {
    fun time(context: Context, millis: Long): String =
        SimpleDateFormat(if (DateFormat.is24HourFormat(context)) "HH:mm" else "h:mm", Locale.getDefault()).format(Date(millis))

    /** Short month so the date never truncates beside the strip's buttons at large font sizes. */
    fun date(millis: Long): String = SimpleDateFormat("EEEE, MMM d", Locale.getDefault()).format(Date(millis))
}

/** Date line (subhead, 20) over the clock line (largeTitle, 41). */
internal val ClockHeight = 61.dp

/** The time in the clock face (Fraunces, the shade's): Home's strip, Notification Center and the lock surface. */
@Composable
internal fun ClockFace(time: String, modifier: Modifier = Modifier, style: TextStyle = LumoType.largeTitle) {
    Text(time, modifier, style = style, color = LumoPalette.Label, maxLines = 1, softWrap = false)
}

/** Where the strip holds the clock, in root pixels, and its width. Written on layout by [ClockSlot]; position read only in the clock's layer. */
@Stable
internal class ClockAnchor {
    var rest by mutableStateOf(Offset.Unspecified)
    var width by mutableIntStateOf(0)
}

/** The shared header: the date (secondary) over the time (the confident element). Home, NC, Control and the strip's slot. */
@Composable
private fun ClockBlock(time: String, date: String, modifier: Modifier = Modifier) {
    Column(modifier) {
        Text(date, style = LumoType.subhead, color = LumoPalette.Label2, maxLines = 1, overflow = TextOverflow.Ellipsis)
        ClockFace(time)
    }
}

/** Provided by the shell, which draws the one clock ([ShellClock]); null elsewhere. */
internal val LocalClockAnchor = staticCompositionLocalOf<ClockAnchor?> { null }

/**
 * The strip's header. Under the shell it is an invisible slot at the header's exact size (TalkBack still
 * reads it); the shell's [ShellClock] draws the visible header over it. Without a shell it draws itself.
 */
@Composable
internal fun ClockSlot() {
    val anchor = LocalClockAnchor.current
    val context = LocalContext.current
    val now by rememberNow()
    val time = ShadeClock.time(context, now)
    if (anchor == null) ClockBlock(time, ShadeClock.date(now))
    else ClockBlock(time, ShadeClock.date(now), Modifier.graphicsLayer { alpha = 0f }.onGloballyPositioned {
        anchor.rest = it.positionInRoot()
        anchor.width = it.size.width
    })
}

/**
 * Home's header, which is also Notification Center's and Lumo Control's: ONE element, drawn once, above the
 * shade, exactly where the strip's [ClockSlot] holds it. Opening a shade never moves or resizes it; in NC it
 * scrolls away with the list (`scroll` px, applied as the NC pull `progress` arrives) and comes back on close.
 * Everything is read in the layer: a pull never recomposes. `dim` follows the Notes scrim, which covers the strip.
 */
@Composable
internal fun ShellClock(anchor: ClockAnchor, progress: () -> Float, scroll: () -> Float?, dim: () -> Float, modifier: Modifier = Modifier) {
    CountRecompositions("Clock")
    val context = LocalContext.current
    val now by rememberNow()
    val density = LocalDensity.current
    val band = with(density) { InboxMetrics.clockBand(fontScale).toPx() }
    ClockBlock(
        ShadeClock.time(context, now), ShadeClock.date(now),
        modifier.width(with(density) { anchor.width.toDp() }).graphicsLayer {
            val rest = anchor.rest
            if (!rest.isSpecified) { alpha = 0f; return@graphicsLayer }
            // Once NC's band has scrolled out, the header is just above the screen; closing brings it back down.
            translationX = rest.x
            translationY = rest.y - progress().coerceIn(0f, 1f) * (scroll() ?: (rest.y + band))
            // Alpha per draw op: no offscreen pass for a fading layer (the S9's frame budget).
            compositingStrategy = CompositingStrategy.ModulateAlpha
            alpha = dim()
        }
    )
}

/** Current time, updated by the system minute tick (no polling). */
@Composable
internal fun rememberNow(): State<Long> {
    val context = LocalContext.current
    val now = remember { mutableLongStateOf(System.currentTimeMillis()) }
    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) { now.longValue = System.currentTimeMillis() }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_TIME_TICK)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
        }
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        now.longValue = System.currentTimeMillis()
        onDispose { context.unregisterReceiver(receiver) }
    }
    return now
}
