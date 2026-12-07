package com.sudhansh6.lumo

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo.FLAG_REQUEST_FINGERPRINT_GESTURES
import android.accessibilityservice.FingerprintGestureController
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.telecom.TelecomManager
import android.view.accessibility.AccessibilityEvent
import java.lang.ref.WeakReference

/** Foreground metadata and the user's optional, system-wide fingerprint notification-panel action. */
class ShellAccessibilityService : AccessibilityService() {
    private var controller: FingerprintGestureController? = null
    private var observing = false
    private val callback = object : FingerprintGestureController.FingerprintGestureCallback() {
        override fun onGestureDetectionAvailabilityChanged(available: Boolean) {
            LumoLog.record(LogEvent.FINGERPRINT_AVAILABLE, flag = available)
            updateCapture()
        }
        override fun onGestureDetected(gesture: Int) {
            LumoLog.record(LogEvent.FINGERPRINT_GESTURE, code = gesture, flag = controller?.isGestureDetectionAvailable)
            if (active?.get() !== this@ShellAccessibilityService || !ShellGesturePolicy.isDown(gesture) || !fingerprintEnabled(this@ShellAccessibilityService)) return
            val inCall = try { getSystemService(TelecomManager::class.java)?.isInCall } catch (_: SecurityException) { null }
            if (!ShellGesturePolicy.mayOpen(
                    getSystemService(PowerManager::class.java)?.isInteractive,
                    getSystemService(KeyguardManager::class.java)?.isKeyguardLocked,
                    inCall, getSystemService(AudioManager::class.java)?.mode)) return
            // Accessibility services may start an activity from the background on Android 10. The shade
            // request has the same owner as banner expansion; never collapse or impersonate SystemUI.
            startActivity(MainActivity.notificationsIntent(this@ShellAccessibilityService))
        }
    }
    private val screen = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = updateCapture()
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        active = WeakReference(this)
        controller = fingerprintGestureController.also {
            it.registerFingerprintGestureCallback(callback, Handler(Looper.getMainLooper()))
        }
        if (!observing) {
            registerReceiver(screen, IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_SCREEN_OFF); addAction(Intent.ACTION_USER_PRESENT)
            })
            observing = true
        }
        updateCapture()
    }

    private fun updateCapture() {
        val info = serviceInfo ?: return
        val request = controller != null && ShellGesturePolicy.capture(fingerprintEnabled(this),
            getSystemService(PowerManager::class.java)?.isInteractive,
            getSystemService(KeyguardManager::class.java)?.isKeyguardLocked)
        val flags = if (request) info.flags or FLAG_REQUEST_FINGERPRINT_GESTURES else info.flags and FLAG_REQUEST_FINGERPRINT_GESTURES.inv()
        if (flags != info.flags) {
            info.flags = flags
            serviceInfo = info
        }
        LumoLog.record(LogEvent.FINGERPRINT_CAPTURE, flag = request, code = if (controller?.isGestureDetectionAvailable == true) 1 else 0)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString()?.take(128) ?: return
        val screen = event.className?.toString()?.substringAfterLast('.')?.take(128).orEmpty()
        LumoBus.publish("screen.changed", "package" to pkg, "title" to screen)
    }

    override fun onInterrupt() = Unit

    private fun disconnect() {
        if (active?.get() === this) active = null
        controller?.unregisterFingerprintGestureCallback(callback)
        controller = null
        if (observing) {
            unregisterReceiver(screen)
            observing = false
        }
    }

    override fun onUnbind(intent: Intent?): Boolean {
        disconnect()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        disconnect()
        super.onDestroy()
    }

    companion object {
        private const val PREFS = "lumo_fingerprint"
        private const val ENABLED = "enabled"
        @Volatile private var active: WeakReference<ShellAccessibilityService>? = null
        private fun prefs(context: Context) = context.createDeviceProtectedStorageContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        internal fun isConnected() = active?.get() != null
        internal fun fingerprintEnabled(context: Context) = prefs(context).getBoolean(ENABLED, false)

        internal fun setFingerprintEnabled(context: Context, on: Boolean): Boolean {
            if (on && !isConnected()) return false
            prefs(context).edit().putBoolean(ENABLED, on).apply()
            active?.get()?.updateCapture()
            return true
        }

        fun performGlobalAction(action: Int): Boolean = active?.get()?.performGlobalAction(action) ?: false
    }
}

internal object ShellGesturePolicy {
    fun isDown(gesture: Int): Boolean = gesture == FingerprintGestureController.FINGERPRINT_GESTURE_SWIPE_DOWN
    fun capture(enabled: Boolean, interactive: Boolean?, locked: Boolean?): Boolean = enabled && interactive == true && locked == false
    fun mayOpen(interactive: Boolean?, locked: Boolean?, inCall: Boolean?, audioMode: Int?): Boolean =
        interactive == true && locked == false && inCall == false && audioMode == AudioManager.MODE_NORMAL
}
