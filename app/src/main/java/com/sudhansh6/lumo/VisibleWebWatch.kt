package com.sudhansh6.lumo

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.webkit.WebView

/** A visible, already-selected source only. A new route, redirect, or sign-in page is not a source. */
internal object WebWatchSnapshot {
    const val MAX_PAYLOAD = 48_000
    const val MAX_ROWS = 30

    fun samePage(sourceUrl: String, pageUrl: String?): Boolean =
        pageUrl != null && WebUrls.normalize(pageUrl)?.let { it == WebUrls.normalize(sourceUrl) } == true

    fun parse(profile: WebSiteProfile, sourceUrl: String, payload: String): WebPageResult? {
        if (!profile.watchesList || payload.length !in 2..MAX_PAYLOAD) return null
        val page = WebPageResult.parse(payload)?.takeIf {
            it.ready && !it.loggedOut && it.rows.size <= MAX_ROWS && samePage(sourceUrl, it.url)
        } ?: return null
        if (WebMessages.messagesUrl(sourceUrl) && page.listScope != ChatListScope.ACTIVE) {
            // Revocation only. Never import archive/search pane content through the visible watcher.
            return page.copy(rows = emptyList())
        }
        return page.takeIf { it.listLabel.equals(profile.extract.listLabel, ignoreCase = true) &&
            (it.rows.isNotEmpty() || it.listScope == ChatListScope.ACTIVE) }
    }
}

/** Samples the observer's dirty bit only while resumed. No injected Android interface, network hook or timer on the page. */
internal class VisibleWebWatch(
    private val context: Context,
    private val view: WebView,
    private val sourceId: String,
    private val sourceUrl: String,
    private val profile: WebSiteProfile,
    private val messageReader: MessageReader? = null,
) {
    private val handler = Handler(Looper.getMainLooper())
    private var active = false
    private var epoch = 0L
    private var pendingEpoch: Long? = null
    private var offList = false
    private val script by lazy {
        runCatching {
            fun asset(name: String) = context.assets.open("connectors/$name.js").bufferedReader().use { it.readText().trim() }
            """(() => {
                if (!(${asset("watch")})) return null;
                ${WebSites.hintsScript(profile.copy(extract = profile.extract.copy(maxRows = WebWatchSnapshot.MAX_ROWS)))}
                ${MessageReaders.script(messageReader)}
                const page = (${asset("generic")});
                if (!page.ready || page.loggedOut || !page.rows || (!page.rows.length && !page.whatsAppListScope)) return null;
                // Keep the bundled reader/parser wire names; these are not the Kotlin model properties.
                return { ready: true, url: page.url, listLabel: page.listLabel, whatsAppListScope: page.whatsAppListScope, rows: page.rows.map(row => ({
                    title: row.title, preview: row.preview, time: row.time, badge: row.badge,
                    whatsAppDirection: row.whatsAppDirection, whatsAppSender: row.whatsAppSender, whatsAppListScope: row.whatsAppListScope
                })) };
            })()""".trimIndent()
        }.getOrNull()
    }
    private val tick = object : Runnable {
        override fun run() {
            if (!active) return
            handler.postDelayed(this, INTERVAL_MS)
            // Same-origin archive/search routes may change without a DOM mutation. Withdraw the saved
            // list's membership without inspecting or transmitting the new route or its contents.
            if (WebMessages.listUrl(sourceUrl) && view.isShown && webWatchUnlocked(context)) {
                val url = view.url
                if (url != null && WebMessages.messagesUrl(url) && !WebMessages.listUrl(url)) {
                    if (!offList) {
                        offList = true
                        epoch++
                        val list = kotlinx.serialization.json.JsonPrimitive(WebMessages.listUrlFor(url) ?: return)
                        publish("""{"ready":true,"url":$list,"whatsAppListScope":"unknown","rows":[]}""")
                    }
                    return
                }
                if (offList && url != null && WebMessages.listUrl(url)) {
                    offList = false
                    view.evaluateJavascript("if (window.__lumoRenderedListWatch) window.__lumoRenderedListWatch.dirty = true;", null)
                }
            }
            if (!canRead() || pendingEpoch == epoch) return
            val generation = epoch
            val read = script ?: return
            pendingEpoch = generation
            view.evaluateJavascript(read) { payload ->
                if (pendingEpoch == generation) pendingEpoch = null
                if (generation != epoch || !canRead() || payload == null) return@evaluateJavascript
                if (WebWatchSnapshot.parse(profile, sourceUrl, payload) == null) return@evaluateJavascript
                publish(payload)
            }
        }
    }

    private fun publish(payload: String) = context.sendBroadcast(Intent(context, ConnectorEventReceiver::class.java)
        .setAction(ConnectorEventReceiver.ACTION_VISIBLE_WEB_SNAPSHOT)
        .putExtra(ConnectorEventReceiver.EXTRA_ID, sourceId)
        .putExtra(ConnectorEventReceiver.EXTRA_WEB_SNAPSHOT, payload)
        .putExtra(ConnectorEventReceiver.EXTRA_MESSAGE_READER_REVISION, MessageReaders.revision(messageReader)))

    fun resume() {
        if (active) return
        active = true
        handler.post(tick)
    }

    fun navigating() { epoch++ }

    fun pause(disconnect: Boolean = true) {
        active = false
        epoch++
        handler.removeCallbacks(tick)
        if (disconnect && WebWatchSnapshot.samePage(sourceUrl, view.url)) {
            view.evaluateJavascript("window.__lumoRenderedListWatch?.observer.disconnect(); delete window.__lumoRenderedListWatch;", null)
        }
    }

    private fun canRead() = active && view.isShown && webWatchUnlocked(context) && WebWatchSnapshot.samePage(sourceUrl, view.url)

    private companion object { const val INTERVAL_MS = 2_500L }
}

internal fun webWatchUnlocked(context: Context): Boolean =
    !TestData.shown(context) && context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == false
