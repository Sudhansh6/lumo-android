package com.sudhansh6.lumo

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private data class ShellVitals(
    val battery: Int,
    val charging: Boolean,
    val connection: String,
    /** Null for the ordinary ringer: the row shows only what differs from normal. */
    val ringer: String?
) {
    fun summary(): String = listOfNotNull(connection, ringer, if (charging) "$battery% charging" else "$battery%").joinToString(" · ")
}

/**
 * The status row: the vitals, nothing else (Android 10's transient bar lands on it). Below it the header block
 * (date over time, [ClockSlot]) is the same on Home, Notification Center and Lumo Control: both shades are
 * opaque over this row and keep the shell's clock where it rests. The Lumo [dot] sits beside Controls and
 * Notifications only while it means something ([LumoDot]); [onDot] does that state's obvious thing.
 */
internal val StripTopRow = LumoSpace.statusHeight

@Composable
internal fun StatusStrip(
    dot: LumoDot, onDot: () -> Unit, onControls: () -> Unit, onNotifications: () -> Unit,
    onSettings: (() -> Unit)? = null
) {
    CountRecompositions("Strip")
    val context = androidx.compose.ui.platform.LocalContext.current
    var vitals by remember { mutableStateOf(readVitals(context)) }

    LaunchedEffect(Unit) {
        while (true) {
            // Battery/network/Wi-Fi reads are binder calls: keep them off the main thread so the 2.4 s
            // tick never lands in a drag frame.
            vitals = withContext(Dispatchers.IO) { readVitals(context) }
            delay(2_400L)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            // No band of its own: the header sits on the page's canvas (Home's glow, or a page's flat Canvas behind
            // it). Pages start below it and never scroll under it, so no scrim is needed. The left edge is NC's text
            // rail: Home, NC and Control draw the clock in the same place.
            .padding(start = InboxMetrics.textRail, end = LumoSpace.inset, bottom = LumoSpace.inset)
    ) {
        Row(Modifier.fillMaxWidth().height(StripTopRow), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(LumoSpace.compact)) {
            // No tap-to-expand: it repeated the summary's own text in a second block (QA Q9).
            Text(vitals.summary(), Modifier.weight(1f), style = LumoType.caption, color = LumoPalette.Label3, maxLines = 1,
                overflow = TextOverflow.Ellipsis, textAlign = TextAlign.End)
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(LumoSpace.compact)) {
            // The one clock's rest slot (ShadeClock.kt): date over time; the shell draws it here, above both shades.
            Box(Modifier.weight(1f)) { ClockSlot() }
            // The logo's orb is the button itself: no disc behind it.
            if (dot != LumoDot.HIDDEN) Box(
                Modifier.size(LumoSpace.rowHeight).clip(CircleShape).clickable(role = Role.Button, onClickLabel = dot.label, onClick = onDot),
                contentAlignment = Alignment.Center
            ) { LumoComponents.AiDot(label = dot.label, size = LumoComponents.AiDotSize.Presence, active = dot.active) }
            ShellStripButton(Icons.Rounded.Tune, "Controls", onControls)
            ShellStripButton(Icons.Rounded.Notifications, "Notifications", onNotifications)
            if (onSettings != null) ShellStripButton(LumoIcons.settings, "Lumo settings", onSettings)
        }
    }
}

@Composable
private fun ShellStripButton(icon: ImageVector, label: String, onClick: () -> Unit) {
    Surface(
        modifier = Modifier.size(LumoSpace.rowHeight).clip(CircleShape).clickable(role = Role.Button, onClick = onClick),
        shape = CircleShape,
        color = LumoPalette.Group,
        contentColor = LumoPalette.Label2
    ) {
        androidx.compose.foundation.layout.Box(contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = label, modifier = Modifier.size(LumoSpace.iconRow), tint = LumoPalette.Label2)
        }
    }
}

private fun readVitals(context: Context): ShellVitals {
    val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
    val level = battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, 0) ?: 0
    val scale = battery?.getIntExtra(BatteryManager.EXTRA_SCALE, 100)?.coerceAtLeast(1) ?: 100
    val pct = ((level * 100f) / scale).toInt().coerceIn(0, 100)
    val status = battery?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
    val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
    val manager = context.getSystemService(ConnectivityManager::class.java)
    val capabilities = manager.activeNetwork?.let(manager::getNetworkCapabilities)
    val connection = when {
        capabilities == null -> "Offline"
        capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
        capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Mobile"
        else -> "Connected"
    }
    val audio = context.getSystemService(AudioManager::class.java)
    val ringer = when (audio.ringerMode) {
        AudioManager.RINGER_MODE_SILENT -> "Silent"
        AudioManager.RINGER_MODE_VIBRATE -> "Vibrate"
        else -> null
    }
    return ShellVitals(pct, charging, connection, ringer)
}
