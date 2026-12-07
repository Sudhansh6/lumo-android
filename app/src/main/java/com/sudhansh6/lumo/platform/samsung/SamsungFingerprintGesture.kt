package com.sudhansh6.lumo

import android.content.Context
import android.content.Intent
import android.provider.Settings

/**
 * Samsung's own finger-sensor swipe gesture (One UI, Settings.System). Apps can read it but not write it, so Lumo only
 * asks the user to turn it off; it would otherwise take the swipe before Lumo's fingerprint gesture sees it.
 * Kept in the com.sudhansh6.lumo package so no manifest component names change.
 */
internal object SamsungFingerprintGesture {
    private const val SETTING = "fingerprint_gesture_quick"
    fun on(context: Context) = Settings.System.getString(context.contentResolver, SETTING) == "1"
    fun settings() = Intent("com.samsung.settings.FINGER_GESTURE_SETTING")
}
