@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package com.sudhansh6.lumo

import android.app.Activity
import android.app.Application
import android.os.Bundle
import androidx.compose.foundation.gestures.AnchoredDraggableState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull

/**
 * The surface in front, for `LogEvent.SURFACE_SHOWN` (docs/gesture-check.sh reads the last one).
 * A fixed enum only: no titles, ids or content ever reach this log.
 * INBOX is Lumo's notification center, CONTROL is Lumo Control.
 */
internal enum class Surface { HOME, ASK, SEARCH, NOTES, INBOX, CONTROL, SETTINGS, LIVE, CAPTURE }

internal object SurfaceLog {
    /**
     * The shell's visible surface, top layer first (shade > Notes sheet > route > pager page), or
     * null while something is still moving or the front is a screen outside the enum (Apps, Activity).
     */
    fun shell(
        page: ShellPage?,
        notes: SheetValue?,
        shade: SheetValue?,
        shadeSurface: ShadeSurface,
        settingsRoute: Boolean,
        otherRoute: Boolean
    ): Surface? = when {
        page == null || notes == null || shade == null -> null
        shade == SheetValue.OPEN -> if (shadeSurface == ShadeSurface.CONTROLS) Surface.CONTROL else Surface.INBOX
        notes == SheetValue.OPEN -> Surface.NOTES
        settingsRoute -> Surface.SETTINGS
        otherRoute -> null
        else -> when (page) {
            ShellPage.HOME -> Surface.HOME
            ShellPage.ASK -> Surface.ASK
            ShellPage.SEARCH -> Surface.SEARCH
        }
    }

    /** Activities outside the shell that are a surface of their own. */
    fun activity(activity: Activity): Surface? = when (activity) {
        is LiveActivity -> Surface.LIVE
        is VoiceNoteActivity, is VideoNoteActivity -> Surface.CAPTURE
        else -> null
    }

    fun record(surface: Surface) = LumoLog.record(LogEvent.SURFACE_SHOWN, state = surface)

    /** Live and capture report on every resume; MainActivity's shell reports through [ReportShellSurface]. */
    fun register(app: Application) {
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(activity: Activity) { activity(activity)?.let(::record) }
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })
    }
}

/** A sheet's value once it has settled; null while a finger holds it or it animates. */
internal fun <T> AnchoredDraggableState<T>.settledOrNull(dragging: Boolean = false): T? =
    if (dragging || isAnimationRunning) null else settledValue

/**
 * Records the shell's surface each time it settles on a new one, and again on every resume (a Home
 * press pauses and resumes MainActivity, so the check always sees a fresh HOME after one).
 */
@Composable
internal fun ReportShellSurface(surface: () -> Surface?) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            snapshotFlow(surface).filterNotNull().distinctUntilChanged().collect(SurfaceLog::record)
        }
    }
}
