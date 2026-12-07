package com.sudhansh6.lumo

import org.junit.Assert.assertEquals
import org.junit.Test

/** DES-4 audit of F's Lumo Control and lock surfaces: grid, clipping, glyphs, one mark, one grabber. */
class ControlDesignTest {

    @Test
    fun appShortcutsShowTheAppsOwnName() {
        val spotify = UiTile("s", UiTileKind.APP_SHORTCUT, packageName = "com.spotify.music")
        assertEquals("Spotify", utilityLabel(spotify, appLabel = "Spotify"))
        assertEquals("Music", utilityLabel(spotify)) // uninstalled: the package fallback
        assertEquals("Music", utilityLabel(spotify, appLabel = " "))
    }
}
