package com.sudhansh6.lumo

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Person
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper

/**
 * Debug-only Lumo Inbox fixtures (acceptance b–e of docs/design/NOTIFICATION_CENTER.md): one of each
 * section, all posted by Lumo under the debug test tag, so the Inbox marks them "Test notification".
 * The person fixture's Reply goes to DebugHooks (it only logs DEBUG_REPLY): no message ever reaches
 * a real contact. adb shell am broadcast -n com.sudhansh6.lumo/.DebugHooks -a com.sudhansh6.lumo.DEBUG_HOOKS --es action post-inbox
 */
internal object InboxFixtures {
    private const val CHANNEL = "lumo.debug.inbox"
    private const val CHANNEL_LOW = "lumo.debug.inbox.low"
    private const val BASE_ID = 7_100

    private data class Fixture(
        val id: Int,
        val appKey: String,
        val appLabel: String,
        val title: String,
        val text: String,
        val category: String? = null,
        val low: Boolean = false,
        val ongoing: Boolean = false,
        val progress: Pair<Int, Int>? = null,
        val sender: String? = null,
        val reply: Boolean = false
    )

    private fun fixtures() = listOf(
        Fixture(1, "com.whatsapp", "WhatsApp", "Asha (test)", "Are we still on for 7? I can bring the projector.", Notification.CATEGORY_MESSAGE, sender = "Asha (test)", reply = true),
        Fixture(2, "com.samsung.android.dialer", "Phone", "Missed call", "Ravi (test)", "missed_call"),
        Fixture(3, "com.ubercab", "Uber", "Your driver is 4 min away", "Ramesh \u00b7 White Dzire \u00b7 KA 01 AB 1234", ongoing = true),
        Fixture(4, "in.amazon.mShop.android.shopping", "Amazon", "Shipped", "Your package with Noise earbuds has shipped."),
        Fixture(5, "com.android.chrome", "Chrome", "report.pdf", "Downloading \u00b7 2.1 of 5 MB", Notification.CATEGORY_PROGRESS, low = true, ongoing = true, progress = 42 to 100),
        Fixture(6, "com.snapwork.hdfc", "HDFC Bank", "HDFC Bank", "482913 is your OTP for login. Do not share it with anyone."),
        Fixture(7, "com.linkedin.android", "LinkedIn", "Priya viewed your profile", "See who else is looking."),
        Fixture(8, "com.linkedin.android", "LinkedIn", "5 new jobs for you", "Software Engineer roles in Bengaluru"),
        Fixture(9, "com.linkedin.android", "LinkedIn", "Your post got 12 reactions", "Keep the conversation going."),
        Fixture(10, "com.medium.reader", "Medium", "Daily Digest", "Three stories picked for you"),
        Fixture(11, "com.myntra.android", "Myntra", "Flat 60% off, today only", "Shop the sale", Notification.CATEGORY_PROMO, low = true),
        Fixture(12, "com.flipkart.android", "Flipkart", "Big Billion Days are back", "Early access starts now", Notification.CATEGORY_PROMO, low = true),
        Fixture(13, "com.flipkart.android", "Flipkart", "Prices dropped on your wishlist", "2 items are cheaper", Notification.CATEGORY_PROMO, low = true)
    )

    fun post(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Lumo debug inbox", NotificationManager.IMPORTANCE_DEFAULT))
        manager.createNotificationChannel(NotificationChannel(CHANNEL_LOW, "Lumo debug inbox (low)", NotificationManager.IMPORTANCE_LOW))
        fixtures().forEach { manager.notify(tag(it), BASE_ID + it.id, build(context, it)) }
        // One thing, one card: the same Amazon notification moves on 3 s later, so its card shows a timeline.
        Handler(Looper.getMainLooper()).postDelayed({
            val next = fixtures().first { it.id == 4 }.copy(title = "Out for delivery", text = "Your package with Noise earbuds is out for delivery. Arriving by 8 PM.")
            manager.notify(tag(next), BASE_ID + next.id, build(context, next))
        }, 3_000L)
        LumoLog.record(LogEvent.DEBUG_NOTIFICATIONS_POSTED, count = fixtures().size)
    }

    fun clear(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        fixtures().forEach { manager.cancel(tag(it), BASE_ID + it.id) }
        LumoLog.record(LogEvent.DEBUG_NOTIFICATIONS_CLEARED)
    }

    private fun tag(f: Fixture) = "${LumoNotificationListener.DEBUG_TEST_TAG_PREFIX}inbox.${f.appKey}.${f.id}"

    private fun build(context: Context, f: Fixture): Notification {
        val launch = Intent(context, MainActivity::class.java).apply {
            action = Intent.ACTION_MAIN
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        val builder = Notification.Builder(context, if (f.low) CHANNEL_LOW else CHANNEL)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(f.title)
            .setContentText(f.text)
            .setContentIntent(PendingIntent.getActivity(context, BASE_ID + f.id, launch, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
            .setOngoing(f.ongoing)
            .setAutoCancel(!f.ongoing)
            .addExtras(Bundle().apply {
                putString(LumoNotificationListener.EXTRA_TEST_APP_KEY, f.appKey)
                putString(LumoNotificationListener.EXTRA_TEST_APP_LABEL, f.appLabel)
                // The real app's icon when it's installed; AppIcon draws a blank badge otherwise.
                putString(LumoNotificationListener.EXTRA_TEST_ICON_PACKAGE, f.appKey)
            })
        f.category?.let(builder::setCategory)
        f.progress?.let { (value, max) -> builder.setProgress(max, value, false) }
        f.sender?.let { name ->
            val me = Person.Builder().setName("You").build()
            builder.setStyle(Notification.MessagingStyle(me).addMessage(f.text, System.currentTimeMillis(), Person.Builder().setName(name).build()))
        }
        if (f.reply) {
            // Mutable so RemoteInput can fill it; the target only logs (DebugHooks.ACTION_REPLY_RECEIVED).
            val reply = Intent(context, DebugHooks::class.java).putExtra(DebugHooks.EXTRA_ACTION, DebugHooks.ACTION_REPLY_RECEIVED)
            val mutable = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE else PendingIntent.FLAG_UPDATE_CURRENT
            val pending = PendingIntent.getBroadcast(context, BASE_ID + 100 + f.id, reply, mutable)
            builder.addAction(Notification.Action.Builder(android.R.drawable.ic_menu_send, "Reply", pending).addRemoteInput(RemoteInput.Builder("reply").setLabel("Reply").build()).build())
            builder.addAction(Notification.Action.Builder(android.R.drawable.ic_menu_view, "Mark as read", PendingIntent.getBroadcast(context, BASE_ID + 200 + f.id, reply, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)).build())
        }
        return builder.build()
    }
}
