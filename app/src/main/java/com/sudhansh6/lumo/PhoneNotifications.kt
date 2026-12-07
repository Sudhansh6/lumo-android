package com.sudhansh6.lumo

import android.Manifest
import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Person
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.content.ContextCompat

internal fun Context.phoneLocked(): Boolean = getSystemService(KeyguardManager::class.java)?.let { it.isKeyguardLocked || it.isDeviceLocked } ?: true

/** Neither the public nor the private version carries a name, number, query, or source text. */
internal object PhoneNotifications {
    private const val INCOMING = "phone_incoming"
    private const val ONGOING = "phone_ongoing"
    private const val ID = 48631
    private const val FLAGS = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT

    fun cancel(context: Context) { context.getSystemService(NotificationManager::class.java)?.cancel(ID) }

    @SuppressLint("MissingPermission") // Explicitly checked; the service remains usable without notifications.
    fun show(context: Context, call: CallControls): Boolean {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return false
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return false
        if (!manager.areNotificationsEnabled()) return false
        val channel = if (call.ringing) INCOMING else ONGOING
        manager.createNotificationChannel(NotificationChannel(channel, if (call.ringing) "Incoming calls" else "Ongoing calls",
            if (call.ringing) NotificationManager.IMPORTANCE_HIGH else NotificationManager.IMPORTANCE_LOW).apply {
            setSound(null, null); enableVibration(false); lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        })
        if (manager.getNotificationChannel(channel)?.importance == NotificationManager.IMPORTANCE_NONE) return false
        val open = PendingIntent.getActivity(context, 0, Intent(context, CallControlsActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP), FLAGS)
        fun action(action: PhoneAction): PendingIntent {
            val data = Uri.fromParts("lumo-call", call.id, null)
            // Answer opens the call window directly; never start an activity from a notification receiver.
            return if (action == PhoneAction.Answer) PendingIntent.getActivity(context, 0, Intent(context, CallControlsActivity::class.java)
                .setAction(action.name).setData(data).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP), FLAGS)
            else PendingIntent.getBroadcast(context, 0, Intent(context, PhoneActionReceiver::class.java).setAction(action.name).setData(data), FLAGS)
        }
        val label = if (call.ringing) "Incoming call" else "Ongoing call"
        val builder = Notification.Builder(context, channel).setSmallIcon(android.R.drawable.sym_action_call)
            .setCategory(Notification.CATEGORY_CALL).setVisibility(Notification.VISIBILITY_PUBLIC).setContentTitle(label)
            .setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true)
        if (call.ringing) builder.setFullScreenIntent(open, true)
        if (Build.VERSION.SDK_INT >= 31) {
            val generic = Person.Builder().setName("Phone call").build()
            builder.setStyle(if (call.ringing) Notification.CallStyle.forIncomingCall(generic, action(PhoneAction.Decline), action(PhoneAction.Answer))
                else Notification.CallStyle.forOngoingCall(generic, action(PhoneAction.End)))
        } else if (call.ringing) {
            builder.addAction(Notification.Action.Builder(null, "Decline", action(PhoneAction.Decline)).build())
            builder.addAction(Notification.Action.Builder(null, "Answer", action(PhoneAction.Answer)).build())
        } else builder.addAction(Notification.Action.Builder(null, "End call", action(PhoneAction.End)).build())
        return runCatching { manager.notify(ID, builder.build()); true }.getOrDefault(false)
    }
}

/** Not exported. A stale notification may only target its original Telecom call. */
class PhoneActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.data?.takeIf { it.scheme == "lumo-call" }?.schemeSpecificPart ?: return
        val action = when (intent.action) {
            PhoneAction.Decline.name -> PhoneAction.Decline
            PhoneAction.End.name -> PhoneAction.End
            else -> return
        }
        CallSession.act(id, action)
    }
}
