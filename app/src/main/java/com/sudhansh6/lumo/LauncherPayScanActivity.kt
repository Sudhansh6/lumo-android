package com.sudhansh6.lumo

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Private, transient surface. Neither frames nor a payment request enter saved state, intents to Lumo, or logs. */
class LauncherPayScanActivity : ComponentActivity() {
    internal companion object { const val PREFERRED = "preferred_handler" }

    private sealed interface Page {
        data object Ready : Page
        class Scanning(val preview: PreviewView) : Page
        class Review(val request: UpiPayRequest) : Page
        class Error(val message: String) : Page
    }

    private var page by mutableStateOf<Page>(Page.Ready)
    private var scanner: LocalPayQrScanner? = null
    private var resumed = false
    private var askingPermission = false
    private var startWhenFocused = false
    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (askingPermission) {
            askingPermission = false
            if (granted) { startWhenFocused = true; startIfReady() }
            else page = Page.Error("Camera access is needed to scan. If access is blocked, allow Camera in Settings.")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            window.decorView.importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
        }
        window.decorView.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        if (phoneLocked()) { finish(); return }
        setContent { LumoTheme { Screen(page) } }
    }

    private fun scanTapped() {
        if (!resumed || !canOpenCue() || askingPermission) return
        if (hasCameraPermission()) { startWhenFocused = true; startIfReady() } else {
            askingPermission = true
            permission.launch(Manifest.permission.CAMERA)
        }
    }

    private fun hasCameraPermission() = checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    private fun startIfReady() {
        // A permission result may arrive before the system returns window focus to us.
        if (!startWhenFocused || !resumed || !canOpenCue()) return
        startWhenFocused = false
        if (!hasCameraPermission()) { page = Page.Error("Camera access is needed to scan."); return }
        val view = PreviewView(this).apply { implementationMode = PreviewView.ImplementationMode.COMPATIBLE }
        val scan = Page.Scanning(view)
        page = scan
        scanner = LocalPayQrScanner(this, onRead = { request ->
            if (page === scan) {
                stopCamera()
                page = when {
                    !resumed || !canOpenCue() -> Page.Ready
                    request == null -> Page.Error("This isn’t a supported one-time UPI payment code.")
                    else -> Page.Review(request)
                }
            }
        }, onFailure = {
            if (page === scan) { stopCamera(); page = Page.Error("The camera is unavailable.") }
        })
        scanner?.start(view)
    }

    private fun stopCamera() { scanner?.close(); scanner = null }

    private fun clearSensitivePage() {
        stopCamera()
        if (page is Page.Scanning || page is Page.Review) page = Page.Ready
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        if (phoneLocked()) finish() else startIfReady()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) clearSensitivePage() else if (phoneLocked()) finish() else startIfReady()
    }

    override fun onPause() {
        resumed = false
        startWhenFocused = false
        clearSensitivePage()
        super.onPause()
    }

    override fun onStop() {
        askingPermission = false
        startWhenFocused = false
        super.onStop()
    }

    override fun onDestroy() { stopCamera(); super.onDestroy() }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.flags and (MotionEvent.FLAG_WINDOW_IS_OBSCURED or MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED) != 0) return false
        return super.dispatchTouchEvent(ev)
    }

    @Composable
    private fun Screen(current: Page) {
        Column(Modifier.fillMaxSize().background(LumoPalette.Canvas).systemBarsPadding().padding(LumoSpace.inset),
            verticalArrangement = Arrangement.spacedBy(LumoSpace.small)) {
            Text(if (current is Page.Review) "Review payment" else "Scan to pay", style = LumoType.largeTitle, color = LumoPalette.Label)
            when (current) {
                is Page.Scanning -> {
                    Text("Point the camera at a UPI QR code.", style = LumoType.body, color = LumoPalette.Label2)
                    AndroidView(factory = { current.preview }, modifier = Modifier.fillMaxWidth().weight(1f))
                }
                is Page.Review -> Review(current, Modifier.weight(1f))
                else -> {
                    Text(if (current is Page.Error) current.message else "Scan a UPI QR code on this phone, then review it before opening a payment app.",
                        style = LumoType.body, color = LumoPalette.Label2)
                    Spacer(Modifier.weight(1f))
                    LumoComponents.PillButton(if (current is Page.Error) "Try again" else "Scan QR code",
                        LumoComponents.PillVariant.Primary, ::scanTapped, Modifier.fillMaxWidth())
                }
            }
            LumoComponents.PillButton(if (current is Page.Review) "Don’t open" else "Close", LumoComponents.PillVariant.Quiet,
                { finish() }, Modifier.fillMaxWidth())
        }
    }

    @Composable
    private fun Review(review: Page.Review, modifier: Modifier) {
        val request = review.request
        var refresh by remember(review) { mutableStateOf(0) }
        var apps by remember(review) { mutableStateOf<List<UpiHandler>?>(null) }
        LaunchedEffect(review, refresh) {
            val preferred = intent.getStringExtra(PREFERRED).orEmpty()
            apps = withContext(Dispatchers.IO) { UpiHandler.installed(this@LauncherPayScanActivity, request, preferred) }
        }
        BoxWithConstraints(modifier.fillMaxWidth()) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = maxHeight),
                verticalArrangement = Arrangement.SpaceBetween) {
                LumoComponents.InsetGroup {
                    request.name?.let { LumoComponents.ListRow(it, subtitle = "Name in QR code", divider = true) }
                    LumoComponents.ListRow(request.address, subtitle = "Payee UPI ID", divider = true)
                    val amount = request.amount?.let { "$it ${request.currency}" }
                        ?: request.currency?.let { "Not specified · $it" } ?: "Amount and currency not specified"
                    LumoComponents.ListRow(amount, subtitle = "Amount in QR code", divider = request.note != null)
                    request.note?.let { LumoComponents.ListRow(it, subtitle = "Payment note") }
                }
                Column(Modifier.padding(top = LumoSpace.section), verticalArrangement = Arrangement.spacedBy(LumoSpace.small)) {
                    Text("Check the payee and amount. Choose an app to review and confirm payment there.",
                        style = LumoType.subhead, color = LumoPalette.Label2)
                    if (refresh > 0) Text("That app couldn’t open this payment.", style = LumoType.subhead, color = LumoPalette.Label2)
                    val choices = apps
                    if (choices != null) {
                        if (choices.isEmpty()) Text("No supported payment app is available.", style = LumoType.body, color = LumoPalette.Label2)
                        else LumoComponents.InsetGroup {
                            choices.forEachIndexed { index, app ->
                                LumoComponents.ListRow("Open in ${app.title}", titleColor = LumoPalette.Tint, chevron = true,
                                    divider = index != choices.lastIndex, onClick = {
                                        if (page === review && resumed && canOpenCue()) {
                                            if (app.openReviewed(this@LauncherPayScanActivity, request)) finish() else refresh++
                                        }
                                    })
                            }
                        }
                    }
                }
            }
        }
    }
}
