package com.sudhansh6.lumo

/** What the person is typing in Ask. Phone-private drafts (numbers, call requests) stay private across edits. */
internal data class AskDraft(val text: String = "", val privatePhone: Boolean = false) {
    fun edited(value: String, phoneReview: Boolean = false): AskDraft =
        AskDraft(value, (privatePhone || phoneReview || AskPhoneParser.privateText(value)) && value.isNotBlank())

    fun savable() = if (privatePhone || AskPhoneParser.privateText(text)) AskDraft() else this

    companion object {
        fun cardFollowUp(subject: String) = AskDraft("About $subject: ")
    }
}
