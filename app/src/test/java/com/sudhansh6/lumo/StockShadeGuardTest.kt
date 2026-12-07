package com.sudhansh6.lumo

import android.accessibilityservice.FingerprintGestureController as Fingerprint
import android.media.AudioManager
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The optional fingerprint action opens Lumo's panel without intercepting SystemUI windows. */
class StockShadeGuardTest {
    @Test fun onlyDownOpensNotificationCenter() {
        assertTrue(ShellGesturePolicy.isDown(Fingerprint.FINGERPRINT_GESTURE_SWIPE_DOWN))
        for (other in listOf(Fingerprint.FINGERPRINT_GESTURE_SWIPE_UP, Fingerprint.FINGERPRINT_GESTURE_SWIPE_LEFT,
                Fingerprint.FINGERPRINT_GESTURE_SWIPE_RIGHT, 0)) assertFalse(ShellGesturePolicy.isDown(other))
    }

    @Test fun captureBelongsToTheUserSwitchAndUnlockNotTheForegroundApp() {
        assertTrue(ShellGesturePolicy.capture(enabled = true, interactive = true, locked = false))
        assertFalse("switch off", ShellGesturePolicy.capture(false, true, false))
        assertFalse("locked or unknown", ShellGesturePolicy.capture(true, true, null))
    }

    @Test fun failsClosedForLockCallAndUnknownDeviceState() {
        for (interactive in listOf(true, false, null)) for (locked in listOf(true, false, null)) for (inCall in listOf(true, false, null)) {
            val actual = ShellGesturePolicy.mayOpen(interactive, locked, inCall, AudioManager.MODE_NORMAL)
            if (interactive == true && locked == false && inCall == false) assertTrue(actual) else assertFalse(actual)
        }
        for (mode in listOf(null, AudioManager.MODE_RINGTONE, AudioManager.MODE_IN_CALL, AudioManager.MODE_IN_COMMUNICATION)) {
            assertFalse("including VoIP outside Telecom", ShellGesturePolicy.mayOpen(true, false, false, mode))
        }
    }

    @Test fun splitPullsAndRepeatedRequestsUseTheSameInAppShade() {
        val notifications = ShellIntent.Open(ShellEntry.Shade(ShadeSurface.NOTIFICATIONS))
        assertEquals(ShadeSurface.NOTIFICATIONS, shadeFor(0.2f))
        assertEquals(ShadeSurface.CONTROLS, shadeFor(0.8f))
        val control = ShellNav().reduce(ShellIntent.Open(ShellEntry.Shade(ShadeSurface.CONTROLS)))
        val inbox = control.reduce(notifications)
        assertEquals(ShadeSurface.NOTIFICATIONS, inbox.shade)
        assertEquals(inbox, inbox.reduce(notifications))
        assertEquals(ShellNav(), inbox.reduce(ShellIntent.Back))
    }

    private fun source(path: String) = listOf(File("src/main/$path"), File("app/src/main/$path")).first { it.exists() }.readText()

}
