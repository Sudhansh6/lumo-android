package com.sudhansh6.lumo

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationManager
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothProfile
import android.content.ComponentName
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.provider.CalendarContract
import android.text.format.DateFormat
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/** The media session Lumo Control's live strip shows. */
internal data class NowPlaying(val title: String, val subtitle: String?, val playing: Boolean)

/** The last change made from Lumo Control, with its Undo when it has one. */
internal data class ControlChange(val summary: String, val undo: (() -> Unit)?)

/**
 * Control Center values and actions. Toggles that apps may flip on Android 10 act directly
 * (Bluetooth, flashlight, ringer, DND, rotation, brightness, volume); Wi-Fi, mobile data and
 * airplane mode open the system panel, because Android 10 no longer lets apps switch them.
 */
internal class ControlCenterState(context: Context) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val audio = appContext.getSystemService(AudioManager::class.java)
    private val policy = appContext.getSystemService(NotificationManager::class.java)
    private val camera = appContext.getSystemService(CameraManager::class.java)
    private var torchId: String? = null
    private val levels = PhoneLevelExecutor(PhoneLevelHardware(context))
    private val window = generateSequence(context) { (it as? android.content.ContextWrapper)?.baseContext }
        .filterIsInstance<android.app.Activity>().firstOrNull()?.window
    private val brightnessDrag = BrightnessDrag(
        preview = { value -> window?.let { it.attributes = it.attributes.apply { screenBrightness = value } }; brightness = value },
        write = { value ->
            runCatching { check(Settings.System.putInt(appContext.contentResolver, Settings.System.SCREEN_BRIGHTNESS, kotlin.math.round(value * 255).toInt())) }
                .onFailure { caption = "Couldn't change brightness."; LumoLog.record(LogEvent.CONTROL_PANEL_FAILED, failure = it) }
        },
        clear = { window?.let { it.attributes = it.attributes.apply { screenBrightness = android.view.WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE } } }
    )
    private var levelFallback by mutableStateOf<LevelReply?>(null)
    val levelSettings get() = levelFallback?.takeIf { lastChange == null && it.text == caption }?.settings
    var brightness by mutableStateOf<Float?>(null); private set
    var volume by mutableStateOf<Float?>(null); private set
    var battery by mutableIntStateOf(0); private set
    var wifi by mutableStateOf(false); private set
    var bluetooth by mutableStateOf(false); private set
    var airplane by mutableStateOf(false); private set
    var mobile by mutableStateOf(false); private set
    var mobileData by mutableStateOf<Boolean?>(null); private set
    var hotspot by mutableStateOf<Boolean?>(null); private set
    var flashlight by mutableStateOf(false); private set
    var silent by mutableStateOf(false); private set
    var dnd by mutableStateOf(false); private set
    var rotationLocked by mutableStateOf(false); private set
    /** One quiet line naming the last change or what Android needs, e.g. "Flashlight on". */
    var caption by mutableStateOf(""); private set

    // Lumo Control's facts (docs/design/CONTROL_CENTER.md).
    var charging by mutableStateOf(false); private set
    var fullAtMillis by mutableStateOf<Long?>(null); private set
    var bluetoothDevice by mutableStateOf<String?>(null); private set
    var nextAlarmMillis by mutableStateOf<Long?>(null); private set
    var event by mutableStateOf<ControlEvent?>(null); private set
    var nextEvent by mutableStateOf<ControlEvent?>(null); private set
    var media by mutableStateOf<NowPlaying?>(null); private set
    var activeMode by mutableStateOf<ControlMode?>(null); private set
    var modeUntil by mutableStateOf<Long?>(null); private set
    var lastChange by mutableStateOf<ControlChange?>(null); private set

    private val tileActions = InterfaceTileActions(appContext)
    private var mindSteps: MutableList<MindStep>? = null

    fun beginMindSequence() { mindSteps = mutableListOf() }
    fun endMindSequence() {
        val steps = mindSteps?.toList().orEmpty()
        mindSteps = null
        MindRuntime.rememberSequence(appContext, steps)
    }
    private fun learnedStep(step: MindStep) {
        val steps = mindSteps ?: return
        if (steps.size >= 4 || steps.lastOrNull()?.opensPanel == true) { mindSteps = null; return }
        steps.add(step)
        if (step.opensPanel) endMindSequence()
    }
    private var controller: MediaController? = null
    private var restore: Restore? = null
    private var modeJob: Job? = null

    fun facts(nowMillis: Long): ControlFacts = ControlFacts(
        nowMillis = nowMillis, use24h = DateFormat.is24HourFormat(appContext),
        dnd = dnd, silent = silent, wifi = wifi, mobile = mobile, airplane = airplane,
        bluetooth = bluetooth, bluetoothDevice = bluetoothDevice, battery = battery, charging = charging,
        fullAtMillis = fullAtMillis, quietUntilMillis = modeUntil?.takeIf { dnd }, event = event,
        nextEvent = nextEvent, nextAlarmMillis = nextAlarmMillis, activeMode = activeMode
    )

    private val torchCallback = object : CameraManager.TorchCallback() {
        override fun onTorchModeChanged(cameraId: String, enabled: Boolean) {
            if (cameraId == torchId) flashlight = enabled
        }
    }

    init {
        runCatching { camera.registerTorchCallback(torchCallback, Handler(Looper.getMainLooper())) }
        refresh()
    }

    fun refresh() {
        caption = ""
        lastChange = null
        levelFallback = null
        refreshLevels()
        scope.launch {
            val snapshot = withContext(Dispatchers.IO) { read() }
            charging = snapshot.charging
            fullAtMillis = snapshot.fullAtMillis
            nextAlarmMillis = snapshot.nextAlarmMillis
            event = snapshot.event
            nextEvent = snapshot.nextEvent
            controller = snapshot.controller
            media = snapshot.media
            // Mode state follows reality: if DND was switched off elsewhere, Focus/Sleep are no longer on.
            if (activeMode == ControlMode.FOCUS || activeMode == ControlMode.SLEEP) {
                if (!snapshot.dnd) { activeMode = null; modeUntil = null; restore = null; modeJob?.cancel() }
            }
            torchId = snapshot.torchId
            battery = snapshot.battery
            wifi = snapshot.wifi
            bluetooth = snapshot.bluetooth
            airplane = snapshot.airplane
            mobile = snapshot.mobile
            mobileData = snapshot.mobileData
            hotspot = snapshot.hotspot
            silent = snapshot.silent
            dnd = snapshot.dnd
            rotationLocked = snapshot.rotationLocked
            bluetoothDevice = if (snapshot.bluetooth) connectedAudioDevice() else null
        }
    }

    fun togglePlayback() {
        val c = controller ?: return
        val playing = media?.playing == true
        runCatching { if (playing) c.transportControls.pause() else c.transportControls.play() }
            .onSuccess { media = media?.copy(playing = !playing) }
    }

    fun openAlarms() = openPanel(android.provider.AlarmClock.ACTION_SHOW_ALARMS)
    fun openSound() = openPanel(Settings.ACTION_SOUND_SETTINGS)
    fun openBluetooth() = openPanel(Settings.ACTION_BLUETOOTH_SETTINGS, learned = MindStep.BLUETOOTH_SETTINGS)
    fun openWifiSettings() = openPanel(Settings.ACTION_WIFI_SETTINGS)

    fun openDirections(destination: String) = openPanel(Intent.ACTION_VIEW, "geo:0,0?q=" + Uri.encode(destination))

    fun clearChange(change: ControlChange) { if (lastChange === change) lastChange = null }

    /**
     * Modes bundle settings. Turning one on remembers what it changes, and turning it off (tap the
     * card again, its Undo, or its end time) puts those settings back. The end time is an in-process
     * timer; Lumo is the home app, so its process normally outlives it, and refresh() reconciles.
     */
    fun toggleMode(mode: ControlMode, untilMillis: Long?, summary: String) {
        if (activeMode == mode) return endMode()
        val needsDnd = mode == ControlMode.FOCUS || mode == ControlMode.SLEEP || dnd
        if (needsDnd && !policy.isNotificationPolicyAccessGranted) {
            caption = "${mode.title} needs Do Not Disturb access: allow Lumo, then tap again"
            return openPanel(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)
        }
        if (activeMode == null) restore = Restore(dnd, silent, bluetooth)
        when (mode) {
            // No mode, expiry timer or undo silently changes the global display setting.
            ControlMode.FOCUS, ControlMode.SLEEP -> applyDnd(true)
            ControlMode.OUT -> { applyDnd(false); setRinger(normal = true) }
            ControlMode.DRIVE -> { applyDnd(false); setRinger(normal = true); if (!bluetooth) toggleBluetooth() }
        }
        activeMode = mode
        modeUntil = untilMillis
        modeJob?.cancel()
        if (untilMillis != null) modeJob = scope.launch {
            delay((untilMillis - System.currentTimeMillis()).coerceAtLeast(0L))
            if (activeMode == mode) endMode()
        }
        change(summary) { endMode() }
    }

    fun endMode() {
        val mode = activeMode ?: return
        modeJob?.cancel()
        activeMode = null
        modeUntil = null
        restore?.let { r ->
            applyDnd(r.dnd)
            setRinger(normal = !r.silent)
            if (bluetooth != r.bluetooth) toggleBluetooth()
        }
        restore = null
        lastChange = null
        caption = "${mode.title} off"
    }

    /** A config utility (G's UiTile): Lumo's own toggles stay here; the rest go through G's tile actions. */
    fun activateTile(tile: UiTile, onRoute: (UiDestination) -> Unit) {
        when (tile.kind) {
            UiTileKind.FLASHLIGHT -> return toggleFlashlight()
            UiTileKind.ROTATION_LOCK -> return toggleRotationLock()
            UiTileKind.SILENT -> return toggleSilent()
            UiTileKind.DND -> return toggleDnd()
            UiTileKind.BLUETOOTH -> return toggleBluetooth()
            UiTileKind.WIFI -> return openWifi()
            else -> Unit
        }
        scope.launch {
            when (val outcome = tileActions.activate(tile)) {
                is InterfaceTileOutcome.Navigate -> { onRoute(outcome.destination) }
                is InterfaceTileOutcome.NeedsSettingsAccess -> { tileActions.requestSettingsAccess(outcome.access) }
                InterfaceTileOutcome.NeedsCameraPermission -> { caption = "Allow camera access in Settings to use this" }
                InterfaceTileOutcome.Unavailable -> { caption = "Not available on this phone" }
                InterfaceTileOutcome.Done -> {}
            }
        }
    }

    /** Records a change made elsewhere in Lumo Control (e.g. arranging utilities) with its Undo. */
    fun noteChange(summary: String, undo: (() -> Unit)?) = change(summary, undo)

    private fun change(summary: String, undo: (() -> Unit)?) {
        caption = ""
        lastChange = ControlChange(summary, undo?.let { u -> { u(); lastChange = null; caption = "Undone" } })
    }

    private fun applyDnd(on: Boolean) {
        if (dnd == on || !policy.isNotificationPolicyAccessGranted) return
        runCatching { policy.setInterruptionFilter(if (on) NotificationManager.INTERRUPTION_FILTER_PRIORITY else NotificationManager.INTERRUPTION_FILTER_ALL) }
            .onSuccess { dnd = on }
    }

    private fun setRinger(normal: Boolean) {
        if (silent == !normal) return
        runCatching { audio.ringerMode = if (normal) AudioManager.RINGER_MODE_NORMAL else AudioManager.RINGER_MODE_VIBRATE }
            .onSuccess { silent = !normal }
    }

    /** Paired devices for the Bluetooth phrase's in-place list (names only; connecting stays Android's). */
    @Suppress("MissingPermission")
    fun pairedDevices(): List<String> =
        runCatching { BluetoothAdapter.getDefaultAdapter()?.bondedDevices?.mapNotNull { it.name }?.distinct()?.sorted() }.getOrNull().orEmpty()

    /** The connected A2DP device's name ("Buds"); a short-lived profile proxy, null on any failure. */
    @Suppress("DEPRECATION", "MissingPermission")
    private suspend fun connectedAudioDevice(): String? {
        val adapter = BluetoothAdapter.getDefaultAdapter() ?: return null
        val connected = runCatching { adapter.getProfileConnectionState(BluetoothProfile.A2DP) == BluetoothProfile.STATE_CONNECTED }.getOrDefault(false)
        if (!connected) return null
        return withTimeoutOrNull(800L) {
            suspendCancellableCoroutine { cont ->
                val listener = object : BluetoothProfile.ServiceListener {
                    override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
                        val name = runCatching { proxy.connectedDevices.firstOrNull()?.name }.getOrNull()
                        runCatching { adapter.closeProfileProxy(profile, proxy) }
                        if (cont.isActive) cont.resume(name)
                    }
                    override fun onServiceDisconnected(profile: Int) = Unit
                }
                val bound = runCatching { adapter.getProfileProxy(appContext, listener, BluetoothProfile.A2DP) }.getOrDefault(false)
                if (!bound && cont.isActive) cont.resume(null)
            }
        }
    }

    private fun readMedia(): Pair<MediaController?, NowPlaying?> = runCatching {
        val sessions = appContext.getSystemService(MediaSessionManager::class.java)
            .getActiveSessions(ComponentName(appContext, LumoNotificationListener::class.java))
        val controller = sessions.firstOrNull { !it.metadata?.getString(MediaMetadata.METADATA_KEY_TITLE).isNullOrBlank() }
            ?: return@runCatching null to null
        val metadata = controller.metadata!!
        controller to NowPlaying(
            title = metadata.getString(MediaMetadata.METADATA_KEY_TITLE),
            subtitle = metadata.getString(MediaMetadata.METADATA_KEY_ARTIST)?.takeIf { it.isNotBlank() },
            playing = controller.playbackState?.state == PlaybackState.STATE_PLAYING
        )
    }.getOrDefault(null to null)

    /** The event happening now and the next one within two hours (not all-day, not declined). */
    private fun readEvents(now: Long): Pair<ControlEvent?, ControlEvent?> {
        if (appContext.checkSelfPermission(Manifest.permission.READ_CALENDAR) != PackageManager.PERMISSION_GRANTED) return null to null
        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().also {
            ContentUris.appendId(it, now - 12 * HOUR)
            ContentUris.appendId(it, now + 2 * HOUR)
        }.build()
        val projection = arrayOf(
            CalendarContract.Instances.TITLE, CalendarContract.Instances.BEGIN, CalendarContract.Instances.END,
            CalendarContract.Instances.ALL_DAY, CalendarContract.Instances.SELF_ATTENDEE_STATUS
        )
        val rows = mutableListOf<ControlEvent>()
        val scope = CalendarSources.scope(appContext)
        runCatching {
            appContext.contentResolver.query(uri, projection, scope.where, scope.args, "${CalendarContract.Instances.BEGIN} ASC")?.use { c ->
                while (c.moveToNext()) {
                    if (c.getInt(3) == 1 || c.getInt(4) == CalendarContract.Attendees.ATTENDEE_STATUS_DECLINED) continue
                    rows += ControlEvent(c.getString(0)?.takeIf { it.isNotBlank() } ?: "Event", c.getLong(1), c.getLong(2))
                }
            }
        }
        return rows.firstOrNull { it.beginMillis <= now && now < it.endMillis } to rows.firstOrNull { it.beginMillis > now }
    }

    fun openWifi() = openPanel(Settings.Panel.ACTION_WIFI, learned = MindStep.WIFI_SETTINGS)
    fun openMobile() = openPanel(Settings.Panel.ACTION_INTERNET_CONNECTIVITY)
    fun openAirplane() = openPanel(Settings.ACTION_AIRPLANE_MODE_SETTINGS)
    fun openBattery() = openPanel(Intent.ACTION_POWER_USAGE_SUMMARY)

    @Suppress("DEPRECATION", "MissingPermission")
    fun toggleBluetooth() {
        val adapter = BluetoothAdapter.getDefaultAdapter() ?: return
        val next = !bluetooth
        val ok = runCatching { if (next) adapter.enable() else adapter.disable() }.getOrDefault(false)
        if (!ok) return openPanel(Settings.ACTION_BLUETOOTH_SETTINGS)
        bluetooth = next
        caption = if (next) "Bluetooth on" else "Bluetooth off"
    }

    fun toggleFlashlight() {
        val id = torchId ?: return
        val next = !flashlight
        runCatching { camera.setTorchMode(id, next) }
            .onSuccess { flashlight = next; caption = if (next) "Flashlight on" else "Flashlight off" }
            .onFailure { LumoLog.record(LogEvent.CONTROL_TORCH_FAILED, failure = it) }
    }

    /** "Silent" mutes the ringer and keeps vibration, like the iPhone switch; needs no DND access. */
    fun toggleSilent() {
        val next = !silent
        if (tileActions.setLumoSilent(next)) {
            silent = next
            caption = if (next) "Silent" else "Ringer on"
            if (next) LumoBus.publish(MindFiles.SILENT_EVENT)
            learnedStep(if (next) MindStep.SILENT_ON else MindStep.SILENT_OFF)
        }
    }

    fun toggleDnd() {
        if (!policy.isNotificationPolicyAccessGranted) return openPanel(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)
        val next = !dnd
        runCatching { policy.setInterruptionFilter(if (next) NotificationManager.INTERRUPTION_FILTER_PRIORITY else NotificationManager.INTERRUPTION_FILTER_ALL) }
            .onSuccess { dnd = next; caption = if (next) "Do Not Disturb on" else "Do Not Disturb off" }
    }

    fun toggleRotationLock() {
        if (!Settings.System.canWrite(appContext)) return openPanel(Settings.ACTION_MANAGE_WRITE_SETTINGS, "package:${appContext.packageName}")
        val next = !rotationLocked
        runCatching { Settings.System.putInt(appContext.contentResolver, Settings.System.ACCELEROMETER_ROTATION, if (next) 0 else 1) }
            .onSuccess { rotationLocked = next; caption = if (next) "Portrait lock on" else "Portrait lock off" }
    }

    fun refreshLevels() {
        fun fraction(kind: PhoneLevel) = (levels.status(kind) as? LevelStatus.Known)?.value?.fraction()?.toFloat()
        if (!brightnessDrag.active) brightness = fraction(PhoneLevel.LIGHT)
        volume = fraction(PhoneLevel.SOUND)
    }

    fun previewBrightness(value: Float) {
        if (value < 0f) { endBrightnessDrag(); return }
        if (!value.isFinite() || value !in 0f..1f) return
        if (!brightnessDrag.active && (window == null || (levels.status(PhoneLevel.LIGHT) as? LevelStatus.Known)?.writable != true)) {
            setLevel(PhoneLevel.LIGHT, null)
            return
        }
        brightnessDrag.update(value, android.os.SystemClock.uptimeMillis())
    }

    fun endBrightnessDrag() {
        if (!brightnessDrag.active) return
        brightnessDrag.finish()
        refreshLevels()
    }

    fun setBrightnessLevel(value: Float?) {
        if (brightnessDrag.active) endBrightnessDrag() else setLevel(PhoneLevel.LIGHT, value)
    }
    fun setVolumeLevel(value: Float?) = setLevel(PhoneLevel.SOUND, value)
    private fun setLevel(kind: PhoneLevel, value: Float?) {
        // An unavailable field can explain its fallback, never fabricate a starting level.
        val reply = value?.let { levels.gesture(kind, it) } ?: levels.prepare(LevelRequest(kind, LevelUnit.READ))
        lastChange = null
        levelFallback = reply.takeIf { it.settings != null }
        caption = reply.text
        refreshLevels()
    }

    fun openLevelSettings() {
        val target = levelSettings ?: return
        levelFallback = null
        caption = if (levels.open(target)) "Review the setting in Android." else "Open Android Settings to check this control."
    }

    fun close() {
        endBrightnessDrag()
        runCatching { camera.unregisterTorchCallback(torchCallback) }
        scope.cancel()
    }

    /** Gesture-only state: every frame previews; native writes are capped at 10 Hz with a final flush. */
    internal class BrightnessDrag(private val preview: (Float) -> Unit, private val write: (Float) -> Unit, private val clear: () -> Unit) {
        private var value: Float? = null
        private var lastWrite = 0L
        val active get() = value != null
        fun update(next: Float, now: Long) {
            val first = !active
            value = next
            preview(next)
            if (first || now - lastWrite >= 100L) { write(next); lastWrite = now }
        }
        fun finish() {
            val final = value ?: return
            try { write(final) } finally { value = null; clear() }
        }
    }

    private fun openPanel(action: String, data: String? = null, learned: MindStep? = null) {
        val intent = Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (data != null) intent.data = Uri.parse(data)
        runCatching { appContext.startActivity(intent) }
            .onSuccess { if (learned != null) learnedStep(learned) }
            .onFailure { LumoLog.record(LogEvent.CONTROL_PANEL_FAILED, failure = it) }
    }

    @Suppress("DEPRECATION", "MissingPermission")
    private suspend fun read(): Snapshot {
        val resolver = appContext.contentResolver
        val sticky = appContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = sticky?.getIntExtra(BatteryManager.EXTRA_LEVEL, 0) ?: 0
        val scale = sticky?.getIntExtra(BatteryManager.EXTRA_SCALE, 100)?.coerceAtLeast(1) ?: 100
        val connectivity = appContext.getSystemService(ConnectivityManager::class.java)
        val caps = connectivity.activeNetwork?.let(connectivity::getNetworkCapabilities)
        val status = sticky?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val now = System.currentTimeMillis()
        val untilFull = runCatching { appContext.getSystemService(BatteryManager::class.java).computeChargeTimeRemaining() }.getOrDefault(-1L)
        val (current, next) = readEvents(now)
        val (controller, media) = readMedia()
        return Snapshot(
            charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL,
            fullAtMillis = untilFull.takeIf { it > 0 }?.let { now + it },
            nextAlarmMillis = runCatching { appContext.getSystemService(AlarmManager::class.java).nextAlarmClock?.triggerTime }.getOrNull(),
            event = current,
            nextEvent = next,
            controller = controller,
            media = media,
            torchId = runCatching { camera.cameraIdList.firstOrNull { camera.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true } }.getOrNull(),
            battery = (level * 100f / scale).toInt().coerceIn(0, 100),
            wifi = runCatching { appContext.getSystemService(WifiManager::class.java).isWifiEnabled }.getOrDefault(false),
            bluetooth = runCatching { BluetoothAdapter.getDefaultAdapter()?.isEnabled == true }.getOrDefault(false),
            airplane = Settings.Global.getInt(resolver, Settings.Global.AIRPLANE_MODE_ON, 0) == 1,
            mobile = caps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true,
            mobileData = tileActions.isOn(UiTileKind.MOBILE_DATA),
            hotspot = tileActions.isOn(UiTileKind.HOTSPOT),
            silent = audio.ringerMode != AudioManager.RINGER_MODE_NORMAL,
            dnd = policy.currentInterruptionFilter > NotificationManager.INTERRUPTION_FILTER_ALL,
            rotationLocked = Settings.System.getInt(resolver, Settings.System.ACCELEROMETER_ROTATION, 1) == 0
        )
    }

    private data class Restore(val dnd: Boolean, val silent: Boolean, val bluetooth: Boolean)

    private data class Snapshot(
        val charging: Boolean, val fullAtMillis: Long?, val nextAlarmMillis: Long?, val event: ControlEvent?, val nextEvent: ControlEvent?,
        val controller: MediaController?, val media: NowPlaying?,
        val torchId: String?, val battery: Int, val wifi: Boolean, val bluetooth: Boolean, val airplane: Boolean,
        val mobile: Boolean, val mobileData: Boolean?, val hotspot: Boolean?, val silent: Boolean, val dnd: Boolean, val rotationLocked: Boolean
    )

    private companion object {
        const val TAG = "LumoControls"
        const val HOUR = 3_600_000L
    }
}
