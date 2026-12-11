package com.sudhansh6.lumo

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.UserManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

class ConnectorEventReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            ACTION_SYNC_AFTER_LOGIN -> {
                val id = intent.getStringExtra(EXTRA_ID)?.takeIf(WebSourceIds::isSafe)
                if (id != null) ConnectorScheduler.syncAfterSignIn(context, id)
            }
            ACTION_VISIBLE_WEB_SNAPSHOT -> {
                val id = intent.getStringExtra(EXTRA_ID)?.takeIf(WebSourceIds::isSafe) ?: return
                val payload = intent.getStringExtra(EXTRA_WEB_SNAPSHOT)?.takeIf { it.length in 2..WebWatchSnapshot.MAX_PAYLOAD } ?: return
                val app = context.applicationContext
                val readerRevision = intent.getStringExtra(EXTRA_MESSAGE_READER_REVISION).orEmpty()
                val pending = goAsync()
                visibleReads.launch {
                    try {
                        withTimeoutOrNull(3_500) {
                            WebSyncLane.shared.run {
                                withContext(Dispatchers.IO) { runCatching { WebSources.acceptVisibleSnapshot(app, id, payload, readerRevision) } }
                            }
                        }
                    } finally { pending.finish() }
                }
            }
            // Screen events arrive via HookRuntime's runtime registration of this receiver (main process).
            Intent.ACTION_SCREEN_OFF -> LockSurface.onScreenOff(context)
            Intent.ACTION_USER_PRESENT, Intent.ACTION_SCREEN_ON -> {
                if (intent.action == Intent.ACTION_SCREEN_ON) LockSurface.onScreenOn(context)
                val userManager = context.getSystemService(UserManager::class.java)
                if (userManager?.isUserUnlocked != true) return
                ConnectorScheduler.ensureScheduled(context)
                ConnectorScheduler.syncIfDue(context)
            }
        }
    }

    companion object {
        private val visibleReads = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        const val ACTION_SYNC_AFTER_LOGIN = "com.sudhansh6.lumo.CONNECTOR_SYNC_AFTER_LOGIN"
        const val ACTION_VISIBLE_WEB_SNAPSHOT = "com.sudhansh6.lumo.CONNECTOR_VISIBLE_WEB_SNAPSHOT"
        const val EXTRA_ID = "connector.id"
        const val EXTRA_MESSAGE_READER_REVISION = "connector.message_reader_revision"
        const val EXTRA_WEB_SNAPSHOT = "connector.visible_snapshot"
    }
}
