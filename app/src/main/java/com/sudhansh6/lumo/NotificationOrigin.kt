package com.sudhansh6.lumo

import android.app.Notification
import java.util.Locale

/** App identity and Android category are source facts, never inferred from notification text. */
internal object NotificationOrigin {
    private val mailApps = setOf(
        "com.google.android.gm", "com.microsoft.office.outlook", "com.samsung.android.email.provider", "com.android.email",
        "com.yahoo.mobile.client.android.mail", "ch.protonmail.android", "com.fsck.k9", "net.thunderbird.android",
        "eu.faircode.email", "com.bluemail.mail", "com.readdle.spark"
    )

    fun isMail(item: LumoNotificationItem): Boolean = isMail(item.packageName, item.category)

    private val automatedLocal = Regex("^(?:no-?reply|do-?not-?reply|donotreply|notifications?|alerts?|orders?|order-update|returns?|shipment-tracking|auto-confirm|account-update|updates?|mailer-daemon)(?:[-+._].*)?$", RegexOption.IGNORE_CASE)

    /** A machine sender address (no-reply@, order@, return@…) is never a person, even when the mail app attaches it as one. */
    fun automatedSender(address: String): Boolean = automatedLocal.matches(address.removePrefix("mailto:").substringBefore('@').trim())

    fun isMail(packageName: String?, category: String?): Boolean =
        category.equals(Notification.CATEGORY_EMAIL, ignoreCase = true) || packageName?.lowercase(Locale.ROOT) in mailApps
}
