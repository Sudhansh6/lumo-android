package com.sudhansh6.lumo

import com.sudhansh6.lumo.Airports.Airport

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.ContactsContract
import androidx.core.content.ContextCompat

/** Boundary reads only; snapshots live in the focused input, never on disk or in a provider prompt. */
internal object PhoneEntities {
    fun airports(context: Context): List<Airport> = Airports.all(context)

    fun read(context: Context): Entities {
        val names = mutableListOf<Entities.Name>()
        if (FocusRuntime.unlocked(context) && !TestData.shown(context) && ActionPolicy.decide(ActionPolicy.READ_CONTEXT) == ActionDisposition.AUTO) {
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED) {
                try {
                    context.contentResolver.query(ContactsContract.Contacts.CONTENT_URI,
                        arrayOf(ContactsContract.Contacts._ID, ContactsContract.Contacts.LOOKUP_KEY, ContactsContract.Contacts.DISPLAY_NAME_PRIMARY),
                        null, null, null)?.use { cursor ->
                        while (cursor.moveToNext()) {
                            val name = cursor.getString(2).orEmpty()
                            if (name.isNotBlank()) names += Entities.Name(EntityType.PERSON,
                                ContactsContract.Contacts.getLookupUri(cursor.getLong(0), cursor.getString(1)).toString(), name)
                        }
                    }
                } catch (error: RuntimeException) { LumoLog.record(LogEvent.ASK_FAILED, failure = error) }
            }
            try {
                SearchIndex.focusRecent(context, setOf("place"), 100).forEach { place ->
                    names += Entities.Name(EntityType.PLACE, place.title, place.title)
                }
            } catch (error: RuntimeException) { LumoLog.record(LogEvent.ASK_FAILED, failure = error) }
        }
        try {
            val apps = SearchRepository.installedApps(context)
            AppMeaning.entries(context, apps).forEach { app ->
                names += Entities.Name(EntityType.APP, app.hit.body, app.hit.title, (listOf(app.hit.title) + app.vocabulary).distinct())
            }
        } catch (error: RuntimeException) { LumoLog.record(LogEvent.ASK_FAILED, failure = error) }
        return Entities(airports(context), names.distinct())
    }
}
