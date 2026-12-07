package com.sudhansh6.lumo

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle

/** Single debug-only entry point for route launches and synthetic notification fixtures. */
class DebugHooks : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (!BuildConfig.DEBUG) return
        when (intent.getStringExtra(EXTRA_ACTION)) {
            ACTION_ROUTE -> openRoute(context, intent.getStringExtra(EXTRA_ROUTE).orEmpty())
            ACTION_POST_NOTIFICATIONS -> postNotifications(context)
            ACTION_CLEANUP_NOTIFICATIONS -> clearNotifications(context)
            ACTION_REFRESH -> BrainScheduler.refresh(context)
            ACTION_REPLY_RECEIVED -> LumoLog.record(LogEvent.DEBUG_REPLY)
            ACTION_POST_INBOX -> InboxFixtures.post(context)
            ACTION_CLEANUP_INBOX -> InboxFixtures.clear(context)
        }
    }

    private fun postNotifications(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Lumo debug previews", NotificationManager.IMPORTANCE_DEFAULT))
        val fixtures = fixtures()
        fixtures.forEach { fixture ->
            val launch = Intent(context, MainActivity::class.java).apply {
                action = Intent.ACTION_MAIN
                putExtra("route", "notifications")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            val pending = PendingIntent.getActivity(context, fixture.id, launch, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            val builder = Notification.Builder(context, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle(fixture.title)
                .setContentText(fixture.text)
                .setContentIntent(pending)
                .setAutoCancel(true)
                .addExtras(Bundle().apply {
                    putString(LumoNotificationListener.EXTRA_TEST_APP_KEY, fixture.appKey)
                    putString(LumoNotificationListener.EXTRA_TEST_APP_LABEL, fixture.appLabel)
                    putString(LumoNotificationListener.EXTRA_TEST_ICON_PACKAGE, fixture.iconPackage)
                })
            if (fixture.canReply) {
                val replyIntent = Intent(context, DebugHooks::class.java).putExtra(EXTRA_ACTION, ACTION_REPLY_RECEIVED)
                val replyFlags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE else PendingIntent.FLAG_UPDATE_CURRENT
                val replyPendingIntent = PendingIntent.getBroadcast(context, 100 + fixture.id, replyIntent, replyFlags)
                val replyAction = Notification.Action.Builder(android.R.drawable.ic_menu_send, "Reply", replyPendingIntent)
                    .addRemoteInput(RemoteInput.Builder("reply").setLabel("Reply").build())
                    .build()
                builder.addAction(replyAction)
            }
            manager.notify(tag(fixture), fixture.id, builder.build())
        }
        LumoLog.record(LogEvent.DEBUG_NOTIFICATIONS_POSTED, count = fixtures.size)
        openRoute(context, "notifications")
    }

    private fun clearNotifications(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        fixtures().forEach { manager.cancel(tag(it), it.id) }
        LumoLog.record(LogEvent.DEBUG_NOTIFICATIONS_CLEARED)
    }

    private fun openRoute(context: Context, route: String) {
        val valid = route in DEBUG_ROUTES
        if (!valid) return
        val launch = Intent(context, MainActivity::class.java).apply {
            action = Intent.ACTION_MAIN
            putExtra("route", route)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        context.startActivity(launch)
    }

    private fun fixtures() = listOf(
        Fixture("messages", "Messages", "com.samsung.android.messaging", "Design review", "The first mock looks great.", 1, canReply = true),
        Fixture("messages", "Messages", "com.samsung.android.messaging", "Follow-up", "I’ll share the final copy soon.", 2),
        Fixture("browser", "Chrome", "com.android.chrome", "Download complete", "The sample report is ready.", 3)
    )

    private fun tag(fixture: Fixture) = "${LumoNotificationListener.DEBUG_TEST_TAG_PREFIX}${fixture.appKey}.${fixture.id}"

    private data class Fixture(
        val appKey: String,
        val appLabel: String,
        val iconPackage: String,
        val title: String,
        val text: String,
        val id: Int,
        val canReply: Boolean = false
    )

    companion object {
        const val ACTION = "com.sudhansh6.lumo.DEBUG_HOOKS"
        const val EXTRA_ACTION = "action"
        const val EXTRA_ROUTE = "route"
        const val ACTION_ROUTE = "route"
        const val ACTION_POST_NOTIFICATIONS = "post-notifications"
        const val ACTION_CLEANUP_NOTIFICATIONS = "cleanup-notifications"
        const val ACTION_REFRESH = "refresh"
        const val ACTION_REPLY_RECEIVED = "reply-received"
        const val ACTION_POST_INBOX = "post-inbox"
        const val ACTION_CLEANUP_INBOX = "cleanup-inbox"
        private const val CHANNEL = "lumo.debug.notification.previews"
        private const val TAG = "LumoDebugHooks"
        private val DEBUG_ROUTES = setOf("home", "ask", "notes", "search", "agents", "apps", "settings", "controls", "notifications", "live", "dialer")
    }
}
