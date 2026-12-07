package com.sudhansh6.lumo

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.os.BatteryManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.CallLog
import android.provider.CalendarContract
import android.provider.ContactsContract
import android.provider.Telephony
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.time.Instant

class LumoApplication : Application() {
    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        LumoPalette.sync(newConfig)
    }

    override fun onCreate() {
        super.onCreate()
        WebSites.all(this) // Warm the site profiles and ride services in every process; context-free checks read these caches.
        Rides.load(this)
        SkillTools.load(this)
        LumoPalette.load(this)
        LumoPalette.sync(resources.configuration)
        LumoCrashHandler.install(noBackupFilesDir)
        LumoLog.diagnostics.attach(noBackupFilesDir) // Also attach in :connector_web and :engine.
        if (Application.getProcessName() == packageName) {
            SettingsStore.cloudConsent(this) // One-time fail-closed migration, before producers start.
            CloudEgress.attach(this)
            HookRuntime.start(this)
            Thread { runCatching { FocusStore.ensureWork(this) } }.start()
            SurfaceLog.register(this)
        }
    }
}

/** Lightweight process-lifetime publishers. No event triggers a whole-brain regeneration. */
object HookRuntime {
    @Volatile private var started = false
    @Volatile internal var outingBattery: OutingBattery? = null
        private set
    private val handler = Handler(Looper.getMainLooper())
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var broadcastReceiver: BroadcastReceiver? = null
    private var screenReceiver: BroadcastReceiver? = null
    private val screenAvailable = kotlinx.coroutines.flow.MutableStateFlow(false)
    internal val homeScreenAvailable: kotlinx.coroutines.flow.StateFlow<Boolean> = screenAvailable
    private var packageReceiver: BroadcastReceiver? = null
    private var calendarObserver: ContentObserver? = null
    private val providerObservers = mutableListOf<ContentObserver>()
    private var providerIndexJob: Job? = null
    private var noteObserver: android.os.FileObserver? = null
    private var journalObserver: android.os.FileObserver? = null
    private var activityCallbacks: Application.ActivityLifecycleCallbacks? = null

    fun start(context: Context) {
        val app = context.applicationContext
        synchronized(this) {
            if (started) return
            started = true
            ioScope.launch { GenUiPage.prepare(app) }
            // CookieManager loads the WebView provider/native library without constructing a View off main.
            ioScope.launch {
                runCatching { android.webkit.CookieManager.getInstance() }
                    .onFailure { LumoLog.record(LogEvent.GENUI_OPEN_FAILED, code = 3, failure = it) }
            }
            OrchestratorRuntime.start(app)
            FocusRuntime.start(app)
            // Source events → typed skill decisions (and the slow agent run). Without it no skill question is ever answered.
            HomeRefresh.ensureStarted(app)
            registerBroadcasts(app)
            registerPackageChanges(app)
            AppMeaning.schedule(app)
            registerCalendarObserver(app)
            registerProviderObservers(app)
            runCatching { SearchIndex.ensurePeriodicCatchUp(app) }
            scheduleSearchCatchUp(app)
            watchNotes(app)
            NotionScheduler.start(app)
            // S (from D): one-time scrub of notification text / event content older builds stored.
            ioScope.launch { runCatching { LegacyScrub.runOnce(app) } }
            (app as? Application)?.let { application ->
                val callbacks = object : Application.ActivityLifecycleCallbacks {
                    override fun onActivityResumed(activity: android.app.Activity) {
                        // A first-run grant may arrive after startup. Install the one observer only once granted.
                        if (calendarObserver == null) registerCalendarObserver(app)
                        screenAvailable.value = app.getSystemService(android.os.PowerManager::class.java)?.isInteractive == true && !app.phoneLocked()
                        LumoBus.publish("screen.changed", "screen" to activity::class.java.simpleName)
                    }
                    override fun onActivityCreated(activity: android.app.Activity, state: Bundle?) = Unit
                    override fun onActivityStarted(activity: android.app.Activity) = Unit
                    override fun onActivityPaused(activity: android.app.Activity) = Unit
                    override fun onActivityStopped(activity: android.app.Activity) = Unit
                    override fun onActivitySaveInstanceState(activity: android.app.Activity, outState: Bundle) = Unit
                    override fun onActivityDestroyed(activity: android.app.Activity) = Unit
                }
                application.registerActivityLifecycleCallbacks(callbacks)
                activityCallbacks = callbacks
            }
            handler.postDelayed(hourlyTick, HOUR_MS)
        }
    }

    private fun registerBroadcasts(context: Context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                when (intent.action) {
                    Intent.ACTION_BATTERY_CHANGED, Intent.ACTION_POWER_CONNECTED, Intent.ACTION_POWER_DISCONNECTED -> {
                        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
                        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
                        LumoBus.publish("battery.changed", "level" to if (level >= 0) ((level * 100) / scale).toString() else "unknown", "charging" to (intent.action == Intent.ACTION_POWER_CONNECTED).toString())
                        if (intent.action == Intent.ACTION_BATTERY_CHANGED) {
                            val old = outingBattery?.needsCharge == true
                            val plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, -1)
                            val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
                            outingBattery = if (level in 0..scale && plugged >= 0) OutingBattery(level * 100 / scale,
                                plugged != 0 || status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL) else null
                            if (old != (outingBattery?.needsCharge == true)) LumoBus.publish("battery.outing.changed")
                        }
                    }
                    Intent.ACTION_TIME_TICK -> publishTimeTick()
                    Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED, Intent.ACTION_DATE_CHANGED -> LumoBus.publish("clock.changed")
                    android.media.AudioManager.RINGER_MODE_CHANGED_ACTION -> LumoBus.publish("ringer.changed", "mode" to intent.getIntExtra(android.media.AudioManager.EXTRA_RINGER_MODE, -1).toString())
                    android.net.ConnectivityManager.CONNECTIVITY_ACTION -> {
                        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
                        @Suppress("DEPRECATION")
                        val connected = manager.activeNetworkInfo?.isConnected == true
                        LumoBus.publish("connectivity.changed", "connected" to connected.toString())
                    }
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_BATTERY_CHANGED)
            addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
            addAction(Intent.ACTION_TIME_TICK)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
            addAction(Intent.ACTION_DATE_CHANGED)
            addAction(android.media.AudioManager.RINGER_MODE_CHANGED_ACTION)
            addAction(android.net.ConnectivityManager.CONNECTIVITY_ACTION)
        }
        context.registerReceiver(receiver, filter)
        broadcastReceiver = receiver
        registerScreenEvents(context)
    }

    /**
     * SCREEN_ON/OFF are registered-only broadcasts (FLAG_RECEIVER_REGISTERED_ONLY) and USER_PRESENT is not
     * delivered to manifest receivers on targetSdk 26+, so the manifest ConnectorEventReceiver never sees them.
     * Register that same receiver here, in the main process only (connector sync and the lock surface).
     */
    private fun registerScreenEvents(context: Context) {
        if (Application.getProcessName() != context.packageName) return
        val connector = ConnectorEventReceiver()
        screenAvailable.value = context.getSystemService(android.os.PowerManager::class.java)?.isInteractive == true && !context.phoneLocked()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                screenAvailable.value = intent.action != Intent.ACTION_SCREEN_OFF && !context.phoneLocked()
                if (!screenAvailable.value) launcherCueGate.invalidate()
                // These three registered-only broadcasts use the connector's synchronous screen path.
                connector.onReceive(context, intent)
            }
        }
        context.registerReceiver(receiver, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_USER_PRESENT)
        })
        screenReceiver = receiver
    }

    private fun registerPackageChanges(context: Context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                SearchRepository.invalidateApps()
                if (intent.action in setOf(Intent.ACTION_PACKAGE_ADDED, Intent.ACTION_PACKAGE_REPLACED)) AppMeaning.schedule(context.applicationContext)
                LumoBus.publish("apps.changed", "action" to intent.action.orEmpty())
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addDataScheme("package")
        }
        packageReceiver = receiver
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
    }

    private fun registerCalendarObserver(context: Context) {
        if (!ContextStore.canReadCalendar(context) || calendarObserver != null) return
        val observer = object : ContentObserver(handler) {
            override fun onChange(selfChange: Boolean) {
                launcherCueGate.calendarChanged()
                ioScope.launch { publishCalendar(context) }
                scheduleSearchCatchUp(context)
            }
            override fun onChange(selfChange: Boolean, uri: android.net.Uri?) = onChange(selfChange)
        }
        runCatching { context.contentResolver.registerContentObserver(CalendarContract.CONTENT_URI, true, observer) }
            .onSuccess { calendarObserver = observer }
    }

    private fun registerProviderObservers(context: Context) {
        val uris = listOf(Telephony.Sms.CONTENT_URI, CallLog.Calls.CONTENT_URI, ContactsContract.Contacts.CONTENT_URI, ContactsContract.Data.CONTENT_URI)
        uris.forEach { uri ->
            val observer = object : ContentObserver(handler) {
                override fun onChange(selfChange: Boolean) = scheduleSearchCatchUp(context)
                override fun onChange(selfChange: Boolean, changed: android.net.Uri?) = scheduleSearchCatchUp(context)
            }
            runCatching { context.contentResolver.registerContentObserver(uri, true, observer) }
                .onSuccess { providerObservers += observer }
        }
    }

    private fun scheduleSearchCatchUp(context: Context) {
        synchronized(this) {
            providerIndexJob?.cancel()
            providerIndexJob = ioScope.launch {
                delay(PROVIDER_DEBOUNCE_MS)
                runCatching { SearchIndex.catchUp(context) }
                LumoBus.publish("search.indexed")
            }
        }
    }

    private fun publishCalendar(context: Context) {
        val count = ContextStore.upcomingCalendar(context, Instant.now()).size
        LumoBus.publish("calendar.changed", "within14days" to (count > 0).toString(), "eventCount" to count.toString())
    }

    private fun watchNotes(context: Context) {
        val directory = File(context.filesDir, "notes").apply { mkdirs() }
        val notes = object : android.os.FileObserver(directory.absolutePath, CLOSE_WRITE or MOVED_TO or CREATE) {
            override fun onEvent(event: Int, path: String?) {
                if (path == "index.jsonl") ioScope.launch { OrchestratorRuntime.catchUpTranscriptions(context) }
            }
        }
        notes.startWatching()
        noteObserver = notes
        val journal = object : android.os.FileObserver(context.filesDir.absolutePath, CLOSE_WRITE or MOVED_TO or CREATE) {
            override fun onEvent(event: Int, path: String?) {
                if (path != "journal.md") return
                ioScope.launch {
                    SearchIndex.catchUp(context)
                    OrchestratorRuntime.catchUpTranscriptions(context)
                    LumoBus.publish("note.edited", "kind" to "journal", "path" to "journal.md")
                }
            }
        }
        journal.startWatching()
        journalObserver = journal
    }

    private val hourlyTick = object : Runnable {
        override fun run() {
            publishTimeTick()
            handler.postDelayed(this, HOUR_MS)
        }
    }

    private fun publishTimeTick() = LumoBus.publish("time.tick", "at" to Instant.now().toString())

    fun stopForTests(context: Context) {
        synchronized(this) {
            broadcastReceiver?.let { runCatching { context.unregisterReceiver(it) } }
            screenReceiver?.let { runCatching { context.unregisterReceiver(it) } }
            screenReceiver = null
            calendarObserver?.let { runCatching { context.contentResolver.unregisterContentObserver(it) } }
            calendarObserver = null
            providerObservers.forEach { runCatching { context.contentResolver.unregisterContentObserver(it) } }
            providerObservers.clear()
            providerIndexJob?.cancel()
            providerIndexJob = null
            noteObserver?.stopWatching()
            journalObserver?.stopWatching()
            activityCallbacks?.let { (context.applicationContext as? Application)?.unregisterActivityLifecycleCallbacks(it) }
            handler.removeCallbacks(hourlyTick)
            broadcastReceiver = null
            calendarObserver = null
            noteObserver = null
            journalObserver = null
            activityCallbacks = null
            started = false
        }
    }

    private const val HOUR_MS = 60 * 60 * 1000L
    private const val PROVIDER_DEBOUNCE_MS = 2_000L
}
