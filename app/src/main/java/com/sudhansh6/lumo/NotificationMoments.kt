package com.sudhansh6.lumo

import java.time.Instant
import java.time.ZoneId

/** A kind is evidence for an update, not for a booking, a delivery stage, a destination, or a deadline. */
internal object NotificationMoments {
    const val TTL_MS = 45 * 60_000L

    fun project(items: List<LumoNotificationItem>, now: Instant, zone: ZoneId, rules: InboxRules, apps: AppCues.Apps): List<Moment> =
        items.asSequence().filter { item ->
            item.postTime in (now.toEpochMilli() - TTL_MS + 1)..now.toEpochMilli() &&
                !item.ongoing && !item.debugTest && !WebMessages.owns(item.key) && item.importance !in 1..2 &&
                item.packageName !in rules.neverApps && item.packageName !in rules.quietApps &&
                InboxModel.kind(item, now.toEpochMilli(), rules) == InboxKind.DIGEST
        }.mapNotNull { item ->
            val title = when (item.businessKind) {
                NotificationMeaningKind.SHIPMENT -> "Shipment update"
                NotificationMeaningKind.TRAVEL -> "Travel update"
                NotificationMeaningKind.RIDE -> "Ride update"
                NotificationMeaningKind.FOOD -> "Food order update"
                else -> return@mapNotNull null
            }
            val cue = AppCues.forNotification(item, apps) ?: return@mapNotNull null
            val evidence = "notification:${item.key}"
            Moment("update:$evidence", MomentKind.UPDATE, momentHorizon(item.postTime, now, zone), title,
                item.postTime, expiresAtMillis = item.postTime + TTL_MS, evidenceIds = listOf(evidence), suggestedActions = listOf(cue))
        }.sortedByDescending(Moment::startsAtMillis).take(3).toList()
}
