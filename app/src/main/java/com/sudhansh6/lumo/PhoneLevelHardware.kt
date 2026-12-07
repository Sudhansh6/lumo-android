package com.sudhansh6.lumo

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.media.AudioManager
import android.net.Uri
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.WindowManager
import androidx.lifecycle.Lifecycle

/** Foreground-only Android 10 adapter. A service, application context or background job has no authority. */
internal class PhoneLevelHardware(private val context: Context) : LevelHardware {
    private tailrec fun Context.home(): MainActivity? = when (this) {
        is MainActivity -> this
        is ContextWrapper -> baseContext?.home()
        else -> null
    }
    private fun foreground(): MainActivity? = if (Looper.myLooper() != Looper.getMainLooper()) null else context.home()?.takeIf {
        !it.isFinishing && !it.isDestroyed && it.hasWindowFocus() && it.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
            it.getSystemService(PowerManager::class.java)?.isInteractive == true && FocusRuntime.unlocked(it)
    }
    override fun read(kind: PhoneLevel): LevelStatus {
        val home = foreground() ?: return LevelStatus.Blocked("Use this control on your unlocked Home outside Test data mode.")
        if (kind == PhoneLevel.LIGHT) {
            val resolver = home.contentResolver
            when (Settings.System.getInt(resolver, Settings.System.SCREEN_BRIGHTNESS_MODE)) {
                Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC -> return LevelStatus.Blocked("Adaptive brightness is on. Adjust it in Display settings.", LevelSettings.DISPLAY)
                Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL -> Unit
                else -> return LevelStatus.Blocked("Couldn’t verify the brightness mode. Check Display settings.", LevelSettings.DISPLAY)
            }
            if (home.window.attributes.screenBrightness != WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE)
                return LevelStatus.Blocked("This window overrides screen brightness. Check Display settings.", LevelSettings.DISPLAY)
            return LevelStatus.Known(NativeLevel(Settings.System.getInt(resolver, Settings.System.SCREEN_BRIGHTNESS), 0, 255), Settings.System.canWrite(home))
        }
        val audio = home.getSystemService(AudioManager::class.java)
        if (audio.isVolumeFixed || audio.isStreamMute(AudioManager.STREAM_MUSIC) && audio.getStreamVolume(AudioManager.STREAM_MUSIC) > 0)
            return LevelStatus.Blocked("Android controls this audio output. Check Sound settings.", LevelSettings.SOUND)
        return LevelStatus.Known(NativeLevel(audio.getStreamVolume(AudioManager.STREAM_MUSIC), audio.getStreamMinVolume(AudioManager.STREAM_MUSIC),
            audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)), writable = true)
    }
    override fun write(review: LevelReview): Boolean {
        val (kind, before, raw) = review
        val home = foreground() ?: return false
        val live = read(kind) as? LevelStatus.Known ?: return false
        if (!live.writable || live.value != before || !review.valid) return false
        if (kind == PhoneLevel.LIGHT) return Settings.System.putInt(home.contentResolver, Settings.System.SCREEN_BRIGHTNESS, raw)
        home.getSystemService(AudioManager::class.java).setStreamVolume(AudioManager.STREAM_MUSIC, raw, 0)
        return true // The executor still has to read back the native stream step.
    }
    override fun open(settings: LevelSettings): Boolean {
        val home = foreground() ?: return false
        val intent = when (settings) {
            LevelSettings.ACCESS -> Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.fromParts("package", home.packageName, null))
            LevelSettings.DISPLAY -> Intent(Settings.ACTION_DISPLAY_SETTINGS)
            LevelSettings.SOUND -> Intent(Settings.ACTION_SOUND_SETTINGS)
        }
        home.startActivity(intent)
        return true // No grant, retry or deferred write on return.
    }
}
