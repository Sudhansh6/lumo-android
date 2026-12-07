package com.sudhansh6.lumo

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * The launcher activity. Home renders only through GenerativeSurface (H); this activity hosts the
 * shell and turns launcher intents (HOME key, banner → shade, debug extras) into shell requests.
 */
class MainActivity : ComponentActivity() {
    private var searchRequest by mutableStateOf<String?>(null)
    private var startSettingsRequest by mutableStateOf(false)
    private var shadeRequest by mutableStateOf<String?>(null)
    private var homeRequest by mutableStateOf(0)
    override fun onResume() {
        super.onResume()
        LumoBanners.apply(this)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        JankProbe.attach(this) // debug builds only: `adb logcat -s LumoJank`
        // Once at launch; KeepSystemBarsHidden re-hides only when Android actually brings the bars back.
        SystemBars.hide(window)
        if (BuildConfig.DEBUG && intent.getBooleanExtra("debug_show_when_locked", false)) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        }
        searchRequest = intent.getStringExtra("genui_search")
        shadeRequest = intent.getStringExtra(EXTRA_SHADE)
        startSettingsRequest = intent.getBooleanExtra(EXTRA_SETTINGS, false)
        LumoConfigStore.importExternal(this)
        KeyWatcherService.start(this)
        BrainScheduler.enqueuePeriodic(this)
        BrainScheduler.ensureFresh(this)
        if (BuildConfig.DEBUG && intent.getBooleanExtra("refresh", false)) BrainScheduler.refresh(this)
        // The theme's windowBackground covers launch (Lock → Home continuity); after the first frame the
        // shell paints every pixel itself, so the decor background would be one more full-screen pass.
        window.decorView.post { window.setBackgroundDrawable(null) }
        setContent {
            LumoTheme {
                KeepSystemBarsHidden(window)
                ShellScaffold(
                    onRefresh = { BrainScheduler.runNow(this) },
                    searchRequest = searchRequest,
                    startSettings = startSettingsRequest,
                    onSearchRequestHandled = { searchRequest = null },
                    onSettingsRequestHandled = { startSettingsRequest = false },
                    shadeRequest = shadeRequest,
                    onShadeRequestHandled = { shadeRequest = null },
                    homeRequest = homeRequest
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.action == Intent.ACTION_MAIN && intent.hasCategory(Intent.CATEGORY_HOME)) homeRequest++
        if (BuildConfig.DEBUG && intent.getBooleanExtra("debug_show_when_locked", false)) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        }
        if (intent.getBooleanExtra(EXTRA_SETTINGS, false)) startSettingsRequest = true
        intent.getStringExtra("genui_search")?.let { searchRequest = it }
        intent.getStringExtra(EXTRA_SHADE)?.let { shadeRequest = it }
        if (BuildConfig.DEBUG && intent.getBooleanExtra("refresh", false)) BrainScheduler.refresh(this)
        // Debug only (DebugHooks "route"): open a shell page or route the way the shade does.
        if (BuildConfig.DEBUG) intent.getStringExtra("route")?.let { LumoBus.publish("shell.route", "target" to it.take(20)) }
        // Debug only: phone checks seed Ask with a fixed neutral question instead of typing (no keystrokes to misroute).
        if (BuildConfig.DEBUG) intent.getStringExtra("ask_seed")?.let { LumoBus.publish("ask", "text" to it.take(200)) }
    }

    companion object {
        /** Opens Lumo's shade on arrival: [SHADE_NOTIFICATIONS] (a banner swiped down) or [SHADE_CONTROLS]. */
        const val EXTRA_SHADE = "com.sudhansh6.lumo.extra.SHADE"
        const val SHADE_NOTIFICATIONS = "notifications"
        const val SHADE_CONTROLS = "controls"
        /** Opens Lumo Settings on arrival (SET-2): Search's "Lumo settings" result and anything else that routes to it. */
        const val EXTRA_SETTINGS = "com.sudhansh6.lumo.extra.SETTINGS"

        fun notificationsIntent(context: android.content.Context): Intent = Intent(context, MainActivity::class.java)
            .putExtra(EXTRA_SHADE, SHADE_NOTIFICATIONS)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)

        fun settingsIntent(context: android.content.Context): Intent = Intent(context, MainActivity::class.java)
            .putExtra(EXTRA_SETTINGS, true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
    }
}
