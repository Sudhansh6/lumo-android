package com.sudhansh6.lumo

import android.app.Notification

private val structuralCategories = setOf(Notification.CATEGORY_MESSAGE, Notification.CATEGORY_CALL,
    "missed_call", Notification.CATEGORY_NAVIGATION, Notification.CATEGORY_TRANSPORT,
    Notification.CATEGORY_STOPWATCH, Notification.CATEGORY_ALARM)

private fun LumoNotificationItem.isNonPersonalAppNotice(): Boolean =
    !isWebPreview && !systemApp && !media && !NotificationOrigin.isMail(this) && category !in structuralCategories && sender == null && !hasPeople

private fun LumoNotificationItem.allowsSemanticLabels(): Boolean = isNonPersonalAppNotice() &&
    NotificationClassifier.acceptsSource(packageName, category)

/** A semantic label can explain an update, not establish urgency, a sender, or a destination. */
internal val LumoNotificationItem.businessKind: NotificationMeaningKind?
    get() = classification?.acceptedKind?.takeIf { it in businessKinds && allowsSemanticLabels() }

private val businessKinds = setOf(NotificationMeaningKind.TRANSACTION, NotificationMeaningKind.SHIPMENT,
    NotificationMeaningKind.TRAVEL, NotificationMeaningKind.BILL, NotificationMeaningKind.RIDE, NotificationMeaningKind.FOOD)
