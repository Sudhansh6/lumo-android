package com.sudhansh6.lumo

import android.Manifest
import android.content.Context
import android.net.Uri
import android.provider.CallLog
import android.provider.ContactsContract
import android.provider.Telephony
import android.telephony.PhoneNumberUtils
import java.text.DateFormat
import java.util.Date

/** Ephemeral facts for one displayed call. No network clients, index writes, logs, or saved queries. */
internal data class CallerFacts(val contact: String? = null, val previous: String? = null, val message: String? = null)

internal object PhoneCallContext {
    fun allowed(context: Context) = !context.phoneLocked() && context.holdsPhoneRole()

    fun load(context: Context, call: PhoneCall): CallerFacts {
        val number = call.number?.take(80)?.takeIf { PhoneNumberUtils.normalizeNumber(it).length >= 3 } ?: return CallerFacts()
        if (call.emergency || !allowed(context)) return CallerFacts()
        val normalized = PhoneNumberUtils.normalizeNumber(number)
        val resolver = context.contentResolver
        val contact = if (!SearchRepository.hasPermission(context, Manifest.permission.READ_CONTACTS)) null else runCatching {
            val uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number))
            resolver.query(uri, arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME, ContactsContract.PhoneLookup.NUMBER), null, null, null)?.use { c ->
                val names = mutableSetOf<String>()
                while (c.moveToNext() && names.size < 2) {
                    if (PhoneNumberUtils.normalizeNumber(c.getString(1).orEmpty()) == normalized) c.getString(0)?.take(100)?.let(names::add)
                }
                names.singleOrNull()
            }
        }.getOrNull()
        val previous = if (!SearchRepository.hasPermission(context, Manifest.permission.READ_CALL_LOG)) null else runCatching {
            val uri = CallLog.Calls.CONTENT_FILTER_URI.buildUpon().appendPath(number).appendQueryParameter(CallLog.Calls.LIMIT_PARAM_KEY, "8").build()
            resolver.query(uri, arrayOf(CallLog.Calls.NUMBER, CallLog.Calls.DATE, CallLog.Calls.TYPE, CallLog.Calls.NUMBER_PRESENTATION),
                null, null, "${CallLog.Calls.DATE} DESC")?.use { c ->
                while (c.moveToNext()) {
                    // The provider's filter can use suffix matching. Never attribute such a near match to this caller.
                    if (c.getInt(3) != android.telecom.TelecomManager.PRESENTATION_ALLOWED ||
                        PhoneNumberUtils.normalizeNumber(c.getString(0).orEmpty()) != normalized) continue
                    val kind = when (c.getInt(2)) {
                        CallLog.Calls.INCOMING_TYPE -> "Incoming call"; CallLog.Calls.OUTGOING_TYPE -> "Outgoing call"
                        CallLog.Calls.MISSED_TYPE -> "Missed call"; CallLog.Calls.REJECTED_TYPE -> "Declined call"
                        else -> continue
                    }
                    return@use "$kind · ${DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(c.getLong(1)))}"
                }
                null
            }
        }.getOrNull()
        val message = if (!SearchRepository.hasPermission(context, Manifest.permission.READ_SMS)) null else runCatching {
            resolver.query(Telephony.Sms.Inbox.CONTENT_URI, arrayOf(Telephony.Sms.BODY, Telephony.Sms.DATE),
                "${Telephony.Sms.ADDRESS} IN (?, ?)", arrayOf(number, normalized), "${Telephony.Sms.DATE} DESC")?.use { c ->
                if (!c.moveToFirst()) return@use null
                val body = c.getString(0).orEmpty()
                if (body.isBlank() || NotificationContent.isOtpOrSecurityCode("", body)) return@use null
                val date = DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(c.getLong(1)))
                "${body.replace(Regex("\\s+"), " ").trim().take(140)} · $date"
            }
        }.getOrNull()
        return if (allowed(context)) CallerFacts(contact, previous, message) else CallerFacts()
    }

    /** Only explicit typed terms search Notes, never an implicit caller name or number. */
    fun answer(context: Context, question: String, call: PhoneCall, facts: CallerFacts): String {
        if (call.emergency || !allowed(context)) return "Unlock to ask about this call."
        return when (questionKind(question)) {
            QuestionKind.CALLER -> facts.contact ?: call.displayName ?: call.number ?: "No caller information is available."
            QuestionKind.HISTORY -> facts.previous?.let { "Call history · $it" } ?: "No previous call is available for this number."
            QuestionKind.MESSAGE -> facts.message?.let { "Messages · $it" } ?: "No recent message is available for this number."
            QuestionKind.NOTES -> {
                val terms = AskLocal.keywords(question.replace(Regex("(?i)\\b(notes?|look up)\\b"), " "))
                val hit = if (terms.isBlank()) null else SearchIndex.search(context, terms, limit = 1, sources = setOf("notes")).firstOrNull()
                val text = hit?.let { NoteText.plain(it.body).trim().take(280).ifBlank { NoteText.inline(it.title) } }
                text?.takeIf(String::isNotBlank)?.let { "Notes · $it" } ?: "No matching note. Try a name or phrase from your notes."
            }
        }
    }

    internal enum class QuestionKind { CALLER, HISTORY, MESSAGE, NOTES }
    internal fun questionKind(question: String): QuestionKind = when {
        Regex("(?i)\\b(notes?)\\b").containsMatchIn(question) -> QuestionKind.NOTES
        Regex("(?i)\\b(messages?|texts?|texted|sms)\\b").containsMatchIn(question) -> QuestionKind.MESSAGE
        Regex("(?i)\\b(calls?|speak|spoke|talk|talked)\\b").containsMatchIn(question) &&
            Regex("(?i)\\b(last|previous|before|history)\\b").containsMatchIn(question) -> QuestionKind.HISTORY
        Regex("(?i)\\b(caller|who(?: is|'s) (?:this|calling)|(?:their|phone) number)\\b").containsMatchIn(question) -> QuestionKind.CALLER
        else -> QuestionKind.NOTES
    }
}
