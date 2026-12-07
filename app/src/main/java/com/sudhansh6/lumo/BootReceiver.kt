package com.sudhansh6.lumo

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_LOCKED_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED -> {
                LumoLog.record(LogEvent.KEY_WATCHER_BOOT)
                KeyWatcherService.start(context)
                BrainScheduler.enqueuePeriodic(context)
                if (intent.action != Intent.ACTION_LOCKED_BOOT_COMPLETED) {
                    SearchIndex.ensurePeriodicCatchUp(context)
                    LumoNotificationListener.requestRebind(context)
                    // If the listener is already bound, reconcile now; otherwise onListenerConnected does it.
                    LumoNotificationListener.reconcileActiveNotifications()
                }
            }
        }
    }
}
