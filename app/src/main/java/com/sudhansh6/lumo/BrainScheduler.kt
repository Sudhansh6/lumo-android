package com.sudhansh6.lumo

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** Foreground refresh starts the run directly. Only automatic and legacy work goes through WorkManager. */
object BrainScheduler {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    fun runNow(context: Context) {
        val app = context.applicationContext
        // Claim the shared run before returning to the tap handler; BrainRunner moves all I/O off the UI thread.
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            BrainRunner.run(app, ensureFresh = false, priority = GeminiPriority.USER, origin = UsageOrigin.USER)
        }
    }

    fun enqueuePeriodic(context: Context) = OrchestratorRuntime.scheduleNightlyViewComposer(context)
    fun ensureFresh(context: Context) = OrchestratorRuntime.ensureViewComposerFresh(context)
    fun refresh(context: Context) = OrchestratorRuntime.requestViewComposer(context)
}
