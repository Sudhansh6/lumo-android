package com.sudhansh6.lumo

import android.content.Context
import android.content.Intent
import java.security.MessageDigest

/** No preview, sender, draft, action intent or URI crosses the activity boundary. */
internal object NotificationTap {
    const val KEY = "notification.key"
    const val REVISION = "notification.revision"
    const val REPLY = "notification.edit"

    fun cardId(key: String, revision: String?) = if (revision == null) key else "revision:$revision:$key"
    private val revisionId = Regex("revision:([0-9a-f]{64}):(.+)", RegexOption.DOT_MATCHES_ALL)
    fun cardTarget(id: String): Pair<String, String?>? {
        revisionId.matchEntire(id)?.let { return it.groupValues[2] to it.groupValues[1] }
        // Older cached Home pages cannot identify the web preview the user saw. Never open its replacement.
        return if (WebMessages.owns(id) || id.startsWith("revision:")) null else id to null
    }

    fun open(context: Context, key: String, revision: String? = null, edit: Boolean = false, draft: String = ""): Boolean {
        if (key.isBlank() || context.phoneLocked()) return false
        return runCatching {
            context.startActivity(Intent(context, FocusedNotificationActivity::class.java)
                .putExtra(KEY, key).putExtra(REVISION, revision).putExtra(REPLY, edit).putExtra("reply.draft", draft.take(1000))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.isSuccess
    }

    fun open(context: Context, item: LumoNotificationItem, edit: Boolean = false) =
        open(context, item.key, revision(item), edit)

    // Length framing keeps untrusted title/sender/body boundaries unambiguous. Classifier decoration
    // is not a revision; a replacement with the same key and time but different wording is.
    fun revision(item: LumoNotificationItem): String {
        val fields = listOf(item.key, item.packageName, item.app, item.postTime.toString(), item.title,
            item.sender, item.conversation, item.text, item.incomingWhatsAppPreview.toString(), item.secret.toString(),
            item.category, item.canReply.toString(), item.canOpen.toString()) + item.actions
        val bytes = fields.joinToString("") { if (it == null) "-1:" else "${it.length}:$it" }.toByteArray()
        val hex = "0123456789abcdef"
        return buildString(64) {
            for (byte in MessageDigest.getInstance("SHA-256").digest(bytes)) {
                val value = byte.toInt() and 0xff
                append(hex[value ushr 4]); append(hex[value and 15])
            }
        }
    }

    internal fun exactContentEligible(creatorPackage: String?, sourcePackage: String, startsActivity: Boolean, providerOnly: Boolean) =
        !providerOnly && startsActivity && creatorPackage == sourcePackage

    enum class Destination { PREVIEW, EDIT_REPLY, SOURCE }
    fun destination(item: LumoNotificationItem, mode: NotificationDetailMode, explicitReply: Boolean) = when {
        !item.isWebPreview && providerOnly(item) -> Destination.SOURCE
        explicitReply -> Destination.EDIT_REPLY
        // A phone notification opens where it came from (that email or chat), like a tap in the shade. Lumo's own
        // preview is only for web messages, which have no app to open unless the user picked the site.
        !item.isWebPreview -> Destination.SOURCE
        mode == NotificationDetailMode.SOURCE -> Destination.SOURCE
        else -> Destination.PREVIEW
    }

    fun providerOnly(item: LumoNotificationItem): Boolean = item.secret ||
        item.classification?.acceptedKind == NotificationMeaningKind.OTP ||
        NotificationContent.isOtpOrSecurityCode(item.title, item.text) ||
        LockSafety.classify(LockNotice(item.packageName, item.app, item.title, item.text, item.postTime)).kind == LockKind.SECURITY ||
        PrivacyPatterns.find("${item.title}\n${item.text}") == null ||
        item.actions.any { it.trim().lowercase() in setOf("approve", "deny", "accept", "decline") }

    /** Presentation controls can withdraw a preview; they never grant one. Only accept a live source projection. */
    fun selected(item: LumoNotificationItem?, expected: String?, config: UiConfig, rules: InboxRules, now: Long): LumoNotificationItem? {
        if (item == null || (expected != null && expected != revision(item))) return null
        val mode = config.notificationRules[item.packageName] ?: UiNotificationMode.NORMAL
        if (mode == UiNotificationMode.MUTE || item.packageName in rules.neverApps) return null
        if (item.isWebPreview && (InboxModel.kind(item, now, rules, webMode = mode) == InboxKind.HIDDEN || providerOnly(item))) return null
        return item
    }
}
