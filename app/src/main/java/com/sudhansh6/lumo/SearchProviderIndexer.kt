package com.sudhansh6.lumo

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CallLog
import android.provider.CalendarContract
import android.provider.ContactsContract
import android.provider.Telephony
import androidx.core.content.ContextCompat
import java.text.DateFormat
import java.util.Date

internal data class IndexedSearchHit(val hit: SearchHit, val updatedAt: Long)

/** Pure provider mapping/window rules, also used by JVM tests. */
internal object SearchProviderRules {
    const val CALENDAR_WINDOW_MS = 90L * 24 * 60 * 60 * 1_000
    const val MESSAGE_LOOKBACK_MS = 365L * 24 * 60 * 60 * 1_000
    const val MAX_ROWS_PER_PROVIDER = 5_000

    fun inCalendarWindow(startMillis: Long, nowMillis: Long): Boolean =
        startMillis in nowMillis..(nowMillis + CALENDAR_WINDOW_MS)

    fun sms(id: Long, address: String, body: String, date: Long, direction: String): IndexedSearchHit? {
        if (NotificationContent.isOtpOrSecurityCode(address, body)) return null
        return IndexedSearchHit(
            SearchHit("sms:$id", address.ifBlank { "Text message" }, "$direction · $address\n$body".take(2_500), "sms", "content://sms/$id"),
            date
        )
    }

    fun call(id: Long, name: String, number: String, date: Long, durationSeconds: Long, direction: String): IndexedSearchHit =
        IndexedSearchHit(
            SearchHit("call_log:$id", name.ifBlank { number.ifBlank { "Call" } }, "$direction · $number · ${durationSeconds.coerceAtLeast(0)} seconds", "call_log", "tel:$number"),
            date
        )

    fun contact(id: Long, name: String, phones: List<String>, path: String): IndexedSearchHit =
        IndexedSearchHit(
            SearchHit("contact:$id", name.ifBlank { "Contact" }, phones.distinct().joinToString(" · ").ifBlank { "Contact" }, "contacts", path),
            0L
        )

    fun calendar(id: Long, startMillis: Long, title: String, endMillis: Long, location: String, description: String, path: String, nowMillis: Long, calendarName: String = ""): IndexedSearchHit? {
        if (!inCalendarWindow(startMillis, nowMillis) || calendarName.equals(TestData.CALENDAR, ignoreCase = true)) return null
        val formatter = DateFormat.getDateTimeInstance()
        val start = formatter.format(Date(startMillis))
        val time = if (endMillis > startMillis) "$start – ${formatter.format(Date(endMillis))}" else start
        val body = listOf(time, location, description).filter(String::isNotBlank).joinToString(" · ")
        return IndexedSearchHit(SearchHit("calendar:$id:$startMillis", title, body, "calendar", path), 0L)
    }
}

/** Reconciles bounded, permission-gated Android provider snapshots into the local FTS index. */
internal object SearchProviderIndexer {
    fun catchUp(context: Context, nowMillis: Long = System.currentTimeMillis()) {
        val app = context.applicationContext
        indexSms(app, nowMillis)
        indexCalls(app, nowMillis)
        indexCalendar(app, nowMillis)
        indexContacts(app)
        LocalContextIndexer.catchUp(app, nowMillis)
    }

    private fun indexSms(context: Context, nowMillis: Long) {
        if (!granted(context, Manifest.permission.READ_SMS)) {
            SearchIndex.replaceSource(context, "sms", emptyList())
            return
        }
        val rows = runCatching {
            context.contentResolver.query(
                Telephony.Sms.CONTENT_URI,
                arrayOf(Telephony.Sms._ID, Telephony.Sms.ADDRESS, Telephony.Sms.BODY, Telephony.Sms.DATE, Telephony.Sms.TYPE),
                "${Telephony.Sms.DATE} >= ? AND ${Telephony.Sms.TYPE} != ?",
                arrayOf((nowMillis - SearchProviderRules.MESSAGE_LOOKBACK_MS).toString(), Telephony.Sms.MESSAGE_TYPE_DRAFT.toString()),
                "${Telephony.Sms.DATE} DESC"
            )?.use { cursor ->
                val id = cursor.getColumnIndexOrThrow(Telephony.Sms._ID)
                val address = cursor.getColumnIndexOrThrow(Telephony.Sms.ADDRESS)
                val body = cursor.getColumnIndexOrThrow(Telephony.Sms.BODY)
                val date = cursor.getColumnIndexOrThrow(Telephony.Sms.DATE)
                val type = cursor.getColumnIndexOrThrow(Telephony.Sms.TYPE)
                buildList {
                    while (cursor.moveToNext() && size < SearchProviderRules.MAX_ROWS_PER_PROVIDER) {
                        val messageType = cursor.getInt(type)
                        val direction = if (messageType == Telephony.Sms.MESSAGE_TYPE_SENT) "Sent" else "Received"
                        SearchProviderRules.sms(cursor.getLong(id), cursor.getString(address).orEmpty(), cursor.getString(body).orEmpty(), cursor.getLong(date), direction)
                            ?.let(::add)
                    }
                }
            }
        }.getOrNull() ?: return
        SearchIndex.replaceSource(context, "sms", rows)
    }

    private fun indexCalls(context: Context, nowMillis: Long) {
        if (!granted(context, Manifest.permission.READ_CALL_LOG)) {
            SearchIndex.replaceSource(context, "call_log", emptyList())
            return
        }
        val rows = runCatching {
            context.contentResolver.query(
                CallLog.Calls.CONTENT_URI,
                arrayOf(CallLog.Calls._ID, CallLog.Calls.CACHED_NAME, CallLog.Calls.NUMBER, CallLog.Calls.DATE, CallLog.Calls.DURATION, CallLog.Calls.TYPE),
                "${CallLog.Calls.DATE} >= ?",
                arrayOf((nowMillis - SearchProviderRules.MESSAGE_LOOKBACK_MS).toString()),
                "${CallLog.Calls.DATE} DESC"
            )?.use { cursor ->
                val id = cursor.getColumnIndexOrThrow(CallLog.Calls._ID)
                val name = cursor.getColumnIndexOrThrow(CallLog.Calls.CACHED_NAME)
                val number = cursor.getColumnIndexOrThrow(CallLog.Calls.NUMBER)
                val date = cursor.getColumnIndexOrThrow(CallLog.Calls.DATE)
                val duration = cursor.getColumnIndexOrThrow(CallLog.Calls.DURATION)
                val type = cursor.getColumnIndexOrThrow(CallLog.Calls.TYPE)
                buildList {
                    while (cursor.moveToNext() && size < SearchProviderRules.MAX_ROWS_PER_PROVIDER) {
                        val direction = when (cursor.getInt(type)) {
                            CallLog.Calls.INCOMING_TYPE -> "Incoming call"
                            CallLog.Calls.OUTGOING_TYPE -> "Outgoing call"
                            CallLog.Calls.MISSED_TYPE -> "Missed call"
                            CallLog.Calls.REJECTED_TYPE -> "Rejected call"
                            else -> "Call"
                        }
                        add(SearchProviderRules.call(cursor.getLong(id), cursor.getString(name).orEmpty(), cursor.getString(number).orEmpty(), cursor.getLong(date), cursor.getLong(duration), direction))
                    }
                }
            }
        }.getOrNull() ?: return
        SearchIndex.replaceSource(context, "call_log", rows)
    }

    private fun indexCalendar(context: Context, nowMillis: Long) {
        if (!granted(context, Manifest.permission.READ_CALENDAR)) {
            SearchIndex.replaceSource(context, "calendar", emptyList())
            return
        }
        val from = nowMillis
        val through = nowMillis + SearchProviderRules.CALENDAR_WINDOW_MS
        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().appendPath(from.toString()).appendPath(through.toString()).build()
        val scope = CalendarSources.scope(context)
        val rows = runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(CalendarContract.Instances.EVENT_ID, CalendarContract.Instances.TITLE, CalendarContract.Instances.BEGIN, CalendarContract.Instances.END, CalendarContract.Instances.EVENT_LOCATION, CalendarContract.Instances.DESCRIPTION, CalendarContract.Instances.CALENDAR_DISPLAY_NAME),
                scope.where, scope.args, "${CalendarContract.Instances.BEGIN} ASC"
            )?.use { cursor ->
                val id = cursor.getColumnIndexOrThrow(CalendarContract.Instances.EVENT_ID)
                val title = cursor.getColumnIndexOrThrow(CalendarContract.Instances.TITLE)
                val begin = cursor.getColumnIndexOrThrow(CalendarContract.Instances.BEGIN)
                val end = cursor.getColumnIndexOrThrow(CalendarContract.Instances.END)
                val location = cursor.getColumnIndex(CalendarContract.Instances.EVENT_LOCATION)
                val description = cursor.getColumnIndex(CalendarContract.Instances.DESCRIPTION)
                val calendar = cursor.getColumnIndex(CalendarContract.Instances.CALENDAR_DISPLAY_NAME)
                buildList {
                    while (cursor.moveToNext() && size < SearchProviderRules.MAX_ROWS_PER_PROVIDER) {
                        val eventId = cursor.getLong(id)
                        val startMillis = cursor.getLong(begin)
                        val contentUri = CalendarContract.Events.CONTENT_URI.buildUpon().appendPath(eventId.toString()).build().toString()
                        SearchProviderRules.calendar(
                            eventId, startMillis, cursor.getString(title).orEmpty(), cursor.getLong(end),
                            if (location >= 0) cursor.getString(location).orEmpty() else "",
                            if (description >= 0) cursor.getString(description).orEmpty() else "",
                            contentUri, nowMillis,
                            if (calendar >= 0) cursor.getString(calendar).orEmpty() else ""
                        )?.let(::add)
                    }
                }
            }
        }.getOrNull() ?: return
        SearchIndex.replaceSource(context, "calendar", rows)
    }

    private fun indexContacts(context: Context) {
        if (!granted(context, Manifest.permission.READ_CONTACTS)) {
            SearchIndex.replaceSource(context, "contacts", emptyList())
            return
        }
        val rows = runCatching {
            val names = LinkedHashMap<Long, Pair<String, String>>()
            context.contentResolver.query(
                ContactsContract.Contacts.CONTENT_URI,
                arrayOf(ContactsContract.Contacts._ID, ContactsContract.Contacts.DISPLAY_NAME, ContactsContract.Contacts.LOOKUP_KEY),
                null, null, "${ContactsContract.Contacts.DISPLAY_NAME} COLLATE NOCASE ASC"
            )?.use { cursor ->
                val id = cursor.getColumnIndexOrThrow(ContactsContract.Contacts._ID)
                val name = cursor.getColumnIndexOrThrow(ContactsContract.Contacts.DISPLAY_NAME)
                val lookup = cursor.getColumnIndexOrThrow(ContactsContract.Contacts.LOOKUP_KEY)
                while (cursor.moveToNext() && names.size < SearchProviderRules.MAX_ROWS_PER_PROVIDER) {
                    names[cursor.getLong(id)] = cursor.getString(name).orEmpty() to cursor.getString(lookup).orEmpty()
                }
            } ?: return
            val phones = HashMap<Long, MutableList<String>>()
            context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                arrayOf(ContactsContract.CommonDataKinds.Phone.CONTACT_ID, ContactsContract.CommonDataKinds.Phone.NUMBER),
                null, null, null
            )?.use { cursor ->
                val id = cursor.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Phone.CONTACT_ID)
                val number = cursor.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Phone.NUMBER)
                while (cursor.moveToNext()) phones.getOrPut(cursor.getLong(id)) { mutableListOf() }.add(cursor.getString(number).orEmpty())
            }
            names.map { (id, details) ->
                val lookupUri = ContactsContract.Contacts.getLookupUri(id, details.second)?.toString().orEmpty()
                SearchProviderRules.contact(id, details.first, phones[id].orEmpty(), lookupUri)
            }
        }.getOrNull() ?: return
        SearchIndex.replaceSource(context, "contacts", rows)
    }

    private fun granted(context: Context, permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
}
