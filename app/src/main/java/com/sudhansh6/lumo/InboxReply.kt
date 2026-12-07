package com.sudhansh6.lumo

/** A draft is bound to the preview the user selected, never a contact, a similar title or another app. */
internal data class InboxReply(
    val item: LumoNotificationItem,
    val text: String = "",
    val reviewing: Boolean = false,
) {
    val web get() = WebMessages.owns(item.key)
    // A group preview may carry the last author's name. The destination is the chat, not that author.
    val recipient get() = if (web) item.title else item.conversation ?: item.sender ?: item.title
    val channel get() = if (web) "WhatsApp Web" else item.app
    val suggestion get() = if (web && eligible(item)) suggestedText(item.text) else null

    fun edit(value: String) = copy(text = value, reviewing = false)
    fun review(): InboxReply? = takeIf { eligible(item) && shareable(text) }?.copy(reviewing = true)

    /** Ignore classifier decorations, but don't reuse a notification key after its contents change. */
    fun matches(current: LumoNotificationItem) = (!web || WebMessages.verifiedIncoming(item)) &&
        item.key == current.key && item.packageName == current.packageName &&
        item.title == current.title && item.sender == current.sender && item.conversation == current.conversation &&
        item.text == current.text && item.postTime == current.postTime && eligible(current)

    companion object {
        private val bareCode = Regex("""\d(?:[\s-]?\d){3,7}""")
        fun shareable(text: String) = text.isNotBlank() && !bareCode.matches(text.trim()) &&
            !NotificationContent.isOtpOrSecurityCode("", text) && PrivacyPatterns.find(text) != null

        fun eligible(item: LumoNotificationItem): Boolean {
            if (NotificationTap.providerOnly(item)) return false
            val web = item.isWebPreview
            val name = if (web) item.title else item.conversation ?: item.sender ?: item.title
            if (name.isBlank() || name.any { it.isISOControl() || it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069' }) return false
            return if (web) WebMessages.verifiedIncoming(item) else item.canReply
        }

        // Closed, local templates, not an instruction interpreter. No availability, commitment or disclosure is inferred.
        private val meeting = Regex("""(?:can|could) we meet at ((?:1[0-2]|[1-9])(?::[0-5]\d)?\s?(?:am|pm))\?""", RegexOption.IGNORE_CASE)
        private val thanks = Regex("""(?:thank you|thanks)(?: so much)?[.!]?""", RegexOption.IGNORE_CASE)
        fun suggestedText(preview: String): String? {
            val text = preview.trim()
            meeting.matchEntire(text)?.let { return "Is ${it.groupValues[1]} still a good time?" }
            return if (thanks.matches(text)) "You’re welcome." else null
        }
    }
}
