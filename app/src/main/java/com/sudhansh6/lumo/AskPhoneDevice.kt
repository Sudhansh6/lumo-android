package com.sudhansh6.lumo

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.SystemClock
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.CommonDataKinds.StructuredName
import android.provider.ContactsContract.Data
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Ask reads only local Contacts name/phone rows. No directory search, Search cache, permission prompt or logging. */
internal class LocalAskPhone(private val app: Context) : AskPhoneDevice {
    override fun deviceBlock() = when {
        app.phoneLocked() -> AskPhoneBlock.LOCKED
        app.getSystemService(android.os.PowerManager::class.java)?.isInteractive != true -> AskPhoneBlock.SCREEN_OFF
        TestData.shown(app) -> AskPhoneBlock.TEST_DATA
        else -> null
    }
    override fun elapsed() = SystemClock.elapsedRealtime()
    override fun contactsBlock() = deviceBlock() ?: when {
        ActionPolicy.decide(ActionPolicy.READ_CONTEXT) != ActionDisposition.AUTO -> AskPhoneBlock.READ_POLICY
        ContextCompat.checkSelfPermission(app, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED -> AskPhoneBlock.CONTACTS_PERMISSION
        else -> null
    }
    override suspend fun matches(name: String): List<AskPhoneContact>? = withContext(Dispatchers.IO) {
        if (contactsBlock() != null) return@withContext null
        // A first name need not be the first word on the display label (e.g. a title or a family-name-first label).
        val given = mutableSetOf<Long>()
        if (' ' !in name) {
            app.contentResolver.query(Data.CONTENT_URI, arrayOf(Data.CONTACT_ID),
                "${Data.MIMETYPE} = ? AND ${StructuredName.GIVEN_NAME} LIKE ?", arrayOf(StructuredName.CONTENT_ITEM_TYPE, name), null)?.use { c ->
                while (c.moveToNext()) { given += c.getLong(0); if (given.size > MAX_ROWS) return@withContext null }
            } ?: return@withContext null
        }
        if (contactsBlock() != null) return@withContext null
        // Both comparisons use bound values; the accepted name grammar contains no LIKE wildcards.
        val projection = arrayOf(Phone._ID, Phone.CONTACT_ID, Phone.LOOKUP_KEY, Phone.DISPLAY_NAME_PRIMARY, Phone.NUMBER)
        val display = Phone.DISPLAY_NAME_PRIMARY
        val selection = "$display LIKE ? OR $display LIKE ?" + if (given.isEmpty()) "" else
            " OR ${Phone.CONTACT_ID} IN (${given.joinToString(",") { "?" }})"
        val args = listOf(name, "$name %") + given.map { it.toString() }
        app.contentResolver.query(Phone.CONTENT_URI, projection, selection, args.toTypedArray(), "${Phone._ID} ASC")?.use { c ->
            val rows = mutableListOf<AskPhoneContact>()
            while (c.moveToNext()) {
                val label = c.getString(3) ?: return@use null
                if (c.getLong(1) !in given && !displayMatches(name, label)) continue
                if (rows.size == MAX_ROWS || label.length > 100 || label.any { it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt() }) return@use null
                val key = c.getString(2)?.takeIf { it.isNotBlank() } ?: return@use null
                val number = c.getString(4)?.let(AskPhoneParser::number) ?: return@use null
                rows += AskPhoneContact(c.getLong(0), c.getLong(1), key, label, number)
            }
            // An unreachable contact must not silently turn an ambiguous first name into a unique match.
            rows.takeIf { contactsBlock() == null && (rows.isEmpty() || rows.map { it.contact }.containsAll(given)) }
        }
    }
    companion object {
        private const val MAX_ROWS = 20
        internal fun displayMatches(query: String, label: String) = label.equals(query, true) || label.substringBefore(' ').equals(query, true)
    }
    override fun open() = LumoPhoneEntry.open(app)
    override fun call(number: String) = LumoPhoneEntry.confirmCall(app, number)
}
