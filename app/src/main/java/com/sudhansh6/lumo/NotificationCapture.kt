package com.sudhansh6.lumo

import android.app.Notification
import android.app.Person
import android.os.Bundle
import androidx.core.app.NotificationCompat

/** API 29+: read the posted extras, never other app storage, intents, URLs or attachments. */
internal object NotificationCapture {
    fun isChild(flags: Int) = flags and Notification.FLAG_GROUP_SUMMARY == 0

    @Suppress("DEPRECATION")
    fun read(notification: Notification, channelName: String?): NotificationContent {
        val extras = notification.extras ?: Bundle.EMPTY
        fun value(key: String) = extras.getCharSequence(key)?.toString()
        val style = runCatching { NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(notification) }.getOrNull()
        fun messages(key: String, parsed: List<NotificationCompat.MessagingStyle.Message>?): List<NotificationMessage> {
            if (!parsed.isNullOrEmpty()) return parsed.map { NotificationMessage(it.text?.toString(), it.person?.name?.toString(), it.timestamp) }
            // Some senders provide the bundle arrays without setting a style marker.
            return extras.getParcelableArray(key).orEmpty().mapNotNull { parcel ->
                val message = parcel as? Bundle ?: return@mapNotNull null
                val sender = message.getParcelable<Person>("sender_person")?.name
                    ?: message.getBundle("person")?.getCharSequence("name") ?: message.getCharSequence("sender")
                NotificationMessage(message.getCharSequence("text")?.toString(), sender?.toString(), message.getLong("time"))
            }
        }
        return NotificationContent(
            title = value(Notification.EXTRA_TITLE), titleBig = value(Notification.EXTRA_TITLE_BIG),
            text = value(Notification.EXTRA_TEXT), bigText = value(Notification.EXTRA_BIG_TEXT),
            subText = value(Notification.EXTRA_SUB_TEXT), summaryText = value(Notification.EXTRA_SUMMARY_TEXT),
            infoText = value(Notification.EXTRA_INFO_TEXT),
            textLines = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES).orEmpty().mapNotNull { it?.toString() },
            messages = messages(Notification.EXTRA_MESSAGES, style?.messages),
            historicMessages = messages(Notification.EXTRA_HISTORIC_MESSAGES, style?.historicMessages),
            conversationTitle = value(Notification.EXTRA_CONVERSATION_TITLE) ?: style?.conversationTitle?.toString(),
            groupConversation = if (extras.containsKey(Notification.EXTRA_IS_GROUP_CONVERSATION))
                extras.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION) else style?.isGroupConversation,
            actionLabels = notification.actions.orEmpty().mapNotNull { it.title?.toString() },
            channelName = channelName,
            picture = extras.containsKey(Notification.EXTRA_PICTURE) || extras.containsKey("android.pictureIcon")
        )
    }

    /** Only allowlisted names and numeric lengths. Never print extra values, keys, or exception messages. */
    fun diagnostic(packageName: String, extras: Bundle, content: NotificationContent) = NotificationCaptureMetadata(
        packageName, NotificationCaptureExtra.entries.filter { extras.containsKey(it.key) },
        content.bodyParts().sumOf { it.length }, content.bigText?.length ?: 0, content.text?.length ?: 0,
        content.textLines.size, content.messages.size, content.historicMessages.size, content.actionLabels.size,
        content.channelName != null, content.picture
    )
}

internal enum class NotificationCaptureExtra(val key: String) {
    TITLE(Notification.EXTRA_TITLE), TITLE_BIG(Notification.EXTRA_TITLE_BIG), TEXT(Notification.EXTRA_TEXT),
    BIG_TEXT(Notification.EXTRA_BIG_TEXT), SUB_TEXT(Notification.EXTRA_SUB_TEXT), SUMMARY_TEXT(Notification.EXTRA_SUMMARY_TEXT),
    INFO_TEXT(Notification.EXTRA_INFO_TEXT), TEXT_LINES(Notification.EXTRA_TEXT_LINES), MESSAGES(Notification.EXTRA_MESSAGES),
    HISTORIC_MESSAGES(Notification.EXTRA_HISTORIC_MESSAGES), CONVERSATION_TITLE(Notification.EXTRA_CONVERSATION_TITLE),
    IS_GROUP_CONVERSATION(Notification.EXTRA_IS_GROUP_CONVERSATION), PICTURE(Notification.EXTRA_PICTURE), PICTURE_ICON("android.pictureIcon")
}

internal data class NotificationCaptureMetadata(
    val publisherPackage: String, val present: List<NotificationCaptureExtra>, val bodyChars: Int, val bigTextChars: Int,
    val textChars: Int, val lines: Int, val messages: Int, val historicMessages: Int, val actions: Int,
    val channel: Boolean, val picture: Boolean
) {
    fun format(): String {
        val pkg = publisherPackage.takeIf { it.length <= 255 && packagePattern.matches(it) } ?: "unknown"
        return "pkg=$pkg extras=[${present.joinToString(",") { it.name }}] bodyChars=$bodyChars bigTextChars=$bigTextChars" +
            " textChars=$textChars lines=$lines messages=$messages historicMessages=$historicMessages actions=$actions" +
            " channel=$channel picture=$picture"
    }

    private companion object { val packagePattern = Regex("[A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z][A-Za-z0-9_]*)*") }
}
