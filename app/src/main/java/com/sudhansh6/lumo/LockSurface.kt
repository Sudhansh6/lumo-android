package com.sudhansh6.lumo

import android.app.ActivityManager
import android.app.Application
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioManager
import android.os.Bundle
import android.os.PowerManager
import android.text.format.DateFormat
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.concurrent.ConcurrentHashMap

/**
 * Lumo's lock surface (F's plan in docs/handoff/F.md item 3, owned by L). Android 10 keeps the secure keyguard,
 * so Lumo shows a showWhenLocked activity above it, the same pattern as the capture and call activities.
 * Screen events arrive through ConnectorEventReceiver (registered at runtime by HookRuntime):
 * - [onScreenOff] arms the surface, so it is already above the keyguard when the screen turns on (no One UI
 *   flash) and anything that wakes the phone later (a call, an alarm, the side-key capture) starts above it.
 * - [onScreenOn] is the fallback when arming was skipped: it never stacks over a Lumo surface that woke the screen.
 * Unlocking hands over to the keyguard's bouncer, then lands on Home.
 */
object LockSurface {
    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Live slots the user hid with a long-press; process lifetime only. */
    private val hiddenLive: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** True while a LockSurfaceActivity exists (main thread writes, receiver reads). */
    @Volatile internal var alive = false

    fun onScreenOff(context: Context) {
        val app = context.applicationContext
        if (isMainProcess(app) && shouldArm(app)) launch(app)
    }

    fun onScreenOn(context: Context) {
        val app = context.applicationContext
        if (!isMainProcess(app) || alive || lumoOnTop()) return
        if (!app.getSystemService(KeyguardManager::class.java).isKeyguardLocked || !shouldArm(app)) return
        launch(app)
    }

    private fun launch(app: Context) {
        // No log: LumoLog (U20) isn't in main yet, and nothing else may log. A failed arm leaves One UI's lock.
        runCatching {
            app.startActivity(Intent(app, LockSurfaceActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION))
        }
    }

    private fun isMainProcess(app: Context) = Application.getProcessName() == app.packageName

    /** A Lumo activity (voice/video note, call, Live) is on top: it woke the screen, so the lock stays out of its way. */
    private fun lumoOnTop(): Boolean {
        val info = ActivityManager.RunningAppProcessInfo()
        ActivityManager.getMyMemoryState(info)
        return info.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
    }

    /** Calls, ringing alarms and active recorders keep their own surface; nothing is stacked over them. */
    private fun shouldArm(context: Context): Boolean {
        val audio = context.getSystemService(AudioManager::class.java) ?: return false
        if (audio.mode != AudioManager.MODE_NORMAL) return false
        if (audio.activeRecordingConfigurations.isNotEmpty()) return false
        return audio.activePlaybackConfigurations.none { it.audioAttributes.usage in wakeUsages }
    }

    private val wakeUsages = setOf(AudioAttributes.USAGE_ALARM, AudioAttributes.USAGE_NOTIFICATION_RINGTONE, AudioAttributes.USAGE_VOICE_COMMUNICATION)

    fun hide(key: String) { hiddenLive += key }

    fun saveEventTitles(context: Context, show: Boolean, then: () -> Unit = {}) {
        val app = context.applicationContext
        io.launch {
            runCatching { SettingsStore.write(app, SettingsStore.read(app).copy(lockEventTitles = show)) }
            withContext(Dispatchers.Main) { then() }
        }
    }

    /**
     * Everything the surface shows: SemanticPrivacyGuard first (only ALLOW items carry a label or a title),
     * then [LockSafety]. Off the main thread; runs at screen-off, so the guard's time is hidden.
     */
    suspend fun load(context: Context, now: Long = System.currentTimeMillis()): LockModel = withContext(Dispatchers.IO) {
        runCatching {
            val guard = SemanticPrivacyGuard.forRequest(context)
            val allowTitles = SettingsStore.read(context).lockEventTitles
            val notices = LumoNotificationListener.classifiedFeedItems().filterNot { WebMessages.owns(it.key) }.map { item ->
                val allowed = !item.ongoing && lockSafe(guard, "n:${item.key}:${item.postTime}", "${item.title}\n${item.text}") != null
                LockNotice(item.packageName, item.app, item.title, item.text, item.postTime, item.ongoing,
                    guardAllowed = allowed, businessKind = item.businessKind)
            }
            val start = Instant.ofEpochMilli(now)
            val events = ContextStore.calendar(context, start, start.plus(1, ChronoUnit.DAYS), limit = 20).map { event ->
                // Titles and places are inspected only when the user allowed them; otherwise they never leave the store.
                val id = "${event.id}:${event.startMillis}"
                val title = if (allowTitles) lockSafe(guard, "t:$id:${event.title.hashCode()}", event.title)?.value.orEmpty() else ""
                val place = if (allowTitles) lockSafe(guard, "p:$id:${event.location.hashCode()}", event.location)?.value.orEmpty() else ""
                LockEvent(event.id, title, event.startMillis, event.endMillis, place)
            }
            LockSafety.compose(notices, events, now, ZoneId.systemDefault(), allowTitles, DateFormat.is24HourFormat(context), hiddenLive.toSet())
        }.getOrDefault(LockModel.EMPTY)
    }

    /** Guard verdicts by item id (no content in keys); bounded, process lifetime. */
    private val verdicts = object : LinkedHashMap<String, GuardedText?>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, GuardedText?>) = size > MAX_VERDICTS
    }
    private const val MAX_VERDICTS = 256

    /** The guard's lock-screen text, non-null only for ALLOW. LOCAL_ONLY isn't cached: it may be a cold-model timeout. */
    private suspend fun lockSafe(guard: SemanticPrivacyGuard, key: String, text: String): GuardedText? {
        if (text.isBlank()) return null
        synchronized(verdicts) { if (verdicts.containsKey(key)) return verdicts[key] }
        val assessment = guard.inspect(text)
        if (assessment.verdict != PrivacyVerdict.LOCAL_ONLY) synchronized(verdicts) { verdicts[key] = assessment.lockScreen }
        return assessment.lockScreen
    }
}

class LockSurfaceActivity : ComponentActivity() {
    private var model by mutableStateOf(LockModel.EMPTY)
    private var resetToken by mutableIntStateOf(0)
    /** The keyguard was dismissed (fingerprint, or the bouncer); the next settle lands on Home. */
    private var pendingHome = false
    private var leaving = false
    private val keyguard by lazy { getSystemService(KeyguardManager::class.java) }
    private val power by lazy { getSystemService(PowerManager::class.java) }

    private val presence = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            pendingHome = true
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) settle()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        LockSurface.alive = true
        // The capture/call pattern (CaptureActivities, CallActivities). Turn-screen-on only when the screen is
        // already on (onScreenOn): armed at screen-off it would undo the user's power press. No KEEP_SCREEN_ON:
        // the lock surface times out like One UI's.
        setShowWhenLocked(true)
        setTurnScreenOn(power.isInteractive)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = android.graphics.Color.TRANSPARENT
        window.navigationBarColor = android.graphics.Color.TRANSPARENT
        ContextCompat.registerReceiver(this, presence, IntentFilter(Intent.ACTION_USER_PRESENT), ContextCompat.RECEIVER_EXPORTED)
        onBackPressedDispatcher.addCallback(this) { /* the lock surface has nothing behind it to go back to */ }
        setContent {
            LumoTheme {
                LockScreen(
                    model = model,
                    resetToken = resetToken,
                    onUnlock = { dismiss(onDone = ::goHome, onNoKeyguard = ::leaveQuietly) },
                    onCapture = ::capture,
                    onHideLive = { key -> LockSurface.hide(key); refresh() },
                    onTitles = ::setTitles,
                    onOpenLine = { line -> LockActions.shadeFor(line).let { shade -> dismiss(onDone = { goHome(shade) }, onNoKeyguard = { goHome(shade) }) } }
                )
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                val appChanges = LumoBus.events.filter { it.type in refreshEvents }.map { Unit }
                appChanges.collect { load() }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        pendingHome = false
        resetToken++
    }

    override fun onResume() {
        super.onResume()
        settle()
    }

    override fun onDestroy() {
        LockSurface.alive = false
        runCatching { unregisterReceiver(presence) }
        super.onDestroy()
    }

    /** Fingerprint unlock lands on Home; while the screen is off nothing happens. */
    private fun settle() {
        if (leaving || !power.isInteractive) return
        if (pendingHome && !keyguard.isKeyguardLocked) goHome()
    }

    private suspend fun load() { model = LockSurface.load(applicationContext) }

    private fun refresh() { lifecycleScope.launch { load() } }

    /** Hands over to the keyguard's bouncer (same callback shape as VideoNoteActivity). With no keyguard (lock grace period) there is nothing to unlock. */
    private fun dismiss(onDone: () -> Unit, onNoKeyguard: () -> Unit) {
        if (leaving) return
        if (!keyguard.isKeyguardLocked) { if (pendingHome) goHome() else onNoKeyguard(); return }
        keyguard.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
            override fun onDismissSucceeded() = onDone()
            override fun onDismissCancelled() { resetToken++ }
            override fun onDismissError() { if (keyguard.isKeyguardLocked) resetToken++ else onDone() }
        })
    }

    /** Turning titles off is always allowed; turning them on needs the owner, so it unlocks first. */
    private fun setTitles(show: Boolean) {
        if (!show) { LockSurface.saveEventTitles(this, false) { refresh() }; return }
        dismiss(
            onDone = { LockSurface.saveEventTitles(this, true); goHome() },
            onNoKeyguard = { LockSurface.saveEventTitles(this, true) { refresh() } }
        )
    }

    private fun capture() {
        runCatching { startActivity(Intent(this, VoiceNoteActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }

    /** `unlock` motion: Home fades in over the lock surface on the same canvas; [shade] opens Lumo's shade on arrival. */
    private fun goHome(shade: String? = null) {
        if (leaving) return
        leaving = true
        startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).setClass(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .apply { shade?.let { putExtra(MainActivity.EXTRA_SHADE, it) } })
        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(R.anim.lock_home_enter, R.anim.lock_exit)
    }

    /** No keyguard yet (lock grace period): step aside to whatever was open, like iOS. */
    private fun leaveQuietly() {
        if (leaving) return
        leaving = true
        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, R.anim.lock_exit)
    }

    private companion object {
        val refreshEvents = setOf("time.tick", "notification.posted", "notification.removed", "notification.feed.changed", NativeNoticeIngress.DISPLAY_CHANGED, "calendar.changed")
    }
}

/** Where a lock-screen action item is acted on once unlocked: events on Home, everything else in Notification Center. */
internal object LockActions {
    fun shadeFor(line: LockLine): String? = if (line.kind == LockKind.EVENT) null else MainActivity.SHADE_NOTIFICATIONS
}
