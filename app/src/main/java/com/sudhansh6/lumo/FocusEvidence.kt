package com.sudhansh6.lumo

import java.time.Instant
import java.time.ZoneId
import java.util.Locale

/** Connector provenance and field projection. Semantic labels come only from the shared decision cache. */
internal object FocusEvidence {
    private val blockedFolders = setOf("spam", "junk", "trash", "promotions", "category_promotions", "category_forums")
    fun mailId(account: String, message: EmailMessage) = "email:" + MindLearning.digest("$account:${message.folder}:${message.uid}")
    fun blockedMail(m: EmailMessage) = m.subject.startsWith("[Test]", true) ||
        m.folder.trim().lowercase(Locale.ROOT).substringAfterLast('/') in blockedFolders ||
        NotificationContent.isOtpOrSecurityCode(m.subject, m.text)

    fun mail(account: String, message: EmailMessage, meaning: String?, zone: ZoneId, kept: Boolean = false): FocusItem? {
        if (message.folder.trim().lowercase(Locale.ROOT).substringAfterLast('/') in blockedFolders ||
            NotificationContent.isOtpOrSecurityCode(message.subject, message.text) || meaning == null && !kept) return null
        val title = message.subject.trim().take(144).ifBlank { return null }
        val kind = FocusCollection.classify(FocusKind.MESSAGE, meaning)
        val received = message.date.takeIf { it > 0 }?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() }
        return FocusCollection.dated(FocusItem(mailId(account, message), kind, title, message.text.take(2000), "email",
            day = if (kind.booking) null else received), zone)
    }

    fun cosine(left: FloatArray?, right: FloatArray?): Float {
        if (left == null || right == null || left.size != right.size || left.isEmpty()) return 0f
        var dot = 0.0; var l = 0.0; var r = 0.0
        for (i in left.indices) { dot += left[i] * right[i]; l += left[i] * left[i]; r += right[i] * right[i] }
        return if (l > 0.0 && r > 0.0) (dot / kotlin.math.sqrt(l * r)).toFloat().takeIf(Float::isFinite) ?: 0f else 0f
    }
}
