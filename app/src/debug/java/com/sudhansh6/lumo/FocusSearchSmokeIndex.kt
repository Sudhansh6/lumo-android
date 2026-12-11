package com.sudhansh6.lumo

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import kotlin.concurrent.thread

/** Shell-only index fixture; does not mutate a normal installation or open Notes to trigger a migration. */
class FocusSearchSmokeIndex : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        if (Build.HARDWARE !in setOf("ranchu", "goldfish")) return
        val result = goAsync()
        thread(name = "lumo-focus-smoke-index") {
            try {
                val pageIds = setOf("p-hero-harbor-booking", "p-hero-summit-booking")
                val pages = NoteStore.allPages(app).filter { it.id in pageIds }
                if (pages.map { it.id }.toSet() != pageIds ||
                    FocusStore.list(app).any { it.id !in setOf("hero-harbor", "hero-summit", FocusStore.LEGACY_WORK_ID) }) return@thread
                pages.forEach { indexPage(app, it) }
                FocusRuntime.invalidateEvidence("notes")
                result.setResultCode(Activity.RESULT_OK)
            } finally {
                result.finish()
            }
        }
    }
}
