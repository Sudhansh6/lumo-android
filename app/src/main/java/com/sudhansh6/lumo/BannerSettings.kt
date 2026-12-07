package com.sudhansh6.lumo

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect

/** Owns Android heads-up suppression while the user's Lumo banners switch is on. */
internal object LumoBanners {
    const val HEADS_UP = "heads_up_notifications_enabled"
    private const val PREFS = "lumo_banners"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_PREVIOUS = "native_heads_up_previous"

    /**
     * Re-applies the user's switch once at startup (process restart, update, reboot). Never on a live change:
     * if the user turns Android banners back on in Android Settings, Lumo does not fight them.
     */
    fun apply(context: Context) {
        if (isEnabled(context) && nativeHeadsUpOn(context)) write(context, 0, LogEvent.HEADS_UP_DISABLE_FAILED)
    }

    private fun write(context: Context, value: Int, failure: LogEvent): Boolean = try {
        Settings.Global.putInt(context.contentResolver, HEADS_UP, value).also { ok -> if (!ok) LumoLog.record(failure) }
    } catch (e: SecurityException) {
        LumoLog.record(failure, failure = e)
        false
    }

    enum class Missing { NOTIFICATION_ACCESS, OVERLAY, SECURE_SETTINGS }

    fun isEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_ENABLED, false)

    fun missing(context: Context): List<Missing> = buildList {
        if (!LumoNotificationListener.isConnected()) add(Missing.NOTIFICATION_ACCESS)
        if (!Settings.canDrawOverlays(context)) add(Missing.OVERLAY)
        if (context.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) != PackageManager.PERMISSION_GRANTED) add(Missing.SECURE_SETTINGS)
    }

    fun nativeHeadsUpOn(context: Context): Boolean = Settings.Global.getInt(context.contentResolver, HEADS_UP, 1) != 0

    /** Save once, before the first write. Do not overwrite the user's original setting on reconnect. */
    fun enable(context: Context): Boolean {
        if (missing(context).isNotEmpty()) return false
        val prefs = prefs(context)
        if (!prefs.contains(KEY_PREVIOUS)) {
            prefs.edit().putInt(KEY_PREVIOUS, Settings.Global.getInt(context.contentResolver, HEADS_UP, 1)).commit()
        }
        val ok = write(context, 0, LogEvent.HEADS_UP_DISABLE_FAILED)
        if (ok) prefs.edit().putBoolean(KEY_ENABLED, true).apply()
        return ok
    }

    fun disable(context: Context) {
        val prefs = prefs(context)
        // A failed restore keeps ownership, so the switch stays truthful and the saved value is not lost.
        if (!write(context, prefs.getInt(KEY_PREVIOUS, 1), LogEvent.HEADS_UP_RESTORE_FAILED)) return
        prefs.edit().putBoolean(KEY_ENABLED, false).remove(KEY_PREVIOUS).apply()
        BannerOverlay.hide()
    }

    fun overlaySettings(context: Context): Intent =
        Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun notificationAccessSettings(): Intent =
        Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}

@Composable
internal fun BannerSettingsSection() {
    val context = LocalContext.current
    var refresh by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { refresh++ }
    val enabled = remember(refresh) { LumoBanners.isEnabled(context) }
    val missing = remember(refresh) { LumoBanners.missing(context) }
    val nativeOn = remember(refresh) { LumoBanners.nativeHeadsUpOn(context) }
    val fingerprintOn = remember(refresh) { ShellAccessibilityService.fingerprintEnabled(context) }
    val samsungGestureOn = remember(refresh) { SamsungFingerprintGesture.on(context) }
    val shellConnected = remember(refresh) { ShellAccessibilityService.isConnected() }

    SettingsSection("Notifications") {
        SettingSwitch("Lumo banners", enabled) { on ->
            if (!on) LumoBanners.disable(context)
            else when {
                LumoBanners.Missing.OVERLAY in missing -> context.startActivity(LumoBanners.overlaySettings(context))
                LumoBanners.Missing.NOTIFICATION_ACCESS in missing -> context.startActivity(LumoBanners.notificationAccessSettings())
                else -> LumoBanners.enable(context)
            }
            refresh++
        }
        SettingsFootnote(when {
            enabled -> "Lumo chooses what pops up. Android heads-up banners are off. Calls and alarms keep their own screens."
            nativeOn -> "Android decides what pops up. Turn on to use Lumo banners instead."
            else -> "Android pop-ups are off. Turn on to use Lumo banners."
        })
        if (!enabled) missing.forEach { need ->
            SettingDivider()
            when (need) {
                LumoBanners.Missing.NOTIFICATION_ACCESS -> SettingActionRow("Notification access", "Allow", { context.startActivity(LumoBanners.notificationAccessSettings()) })
                LumoBanners.Missing.OVERLAY -> SettingActionRow("Display over other apps", "Allow", { context.startActivity(LumoBanners.overlaySettings(context)) })
                LumoBanners.Missing.SECURE_SETTINGS -> DeveloperCommand("Grant once from a computer", "adb shell pm grant ${context.packageName} android.permission.WRITE_SECURE_SETTINGS")
            }
        }
    }
    SettingsSection("Fingerprint") {
        SettingSwitch("Fingerprint notification panel", fingerprintOn && shellConnected) { on ->
            ShellAccessibilityService.setFingerprintEnabled(context, on)
            refresh++
        }
        SettingsFootnote("Swipe down on the rear sensor to open Lumo notifications from any app while unlocked. Calls keep their own screen.")
        if (!shellConnected) SettingsFootnote("Enable Lumo shell gestures in Android Accessibility first.")
        else if (fingerprintOn && samsungGestureOn) {
            SettingDivider()
            SettingActionRow("Samsung’s finger sensor gesture is on", "Turn off", { context.startActivity(SamsungFingerprintGesture.settings()) })
        }
    }
}

