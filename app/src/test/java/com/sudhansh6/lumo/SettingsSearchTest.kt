package com.sudhansh6.lumo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** SET-2: Lumo Settings is a Search result, by name or by what it holds, ahead of Android's settings pages. */
class SettingsSearchTest {
    private fun titles(q: String) = SearchRepository.settings(q).map { it.title }

    @Test
    fun lumoSettingsIsFoundByNameAndByWhatItHolds() {
        assertEquals("Lumo settings", titles("settings").first())
        listOf("lumo", "Lumo settings", "api key", "token usage", "embeddings", "banners").forEach { q ->
            assertTrue("$q finds Lumo settings", "Lumo settings" in titles(q))
        }
        assertEquals("settings:${SearchRepository.LUMO_SETTINGS}", SearchRepository.settings("lumo").first().path)
    }

    @Test
    fun androidSettingsStillMatch() {
        assertEquals(listOf("Wi-Fi"), titles("wifi"))
        assertTrue("Lumo settings" !in titles("bluetooth"))
    }
}
