package com.sudhansh6.lumo

import android.app.Notification
import android.app.RemoteInput
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.os.Bundle
import android.os.Process
import android.service.notification.NotificationListenerService
import android.service.notification.NotificationListenerService.Ranking
import android.service.notification.StatusBarNotification
import org.json.JSONObject
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

data class LumoNotificationItem(
    val key: String,
    val packageName: String,
    val app: String,
    val title: String,
    val text: String,
    val postTime: Long,
    val canReply: Boolean,
    val iconPackageName: String = packageName,
    val ongoing: Boolean = false,
    val canOpen: Boolean = false,
    val debugTest: Boolean = false,
    /** Notification Center ranking inputs (see NotificationSignals). Media sessions report as `transport`. */
    val category: String? = null,
    /** Channel importance from the listener ranking; [IMPORTANCE_UNKNOWN] when unavailable. */
    val importance: Int = IMPORTANCE_UNKNOWN,
    val hasPeople: Boolean = false,
    /** A non-updated preinstalled app (OEM/system internals). */
    val systemApp: Boolean = false,
    // Lumo Inbox inputs (docs/design/NOTIFICATION_CENTER.md), all read from the notification as posted.
    /** MessagingStyle: the latest message's sender, and the conversation title of a group chat. */
    val sender: String? = null,
    val conversation: String? = null,
    /** Person URIs the app attached (tel:, mailto:, contact lookup): the contact merge's best evidence. */
    val personUris: List<String> = emptyList(),
    /** The app's own non-reply action labels, in order (Mark as read, Pause). */
    val actions: List<String> = emptyList(),
    val media: Boolean = false,
    val progress: Int = 0,
    val progressMax: Int = 0,
    val indeterminate: Boolean = false,
    /** A chronometer (timer or stopwatch) counting from [whenMillis]; down when [countDown]. */
    val chronometer: Boolean = false,
    val whenMillis: Long = 0L,
    val countDown: Boolean = false,
    /** Active feed only; never written to the index, history, or event ledger. */
    val classification: NotificationClassification? = null,
    /** The posting app explicitly asked not to expose this item on glanceable surfaces. */
    val secret: Boolean = false,
    /** Set only by the incoming WhatsApp Web projection, not by an unread badge or a key prefix. */
    val incomingWhatsAppPreview: Boolean = false,
    /** An actual source message time, which need not equal Android's notification-post time. */
    val sourceMessageAt: Long? = null,
    /** A source identified the latest styled message as the local user's own. */
    val outgoingMessage: Boolean = false
) {
    companion object { const val IMPORTANCE_UNKNOWN = -1000 }
}

class LumoNotificationListener : NotificationListenerService() {
    private val banners = BannerMemory()
    private val ingress = NativeNoticeIngress()
    private val writer = ScheduledThreadPoolExecutor(1, { task ->
        Thread({
            runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND) }
            task.run()
        }, "lumo-notifications").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
        }
    }).apply { removeOnCancelPolicy = true }

    private var pendingMindCheck: java.util.concurrent.ScheduledFuture<*>? = null

    // Work is local and snapshot-based, so reconnect reconciles a missed post without replaying a phone action.
    private fun scheduleMindCheck(source: String? = null) {
        if (source != null && source !in UiConfigStore.shared(filesDir).state.value.config.nativeNoticeWorkflows) return
        if (pendingMindCheck?.isDone == false) {
            // Keep one trailing sample. A burst never queues one executor job per notification.
            pendingMindCheck?.cancel(false)
        }
        pendingMindCheck = writer.schedule({
            if (connected === this) MindLocalCheckpoint.reconcile(this)
        }, 350, java.util.concurrent.TimeUnit.MILLISECONDS)
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        connected = this
        LumoBanners.apply(this)
        scheduleMindCheck()
        LumoBus.publish("notification.feed.changed")
    }

    override fun onListenerDisconnected() {
        releaseFeed()
        super.onListenerDisconnected()
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        launcherCueGate.notificationChanged(sbn.key)
        banners.forget(sbn.key)
        if (ingress.removed(sbn.key, feedItem(sbn))) {
            if (sbn.user == Process.myUserHandle()) scheduleMindCheck(sbn.packageName)
            LumoBus.publish("notification.removed", "key" to sbn.key, "pkg" to sbn.packageName)
        } else LumoBus.invalidateDisplay(NativeNoticeIngress.DISPLAY_CHANGED)
    }

    // Android can return null (or throw) if the listener isn't bound. That's not a successful empty read.
    private fun readNativeItems(): List<LumoNotificationItem>? = runCatching {
        activeNotifications?.mapNotNull(::feedItem)?.sortedByDescending { it.postTime }
    }.getOrNull()

    fun activeFeedItems(): List<LumoNotificationItem> = readNativeItems().orEmpty()

    /** One notification as Lumo reads it (the Inbox, Home and banners); null for Lumo's own posts and group summaries. */
    private fun feedItem(sbn: StatusBarNotification): LumoNotificationItem? {
            val notification = sbn.notification
            val test = sbn.packageName == packageName && sbn.tag?.startsWith(DEBUG_TEST_TAG_PREFIX) == true
            if ((sbn.packageName == packageName && !test) || !NotificationCapture.isChild(notification.flags)) return null
            val extras = notification.extras
            val appKey = if (test) extras.getString(EXTRA_TEST_APP_KEY).orEmpty().ifBlank { packageName } else sbn.packageName
            val app = if (test) extras.getString(EXTRA_TEST_APP_LABEL).orEmpty().ifBlank { appKey } else runCatching {
                packageManager.getApplicationLabel(packageManager.getApplicationInfo(sbn.packageName, 0)).toString()
            }.getOrDefault(sbn.packageName)
            val iconPackage = if (test) extras.getString(EXTRA_TEST_ICON_PACKAGE).orEmpty().ifBlank { packageName } else sbn.packageName
            val ongoing = notification.flags and (Notification.FLAG_ONGOING_EVENT or Notification.FLAG_FOREGROUND_SERVICE) != 0
            val ranking = Ranking().takeIf { currentRanking?.getRanking(sbn.key, it) == true }
            // The shell's "[Test]" posts stand in for an app (docs/RULES.md "Real data"), so they're read like one, not as Android's own.
            val appFlags = if (test || sbn.packageName == TestData.SHELL_PACKAGE) 0 else runCatching { packageManager.getApplicationInfo(sbn.packageName, 0).flags }.getOrDefault(0)
            val style = runCatching { androidx.core.app.NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(notification) }.getOrNull()
            val latest = style?.messages?.lastOrNull()
            val group = style?.isGroupConversation == true
            return LumoNotificationItem(
                key = sbn.key,
                packageName = appKey,
                app = app,
                title = NotificationText.sender(extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()),
                // The newest message rather than a count: a person row shows what they said.
                text = NotificationText.clean(
                    extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty(),
                    (latest?.text ?: extras.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: extras.getCharSequence(Notification.EXTRA_TEXT) ?: extras.getCharSequence(Notification.EXTRA_SUB_TEXT))?.toString().orEmpty()
                ),
                postTime = sbn.postTime,
                sourceMessageAt = latest?.timestamp?.takeIf { it > 0 },
                outgoingMessage = latest != null && latest.person == null,
                canReply = textReplyAction(sbn) != null,
                iconPackageName = iconPackage,
                ongoing = ongoing,
                canOpen = notification.contentIntent != null,
                debugTest = test,
                secret = notification.visibility == Notification.VISIBILITY_SECRET || ranking?.channel?.lockscreenVisibility == Notification.VISIBILITY_SECRET,
                category = notification.category ?: Notification.CATEGORY_TRANSPORT.takeIf { extras.containsKey(Notification.EXTRA_MEDIA_SESSION) },
                importance = ranking?.importance ?: LumoNotificationItem.IMPORTANCE_UNKNOWN,
                hasPeople = extras.containsKey(Notification.EXTRA_PEOPLE_LIST) || extras.containsKey(Notification.EXTRA_MESSAGES),
                systemApp = appFlags and ApplicationInfo.FLAG_SYSTEM != 0 && appFlags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP == 0,
                sender = latest?.person?.name?.toString()?.takeIf(String::isNotBlank),
                conversation = style?.conversationTitle?.toString()?.takeIf { group && it.isNotBlank() },
                personUris = (style?.messages.orEmpty().mapNotNull { it.person?.uri } + peopleUris(extras)).distinct().take(4),
                actions = notification.actions.orEmpty().filter { it.remoteInputs.isNullOrEmpty() && !it.title.isNullOrBlank() }.map { it.title.toString() },
                media = extras.containsKey(Notification.EXTRA_MEDIA_SESSION),
                progress = extras.getInt(Notification.EXTRA_PROGRESS, 0),
                progressMax = extras.getInt(Notification.EXTRA_PROGRESS_MAX, 0),
                indeterminate = extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE, false),
                chronometer = extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER, false),
                whenMillis = notification.`when`,
                countDown = extras.getBoolean(EXTRA_CHRONOMETER_COUNT_DOWN, false)
            )
    }

    private fun classifyFeedItems(): List<LumoNotificationItem> {
        val items = (activeFeedItems() + WebMessages.feedItems(this)).sortedByDescending { it.postTime }
        return items
    }

    private fun exactPost(item: LumoNotificationItem): StatusBarNotification? = getActiveNotifications(arrayOf(item.key))?.singleOrNull { sbn ->
        feedItem(sbn)?.let { NotificationTap.revision(it) == NotificationTap.revision(item) } == true
    }

    fun dismissItem(key: String): Boolean = runCatching {
        if (activeNotifications.orEmpty().none { it.key == key }) return false
        cancelNotification(key)
        true
    }.getOrDefault(false)

    /** Runs the app's own action with this label (a text pill such as Mark as read). User tap only. */
    private fun actionItem(item: LumoNotificationItem, label: String): Boolean = runCatching {
        if (phoneLocked()) return false
        val sbn = exactPost(item) ?: return false
        if (feedItem(sbn)?.let(NotificationTap::providerOnly) != false) return false
        val action = sbn.notification.actions.orEmpty().singleOrNull { it.remoteInputs.isNullOrEmpty() && it.title?.toString() == label && it.actionIntent?.creatorPackage == sbn.packageName } ?: return false
        action.actionIntent.send()
        true
    }.getOrDefault(false)

    /** System snooze: Android hides it and re-posts it after [durationMs]. */
    fun snoozeItem(key: String, durationMs: Long): Boolean = runCatching {
        if (activeNotifications.orEmpty().none { it.key == key }) return false
        snoozeNotification(key, durationMs.coerceAtLeast(60_000L))
        true
    }.getOrDefault(false)

    private fun peopleUris(extras: Bundle): List<String> = runCatching {
        @Suppress("DEPRECATION")
        extras.getParcelableArrayList<android.app.Person>(Notification.EXTRA_PEOPLE_LIST).orEmpty().mapNotNull { it.uri }
    }.getOrDefault(emptyList())

    private fun textReplyAction(sbn: StatusBarNotification): Notification.Action? = sbn.notification.actions.orEmpty().singleOrNull {
        it.actionIntent?.creatorPackage == sbn.packageName && it.remoteInputs?.singleOrNull()?.allowFreeFormInput == true &&
            (it.semanticAction == Notification.Action.SEMANTIC_ACTION_REPLY ||
                (it.semanticAction == Notification.Action.SEMANTIC_ACTION_NONE && it.title?.toString().equals("Reply", ignoreCase = true)))
    }

    private fun replyItem(review: InboxReply): Boolean = runCatching {
        if (phoneLocked() || review.web || !review.reviewing || !InboxReply.shareable(review.text)) return false
        val sbn = activeNotifications.orEmpty().singleOrNull { it.key == review.item.key } ?: return false
        if (feedItem(sbn)?.let(review::matches) != true) return false
        val action = textReplyAction(sbn) ?: return false
        val inputs = action.remoteInputs ?: return false
        val fillIn = Intent()
        val results = Bundle().apply { putCharSequence(inputs.single().resultKey, review.text) }
        RemoteInput.addResultsToIntent(inputs, fillIn, results)
        action.actionIntent.send(this, 0, fillIn)
        true
    }.getOrDefault(false)

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        val ranking = Ranking().takeIf { currentRanking?.getRanking(sbn.key, it) == true }
        val kind = BannerPolicy.nativeKind(sbn.notification.fullScreenIntent != null, sbn.notification.category)
        if (kind != NativeBannerKind.ORDINARY || (ranking?.importance ?: 0) >= 4) {
            // Fixed metadata only: enough to correlate SystemUI/edge logs without copying a notification.
            LumoLog.record(LogEvent.NATIVE_BANNER_POST, state = kind, count = ranking?.importance,
                flag = LumoBanners.isEnabled(this), code = if (LumoBanners.nativeHeadsUpOn(this)) 1 else 0)
        }
        launcherCueGate.notificationChanged(sbn.key)
        if (sbn.packageName == packageName) {
            // Lumo's own posts are never indexed; debug test fixtures still refresh the Inbox.
            if (sbn.tag?.startsWith(DEBUG_TEST_TAG_PREFIX) == true) LumoBus.publish("notification.feed.changed")
            return
        }
        if (!NotificationCapture.isChild(sbn.notification.flags)) return
        // A duplicate or an ongoing device status still redraws the UI, but is not a new
        // notification input for the Mind, Email refresh, or a classifier.
        if (ingress.posted(feedItem(sbn))) {
            LumoBus.publish("notification.posted", "key" to sbn.key, "pkg" to sbn.packageName)
            if (sbn.user == Process.myUserHandle()) scheduleMindCheck(sbn.packageName)
            if (sbn.notification.category == Notification.CATEGORY_EMAIL) ConnectorScheduler.onMailEvent(this)
        } else LumoBus.invalidateDisplay(NativeNoticeIngress.DISPLAY_CHANGED)

        val flags = sbn.notification.flags
        if (flags and Notification.FLAG_ONGOING_EVENT != 0) return
        // No raw pop-ups (NOTIF-2/3/4): with Lumo banners on, Android's heads-up is off and Lumo pops up only what
        // its triage says needs you now (BannerPolicy), once per post (BannerMemory). Calls/alarms keep their own screen.
        if (!BannerOverlay.candidate(this, sbn, currentRanking)) return
        val alertOnce = flags and Notification.FLAG_ONLY_ALERT_ONCE != 0
        writer.execute {
            runCatching {
                val item = feedItem(sbn) ?: return@runCatching
                val config = kotlinx.coroutines.runBlocking { UiConfigStore.shared(filesDir).load().config }
                val pops = BannerPolicy.interrupts(item, System.currentTimeMillis(), InboxPreferences.read(this), TestData.shown(this),
                    UiConfigStore.all(this, config), config.notificationRules[item.packageName] ?: UiNotificationMode.NORMAL)
                if (pops && banners.fresh(item, alertOnce)) BannerOverlay.show(this, item)
            }.onFailure { LumoLog.record(LogEvent.NOTIFICATION_SAVE_FAILED, failure = it) }
        }
    }

    private fun releaseFeed() {
        ingress.clear()
        if (connected === this) {
            launcherCueGate.invalidate { it is LauncherEvidenceId.Notification }
            connected = null
            LumoBus.publish("notification.feed.changed") // Withdraw listener-derived Home cues too.
        }
    }

    override fun onDestroy() {
        releaseFeed()
        pendingMindCheck?.cancel(false)
        writer.shutdown()
        super.onDestroy()
    }

    companion object {
        const val DEBUG_TEST_TAG_PREFIX = "lumo.debug.test."
        const val EXTRA_TEST_APP_KEY = "lumo.debug.app_key"
        const val EXTRA_TEST_APP_LABEL = "lumo.debug.app_label"
        const val EXTRA_TEST_ICON_PACKAGE = "lumo.debug.icon_package"
        /** Notification.EXTRA_CHRONOMETER_COUNT_DOWN is public only from API 31; the key is the same on 29. */
        private const val EXTRA_CHRONOMETER_COUNT_DOWN = "android.chronometerCountDown"
        @Volatile private var connected: LumoNotificationListener? = null

        /** IO: get the content intent of this exact active post, never the newest post for a reused key. */
        internal fun cueIntent(evidence: LauncherEvidenceId.Notification) = connected?.getActiveNotifications(arrayOf(evidence.key))
            ?.singleOrNull { evidence.isRevision(it.key, it.postTime) }?.notification?.contentIntent

        fun isConnected(): Boolean = connected != null
        fun requestRebind(context: android.content.Context) {
            runCatching { NotificationListenerService.requestRebind(ComponentName(context, LumoNotificationListener::class.java)) }
        }
        fun reconcileActiveNotifications() { LumoBus.publish("notification.feed.changed") }
        fun feedItems(): List<LumoNotificationItem> = connected?.activeFeedItems().orEmpty()
        /** Inbox and Home share the local read model; Lock and cloud context keep their separate policies. */
        internal fun classifiedFeedItems(): List<LumoNotificationItem> = connected?.classifyFeedItems().orEmpty()
        internal fun inboxFeed(context: android.content.Context) =
            (connected?.activeFeedItems().orEmpty() + WebMessages.feedItems(context)).sortedByDescending { it.postTime }
        /** NC alone needs to distinguish a confirmed empty read from a web-only fallback. No rebind or grant request. */
        internal fun inboxSnapshot(context: android.content.Context): Pair<PhoneInboxSource, List<LumoNotificationItem>> {
            val grant = runCatching {
                context.getSystemService(android.app.NotificationManager::class.java)?.isNotificationListenerAccessGranted(
                    ComponentName(context, LumoNotificationListener::class.java))
            }.getOrNull()
            val web = WebMessages.feedItems(context)
            val listener = connected
            val native = if (grant == true && listener != null) listener.readNativeItems()?.takeIf { connected === listener } else null
            val source = PhoneInboxSource.afterRead(grant, native != null)
            return source to (native.orEmpty() + web).sortedByDescending { it.postTime }
        }

        /** Read only the current Android user's active native posts; no web cache, rebind or capability use. */
        internal fun workflowNativeSnapshot(context: android.content.Context): List<LumoNotificationItem>? {
            if (context.phoneLocked()) return null
            val listener = connected ?: return null
            return runCatching {
                if (!context.getSystemService(android.app.NotificationManager::class.java)
                    .isNotificationListenerAccessGranted(ComponentName(context, LumoNotificationListener::class.java))) return null
                listener.activeNotifications?.filter { it.user == android.os.Process.myUserHandle() }?.mapNotNull(listener::feedItem)
                    ?.takeIf { connected === listener && !context.phoneLocked() }
            }.getOrNull()
        }

        internal fun understoodNativeItems(): List<LumoNotificationItem> = feedItems()
        /** Resolve exactly one live row on IO. Looking up a detail never schedules classification or a web sync. */
        internal fun detailItem(context: android.content.Context, key: String): LumoNotificationItem? {
            if (context.phoneLocked()) return null
            val raw = if (WebMessages.owns(key)) WebMessages.currentItem(context, key) else {
                val listener = connected ?: return null
                if (!listener.getSystemService(android.app.NotificationManager::class.java)
                        .isNotificationListenerAccessGranted(ComponentName(listener, LumoNotificationListener::class.java))) return null
                listener.getActiveNotifications(arrayOf(key))?.singleOrNull()?.let(listener::feedItem)
            } ?: return null
            return raw
        }

        /**
         * Read-only local capability for an already selected native notification. No history file,
         * content URI access, new grant, model, or cross-notification lookup. Run on IO.
         */
        internal fun recentThread(context: android.content.Context, item: LumoNotificationItem,
                                  config: UiConfig, rules: InboxRules): RecentNotificationThread.Partial? = runCatching {
            if (context.phoneLocked() || item.isWebPreview || NotificationTap.providerOnly(item)) return null
            val listener = connected ?: return null
            fun allowed() = connected === listener && !context.phoneLocked() &&
                listener.getSystemService(android.app.NotificationManager::class.java)
                    .isNotificationListenerAccessGranted(ComponentName(listener, LumoNotificationListener::class.java))
            if (!allowed()) return null
            val post = listener.exactPost(item)?.takeIf { it.user == android.os.Process.myUserHandle() } ?: return null
            val notification = post.notification
            if (notification.extras?.getString(Notification.EXTRA_TEMPLATE) != Notification.MessagingStyle::class.java.name) return null
            val live = listener.feedItem(post) ?: return null
            if (NotificationTap.selected(live, NotificationTap.revision(item), config, rules, System.currentTimeMillis()) == null ||
                NotificationTap.providerOnly(live)) return null
            fun androidx.core.app.NotificationCompat.MessagingStyle.Message.project() =
                RecentNotificationThread.Posted(text?.toString(), person?.name?.toString(), timestamp,
                    dataMimeType != null || dataUri != null)
            fun read(sbn: StatusBarNotification): RecentNotificationThread.Partial? {
                val current = listener.feedItem(sbn) ?: return null
                if (NotificationTap.providerOnly(current)) return null
                val style = androidx.core.app.NotificationCompat.MessagingStyle
                    .extractMessagingStyleFromNotification(sbn.notification) ?: return null
                return RecentNotificationThread.preceding(item, current,
                    style.messages.takeLast(RecentNotificationThread.MAX_POSTED_ROWS).map { it.project() },
                    style.historicMessages.takeLast(RecentNotificationThread.MAX_POSTED_ROWS).map { it.project() },
                    canRead = allowed())
            }
            val view = read(post) ?: return null
            // Also compare visible earlier turns if a replacement kept the same latest text/revision.
            val after = listener.exactPost(live)?.takeIf { it.user == post.user } ?: return null
            view.takeIf { allowed() && read(after) == view && allowed() }
        }.getOrNull()

        internal fun openProvider(context: android.content.Context, item: LumoNotificationItem): Boolean = runCatching {
            if (context.phoneLocked() || NotificationTap.providerOnly(item)) return false
            if (item.isWebPreview) return WebMessages.open(context, item.key, expected = item)
            val sbn = connected?.exactPost(item) ?: return false
            // Only the selected post's content intent; never a notification button or an app fallback.
            val intent = sbn.notification.contentIntent ?: return false
            val activity = android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.S || intent.isActivity
            if (!NotificationTap.exactContentEligible(intent.creatorPackage, sbn.packageName, activity, providerOnly = false)) return false
            if (context.phoneLocked()) return false
            intent.send()
            true
        }.getOrDefault(false)

        /** The default app is a separate, honestly labelled user action, not an exact open. */
        internal fun openProviderApp(context: android.content.Context, item: LumoNotificationItem): Boolean = runCatching {
            if (context.phoneLocked() || item.isWebPreview) return false
            val sbn = connected?.exactPost(item) ?: return false
            val launch = context.packageManager.getLaunchIntentForPackage(sbn.packageName) ?: return false
            if (context.phoneLocked()) return false
            context.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        }.getOrDefault(false)

        internal fun dismissExact(context: android.content.Context, item: LumoNotificationItem): Boolean = runCatching {
            if (context.phoneLocked() || item.ongoing) return false
            if (item.isWebPreview) return WebMessages.dismiss(context, item.key, expected = item)
            val listener = connected ?: return false
            val sbn = listener.exactPost(item) ?: return false
            listener.cancelNotification(sbn.key)
            true
        }.getOrDefault(false)
        fun dismiss(key: String): Boolean = if (WebMessages.owns(key)) connected?.let { WebMessages.dismiss(it, key) } == true else connected?.dismissItem(key) == true
        // Only an explicitly reviewed native notification can reach a PendingIntent. No web fallback.
        internal fun reply(review: InboxReply): Boolean = !review.web && connected?.replyItem(review) == true
        internal fun action(item: LumoNotificationItem, label: String): Boolean = !item.isWebPreview && connected?.actionItem(item, label) == true
        fun snooze(key: String, durationMs: Long): Boolean = if (WebMessages.owns(key)) connected?.let { WebMessages.snooze(it, key, durationMs) } == true else connected?.snoozeItem(key, durationMs) == true
    }
}

/** Notification text as Lumo shows it everywhere (Inbox, banner, Home, the History index). Pure. */
internal object NotificationText {
    private val bareAddress = Regex("""^\s*<?[\w.+-]+@([\w-]+(?:\.[\w-]+)+)>?\s*$""")

    /** R15: a title that is only an email address ("return@amazon.com") reads as its brand ("Amazon"). */
    fun sender(title: String): String {
        val host = bareAddress.find(title)?.groupValues?.get(1)?.lowercase() ?: return title
        val labels = host.split('.')
        val country = labels.size >= 3 && labels.last().length == 2 && labels[labels.size - 2] in setOf("co", "com", "org", "net", "ac")
        val brand = labels[labels.size - if (country) 3 else 2]
        return brand.replaceFirstChar { it.titlecase() }
    }

    private val space = Regex("\\s+")

    /**
     * Q24: says each line once. Gmail's big text is "Subject\nSubject Body…", so the card read the subject
     * twice: a line repeated, or one another line extends (or truncates with "…"), keeps only the longer
     * copy. A first line that is just the title is dropped when more follows.
     */
    fun clean(title: String, raw: String): String {
        val lines = raw.lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (lines.size < 2) return raw.trim()
        val kept = mutableListOf<String>()
        for (line in lines) {
            val key = line.squash()
            if (kept.any { it.squash().startsWith(key) }) continue
            kept.removeAll { key.startsWith(it.squash()) }
            kept += line
        }
        if (kept.size > 1 && kept.first().squash() == title.squash()) kept.removeAt(0)
        return kept.joinToString("\n")
    }

    private fun String.squash(): String = lowercase().replace(space, " ").trimEnd('\u2026', '.', ' ')
}
