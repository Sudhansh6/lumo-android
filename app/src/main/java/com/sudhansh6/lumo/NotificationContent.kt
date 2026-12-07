package com.sudhansh6.lumo

import kotlinx.serialization.Serializable

/** Structural source provenance, including malformed web previews. Never grants access. */
internal val LumoNotificationItem.isWebPreview: Boolean
    get() = WebMessages.owns(key) || WebMessages.isMessagesHost(packageName) || incomingWhatsAppPreview

/** Text Android actually posted. Null means an extra was absent; lists retain source order. */
@Serializable
internal data class NotificationContent(
    val title: String? = null,
    val titleBig: String? = null,
    val text: String? = null,
    val bigText: String? = null,
    val subText: String? = null,
    val summaryText: String? = null,
    val infoText: String? = null,
    val textLines: List<String> = emptyList(),
    val messages: List<NotificationMessage> = emptyList(),
    val historicMessages: List<NotificationMessage> = emptyList(),
    val conversationTitle: String? = null,
    val groupConversation: Boolean? = null,
    val actionLabels: List<String> = emptyList(),
    val channelName: String? = null,
    val picture: Boolean = false
) {
    companion object {
    private val explicitCodeCue = Regex(
        "(?i)\\b(?:otp|one[- ]time\\s+(?:code|password)|verification\\s+(?:code|password)|security\\s+code|authentication\\s+(?:code|password)|login\\s+code|passcode|2fa)\\b"
    )
    private val genericCodePattern = Regex(
        "(?i)(?:\\b(?:code|pin|passcode|password)\\b[^\\n]{0,32}\\b\\d{4,8}\\b|\\b\\d{4,8}\\b[^\\n]{0,32}\\b(?:code|pin|passcode|password)\\b)"
    )

    fun isOtpOrSecurityCode(title: String, text: String): Boolean {
        val content = "$title\n$text"
        return explicitCodeCue.containsMatchIn(content) || genericCodePattern.containsMatchIn(content)
    }

    }

    val displayTitle get() = title.nonBlank() ?: titleBig.nonBlank().orEmpty()
    val displayText get() = NotificationText.clean(displayTitle, messages.lastOrNull()?.text.nonBlank()
        ?: bigText.nonBlank() ?: text.nonBlank() ?: textLines.lastOrNull().nonBlank() ?: subText.nonBlank().orEmpty())

    /** Most informative prose comes first. Exact aliases stay in storage but are not repeated here. */
    fun bodyParts(): List<String> = (listOfNotNull(bigText, text, subText, summaryText, infoText) + textLines +
        allMessages().map { it.display() }).filter(String::isNotBlank).distinct()

    fun searchParts(): List<String> = (bodyParts() + listOfNotNull(title, titleBig, conversationTitle, channelName) + actionLabels)
        .filter(String::isNotBlank).distinct()

    fun allMessages() = mergeNotificationMessages(listOf(historicMessages, messages))
}

@Serializable
internal data class NotificationMessage(val text: String?, val sender: String?, val timeMillis: Long) {
    fun display(): String = listOfNotNull(sender.nonBlank(), text.nonBlank()).joinToString(": ")
}

/** Overlapping MessagingStyle snapshots repeat old messages, including in the historic array.
 * Keep the greatest observed multiplicity so genuinely identical entries inside one array survive. */
internal fun mergeNotificationMessages(snapshots: Iterable<List<NotificationMessage>>): List<NotificationMessage> {
    val count = HashMap<NotificationMessage, Int>()
    val merged = mutableListOf<NotificationMessage>()
    for (snapshot in snapshots) {
        val seen = HashMap<NotificationMessage, Int>()
        for (message in snapshot) {
            val occurrence = (seen[message] ?: 0) + 1
            seen[message] = occurrence
            if (occurrence > (count[message] ?: 0)) {
                count[message] = occurrence
                merged += message
            }
        }
    }
    return merged.sortedBy { it.timeMillis }
}

private fun String?.nonBlank(): String? = this?.takeIf(String::isNotBlank)