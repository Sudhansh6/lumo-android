package com.sudhansh6.lumo

import android.Manifest
import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.net.wifi.WifiManager
import android.telephony.TelephonyManager
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.provider.AlarmClock
import android.provider.Settings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

sealed interface InterfaceTileOutcome {
    data object Done : InterfaceTileOutcome
    data object Unavailable : InterfaceTileOutcome
    data object NeedsCameraPermission : InterfaceTileOutcome
    data class NeedsSettingsAccess(val access: InterfaceSettingsAccess) : InterfaceTileOutcome
    data class Navigate(val destination: UiDestination) : InterfaceTileOutcome
}

enum class InterfaceSettingsAccess { DISPLAY, NOTIFICATION_POLICY }
enum class InterfaceConnectivityControl { AIRPLANE, WIFI, BLUETOOTH, MOBILE_DATA }

/** Executes a user gesture with the host activity context. Applying UiConfig must never call these operations. */
class InterfaceTileActions(private val context: Context) {
    // Kept as expressions so constructing this in the renderer does not query system services.
    private val audio get() = context.getSystemService(AudioManager::class.java)
    private val notifications get() = context.getSystemService(NotificationManager::class.java)
    private val cameras get() = context.getSystemService(CameraManager::class.java)
    private val resolver get() = context.contentResolver

    suspend fun activate(tile: UiTile, torchOn: Boolean? = null): InterfaceTileOutcome {
        // Reuse the config validator before a target can reach an Android intent.
        val valid = try { UiConfigValidator.normalizeTile(tile) }
        catch (_: IllegalArgumentException) { return InterfaceTileOutcome.Unavailable }
        return platform(InterfaceTileOutcome.Unavailable) {
            when (valid.kind) {
                UiTileKind.WIFI -> launchConnectivity(InterfaceConnectivityControl.WIFI)
                // Android 10 has no hotspot panel; this is Settings' exported tethering activity.
                UiTileKind.HOTSPOT -> launch(Intent(Intent.ACTION_MAIN).setClassName("com.android.settings", "com.android.settings.Settings\$TetherSettingsActivity"))
                UiTileKind.MOBILE_DATA -> launchConnectivity(InterfaceConnectivityControl.MOBILE_DATA)
                UiTileKind.AIRPLANE -> launchConnectivity(InterfaceConnectivityControl.AIRPLANE)
                UiTileKind.BLUETOOTH -> launchConnectivity(InterfaceConnectivityControl.BLUETOOTH)
                UiTileKind.FLASHLIGHT -> toggleTorch(torchOn)
                UiTileKind.DND -> toggleDnd()
                UiTileKind.SILENT -> toggleSilent()
                UiTileKind.ROTATION_LOCK -> writeDisplay {
                    Settings.System.putInt(resolver, Settings.System.ACCELEROMETER_ROTATION, if (rotationLocked()) 1 else 0)
                }
                UiTileKind.TIMER -> launch(Intent(AlarmClock.ACTION_SET_TIMER)
                    .putExtra(AlarmClock.EXTRA_LENGTH, requireNotNull(valid.seconds))
                    .putExtra(AlarmClock.EXTRA_SKIP_UI, false))
                UiTileKind.CAMERA -> openDestination(UiDestination.CAMERA)
                UiTileKind.VOICE_NOTE -> openDestination(UiDestination.VOICE_NOTE)
                UiTileKind.VIDEO_NOTE -> openDestination(UiDestination.VIDEO_NOTE)
                UiTileKind.APP_SHORTCUT -> launch(context.packageManager.getLaunchIntentForPackage(requireNotNull(valid.packageName)))
                UiTileKind.WEB_SHORTCUT -> launch(Intent(Intent.ACTION_VIEW, Uri.parse(requireNotNull(valid.url))).setPackage("com.android.chrome"))
                UiTileKind.LUMO_ACTION -> openDestination(requireNotNull(valid.actionId))
                UiTileKind.CONNECTIVITY, UiTileKind.BRIGHTNESS, UiTileKind.VOLUME, UiTileKind.BATTERY -> InterfaceTileOutcome.Unavailable
            }
        }
    }

    suspend fun openShortcut(shortcut: UiPinnedShortcut): InterfaceTileOutcome = activate(UiTile(
        id = shortcut.id,
        kind = when {
            shortcut.packageName != null -> UiTileKind.APP_SHORTCUT
            shortcut.url != null -> UiTileKind.WEB_SHORTCUT
            else -> UiTileKind.LUMO_ACTION
        },
        packageName = shortcut.packageName,
        url = shortcut.url,
        actionId = shortcut.actionId
    ))

    suspend fun openConnectivity(control: InterfaceConnectivityControl): InterfaceTileOutcome =
        platform(InterfaceTileOutcome.Unavailable) { launchConnectivity(control) }

    suspend fun requestSettingsAccess(access: InterfaceSettingsAccess): InterfaceTileOutcome = platform(InterfaceTileOutcome.Unavailable) {
        when (access) {
            InterfaceSettingsAccess.DISPLAY -> launch(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.fromParts("package", context.packageName, null)))
            InterfaceSettingsAccess.NOTIFICATION_POLICY -> launch(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
        }
    }

    /** Lumo Control's Silent switch uses vibration, not Android total silence. */
    fun setLumoSilent(on: Boolean): Boolean {
        val manager = audio ?: return false
        val target = if (on) AudioManager.RINGER_MODE_VIBRATE else AudioManager.RINGER_MODE_NORMAL
        return runCatching { manager.ringerMode = target; manager.ringerMode == target }.getOrDefault(false)
    }

    /** Null means unknown or unavailable. Flashlight state comes from [torchState]. */
    suspend fun isOn(kind: UiTileKind): Boolean? = platform(null) {
        when (kind) {
            UiTileKind.SILENT -> audio?.let { it.ringerMode == AudioManager.RINGER_MODE_SILENT }
            UiTileKind.DND -> dndOn()
            UiTileKind.ROTATION_LOCK -> rotationLocked()
            UiTileKind.HOTSPOT -> {
                // Hidden Android 10 API (ACCESS_WIFI_STATE); 11 = disabled, 13 = enabled, else changing.
                when (WifiManager::class.java.getMethod("getWifiApState").invoke(context.getSystemService(WifiManager::class.java)) as Int) {
                    11 -> false
                    13 -> true
                    else -> null
                }
            }
            UiTileKind.MOBILE_DATA -> try {
                context.getSystemService(TelephonyManager::class.java)?.isDataEnabled
            } catch (_: SecurityException) {
                null // A fresh install can show this tile before phone-state access is granted.
            }
            UiTileKind.AIRPLANE -> Settings.Global.getInt(resolver, Settings.Global.AIRPLANE_MODE_ON, 0) == 1
            else -> null
        }
    }

    /** Collect while the panel is shown. Pass the last non-null value to [activate]. */
    fun torchState(): Flow<Boolean?> = callbackFlow<Boolean?> {
        val manager = cameras
        val cameraId = manager?.let(::flashCameraId)
        if (manager == null || cameraId == null) {
            trySend(null)
            close()
            return@callbackFlow
        }
        val callback = object : CameraManager.TorchCallback() {
            override fun onTorchModeChanged(id: String, enabled: Boolean) {
                if (id == cameraId) trySend(enabled)
            }
            override fun onTorchModeUnavailable(id: String) {
                if (id == cameraId) trySend(null)
            }
        }
        manager.registerTorchCallback(callback, Handler(Looper.getMainLooper()))
        awaitClose { manager.unregisterTorchCallback(callback) }
    }.catch { LumoLog.record(LogEvent.TILE_TORCH_UNAVAILABLE); emit(null) }
        .distinctUntilChanged().flowOn(Dispatchers.IO)

    suspend fun batteryPercent(): Int? = platform(null) {
        val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return@platform null
        val level = battery.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = battery.getIntExtra(BatteryManager.EXTRA_SCALE, 0)
        if (level < 0 || scale <= 0) null else (level * 100f / scale).roundToInt().coerceIn(0, 100)
    }

    private fun toggleTorch(on: Boolean?): InterfaceTileOutcome {
        if (context.checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            return InterfaceTileOutcome.NeedsCameraPermission
        }
        val manager = cameras ?: return InterfaceTileOutcome.Unavailable
        val id = flashCameraId(manager) ?: return InterfaceTileOutcome.Unavailable
        if (on == null) return InterfaceTileOutcome.Unavailable
        manager.setTorchMode(id, !on)
        return InterfaceTileOutcome.Done
    }

    private fun flashCameraId(manager: CameraManager): String? = manager.cameraIdList.firstOrNull { id ->
        manager.getCameraCharacteristics(id).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
    }

    private fun dndOn(manager: NotificationManager? = notifications): Boolean? = when (manager?.currentInterruptionFilter) {
        NotificationManager.INTERRUPTION_FILTER_ALL -> false
        NotificationManager.INTERRUPTION_FILTER_PRIORITY, NotificationManager.INTERRUPTION_FILTER_ALARMS,
        NotificationManager.INTERRUPTION_FILTER_NONE -> true
        else -> null
    }

    private fun toggleDnd(): InterfaceTileOutcome {
        val manager = notifications ?: return InterfaceTileOutcome.Unavailable
        if (!manager.isNotificationPolicyAccessGranted) return InterfaceTileOutcome.NeedsSettingsAccess(InterfaceSettingsAccess.NOTIFICATION_POLICY)
        val on = dndOn(manager) ?: return InterfaceTileOutcome.Unavailable
        manager.setInterruptionFilter(if (on) NotificationManager.INTERRUPTION_FILTER_ALL else NotificationManager.INTERRUPTION_FILTER_PRIORITY)
        return InterfaceTileOutcome.Done
    }

    private fun toggleSilent(): InterfaceTileOutcome {
        val manager = audio ?: return InterfaceTileOutcome.Unavailable
        val policy = notifications ?: return InterfaceTileOutcome.Unavailable
        if (!policy.isNotificationPolicyAccessGranted) return InterfaceTileOutcome.NeedsSettingsAccess(InterfaceSettingsAccess.NOTIFICATION_POLICY)
        manager.ringerMode = if (manager.ringerMode == AudioManager.RINGER_MODE_SILENT) AudioManager.RINGER_MODE_NORMAL
        else AudioManager.RINGER_MODE_SILENT
        return InterfaceTileOutcome.Done
    }

    private fun rotationLocked(): Boolean = Settings.System.getInt(resolver, Settings.System.ACCELEROMETER_ROTATION, 1) == 0

    private fun writeDisplay(write: () -> Boolean): InterfaceTileOutcome = when {
        !Settings.System.canWrite(context) -> InterfaceTileOutcome.NeedsSettingsAccess(InterfaceSettingsAccess.DISPLAY)
        write() -> InterfaceTileOutcome.Done
        else -> InterfaceTileOutcome.Unavailable
    }

    private fun openDestination(destination: UiDestination): InterfaceTileOutcome = when (destination) {
        UiDestination.CAMERA -> launch(SamsungCamera.still(context))
        UiDestination.VOICE_NOTE -> launch(Intent(context, VoiceNoteActivity::class.java))
        UiDestination.VIDEO_NOTE -> launch(Intent(context, VideoNoteActivity::class.java))
        UiDestination.LIVE -> launch(Intent(context, LiveActivity::class.java))
        UiDestination.NONE -> InterfaceTileOutcome.Unavailable
        else -> InterfaceTileOutcome.Navigate(destination)
    }

    private fun launchConnectivity(control: InterfaceConnectivityControl): InterfaceTileOutcome = when (control) {
        InterfaceConnectivityControl.AIRPLANE -> launch(Intent(Settings.ACTION_AIRPLANE_MODE_SETTINGS))
        InterfaceConnectivityControl.BLUETOOTH -> launch(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
        InterfaceConnectivityControl.WIFI -> launchInternetPanel(Settings.Panel.ACTION_WIFI)
        InterfaceConnectivityControl.MOBILE_DATA -> launch(Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY))
    }

    private fun launchInternetPanel(action: String): InterfaceTileOutcome {
        val outcome = launch(Intent(action))
        return if (outcome == InterfaceTileOutcome.Unavailable) launch(Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY)) else outcome
    }

    private fun launch(intent: Intent?): InterfaceTileOutcome {
        if (intent == null) return InterfaceTileOutcome.Unavailable
        return try {
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            InterfaceTileOutcome.Done
        } catch (_: ActivityNotFoundException) {
            InterfaceTileOutcome.Unavailable
        }
    }

    private suspend fun <T> platform(fallback: T, block: () -> T): T = withContext(Dispatchers.IO) {
        try { block() }
        catch (_: Exception) { LumoLog.record(LogEvent.TILE_OPERATION_UNAVAILABLE); fallback }
    }

    private companion object { const val TAG = "LumoTiles" }
}
