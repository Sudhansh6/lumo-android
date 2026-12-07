package com.sudhansh6.lumo

import android.os.Build
import android.view.View
import android.view.Window
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.areNavigationBarsVisible
import androidx.compose.foundation.layout.areStatusBarsVisible
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle

/** Immersive-sticky on the shell window only. Android still owns transient edge reveals and the IME. */
internal object SystemBars {
    fun hide(window: Window) {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            // Swiped-in bars keep readable icons on the light scheme (R17).
            isAppearanceLightStatusBars = !LumoPalette.dark
            isAppearanceLightNavigationBars = !LumoPalette.dark
            hide(WindowInsetsCompat.Type.statusBars() or WindowInsetsCompat.Type.navigationBars())
        }
    }
}

internal object SystemBarsPolicy {
    @Suppress("DEPRECATION")
    private const val IMMERSIVE_FLAGS = View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION

    fun requestLost(flags: Int): Boolean = flags and IMMERSIVE_FLAGS != IMMERSIVE_FLAGS
    fun shouldHide(barsReturned: Boolean, imeVisible: Boolean, resumed: Boolean, focused: Boolean): Boolean =
        barsReturned && !imeVisible && resumed && focused
}

/**
 * One correction on a change of window state. On API 29 a dialog or keyboard may clear the decor's
 * hide request even without a new inset size. A transient reveal does not clear the sticky request.
 * Re-evaluate on focus return, not while the covering window owns input. No scheduled re-hide.
 */
@OptIn(ExperimentalLayoutApi::class)
@Suppress("DEPRECATION")
@Composable
internal fun KeepSystemBarsHidden(window: Window) {
    val decor = window.decorView
    val legacy = Build.VERSION.SDK_INT < Build.VERSION_CODES.R
    var lost by remember(decor) { mutableStateOf(legacy && SystemBarsPolicy.requestLost(decor.systemUiVisibility)) }
    DisposableEffect(decor) {
        if (legacy) decor.setOnSystemUiVisibilityChangeListener {
            // The callback mask contains only public visibility bits. Read the actual app request instead.
            lost = SystemBarsPolicy.requestLost(decor.systemUiVisibility)
        }
        onDispose { if (legacy) decor.setOnSystemUiVisibilityChangeListener(null) }
    }
    val barsVisible = WindowInsets.areStatusBarsVisible || WindowInsets.areNavigationBarsVisible
    val ime = WindowInsets.isImeVisible
    val state by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    val eligible = state.isAtLeast(Lifecycle.State.RESUMED)
    val focused = LocalWindowInfo.current.isWindowFocused
    // A sticky edge reveal overlays without persistent system-bar insets. Let Android end it.
    val returned = barsVisible || lost
    LaunchedEffect(window, returned, ime, eligible, focused) {
        // Focus can return without dispatching new visibility or inset values on One UI.
        val needsRestore = returned || (legacy && SystemBarsPolicy.requestLost(decor.systemUiVisibility))
        if (SystemBarsPolicy.shouldHide(needsRestore, ime, eligible, focused) && decor.hasWindowFocus()) {
            SystemBars.hide(window)
            if (legacy) lost = SystemBarsPolicy.requestLost(decor.systemUiVisibility)
        }
    }
}
