package com.sudhansh6.lumo

import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ResultReceiver
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.core.app.ServiceCompat
import org.json.JSONTokener
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicBoolean

/** One short-lived foreground service in :connector_web; it loads each source in turn, then stops. */
class ConnectorWebSyncService : Service() {
    private var runner: ConnectorWebRunner? = null
    private var receiver: ResultReceiver? = null
    private var acquired = false
    private var startId = 0

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        this.startId = startId
        val reply = if (Build.VERSION.SDK_INT >= 33) intent?.getParcelableExtra(EXTRA_RECEIVER, ResultReceiver::class.java)
        else @Suppress("DEPRECATION") intent?.getParcelableExtra(EXTRA_RECEIVER)
        val ids = intent?.getStringArrayListExtra(EXTRA_IDS).orEmpty()
        val urls = intent?.getStringArrayListExtra(EXTRA_URLS).orEmpty()
        val readers = intent?.getStringArrayListExtra(EXTRA_READERS).orEmpty()
        val messageReaders = intent?.getStringArrayListExtra(EXTRA_MESSAGE_READERS).orEmpty()
        if (acquired) {
            // A second start must not replace the active ResultReceiver or tear down its WebView.
            reply.sendResults(skippedWebTargets(ids))
            return START_NOT_STICKY
        }
        receiver = reply
        startForeground(ConnectorNotification.NOTIFICATION_ID, ConnectorNotification.notification(this))
        if (!ConnectorWebProfile.ready) {
            LumoLog.record(LogEvent.WEB_SYNC_FAILED, flag = false)
            finish(arrayListOf())
            return START_NOT_STICKY
        }
        if (!ConnectorWebSessionLock.acquire()) {
            // The visible sign-in owns the profile; this was a skipped read, not a failed connection.
            finish(skippedWebTargets(ids))
            return START_NOT_STICKY
        }
        acquired = true
        ConnectorWebProfile.applyForgets(this)
        val targets = ids.zip(urls).mapIndexedNotNull { index, (id, url) ->
            val exact = WebUrls.normalize(url)?.takeIf { WebSourceIds.isSafe(id) } ?: return@mapIndexedNotNull null
            val profile = WebSites.forUrl(this, exact)
            val wire = readers.getOrNull(index).orEmpty()
            val reader = if (wire.isEmpty()) null else AuthoredConnectors.decode(wire)?.takeIf {
                it.publicLinkedAt == 0L && id == WebSourceIds.forUrl(exact) && AuthoredConnectors.eligible(exact, profile)
            } ?: return@mapIndexedNotNull null
            val messageWire = messageReaders.getOrNull(index).orEmpty()
            val messageReader = if (messageWire.isEmpty()) null else MessageReaders.decode(messageWire)?.takeIf {
                id == WebSourceIds.forUrl(exact) && WebMessages.listUrl(exact)
            } ?: return@mapIndexedNotNull null
            ConnectorWebRunner.Target(id, exact, profile, reader, messageReader)
        }
        val active = ConnectorWebRunner(this, ::finish) { id, line ->
            receiver?.send(RESULT_STEP, Bundle().apply { putString(RESULT_STEP_ID, id); putString(RESULT_STEP_LINE, line) })
        }
        runner = active
        active.run(targets)
        return START_NOT_STICKY
    }

    private fun ResultReceiver?.sendResults(lines: ArrayList<String>) {
        this?.send(RESULT_DONE, Bundle().apply { putStringArrayList(RESULT_LINES, lines) })
    }

    private fun finish(lines: ArrayList<String>) {
        receiver.sendResults(lines)
        receiver = null
        runner?.close()
        runner = null
        if (acquired) { acquired = false; ConnectorWebSessionLock.release() }
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf(startId)
    }

    override fun onDestroy() {
        // Stopped early (the user opened a site in Lumo): report what finished and which targets never started.
        runner?.let { finish(it.interrupt()) }
        if (acquired) { acquired = false; ConnectorWebSessionLock.release() }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val EXTRA_IDS = "connector.ids"
        const val EXTRA_URLS = "connector.urls"
        const val EXTRA_READERS = "connector.readers"
        const val EXTRA_MESSAGE_READERS = "connector.message_readers"
        const val EXTRA_RECEIVER = "connector.receiver"
        const val RESULT_LINES = "connector.results"
        const val RESULT_DONE = 1
        const val RESULT_STEP = 2
        const val RESULT_STEP_ID = "connector.step.id"
        const val RESULT_STEP_LINE = "connector.step.line"
        const val SKIPPED = "SKIPPED"
    }
}

internal fun skippedWebTargets(ids: List<String>): ArrayList<String> = ids
    .filter(WebSourceIds::isSafe)
    .mapTo(ArrayList()) { "$it\t${ConnectorWebSyncService.SKIPPED}\t\t" }

/**
 * Sequential, bounded WebView work for any site. It never clicks, types, or exposes a JavaScript bridge; it runs
 * the bundled generic.js with the site's hints. Articles: WebReadable extracts the returned HTML. Lists
 * (conversations): WebLists maps the rows generic.js read. A site profile (sites.json) only sets data: user agent,
 * viewport, visible rendering, keep-alive.
 */
class ConnectorWebRunner(
    private val context: Context,
    private val onComplete: (ArrayList<String>) -> Unit,
    /** Live activity (R10): one short line per stage of reading a source, never page content. */
    private val onStep: (id: String, line: String) -> Unit = { _, _ -> },
) {
    private fun step(target: Target, line: String) = runCatching { onStep(target.id, line.take(120)) }
    data class Target(val id: String, val url: String, val profile: WebSiteProfile, val reader: AuthoredConnector? = null,
                      val messageReader: MessageReader? = null)

    // The runner's own main-looper Handler. An off-screen WebView has no window, so WebView.getHandler() is null:
    // calling removeCallbacks on it crashed :connector_web in onPageFinished on every sync (19 Nov device logs).
    private val readerHandler = Handler(Looper.getMainLooper())
    private val script by lazy { runCatching { context.assets.open("connectors/generic.js").bufferedReader().use { it.readText() } }.getOrDefault("") }
    private val results = ArrayList<String>()
    private var targets: List<Target> = emptyList()
    private var index = 0
    private var polls = 0
    private var saving = false
    private var webView: WebView? = null
    private var host: WebViewHost? = null
    private var finished = false
    private var timeout: Runnable? = null
    /** Keep-alive sites: the first complete read, kept while the page stays open to receive pending messages. */
    private var firstRead: WebPageResult? = null
    /** The main page's HTTP error status (0 = none), for the failure reason. */
    private var httpStatus = 0
    /** Follow phase (lists with extract.follow): the list read, the rows to open, and their texts by link. */
    private var listRead: WebPageResult? = null
    private var follows: List<WebRow> = emptyList()
    private var followAt = -1
    private val followed = HashMap<String, String>()
    /** Scroll-and-read phase (virtualized lists): the read it started from, rows so far, and the pass (0 = off). */
    private var scrollBase: WebPageResult? = null
    private val scrollRows = LinkedHashMap<String, WebRow>()
    private var scrollPass = 0
    private var confirmingWhatsApp = false
    /** Renderer crashes on the current target (onRenderProcessGone). */
    private var crashes = 0

    fun run(targets: List<Target>) {
        this.targets = targets
        loadNext()
    }

    private fun loadNext() {
        if (finished) return
        val target = targets.getOrNull(index) ?: return complete()
        val at = index
        if (script.isEmpty()) return record(at, WebSourceState.FAILED, "", "Lumo's page reader is missing from this build.")
        if (!WebUrls.permitsCapture(target.url)) return record(at, WebSourceState.FAILED, "", "Lumo reads https:// pages only; ChatGPT chats come in through Import.")
        if (!WebNetwork.read(context).ready) return record(at, WebSourceState.WAITING_FOR_NETWORK, "", WebFailure.WAITING_FOR_INTERNET)
        polls = 0
        saving = false
        firstRead = null
        listRead = null
        follows = emptyList()
        followAt = -1
        followed.clear()
        scrollBase = null
        scrollRows.clear()
        scrollPass = 0
        confirmingWhatsApp = false
        step(target, "Opening ${Uri.parse(target.url).host.orEmpty().removePrefix("www.")}")
        val view = WebView(context)
        configure(view, context, target.profile, reader = true)
        view.webViewClient = ReaderClient(at, target)
        webView = view
        host = WebViewHost.attach(context, view, viewport(context, target.profile), target.profile.renderVisible)
        val limit = PAGE_TIMEOUT_MS + target.profile.keepAliveSeconds * 1000L + target.profile.extract.followMax * FOLLOW_TIMEOUT_MS
        timeout = Runnable {
            // Keep whatever was read; only an empty read with no server answer on a degraded network is a wait.
            (listRead ?: scrollBase?.copy(rows = scrollRows.values.toList()) ?: firstRead)?.let { saveFallback(at, target, it) }
                ?: if (httpStatus == 0 && !WebNetwork.read(context).ready) record(at, WebSourceState.WAITING_FOR_NETWORK, "", WebFailure.WAITING_FOR_INTERNET)
                else record(at, WebSourceState.FAILED, "", WebFailure.timeout(limit, httpStatus))
        }.also { readerHandler.postDelayed(it, limit) }
        httpStatus = 0
        view.loadUrl(target.url)
    }

    /** Detached WebViews have no Handler. Keep callbacks outside any WebView receiver scope. */
    private inner class ReaderClient(private val at: Int, private val target: Target) : WebViewClient() {
        override fun onPageFinished(view: WebView, finishedUrl: String?) {
            if (view !== webView) return
            readerHandler.removeCallbacks(extract)
            if (finishedUrl != null && target.reader != null && !AuthoredConnectors.atSourceOrigin(target.url, finishedUrl)) {
                return record(at, WebSourceState.NEEDS_SIGN_IN, "", "The reader stayed on the approved origin.")
            }
            if (finishedUrl == null || !WebUrls.permitsCapture(finishedUrl)) {
                record(at, WebSourceState.FAILED, "", "The site sent Lumo to an address it doesn't read.")
                return
            }
            readerHandler.postDelayed(extract, FIRST_READ_MS)
        }
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
            blocked(request.url) || !WebUrls.permitsCapture(request.url.toString()) ||
                (target.reader != null && request.isForMainFrame && !AuthoredConnectors.atSourceOrigin(target.url, request.url.toString()))
        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: android.webkit.WebResourceError) {
            if (request.isForMainFrame && view === webView) {
                val network = WebNetwork.read(context)
                val state = WebNetwork.failureState(error.errorCode, network.ready)
                // A numeric WebView code and network state only: no URL, page content or account data.
                LumoLog.record(LogEvent.WEB_PAGE, code = error.errorCode, state = state, flag = network.ready)
                record(at, state, "", if (state == WebSourceState.WAITING_FOR_NETWORK) WebFailure.WAITING_FOR_INTERNET
                    else WebFailure.load(error.errorCode, error.description?.toString().orEmpty()))
            }
        }
        override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: android.webkit.WebResourceResponse) {
            if (request.isForMainFrame && view === webView) httpStatus = response.statusCode
        }
        // Without this, a dead renderer takes the whole :connector_web process (and every later site) down.
        override fun onRenderProcessGone(view: WebView, detail: android.webkit.RenderProcessGoneDetail): Boolean {
            if (view === webView) rendererGone(at) else runCatching { view.destroy() }
            return true
        }
    }

    private val extract = object : Runnable {
        override fun run() {
            val target = targets.getOrNull(index) ?: return
            val at = index
            val view = webView ?: return
            if (saving) return
            if (view.url?.let(WebUrls::permitsCapture) != true) return record(at, WebSourceState.FAILED, "", "The site sent Lumo to an address it doesn't read.")
            val mode = if (followAt >= 0) "text" else target.profile.extract.mode
            val reader = target.reader
            if (reader != null && !AuthoredConnectors.atSourceOrigin(target.url, view.url.orEmpty()))
                return record(at, WebSourceState.NEEDS_SIGN_IN, "", "The reader stayed on the approved origin.")
            val hints = WebSites.hintsScript(target.profile, mode, scroll = scrollPass > 0) + MessageReaders.script(target.messageReader) +
                if (reader == null) "" else "LUMO_HINTS.reader = ${AuthoredConnectors.encode(reader)};\n"
            view.evaluateJavascript(hints + script) { encoded ->
                if (webView !== view || at != index || saving) return@evaluateJavascript
                val page = WebPageResult.parse(decode(encoded))
                if (page != null && !WebUrls.permitsCapture(page.url)) return@evaluateJavascript record(at, WebSourceState.FAILED, "", "The site sent Lumo to an address it doesn't read.")
                polls++
                if (reader != null) {
                    if (page?.loggedOut == true) return@evaluateJavascript record(at, WebSourceState.NEEDS_SIGN_IN, "", "The site shows its sign-in page.")
                    val verified = page?.let { AuthoredConnectors.verify(target.id, target.url, reader, it,
                        System.currentTimeMillis(), ZoneId.systemDefault(), monthFirst()) }
                    if (page != null && verified != null && (!verified.usedFallback || polls >= 3)) {
                        save(at, target, page, verified)
                    } else if (polls < MAX_POLLS) readerHandler.postDelayed(this, POLL_MS)
                    else record(at, WebSourceState.FAILED, "", AuthoredConnectors.NO_MATCH)
                    return@evaluateJavascript
                }
                if (followAt >= 0) return@evaluateJavascript onFollowRead(at, target, view, page)
                if (confirmingWhatsApp) return@evaluateJavascript finishWhatsAppScan(at, target, view, page)
                if (scrollPass > 0) return@evaluateJavascript onScrollRead(at, target, view, page)
                val retry = {
                    if (polls < MAX_POLLS) readerHandler.postDelayed(this, POLL_MS)
                    else firstRead?.let { saveFallback(at, target, it) } ?: record(at, WebSourceState.FAILED, page?.title.orEmpty(), WebFailure.empty(page != null, httpStatus))
                }
                when {
                    page == null -> retry()
                    page.loggedOut -> record(at, WebSourceState.NEEDS_SIGN_IN, page.title,
                        if (target.profile.qr) "${target.profile.name.ifBlank { "The site" }} shows its QR code: Lumo isn't linked." else "The site shows its sign-in page.")
                    // Redirected to another site (usually its sign-in): never store that site's page as this source.
                    page.ready && !WebUrls.sameSite(target.url, page.url) -> record(at, WebSourceState.FAILED, "", "The site redirected outside this source.")
                    // Wait for script-rendered pages to fill in.
                    !page.ready || (!target.profile.listMode && page.textLength < 200 && polls < 3) -> retry()
                    // Stay open a while (linked-device sites deliver pending messages after connecting), then read again.
                    target.profile.keepAliveSeconds > 0 && firstRead == null -> {
                        step(target, "Connected · waiting ${target.profile.keepAliveSeconds}s for new messages")
                        firstRead = page
                        readerHandler.postDelayed(this, target.profile.keepAliveSeconds * 1000L)
                    }
                    // Virtualized lists render only what fits: scroll the list and read again for older rows.
                    target.profile.listMode && page.rows.isNotEmpty() && page.rows.size < target.profile.extract.maxRows -> {
                        step(target, "Found ${page.rows.size} rows · scrolling for more")
                        startScroll(page)
                    }
                    else -> finishList(at, target, view, page)
                }
            }
        }
    }

    private fun startScroll(page: WebPageResult) {
        scrollBase = page
        scrollRows.clear()
        ListScroll.merge(scrollRows, page.rows)
        scrollPass = 1
        readerHandler.post(extract)
    }

    private fun onScrollRead(at: Int, target: Target, view: WebView, page: WebPageResult?) {
        val base = scrollBase ?: return
        val max = target.profile.extract.maxRows
        val usable = page != null && page.ready && !page.loggedOut && WebUrls.sameSite(target.url, page.url)
        val whatsapp = WebMessages.messagesUrl(target.url)
        if (whatsapp && (!usable || page?.listScope != ChatListScope.ACTIVE)) {
            return finishWhatsAppScan(at, target, view, null)
        }
        val added = if (usable) ListScroll.merge(scrollRows, page!!.rows) else 0
        if (usable && !ListScroll.done(scrollPass, added, page!!.more, scrollRows.size, max)) {
            scrollPass++
            readerHandler.postDelayed(extract, SCROLL_SETTLE_MS)
            return
        }
        if (whatsapp) {
            if (scrollPass == 1 && page?.more != true) return finishWhatsAppScan(at, target, view, page)
            // Return to the newest chats. Confirm eligibility from one fresh frame, never a union
            // of old viewports. A timeout while settling can save history but cannot grant membership.
            scrollPass = 0
            confirmingWhatsApp = true
            view.evaluateJavascript(WebSites.hintsScript(target.profile) + "LUMO_HINTS.scrollHome = true;\n" + script) {
                if (webView === view && at == index && !saving) readerHandler.postDelayed(extract, SCROLL_SETTLE_MS)
            }
            return
        }
        scrollPass = 0
        scrollBase = null
        finishList(at, target, view, base.copy(rows = scrollRows.values.take(max)))
    }

    private fun finishWhatsAppScan(at: Int, target: Target, view: WebView, frame: WebPageResult?) {
        val base = scrollBase ?: return
        val current = frame?.takeIf { it.ready && !it.loggedOut && it.listScope == ChatListScope.ACTIVE }?.rows.orEmpty()
        val rows = ListScroll.confirmVisible(scrollRows.values, current, target.profile.extract.maxRows)
        scrollPass = 0
        scrollBase = null
        confirmingWhatsApp = false
        finishList(at, target, view, base.copy(rows = rows))
    }

    private fun saveFallback(at: Int, target: Target, page: WebPageResult) {
        val history = if (WebMessages.messagesUrl(target.url)) page.copy(rows = ListScroll.confirmVisible(page.rows, emptyList(), target.profile.extract.maxRows)) else page
        save(at, target, history)
    }

    /** The page's renderer died: drop that WebView, retry the same site once after a pause, then report it. */
    private fun rendererGone(at: Int) {
        if (finished || at != index) return
        crashes++
        LumoLog.record(LogEvent.WEB_SYNC_FAILED, code = crashes)
        teardown()
        val wait = ReaderCrash.retryDelay(crashes)
        if (wait != null) readerHandler.postDelayed(::loadNext, wait) else record(at, WebSourceState.FAILED, "", WebFailure.CRASHED)
    }

    /** Lists with extract.follow: open the newest matching row links one by one, then save everything. */
    private fun finishList(at: Int, target: Target, view: WebView, page: WebPageResult) {
        val rows = if (target.profile.listMode) {
            WebLists.followable(page.rows, target.profile.extract, target.url).filter { WebUrls.permitsCapture(it.href) }
        } else emptyList()
        if (rows.isEmpty()) return save(at, target, page)
        step(target, "Opening ${WebSourceStatus.count(rows.size, "linked items")}")
        listRead = page
        follows = rows
        followAt = 0
        loadFollow(view)
    }

    private fun loadFollow(view: WebView) {
        polls = 0
        readerHandler.removeCallbacks(extract)
        view.loadUrl(follows[followAt].href)
    }

    private fun onFollowRead(at: Int, target: Target, view: WebView, page: WebPageResult?) {
        val done = page != null && page.ready && WebUrls.sameSite(target.url, page.url)
        if (!done && polls < FOLLOW_POLLS && page?.loggedOut != true) { readerHandler.postDelayed(extract, POLL_MS); return }
        if (done) followed[follows[followAt].href] = page!!.text
        followAt++
        if (followAt < follows.size) loadFollow(view) else save(at, target, listRead ?: return)
    }

    private fun save(at: Int, target: Target, page: WebPageResult, verified: AuthoredConnectors.Verified? = null) {
        if (saving) return
        saving = true
        readerHandler.removeCallbacks(extract)
        val pageUrl = WebUrls.normalize(page.url) ?: target.url
        val monthFirst = monthFirst()
        step(target, if (target.profile.listMode) "Read ${WebSourceStatus.count(page.rows.size, "rows")} · saving" else "Read the page · saving")
        // Parsing a large page is CPU work: keep it off the main thread, then continue there.
        Thread {
            val outcome = runCatching {
                val now = System.currentTimeMillis()
                val (fresh, title) = if (verified != null) {
                    val current = kotlinx.coroutines.runBlocking { UiConfigStore(context.filesDir).load().config.authoredConnectors[target.id] }
                    check(current == target.reader && WebSources.get(context, target.id)?.url == target.url)
                    verified.records to page.title
                } else if (target.profile.listMode) {
                    if (WebMessages.listUrl(target.url)) {
                        val config = kotlinx.coroutines.runBlocking { UiConfigStore(context.filesDir).load().config }
                        check(MessageReaders.forSource(config, target.id, target.url) == target.messageReader)
                    }
                    val rows = WebLists.items(target.id, page.rows, pageUrl, now, ZoneId.systemDefault(), monthFirst,
                        MessageReaders.revision(target.messageReader))
                    // Followed pages replace their row's item with the page text (same thread) plus more chunks.
                    val pages = follows.flatMap { row -> followed[row.href]?.let { WebLists.followItems(target.id, row, it, now) }.orEmpty() }
                    (rows + pages).associateBy { it.thread }.values.toList() to target.profile.name.ifBlank { page.title }
                } else {
                    val readable = WebReadable.extract(page.html, pageUrl, page.title)
                    WebReadable.items(target.id, readable, pageUrl) to readable.title
                }
                // A list shows only its newest rows (virtualized): rows that scrolled out are kept, not deleted.
                val diff = WebDiff.apply(ContextStore.webItems(context, target.id), fresh, now, keepMissing = target.profile.listMode,
                    clearMissingUnread = !WebMessages.messagesUrl(target.url))
                ContextStore.replaceWebItems(context, target.id, diff.items)
                title
            }
            readerHandler.post {
                outcome.onSuccess { record(at, WebSourceState.SYNCED, it,
                    if (verified?.usedFallback == true) AuthoredConnectors.FALLBACK else "", signInAvailable = page.signInAvailable) }
                    .onFailure { LumoLog.record(LogEvent.WEB_SYNC_FAILED, failure = it); record(at, WebSourceState.FAILED, page.title, "Lumo couldn't save what it read (${it.javaClass.simpleName}).") }
            }
        }.start()
    }

    /** Records the outcome of page [at] once; late callbacks for an earlier page are ignored. */
    private fun record(at: Int, state: WebSourceState, title: String, reason: String = "", signInAvailable: Boolean = false) {
        if (finished || at != index) return
        val target = targets.getOrNull(index) ?: return
        results += line(target.id, state.name, title, reason, signInAvailable)
        step(target, if (state == WebSourceState.SYNCED) reason.ifBlank { "Saved" } else reason.ifBlank { state.name.lowercase().replace('_', ' ') })
        crashes = 0
        teardown()
        index++
        readerHandler.post(::loadNext)
    }

    private fun line(id: String, state: String, title: String, reason: String = "", signInAvailable: Boolean = false) =
        listOf(id, state, title, reason).map { it.replace('\t', ' ').replace('\n', ' ').take(180) }.joinToString("\t") +
            if (signInAvailable) "\t1" else ""

    private fun teardown() {
        timeout?.let(readerHandler::removeCallbacks)
        timeout = null
        readerHandler.removeCallbacks(extract)
        CookieManager.getInstance().flush()
        val view = webView
        webView = null
        view?.stopLoading()
        host?.detach()
        host = null
        view?.destroy()
    }

    private fun complete() {
        if (finished) return
        finished = true
        onComplete(results)
    }

    /** Stops now; targets not yet finished are reported SKIPPED (their state is kept, not marked failed). */
    fun interrupt(): ArrayList<String> {
        val lines = ArrayList(results)
        targets.drop(results.size).forEach { lines += line(it.id, ConnectorWebSyncService.SKIPPED, "") }
        close()
        return lines
    }

    fun close() {
        teardown()
        finished = true
    }

    private fun decode(encoded: String?): String {
        if (encoded.isNullOrBlank() || encoded == "null") return "{}"
        return runCatching { JSONTokener(encoded).nextValue() as? String }.getOrNull() ?: encoded
    }

    companion object {
        private const val PAGE_TIMEOUT_MS = 75_000L
        private const val FIRST_READ_MS = 1_500L
        private const val POLL_MS = 1_500L
        private const val MAX_POLLS = 45
        private const val FOLLOW_POLLS = 8
        const val FOLLOW_TIMEOUT_MS = 20_000L
        private const val SCROLL_SETTLE_MS = 900L

        /** reader: the off-screen runner (screen-sized surface; desktop pages lay out wide and fit by overview). */
        fun configure(view: WebView, context: Context, profile: WebSiteProfile, reader: Boolean = false) {
            view.settings.javaScriptEnabled = true
            view.settings.domStorageEnabled = true
            view.settings.databaseEnabled = true
            view.settings.setSupportMultipleWindows(false)
            // Signed-in sites never read the phone's files or content providers through this WebView.
            view.settings.allowFileAccess = false
            view.settings.allowContentAccess = false
            view.settings.javaScriptCanOpenWindowsAutomatically = false
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) view.settings.safeBrowsingEnabled = true
            val default = WebSettings.getDefaultUserAgent(context)
            view.settings.userAgentString = if (profile.desktop) WebSites.desktopUserAgent(default) else default
            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(view, true)
            if (reader || profile.desktop) {
                view.settings.useWideViewPort = true
                view.settings.loadWithOverviewMode = true
            }
        }

        /** The reader's size in pixels: the profile's CSS viewport, bounded by this phone's screen (ReaderViewport). */
        fun viewport(context: Context, profile: WebSiteProfile): Pair<Int, Int> {
            val metrics = context.resources.displayMetrics
            return ReaderViewport.size(metrics.widthPixels, metrics.heightPixels, metrics.density, profile.viewport)
        }

        /** Only HTTPS navigation; Google's account pages refuse embedded WebViews, so they are not loaded at all. */
        fun blocked(uri: Uri): Boolean = uri.scheme != "https" || uri.host.equals("accounts.google.com", true)

        private fun monthFirst(): Boolean =
            (DateFormat.getDateInstance(DateFormat.SHORT) as? SimpleDateFormat)?.toPattern()?.firstOrNull { it.isLetter() }?.lowercaseChar() == 'm'
    }
}

/**
 * Where the reader's WebView lives. Unattached, Chromium treats the page as hidden and skips rendering updates
 * (animation frames, observers) that list UIs use to fill in rows. With renderVisible and "Display over other
 * apps", it is attached to a 1×1 transparent, untouchable overlay window: the page counts as visible, a parent that
 * ignores the window size gives it the full viewport, and only that one pixel is ever drawn.
 */
internal class WebViewHost private constructor(private val windows: WindowManager?, private val root: View?) {
    fun detach() {
        val w = windows ?: return
        val r = root ?: return
        runCatching { w.removeViewImmediate(r) }
    }

    private class SizedFrame(context: Context, private val w: Int, private val h: Int) : FrameLayout(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            getChildAt(0)?.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
            setMeasuredDimension(w, h)
        }
        override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
            getChildAt(0)?.layout(0, 0, w, h)
        }
    }

    companion object {
        fun attach(context: Context, view: WebView, size: Pair<Int, Int>, visible: Boolean): WebViewHost {
            val (w, h) = size
            if (ReaderViewport.needsWindow(Build.VERSION.SDK_INT, visible) &&
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && Settings.canDrawOverlays(context)) {
                val attached = runCatching {
                    val windows = context.getSystemService(WindowManager::class.java) ?: error("no window manager")
                    val frame = SizedFrame(context, w, h).apply { addView(view, FrameLayout.LayoutParams(w, h)) }
                    val params = WindowManager.LayoutParams(
                        1, 1, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                        PixelFormat.TRANSLUCENT
                    ).apply { gravity = Gravity.TOP or Gravity.START; alpha = 0f; title = "Lumo web reader" }
                    windows.addView(frame, params)
                    WebViewHost(windows, frame)
                }.getOrNull()
                if (attached != null) return attached
                (view.parent as? FrameLayout)?.removeView(view)
            }
            // Unattached: give it a size, or layout-based reading sees an empty page.
            view.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
            view.layout(0, 0, w, h)
            return WebViewHost(null, null)
        }
    }
}

/** Shared by sign-in and the runner inside :connector_web: one page of a signed-in site at a time. */
object ConnectorWebSessionLock {
    private val busy = AtomicBoolean(false)
    fun acquire(): Boolean = busy.compareAndSet(false, true)
    fun release() { busy.set(false) }
}

/** ContentProvider runs before Activity/Service creation in :connector_web, isolating its WebView data. */
class ConnectorWebViewInitProvider : android.content.ContentProvider() {
    override fun onCreate(): Boolean = runCatching {
        // Same profile directory as before the generic connector: existing sign-ins (a linked WhatsApp) are kept.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) WebView.setDataDirectorySuffix("connector_web")
        ConnectorWebProfile.ready = true
        true
    }.getOrDefault(false)
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?) = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: android.content.ContentValues?) = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun update(uri: Uri, values: android.content.ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
}

object ConnectorWebProfile {
    @Volatile var ready = false

    /** Applies queued "forget this site" requests (Remove) in this WebView profile. */
    fun applyForgets(context: Context) {
        val origins = WebForget.take(context)
        if (origins.isEmpty()) return
        val cookies = CookieManager.getInstance()
        // Only the sites the user unlinked. Never a profile-wide wipe: WhatsApp Web keeps its link in IndexedDB.
        origins.forEach { origin ->
            val host = Uri.parse(origin).host.orEmpty()
            cookies.getCookie(origin)?.split(';')?.map { it.substringBefore('=').trim() }?.filter(String::isNotEmpty)?.forEach { name ->
                cookies.setCookie(origin, "$name=; Max-Age=0; Path=/")
                if (host.isNotEmpty()) {
                    cookies.setCookie(origin, "$name=; Max-Age=0; Path=/; Domain=$host")
                    host.substringAfter('.', "").takeIf { it.contains('.') }?.let { parent -> cookies.setCookie(origin, "$name=; Max-Age=0; Path=/; Domain=.$parent") }
                }
            }
            WebStorage.getInstance().deleteOrigin(origin)
        }
        cookies.flush()
    }
}
