package com.sudhansh6.lumo

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CallLog
import android.provider.ContactsContract
import androidx.core.content.ContextCompat

/** One callable number: a contact's, or a recent call's (with when and how it went). */
internal data class DialEntry(val name: String, val number: String, val lastCall: Long? = null, val missed: Boolean = false)

/** The dialer's people: every contact number, and the latest calls, one row per number. */
internal data class DialBook(val contacts: List<DialEntry> = emptyList(), val recents: List<DialEntry> = emptyList())

/** As-you-type matches for Lumo's keypad: digits match a number or a name's keypad letters; nothing typed shows recents. */
internal object DialerSuggest {
    private val letters = mapOf("abc" to '2', "def" to '3', "ghi" to '4', "jkl" to '5', "mno" to '6', "pqrs" to '7', "tuv" to '8', "wxyz" to '9')
        .flatMap { (chars, digit) -> chars.map { it to digit } }.toMap()

    /** The same number written two ways (+1 650…, (650) …) is one row. */
    fun key(number: String): String = number.filter(Char::isDigit).takeLast(10).ifEmpty { number }

    private fun keypad(word: String) = word.lowercase().map { letters[it] ?: it }.joinToString("")

    fun matches(query: String, entry: DialEntry): Boolean {
        val typed = query.trim()
        if (typed.any(Char::isLetter)) return entry.name.contains(typed, ignoreCase = true)
        val digits = typed.filter(Char::isDigit)
        if (digits.isEmpty()) return false
        if (entry.number.filter(Char::isDigit).contains(digits)) return true
        val words = entry.name.split(Regex("[^\\p{L}\\p{N}]+")).filter(String::isNotBlank)
        return words.any { keypad(it).startsWith(digits) } || keypad(words.joinToString("")).startsWith(digits)
    }

    /** Recent calls rank above other contacts; each number appears once. */
    fun suggest(query: String, book: DialBook, limit: Int = 4): List<DialEntry> {
        val names = book.contacts.associate { key(it.number) to it.name }
        val recents = book.recents.map { if (it.name.isBlank()) it.copy(name = names[key(it.number)].orEmpty()) else it }
        if (query.isBlank()) return recents.take(limit)
        return (recents + book.contacts).distinctBy { key(it.number) }.filter { matches(query, it) }.take(limit)
    }

    /** Reads only what Android already granted Lumo; either half is empty without its permission. */
    fun load(context: Context): DialBook {
        fun granted(permission: String) = ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
        val contacts = if (!granted(Manifest.permission.READ_CONTACTS)) emptyList() else runCatching {
            val phone = ContactsContract.CommonDataKinds.Phone.CONTENT_URI
            val columns = arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER)
            context.contentResolver.query(phone, columns, null, null, "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} COLLATE LOCALIZED ASC")?.use { c ->
                buildList { while (c.moveToNext()) c.getString(1)?.takeIf(String::isNotBlank)?.let { add(DialEntry(c.getString(0).orEmpty(), it)) } }
            }.orEmpty().distinctBy { key(it.number) }
        }.getOrDefault(emptyList())
        val names = contacts.associate { key(it.number) to it.name }
        val recents = if (!granted(Manifest.permission.READ_CALL_LOG)) emptyList() else runCatching {
            val columns = arrayOf(CallLog.Calls.NUMBER, CallLog.Calls.CACHED_NAME, CallLog.Calls.DATE, CallLog.Calls.TYPE)
            context.contentResolver.query(CallLog.Calls.CONTENT_URI, columns, null, null, "${CallLog.Calls.DATE} DESC")?.use { c ->
                buildList {
                    while (c.moveToNext() && size < 200) c.getString(0)?.takeIf(String::isNotBlank)?.let { number ->
                        val name = c.getString(1)?.takeIf(String::isNotBlank) ?: names[key(number)].orEmpty()
                        add(DialEntry(name, number, c.getLong(2), c.getInt(3) == CallLog.Calls.MISSED_TYPE))
                    }
                }
            }.orEmpty().distinctBy { key(it.number) }.take(20)
        }.getOrDefault(emptyList())
        return DialBook(contacts, recents)
    }
}
