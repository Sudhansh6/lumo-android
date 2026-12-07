@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.sudhansh6.lumo

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import java.time.ZoneId

/**
 * In motion: ONE evolving card per thing. The typed parts (Package, Flight) are K's [TypedCard]
 * fields from TypedCardRules, drawn natively here (no WebView in the shade); other kinds use only the
 * notification's own fields. Every field is real; an unknown one is not drawn.
 */
@Composable
internal fun MotionCardView(
    card: MotionCard,
    now: Long,
    zone: ZoneId,
    progress: () -> Float,
    onOpen: () -> Unit,
    actions: RowActions,
    onPick: (RowAction) -> Unit,
    onMore: () -> Unit,
    onLongPress: () -> Unit
) {
    PressSurface(onClick = onOpen, onLongClick = onLongPress, shape = RoundedCornerShape(LumoRadii.insetGroup), color = LumoPalette.Group, modifier = Modifier.fillMaxWidth()) {
        // LumoComponents.Card's padding: one inset all round.
        Column(Modifier.fillMaxWidth().padding(LumoSpace.inset), verticalArrangement = Arrangement.spacedBy(LumoSpace.tight)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(LumoSpace.tight)) {
                AppIcon(card.item.iconPackageName, Modifier.size(InboxMetrics.inlineBadge), monochrome = true)
                Text("${kindLabel(card)} \u00b7 ${card.item.app}", Modifier.weight(1f), style = LumoType.footnote, color = LumoPalette.Label2, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(NotificationGrouping.relativeTime(card.item.postTime, now, zone), style = LumoType.footnote, color = LumoPalette.Label3, maxLines = 1)
            }
            Text(card.title, style = LumoType.headline, color = LumoPalette.Label, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (card.status.isNotBlank() && card.status != card.title) Text(card.status, style = LumoType.subhead, color = LumoPalette.Label2, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (card.kind == MotionKind.TIMER && card.item.chronometer && card.item.whenMillis > 0L) TimerText(card.item)
            if (card.facts.isNotEmpty()) Text(card.facts.joinToString(" \u00b7 "), style = LumoType.subhead.copy(fontWeight = FontWeight.Medium), color = LumoPalette.Label, maxLines = 2, overflow = TextOverflow.Ellipsis)
            val value = card.progress
            if (value != null || card.item.indeterminate) ProgressLine(value, progress, Modifier.padding(top = LumoSpace.tight))
            (card.typed as? TypedCard.Package)?.let { PackageSteps(it.steps, it.current) }
            card.next?.let { Text(it, style = LumoType.footnote, color = LumoPalette.Label3, maxLines = 2, overflow = TextOverflow.Ellipsis) }
            if (card.timeline.isNotEmpty()) Text(
                card.timeline.joinToString(" \u2192 ") { "${it.label} ${InboxModel.time(it.atMillis, zone)}" },
                style = LumoType.footnote, color = LumoPalette.Label3, maxLines = 2, overflow = TextOverflow.Ellipsis
            )
            if (card.item.debugTest) TestMark()
            // The app's own actions (play/pause, "Track order"): its intents, run on the user's tap. One line: the
            // main one, the rest behind "⋯".
            ActionPills(actions, onPick, onMore, Modifier.padding(top = LumoSpace.tight))
        }
    }
}

private fun kindLabel(card: MotionCard): String = when (card.kind) {
    MotionKind.RIDE -> "Ride"
    MotionKind.FOOD -> "Order"
    MotionKind.PACKAGE -> "Package"
    MotionKind.FLIGHT -> "Flight"
    MotionKind.TIMER -> "Timer"
    MotionKind.MEDIA -> "Now playing"
    MotionKind.PROGRESS -> if (Regex("(?i)upload").containsMatchIn("${card.title} ${card.status}")) "Upload" else "Download"
    MotionKind.NAVIGATION -> "Navigation"
    MotionKind.CALL -> "Call"
    MotionKind.PLAIN -> "Live"
}

/**
 * The progress line. It fills to the current value as the shade opens (finger-tracked) and springs
 * to each new value on an update; both are draw-phase reads, so neither recomposes the card.
 */
@Composable
private fun ProgressLine(value: Float?, progress: () -> Float, modifier: Modifier = Modifier) {
    val animated = animateFloatAsState(value ?: 0f, spring(stiffness = 300f), label = "progress")
    Box(modifier.fillMaxWidth().height(4.dp).drawBehind {
        val r = CornerRadius(size.height / 2, size.height / 2)
        drawRoundRect(LumoPalette.Separator, cornerRadius = r)
        val reveal = revealAt(progress(), 0.3f)
        if (value == null) {
            // Indeterminate: a steady third, not a spinner (no per-frame work while open).
            drawRoundRect(LumoPalette.Tint.copy(alpha = 0.5f), size = Size(size.width * 0.33f * reveal, size.height), cornerRadius = r)
        } else {
            drawRoundRect(LumoPalette.Tint, size = Size(size.width * animated.value * reveal, size.height), cornerRadius = r)
        }
    })
}

@Composable
private fun PackageSteps(steps: List<String>, current: Int) {
    Row(Modifier.fillMaxWidth().padding(top = InboxMetrics.textGap)) {
        steps.forEachIndexed { i, step ->
            Text(
                step, Modifier.weight(1f), style = LumoType.caption,
                color = when {
                    i == current -> LumoPalette.Label
                    i < current -> LumoPalette.Label2
                    else -> LumoPalette.Label3
                },
                maxLines = 1, overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/** A running timer or stopwatch, from the notification's chronometer base; only this text ticks. */
@Composable
private fun TimerText(item: LumoNotificationItem) {
    var clock by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(item.whenMillis) {
        while (true) {
            clock = System.currentTimeMillis()
            delay(1_000L - clock % 1_000L)
        }
    }
    val seconds = ((if (item.countDown) item.whenMillis - clock else clock - item.whenMillis) / 1_000L).coerceAtLeast(0L)
    val text = if (seconds >= 3_600) "%d:%02d:%02d".format(seconds / 3_600, seconds / 60 % 60, seconds % 60) else "%d:%02d".format(seconds / 60, seconds % 60)
    Row(verticalAlignment = Alignment.CenterVertically) {
        // Lumo's own face with tabular figures (as the clocks): steady width each second, not system Monospace.
        Text(text, style = InboxMetrics.digits, color = LumoPalette.Label, maxLines = 1)
        Spacer(Modifier.size(LumoSpace.compact))
        Text(if (item.countDown) "left" else "elapsed", style = LumoType.footnote, color = LumoPalette.Label3)
    }
}
