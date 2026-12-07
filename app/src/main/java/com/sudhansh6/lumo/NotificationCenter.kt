package com.sudhansh6.lumo

import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.res.painterResource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.ZoneId

/*
 * Notification pieces shared by Lumo banners (BannerOverlay) and Lumo Inbox. The Notification
 * Center itself is LumoInbox.kt (docs/design/NOTIFICATION_CENTER.md); the iOS-style app stacks
 * that lived here were retired with it.
 */

internal val CardShape = RoundedCornerShape(LumoRadii.notificationCard)

/** One notification as a card: the banner's layout. */
@Composable
internal fun NotificationCard(item: LumoNotificationItem, now: Long, zone: ZoneId, maxLines: Int, onClick: () -> Unit) {
    CountRecompositions("NC.card")
    PressSurface(onClick = onClick, shape = CardShape, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                LumoMarkWithApp(item.iconPackageName)
                Spacer(Modifier.width(8.dp))
                Text(item.app, Modifier.weight(1f), style = LumoType.footnote, color = LumoPalette.Label2, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(NotificationGrouping.relativeTime(item.postTime, now, zone), style = LumoType.footnote, color = LumoPalette.Label3)
            }
            Spacer(Modifier.size(6.dp))
            if (item.title.isNotBlank()) Text(item.title, style = LumoType.headline, color = LumoPalette.Label, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (item.text.isNotBlank()) Text(item.text, style = LumoType.subhead, color = LumoPalette.Label2, maxLines = maxLines, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** NOTIF-2: a banner is Lumo's, not Android's: Lumo's mark, with the posting app as a small badge. */
@Composable
private fun LumoMarkWithApp(packageName: String) {
    Box(Modifier.size(24.dp)) {
        Image(painterResource(R.drawable.lumo_mark_transparent), contentDescription = "Lumo", modifier = Modifier.size(22.dp).clip(CircleShape))
        AppIcon(packageName, Modifier.size(13.dp).align(Alignment.BottomEnd).border(1.5.dp, LumoPalette.Group, RoundedCornerShape(5.dp)))
    }
}

private val iconCache = LruCache<String, ImageBitmap>(48)

/** Grey, slightly dimmed: app identity as a small badge, never a colored header (DESIGN_TOKENS). */
private val Monochrome = ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(0f) })

@Composable
internal fun AppIcon(packageName: String, modifier: Modifier, monochrome: Boolean = false) {
    val context = LocalContext.current
    var bitmap by remember(packageName) { mutableStateOf<ImageBitmap?>(iconCache.get(packageName)) }
    LaunchedEffect(packageName) {
        if (bitmap != null) return@LaunchedEffect
        bitmap = withContext(Dispatchers.IO) {
            runCatching { context.packageManager.getApplicationIcon(packageName).toBitmap(60, 60).asImageBitmap() }.getOrNull()
        }?.also { iconCache.put(packageName, it) }
    }
    val icon = bitmap
    if (icon != null) Image(
        icon, contentDescription = null, modifier = modifier.clip(RoundedCornerShape(5.dp)),
        colorFilter = if (monochrome) Monochrome else null, alpha = if (monochrome) 0.75f else 1f
    )
    else Box(modifier.clip(RoundedCornerShape(5.dp)).background(LumoPalette.GroupPressed))
}
