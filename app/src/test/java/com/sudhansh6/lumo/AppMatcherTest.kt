package com.sudhansh6.lumo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Synthetic launcher apps; no installed-app or personal data. */
class AppMatcherTest {
    private fun app(label: String, pkg: String) = SearchHit("app:$pkg/.Main", label, pkg, "apps", "app:$pkg/.Main", 1f)
    private val apps = listOf(
        app("Google Maps", "com.google.android.apps.maps"),
        app("Play Store", "com.android.vending"),
        app("Spotify", "com.spotify.music"),
        app("YouTube Music", "com.google.android.apps.youtube.music"),
        app("YouTube", "com.google.android.youtube"),
        app("WhatsApp Business", "com.whatsapp.w4b"),
        app("Café Bar", "test.cafe.bar"),
        app("Messages", "com.samsung.android.messaging"),
        app("Lumo Phone", "com.sudhansh6.lumo"),
    )
    private val entries = AppMatcher.entries(apps)
    private fun top(q: String, launches: Map<String, LaunchStat> = emptyMap(), phone: Boolean = false) =
        AppMatcher.rank(entries, q, launches, now = 1_000_000L, phoneId = apps.last().id, phoneRequested = phone).map { it.title }

    @Test fun exactThenPrefix() {
        assertEquals("YouTube", top("youtube").first())
        assertEquals("Spotify", top("spo").first())
    }

    @Test fun wordPrefixesAndInitials() {
        assertEquals("Play Store", top("pl st").first())
        assertEquals("Google Maps", top("maps").first())
        assertEquals("Google Maps", top("gm").first())
        assertEquals("YouTube Music", top("ytm").first())
    }

    @Test fun oneTypoInALongWord() {
        assertEquals("Spotify", top("spotfy").first())
        assertEquals("Spotify", top("sptoify").first())
        assertFalse("Spotify" in top("spxxfy"))
    }

    @Test fun packageWordsAndAccents() {
        assertEquals("WhatsApp Business", top("w4b").first())
        assertEquals("Café Bar", top("cafe").first())
    }

    @Test fun launchHistoryBreaksTiesOnly() {
        val often = mapOf("com.google.android.apps.youtube.music/.Main" to LaunchStat(40, 1_000_000L))
        assertEquals(listOf("YouTube", "YouTube Music"), top("youtube").take(2)) // exact beats a frequent prefix
        assertEquals("YouTube Music", top("you", often).first())
    }

    @Test fun phoneByIntentWord() {
        assertEquals("Lumo Phone", top("call", phone = true).first())
    }

    @Test fun emptyAndNoMatch() {
        assertTrue(top("  ").isEmpty())
        assertTrue(top("zzzz").isEmpty())
    }

    @Test fun everydayWordsFindTaxiAppsAndOneMissingLetterFindsUber() {
        fun known(label: String, words: List<String>) = AppMatcher.Entry(app("[Test] $label", "test.$label"), words)
        val known = listOf(
            known("Uber", listOf("ride", "taxi", "cab", "car", "food", "delivery")),
            known("Ola", listOf("cab", "taxi", "ride", "car", "driver", "travel")),
            known("Lyft", listOf("taxi", "cab", "ride", "driver", "car", "travel")),
            known("Lantern", listOf("notes", "writing", "journal", "lists", "text", "ideas")))
        for (query in listOf("cab", "taxi", "ta"))
            assertEquals(setOf("[Test] Uber", "[Test] Ola", "[Test] Lyft"), AppMatcher.rank(known, query).map { it.title }.toSet())
        assertEquals("[Test] Uber", AppMatcher.rank(known, "ubr").first().title)
    }
}
