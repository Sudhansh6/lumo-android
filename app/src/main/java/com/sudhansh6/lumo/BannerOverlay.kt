package com.sudhansh6.lumo

import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.view.Gravity
import android.view.WindowManager
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.ZoneId

/**
 * Lumo banners: a TYPE_APPLICATION_OVERLAY window at the top of the screen showing one
 * notification card with the same anatomy as a Notification Center card (so it settles into NC
 * without restyling). This is the only use of the overlay permission.
 *
 * Shown only when the "Lumo banners" switch is on (which turned Android's heads-up off), the screen
 * is on and unlocked, Notification Center isn't already on screen, and the post may alert at all:
 * importance DEFAULT or above (it makes a sound), allowed by Do Not Disturb, and not a full-screen
 * intent (calls and alarms keep their own screen). Which of those pop up is Lumo's triage ([BannerPolicy]).
 */
internal object BannerOverlay {
    private val main = Handler(Looper.getMainLooper())
    private var window: BannerWindow? = null

    /** Notification Center is open in the foreground: a new post appears there, so it doesn't also pop up. */
    @Volatile var inboxVisible = false

    /** Listener main thread: the posts allowed to alert, read while the ranking is current. */
    fun candidate(context: Context, sbn: StatusBarNotification, rankings: NotificationListenerService.RankingMap?): Boolean {
        if (!LumoBanners.isEnabled(context) || inboxVisible) return false
        val ranking = NotificationListenerService.Ranking()
        if (rankings?.getRanking(sbn.key, ranking) != true) return false
        if (ranking.importance < NotificationManager.IMPORTANCE_DEFAULT || !ranking.matchesInterruptionFilter()) return false
        return BannerPolicy.nativeKind(sbn.notification.fullScreenIntent != null, sbn.notification.category) == NativeBannerKind.ORDINARY &&
            (sbn.notification.flags and Notification.FLAG_ONGOING_EVENT) == 0
    }

    /** Any thread. */
    fun show(context: Context, item: LumoNotificationItem) {
        val app = context.applicationContext
        main.post {
            if (!canShow(app)) return@post
            val host = window ?: BannerWindow(app).also { window = it }
            host.show(item)
        }
    }

    fun hide() {
        main.post { window?.dismiss() }
    }

    internal fun detached(host: BannerWindow) {
        if (window === host) window = null
    }

    private fun canShow(context: Context): Boolean {
        if (!LumoBanners.isEnabled(context) || inboxVisible || !Settings.canDrawOverlays(context)) return false
        val power = context.getSystemService(PowerManager::class.java)
        val keyguard = context.getSystemService(KeyguardManager::class.java)
        return power.isInteractive && !keyguard.isKeyguardLocked
    }

}

/** One overlay window per visible banner; removed as soon as the banner leaves the screen. */
internal class BannerWindow(private val context: Context) : SavedStateRegistryOwner {
    private val manager = context.getSystemService(WindowManager::class.java)
    private val registry = LifecycleRegistry(this)
    private val saved = SavedStateRegistryController.create(this)
    private var view: ComposeView? = null

    var item by mutableStateOf<LumoNotificationItem?>(null)
        private set
    /** Bumped for every new notification so the 4 s timer restarts. */
    var token by mutableIntStateOf(0)
        private set
    var leaving by mutableStateOf(false)
        private set

    override val lifecycle: Lifecycle get() = registry
    override val savedStateRegistry: SavedStateRegistry get() = saved.savedStateRegistry

    fun show(next: LumoNotificationItem) {
        item = next
        token++
        leaving = false
        if (view == null) attach()
    }

    /** Animate out, then remove the window. */
    fun dismiss() {
        leaving = true
    }

    fun open() {
        val current = item ?: return
        NotificationTap.open(context, current)
        dismiss()
    }

    /** Swipe down: continue into Lumo's Notification Center. */
    fun expand() {
        val intent = MainActivity.notificationsIntent(context)
        runCatching { context.startActivity(intent) }.onFailure { LumoLog.record(LogEvent.BANNER_EXPAND_FAILED, failure = it) }
        dismiss()
    }

    fun detach() {
        val current = view ?: return
        view = null
        runCatching { manager.removeView(current) }
        registry.currentState = Lifecycle.State.DESTROYED
        BannerOverlay.detached(this)
    }

    private fun attach() {
        saved.performRestore(null)
        registry.currentState = Lifecycle.State.RESUMED
        val compose = ComposeView(context).apply {
            setViewTreeLifecycleOwner(this@BannerWindow)
            setViewTreeSavedStateRegistryOwner(this@BannerWindow)
            setContent { BannerContent(this@BannerWindow) }
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            // Not focusable: the app underneath keeps the keyboard; touches outside the card pass through.
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP
            title = "Lumo banner"
        }
        runCatching { manager.addView(compose, params) }
            .onSuccess { view = compose; LumoLog.record(LogEvent.BANNER_SHOWN) }
            .onFailure { LumoLog.record(LogEvent.BANNER_REFUSED, failure = it); registry.currentState = Lifecycle.State.DESTROYED; BannerOverlay.detached(this) }
    }
}

/**
 * `banner` motion: drops from the top on the 0.8/420 spring, follows the finger, swipe up dismisses,
 * swipe down expands into NC, auto-hides after 4 s (paused while touched).
 */
@Composable
private fun BannerContent(host: BannerWindow) {
    val item = host.item ?: return
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val zone = remember { ZoneId.systemDefault() }
    val stretch = with(density) { 16.dp.toPx() }
    val expandAt = with(density) { 12.dp.toPx() }
    val fling = with(density) { LumoMotion.flingVelocityDpPerSecond.toPx() }
    var height by remember { mutableStateOf(0f) }
    var touching by remember { mutableStateOf(false) }
    val offset = remember { Animatable(0f) }
    var entered by remember { mutableStateOf(false) }

    // Enter once the card is measured; a replacement notification swaps content in place.
    LaunchedEffect(height > 0f) {
        if (height > 0f && !entered) {
            entered = true
            offset.snapTo(-height)
            offset.animateTo(0f, GestureMotion.banner())
        }
    }
    LaunchedEffect(host.token, touching) {
        if (!touching) {
            delay(GestureMotion.BANNER_HIDE_MS)
            host.dismiss()
        }
    }
    LaunchedEffect(host.leaving) {
        if (host.leaving) {
            offset.animateTo(-height - stretch, GestureMotion.banner())
            host.detach()
        } else if (entered) {
            // A new notification arrived mid-exit: drop back in.
            offset.animateTo(0f, GestureMotion.banner())
        }
    }

    Box(
        Modifier
            .fillMaxWidth()
            .padding(start = 8.dp, end = 8.dp, top = 8.dp, bottom = 16.dp)
            .onSizeChanged { height = it.height.toFloat() }
            // Gestures read untranslated coordinates, so the velocity is the finger's, not the card's.
            .pointerInput(host) {
                val tracker = VelocityTracker()
                detectVerticalDragGestures(
                    onDragStart = { touching = true; tracker.resetTracking() },
                    onDragEnd = {
                        touching = false
                        val velocity = tracker.calculateVelocity().y
                        when {
                            offset.value > expandAt || velocity > fling -> host.expand()
                            offset.value < -height * 0.3f || velocity < -fling -> host.dismiss()
                            else -> scope.launch { offset.animateTo(0f, GestureMotion.banner()) }
                        }
                    },
                    onDragCancel = { touching = false; scope.launch { offset.animateTo(0f, GestureMotion.banner()) } }
                ) { change, dy ->
                    change.consume()
                    tracker.addPosition(change.uptimeMillis, change.position)
                    // Up follows the finger 1:1; down stretches a little (the window ends 16 dp below).
                    val next = if (offset.value + dy > 0f) (offset.value + dy * 0.35f).coerceAtMost(stretch) else offset.value + dy
                    scope.launch { offset.snapTo(next) }
                }
            }
            .graphicsLayer { translationY = offset.value }
    ) {
        NotificationCard(item, System.currentTimeMillis(), zone, maxLines = 2, onClick = host::open)
    }
}
