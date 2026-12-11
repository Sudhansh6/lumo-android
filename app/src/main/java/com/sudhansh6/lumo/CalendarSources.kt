package com.sudhansh6.lumo

import android.content.ContentUris
import android.content.Context
import android.provider.CalendarContract
import java.security.MessageDigest

/** Android grants provider access; Settings → Sources separately chooses which accounts Lumo can read. */
internal object CalendarSources {
    internal data class Account(val key: String, val label: String, val calendarIds: Set<Long>)
    internal data class Scope(val where: String, val args: Array<String>)
    private const val MAX_IDS = 500

    fun key(type: String, name: String): String = MessageDigest.getInstance("SHA-256")
        .digest("$type\u0000$name".toByteArray()).joinToString("") { "%02x".format(it) }

    enum class Availability { PERMISSION_NEEDED, NO_SYNCED_CALENDARS, PROVIDER_UNAVAILABLE, READY }
    data class Discovery(val availability: Availability, val accounts: List<Account> = emptyList())

    fun accounts(context: Context): List<Account> = discover(context).accounts

    fun discover(context: Context): Discovery = discover(ContextStore.canReadCalendar(context)) { readAccounts(context) }

    internal fun discover(granted: Boolean, read: () -> List<Account>): Discovery {
        if (!granted) return Discovery(Availability.PERMISSION_NEEDED)
        val rows = runCatching { read() }.getOrElse { return Discovery(Availability.PROVIDER_UNAVAILABLE) }
        return if (rows.isEmpty()) Discovery(Availability.NO_SYNCED_CALENDARS)
            else Discovery(Availability.READY, rows)
    }

    private fun readAccounts(context: Context): List<Account> {
        val columns = arrayOf(CalendarContract.Calendars._ID, CalendarContract.Calendars.ACCOUNT_TYPE, CalendarContract.Calendars.ACCOUNT_NAME)
        val rows = mutableMapOf<String, Pair<String, MutableSet<Long>>>()
        val cursor = context.contentResolver.query(CalendarContract.Calendars.CONTENT_URI, columns, null, null, null)
            ?: error("Calendar provider returned no cursor")
        cursor.use {
            var count = 0
            while (count < MAX_IDS && it.moveToNext()) {
                count++
                val type = it.getString(1).orEmpty()
                val name = it.getString(2).orEmpty()
                val identity = key(type, name)
                rows.getOrPut(identity) { name.ifBlank { "On this phone" } to mutableSetOf() }.second.add(it.getLong(0))
            }
        }
        return rows.map { (identity, row) -> Account(identity, row.first, row.second.toSet()) }.sortedBy { it.label }
    }

    private fun prefs(context: Context) = context.getSharedPreferences("calendar_sources", Context.MODE_PRIVATE)
    @Synchronized fun selected(context: Context): Set<String> = prefs(context).getStringSet("accounts", emptySet()).orEmpty().toSet()

    @Synchronized fun setAllowed(context: Context, key: String, allowed: Boolean): Boolean {
        val current = selected(context)
        if (allowed && accounts(context).none { it.key == key }) return false
        val next = if (allowed) current + key else current - key
        if (next != current) launcherCueGate.calendarChanged()
        if (!prefs(context).edit().putStringSet("accounts", next).commit()) return false
        SearchIndex.replaceSource(context, "calendar", emptyList())
        LumoBus.publish("calendar.changed")
        return true
    }

    /** The same selection for projecting instances and for rechecking the exact event on tap. */
    fun eventScope(test: Boolean?, selected: () -> Scope): Scope {
        val name = CalendarContract.Calendars.CALENDAR_DISPLAY_NAME
        if (test == true) return Scope("$name = ? COLLATE NOCASE", arrayOf(TestData.CALENDAR))
        val scope = selected()
        return if (test == false) Scope("(${scope.where}) AND ($name IS NULL OR $name != ? COLLATE NOCASE)", scope.args + TestData.CALENDAR) else scope
    }

    /** IO at handoff: READ_CALENDAR alone is not a grant to this event's owning account. */
    fun allowsEvent(context: Context, eventId: Long, test: Boolean): Boolean {
        if (!ContextStore.canReadCalendar(context)) return false
        val scope = eventScope(test) { scope(context) }
        val uri = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, eventId)
        return context.contentResolver.query(uri, arrayOf(CalendarContract.Events._ID), scope.where, scope.args, null)?.use {
            it.moveToFirst() && it.getLong(0) == eventId
        } == true
    }

    fun indexedEventAllowed(id: String, allowed: Set<Long>): Boolean =
        id.startsWith("calendar:") && id.substringAfter(':').substringBefore(':').toLongOrNull() in allowed

    fun scope(context: Context) = scope(accounts(context), selected(context))

    fun scope(accounts: List<Account>, selected: Set<String>): Scope {
        val ids = accounts.asSequence().filter { it.key in selected }.flatMap { it.calendarIds.asSequence() }
            .distinct().sorted().take(MAX_IDS).toList()
        if (ids.isEmpty()) return Scope("1=0", emptyArray())
        return Scope("${CalendarContract.Events.CALENDAR_ID} IN (${ids.joinToString(",") { "?" }})", ids.map(Long::toString).toTypedArray())
    }
}
