package com.sudhansh6.lumo

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Bundle
import android.os.PersistableBundle
import android.view.View
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.view.WindowCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Owns one physical tap. Never restore its contents or resume a deferred open/copy after lock. */
class FocusedNotificationActivity : ComponentActivity() {
    internal var item by mutableStateOf<LumoNotificationItem?>(null)
        private set
    internal var recentThread by mutableStateOf<RecentNotificationThread.Partial?>(null)
        private set
    internal var reply by mutableStateOf<InboxReply?>(null)
        private set
    internal var confirmingReply by mutableStateOf(false)
        private set
    internal var notice by mutableStateOf<String?>(null)
        private set
    internal var appFallback by mutableStateOf(false)
        private set
    private var expected: String? = null
    private var first = true
    @Volatile private var ended = false
    private var refreshJob: Job? = null
    private val store get() = UiConfigStore.shared(filesDir)
    private val key get() = intent.getStringExtra(NotificationTap.KEY).orEmpty()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        // Match the shell's adjustResize/insets setup: Compose sees the unobstructed window and
        // the dock owns the keyboard inset. Do not let the decor and the dock both apply it.
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.decorView.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            window.decorView.importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
        }
        if (savedInstanceState != null || key.isBlank() || phoneLocked()) { finish(); return }
        expected = intent.getStringExtra(NotificationTap.REVISION)
        setContent { LumoTheme { FocusedNotificationScreen(this) } }
        lifecycleScope.launch {
            LumoBus.events.collect { event ->
                when {
                    event.type == "screen.off" || phoneLocked() -> leave()
                    event.type.startsWith("notification.") || event.type == WEB_SOURCES_EVENT || event.type == "context.web" -> refresh()
                }
            }
        }
        lifecycleScope.launch {
            store.load()
            store.state.map { it.config.notificationRules }.distinctUntilChanged().collect { refresh() }
        }
    }

    override fun onPause() { leave(); super.onPause() }

    private fun available() = !ended && !isFinishing && !phoneLocked()
    private fun leave() { ended = true; item = null; recentThread = null; reply = null; finish() }
    private fun stale() {
        ended = true; item = null; recentThread = null; reply = null; notice = "This preview changed or is no longer available."
    }

    private suspend fun current(config: UiConfig): LumoNotificationItem? = withContext(Dispatchers.IO) {
        runCatching {
            val live = LumoNotificationListener.detailItem(this@FocusedNotificationActivity, key)?.takeIf {
                TestData.isTest(it) == TestData.shown(this@FocusedNotificationActivity)
            }
            NotificationTap.selected(live, expected, config, InboxPreferences.read(this@FocusedNotificationActivity), System.currentTimeMillis())
        }.getOrNull()
    }

    private fun refresh() {
        if (!available()) return
        refreshJob?.cancel()
        recentThread = null
        refreshJob = lifecycleScope.launch {
            val config = store.load().config
            val live = current(config)
            if (!available()) return@launch
            if (live == null) { stale(); return@launch }
            item = live
            if (reply?.matches(live) == false) {
                reply = null
                notice = "This notification no longer offers a reply."
            }
            if (first) {
                first = false
                expected = NotificationTap.revision(live)
                if (live.isWebPreview) lifecycleScope.launch {
                    delay((live.postTime + 86_400_001L - System.currentTimeMillis()).coerceAtLeast(1))
                    refresh()
                }
                // Changing the preference later never navigates; only this tap can select SOURCE.
                when (NotificationTap.destination(live, config.notificationDetailMode, intent.getBooleanExtra(NotificationTap.REPLY, false))) {
                    NotificationTap.Destination.EDIT_REPLY -> startReply()
                    NotificationTap.Destination.SOURCE -> openProvider()
                    NotificationTap.Destination.PREVIEW -> Unit
                }
            }
            // Keep the selected current message usable even if it did not contain prior turns.
            val thread = withContext(Dispatchers.IO) {
                if (available()) LumoNotificationListener.recentThread(this@FocusedNotificationActivity, live,
                    config, InboxPreferences.read(this@FocusedNotificationActivity)) else null
            }
            if (available() && item === live) recentThread = thread
        }
    }

    /** Recheck entitlement + exact revision on each action; never replace the selected chat by name. */
    private fun act(block: suspend (LumoNotificationItem) -> Unit) {
        if (item == null || !available() || confirmingReply) return
        confirmingReply = true
        lifecycleScope.launch {
            try {
                val live = current(store.load().config)
                if (!available()) return@launch
                if (live == null) stale() else block(live)
            } finally { confirmingReply = false }
        }
    }

    internal fun openProvider() = act { live ->
        if (!withContext(Dispatchers.IO) { available() && LumoNotificationListener.openProvider(this@FocusedNotificationActivity, live) }) {
            appFallback = !live.isWebPreview
            notice = if (appFallback) "This notification doesn’t offer an exact open. You can open the app separately."
                else "The source could not be opened."
        }
    }

    internal fun refreshWebSource() = act { live ->
        if (!live.isWebPreview) return@act
        val result = withContext(Dispatchers.IO) {
            if (!available()) return@withContext null
            val source = WebMessages.sourceId(live.key)?.let { WebSources.get(this@FocusedNotificationActivity, it) }
            if (source == null || !WebMessages.authorized(source)) null
            else MindClient.refresh(this@FocusedNotificationActivity, source)
        }
        if (available()) notice = result ?: "That source is no longer available."
    }

    internal fun openProviderApp() = act { live ->
        if (!appFallback) return@act
        if (!withContext(Dispatchers.IO) { available() && LumoNotificationListener.openProviderApp(this@FocusedNotificationActivity, live) })
            notice = "The app could not be opened."
    }

    internal fun dismissItem() = act { live ->
        val ok = withContext(Dispatchers.IO) { available() && LumoNotificationListener.dismissExact(this@FocusedNotificationActivity, live) }
        if (ok) leave() else stale()
    }

    internal fun startReply() = act { live ->
        if (InboxReply.eligible(live)) {
            val draft = intent.getStringExtra("reply.draft").orEmpty().take(1000)
            reply = InboxReply(live, text = draft.takeIf { it.isBlank() || InboxReply.shareable(it) }.orEmpty())
            intent.removeExtra("reply.draft")
            notice = null
        } else notice = "Reply is unavailable. Open the source instead."
    }
    internal fun cancelReply() { if (!confirmingReply) { reply = null; notice = null } }
    internal fun editReply(draft: InboxReply, value: String) {
        val active = reply ?: return
        if (active.item === draft.item && active.reviewing == draft.reviewing && !confirmingReply) {
            reply = active.edit(value); notice = null
        }
    }
    internal fun reviewReply(draft: InboxReply) {
        if (reply !== draft || confirmingReply) return
        val reviewed = draft.review()
        if (reviewed != null) { reply = reviewed; notice = null }
        else notice = "Remove codes or credentials before reviewing this reply."
    }

    /** Only the named confirmation button calls this. A web handoff never reaches Android RemoteInput. */
    internal fun confirmReply(review: InboxReply) {
        if (reply !== review || !review.reviewing || !InboxReply.shareable(review.text)) return
        act { live ->
            if (!review.matches(live)) { stale(); return@act }
            if (review.web) {
                // A link removal or a replacement snapshot between the IO read and the clipboard
                // write invalidates this tap. The same fence already guards Home's provider handoff.
                val tap = launcherCueGate.begin(LauncherEvidenceId.Web(live.key, live.postTime))
                try {
                    val source = withContext(Dispatchers.IO) { runCatching { WebMessages.handoffSource(this@FocusedNotificationActivity, review) }.getOrNull() }
                    if (reply !== review || !available()) return@act
                    val handled = launcherCueGate.finish(tap) {
                        if (source == null || !webWatchUnlocked(this) || !available() ||
                            NotificationTap.selected(live, expected, store.state.value.config, InboxPreferences.read(this), System.currentTimeMillis()) == null) return@finish false
                        val copied = runCatching {
                            getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Reply draft", review.text).apply {
                                description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
                            })
                        }.isSuccess
                        if (!copied) notice = "Couldn't copy the draft. WhatsApp Web wasn't opened."
                        else if (runCatching { WebSiteOpen.inLumo(this, source) }.isFailure) notice = "Draft copied. Couldn't open WhatsApp Web."
                        else leave()
                        true
                    }
                    if (!handled) stale()
                } finally { launcherCueGate.finish(tap) }
            } else {
                val submitted = withContext(Dispatchers.IO) { available() && LumoNotificationListener.reply(review) }
                if (reply !== review || !available()) return@act
                if (submitted) {
                    withContext(Dispatchers.IO) { AttentionLog.notification(this@FocusedNotificationActivity, live, "replied") }
                    reply = null
                }
                notice = if (submitted) "Reply passed to ${review.channel}. Delivery isn't confirmed."
                    else "Couldn't pass the reply to ${review.channel}. Check the conversation before retrying."
            }
        }
    }
}
