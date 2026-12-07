package com.sudhansh6.lumo

import android.view.View
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SystemBarsTest {
    private fun file(path: String) = listOf(File(path), File("app/$path")).first { it.exists() }.readText()

    @Test fun restoresOnlyOnTheFocusedInteractiveShellWithoutAnIme() {
        assertTrue(SystemBarsPolicy.shouldHide(barsReturned = true, imeVisible = false, resumed = true, focused = true))
        assertFalse(SystemBarsPolicy.shouldHide(false, false, true, true))
        assertFalse(SystemBarsPolicy.shouldHide(true, true, true, true))
        assertFalse(SystemBarsPolicy.shouldHide(true, false, false, true))
        assertFalse("shade or permission dialog has focus", SystemBarsPolicy.shouldHide(true, false, true, false))
        assertTrue("once focus returns, restore", SystemBarsPolicy.shouldHide(true, false, true, true))
    }

    @Suppress("DEPRECATION")
    @Test fun transientRevealWithIntactRequestIsDifferentFromClearedFlagsOnAndroid10() {
        val sticky = View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        val status = View.SYSTEM_UI_FLAG_FULLSCREEN
        val nav = View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
        assertFalse(SystemBarsPolicy.requestLost(sticky or status or nav or View.SYSTEM_UI_FLAG_LAYOUT_STABLE))
        assertTrue("status returned", SystemBarsPolicy.requestLost(sticky or nav))
        assertTrue("navigation returned", SystemBarsPolicy.requestLost(sticky or status))
        assertTrue("immersive lost", SystemBarsPolicy.requestLost(status or nav))
    }

}
