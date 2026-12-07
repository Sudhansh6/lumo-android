package com.sudhansh6.lumo

import android.os.Bundle
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import java.time.ZonedDateTime

/**
 * Debug-only, isolated process: Focus Home from synthetic [Test] Items through the production path
 * (HomeFloor.compose → HomeRenderer → GenUiPage). No user Home, index, providers or stores are read or written.
 * Tap the Focus card to enter its scope; its ⋯ (here standing in for the sheet's Exit focus) or Back leaves it.
 * `adb shell am start -n com.sudhansh6.lumo/.FocusFixtureActivity --ez scoped true` opens it scoped.
 */
class FocusFixtureActivity : ComponentActivity() {
    private companion object {
        val fixtureWebViewDirectory by lazy { WebView.setDataDirectorySuffix("focus-fixture") }
        const val ID = "focus-fixture"
        const val TITLE = "[Test] Pebble Lake trip"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        fixtureWebViewDirectory
        val now = ZonedDateTime.now()
        val at = now.toInstant().toEpochMilli()
        val hour = 3_600_000L
        val items = listOf(
            Item("n-hotel", "notification", app = "com.booking", from = "Booking", title = "[Test] Glass Slope hotel", text = "[Test] Check-in confirmed for Friday", at = at - hour),
            Item("n-maya", "notification", app = "com.whatsapp", from = "[Test] Maya", title = "[Test] Maya", text = "[Test] Can we move the design review?", at = at - 2 * hour),
            Item("c-flight", "calendar", title = "[Test] Flight ZZ 555 to Pebble Lake", at = at, start = at + 26 * hour, end = at + 29 * hour),
            Item("c-dentist", "calendar", title = "[Test] Dentist", at = at, start = at + 50 * hour, end = at + 51 * hour),
        )
        val skills = listOf(
            Skill("needs", "[Test] Messages", listOf(SkillMatch(source = "notification")), SkillShow("needs", actions = listOf(SkillAction("open")))),
            Skill("coming", "[Test] Calendar", listOf(SkillMatch(source = "calendar")), SkillShow("coming", maxAge = 7 * 86400)),
            Skill("trip", "[Test] Trip", listOf(SkillMatch(title = "Pebble Lake|Glass Slope")), SkillShow("none", maxAge = 7 * 86400), into = ID),
        )
        val card = FocusCard(ID, TITLE, "flight", "[Test] 2 items from skills")
        fun page(scoped: Boolean): String {
            val local = HomeFloor.compose(items, skills, now, focuses = if (scoped) emptyList() else listOf(card),
                collectionId = ID.takeIf { scoped }, collectionTitle = TITLE)
            return GenUiPage.wrap(this, HomeRenderer.render(now, local, cueRef = { error("Fixture contains no app cues") }))
        }
        setContent {
            LumoTheme {
                var scoped by remember { mutableStateOf(intent.getBooleanExtra("scoped", false)) }
                BackHandler(enabled = scoped) { scoped = false }
                AndroidView(factory = { context ->
                    WebView(context).apply {
                        setBackgroundColor(android.graphics.Color.TRANSPARENT)
                        settings.javaScriptEnabled = true
                        settings.allowFileAccess = false
                        settings.allowContentAccess = false
                        webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?) = true
                            override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? =
                                WebResourceResponse("text/plain", "UTF-8", "".byteInputStream())
                        }
                        addJavascriptInterface(object {
                            @JavascriptInterface fun action(action: String, ignored: String) {
                                when (action) {
                                    "focus.open" -> runOnUiThread { scoped = true }
                                    "focus.options" -> runOnUiThread { scoped = false }
                                }
                            }
                        }, "Lumo")
                    }
                }, modifier = Modifier.fillMaxSize().background(LumoPalette.Canvas).systemBarsPadding(),
                    update = { GenUiPage.load(it, page(scoped)) })
            }
        }
    }
}
