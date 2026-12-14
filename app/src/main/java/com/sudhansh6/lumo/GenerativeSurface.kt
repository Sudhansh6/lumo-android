package com.sudhansh6.lumo

import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.CalendarContract
import android.webkit.ConsoleMessage
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import org.json.JSONObject

object GenerativeState {
    var hasContent by mutableStateOf(false)
        private set

    /** True while a thread page is open inside Home, so system Back returns to Home first. */
    var pageOpen by mutableStateOf(false)
        private set

    internal fun update(value: Boolean) { hasContent = value }
    internal fun setPageOpen(value: Boolean) { pageOpen = value }
}

private class WebViewHolder { var view: WebView? = null }

/** The cues on the Home page now shown: the page sends only an opaque token, resolved here on tap. */
internal object HomeCueTokens {
    @Volatile private var cues: Map<String, MomentAction.AppCue> = emptyMap()
    fun replace(next: Map<String, MomentAction.AppCue>) { cues = next }
    fun get(token: String): MomentAction.AppCue? = cues[token]
}

@Composable
fun GenerativeSurface(modifier: Modifier = Modifier, card: AskCard? = null, homeVisible: () -> Boolean = { true }) {
    val context = LocalContext.current
    val holder = remember { WebViewHolder() }
    val previous = remember(card) { if (card == null) GenUiPage.lastHome?.beforeBoundary() else null }
    var currentHome by remember(card) { mutableStateOf(previous) }
    var page by remember(card) { mutableStateOf(previous?.html) }
    var nextRideChange by remember { mutableStateOf<Long?>(null) }
    // A new WebView when the renderer process died (onRenderProcessGone); the last good page loads into it.
    var webViews by remember { mutableIntStateOf(0) }
    val invalidations = remember { Channel<Unit>(Channel.CONFLATED) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val resumed by lifecycle.currentStateFlow.collectAsState()
    val unlockedScreen by HookRuntime.homeScreenAvailable.collectAsState()
    val focused = LocalWindowInfo.current.isWindowFocused
    val pageActive = LocalPageActive.current
    val visible by remember(homeVisible) { derivedStateOf(homeVisible) }
    val store = remember(context) { UiConfigStore.shared(context.applicationContext.filesDir) }
    val config by store.state.collectAsState()
    val floorVisible = card == null && visible && pageActive && unlockedScreen && resumed == Lifecycle.State.RESUMED
    val mayReplayFocusSwipe by rememberUpdatedState<() -> Boolean>({
        card == null && pageActive && homeVisible() && !GenerativeState.pageOpen &&
            HookRuntime.homeScreenAvailable.value && lifecycle.currentState == Lifecycle.State.RESUMED
    })
    var clockRevision by remember { mutableIntStateOf(0) }
    var built by remember { mutableIntStateOf(-1) }
    var rideRevision by remember { mutableIntStateOf(0) }
    var builtRideRevision by remember { mutableIntStateOf(-1) }
    val layout = config.config
    var builtLayout by remember { mutableStateOf(layout) }
    LaunchedEffect(context, card) {
        if (card != null) {
            page = withContext(Dispatchers.IO) { GenUiPage.card(context, card) }
            return@LaunchedEffect
        }
        GenerativeState.update(true)
        LumoBus.events.collect { event ->
            val floor = HomeRefresh.affectsFloor(event.type)
            if (event.type == "clock.changed") clockRevision++
            if (event.type == "ride.changed") rideRevision++
            if (floor && !MindSourceEvidence.topic(event.type)) invalidations.trySend(Unit)
        }
    }
    LaunchedEffect(card) {
        if (card == null) MindSourceEvidence.changes.drop(1).collect { invalidations.trySend(Unit) }
    }
    // Entering or leaving a Focus rebuilds this same Home with that scope (GenUiPage.home reads it).
    val focusScope by FocusRuntime.active.collectAsState()
    // Its gathering finishing (or a refresh) rebuilds the scoped Home with the Focus's own items.
    LaunchedEffect(focusScope) {
        val id = focusScope ?: return@LaunchedEffect
        FocusRuntime.models.map { it[id] }.distinctUntilChanged().drop(1).collect { invalidations.trySend(Unit) }
    }
    LaunchedEffect(focusScope) {
        val id = focusScope ?: return@LaunchedEffect
        FocusRuntime.refreshStatus.map { it[id] }.distinctUntilChanged().drop(1).collect { invalidations.trySend(Unit) }
    }
    // R17: the phone's dark mode flipping repaints the page in place; the shell reads the theme itself on load.
    LaunchedEffect(Unit) {
        snapshotFlow { LumoPalette.dark }.drop(1).collect { dark ->
            holder.view?.evaluateJavascript("window.lumoTheme&&lumoTheme('${if (dark) "dark" else "light"}')", null)
        }
    }
    LaunchedEffect(floorVisible, layout, focusScope) {
        if (!floorVisible) return@LaunchedEffect
        if (page == null) GenUiPage.previous()?.let { cached ->
            currentHome = cached
            page = cached.html
            nextRideChange = cached.next
        }
        // Finish each build; bursts during IO become one subsequent read, never a cancelled restart.
        HomeRefresh.collectInvalidations(invalidations) {
            try {
                val ride = rideRevision
                val at = SystemClock.elapsedRealtime()
                val resultPage = withContext(Dispatchers.IO) { GenUiPage.home(context, cachedRides = ride == builtRideRevision) }
                LumoLog.record(LogEvent.HOME_BUILD, count = resultPage.skills.size, durationMs = SystemClock.elapsedRealtime() - at, flag = built >= 0)
                currentHome = resultPage
                page = resultPage.html
                nextRideChange = resultPage.next
                builtRideRevision = ride
                builtLayout = layout
                built++
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (failure: Exception) { LumoLog.record(LogEvent.GENUI_OPEN_FAILED, failure = failure) }
        }
    }
    LaunchedEffect(nextRideChange, floorVisible, clockRevision) {
        if (!floorVisible) return@LaunchedEffect
        val at = nextRideChange ?: return@LaunchedEffect
        delay((at - System.currentTimeMillis()).coerceAtLeast(0L))
        invalidations.trySend(Unit)
    }
    // Android grants can change while away. Resume rechecks local state even after a brief Settings visit.
    DisposableEffect(lifecycle, card) {
        val observer = LifecycleEventObserver { _, event ->
            if (card != null || event != Lifecycle.Event.ON_RESUME) return@LifecycleEventObserver
            if (built >= 0) invalidations.trySend(Unit)
            (holder.view as? HomeWebView)?.ensurePainted()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    BackHandler(enabled = card == null && GenerativeState.pageOpen) {
        GenerativeState.setPageOpen(false)
        holder.view?.evaluateJavascript("window.lumoBack && window.lumoBack()", null)
    }
    // Horizontal rows in this page scroll before the shell pager turns (NestedHorizontal); only while
    // this page is the one shown, so a parked page's rows never catch a touch.
    val rows = remember(holder) {
        NestedHorizontal.Source(
            toPage = { x, y -> (holder.view as? HomeWebView)?.toPage(x, y) },
            rows = { (holder.view as? HomeWebView)?.hRows.orEmpty() }
        )
    }
    DisposableEffect(rows, pageActive) {
        if (pageActive) NestedHorizontal.register(rows)
        onDispose { NestedHorizontal.unregister(rows) }
    }
    if (card == null && !unlockedScreen) return
    val current = page
    Column(modifier.fillMaxSize()) {
        key(webViews) {
            AndroidView(
                modifier = Modifier.weight(1f).fillMaxSize(),
                factory = {
                    createLockedWebView(it, nativeFocusSwipes = card == null, mayReplayFocusSwipe = { mayReplayFocusSwipe() },
                        onGone = { webViews++ }).also { view ->
                        holder.view = view
                        view.allowBlankFocusContact = { mayReplayFocusSwipe() }
                        view.onReturn = { view.post { view.ensurePainted() } }
                    }
                },
                update = { view ->
                    currentHome?.takeIf { it.html == current }?.let(GenUiPage::activate)
                    if (current != null && view.shown != current) {
                        val content = if (card == null && view.shown != null) GenUiPage.contentOf(view.context, current) else null
                        if (content != null) view.update(current, content)
                        else {
                            if (card == null) GenerativeState.setPageOpen(false)
                            view.show(current)
                        }
                    }
                },
                onRelease = { view -> if (holder.view === view) holder.view = null; view.destroy() }
            )
        }

    }
}

@Composable
internal fun LauncherPreviewSurface(config: UiConfig, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var html by remember(config) { mutableStateOf<String?>(null) }
    var failed by remember(config) { mutableStateOf(false) }
    LaunchedEffect(config) { html = withContext(Dispatchers.IO) { GenUiPage.previewLauncherHome(context, config) } }
    val page = html ?: return
    if (failed) return
    AndroidView(modifier = modifier, factory = { createLockedWebView(it, preview = true, onGone = { failed = true }) },
        update = { if (it.shown != page) it.show(page) }, onRelease = { it.destroy() })
}

internal fun createLockedWebView(
    context: Context, preview: Boolean = false, ui: OpenUiBridge? = null,
    nativeFocusSwipes: Boolean = false, mayReplayFocusSwipe: () -> Boolean = { false }, onGone: () -> Unit,
): HomeWebView = HomeWebView(context, nativeFocusSwipes).apply {
    // Debug builds only: lets phone checks measure one element (e.g. a hero card) instead of screenshotting all of Home.
    if (BuildConfig.DEBUG) WebView.setWebContentsDebuggingEnabled(true)
    setBackgroundColor(android.graphics.Color.TRANSPARENT)
    settings.javaScriptEnabled = !preview
    settings.domStorageEnabled = false
    settings.allowFileAccess = false
    settings.allowContentAccess = false
    settings.allowFileAccessFromFileURLs = false
    settings.allowUniversalAccessFromFileURLs = false
    settings.javaScriptCanOpenWindowsAutomatically = false
    settings.setSupportMultipleWindows(false)
    webChromeClient = object : WebChromeClient() {
        override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean = true
    }
    if (!preview) addJavascriptInterface(GenUiBridge(context.applicationContext, ui, nativeFocusSwipes, mayReplayFocusSwipe) { report -> hRows = NestedHorizontal.parse(report) }, "Lumo")
    webViewClient = object : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean = true
        override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
            val url = request?.url ?: return blockedResponse()
            if (url.scheme == "https" && url.host == "lumo.local") {
                val asset = when (url.path) {
                    "/fonts/manrope.ttf" -> "genui/fonts/manrope.ttf"
                    "/fonts/fraunces.ttf" -> "genui/fonts/fraunces.ttf"
                    "/genui/vendor/openui-lang-core-1.2.1.js" -> "genui/vendor/openui-lang-core-1.2.1.js"
                    else -> return blockedResponse()
                }
                val mime = if (asset.endsWith(".js")) "text/javascript" else "font/ttf"
                return runCatching { WebResourceResponse(mime, "UTF-8", context.assets.open(asset)) }.getOrElse { blockedResponse() }
            }
            return if (url.scheme == "data" || url.scheme == "about") null else blockedResponse()
        }

        override fun onPageFinished(view: WebView?, url: String?) { (view as? HomeWebView)?.ready = true }

        override fun onPageCommitVisible(view: WebView?, url: String?) {
            val page = (view as? HomeWebView)?.shown ?: return
            LumoLog.record(LogEvent.GENUI_PAINT)
            GenUiPage.committed(page)
        }

        /** The renderer died (OOM or a crash): drop this WebView; the surface makes a new one with the last page. */
        override fun onRenderProcessGone(view: WebView?, detail: android.webkit.RenderProcessGoneDetail?): Boolean {
            LumoLog.record(LogEvent.GENUI_OPEN_FAILED, code = 2) // 2 = renderer gone
            onGone()
            return true
        }
    }
}

private fun blockedResponse() = WebResourceResponse("text/plain", "UTF-8", 403, "Blocked", mapOf("Cache-Control" to "no-store"), "".byteInputStream())

/** JS bridge. Methods run on the WebView's binder thread, never the main thread. */
private class GenUiBridge(
    private val context: Context, private val ui: OpenUiBridge? = null,
    private val nativeFocusSwipes: Boolean = false, private val mayReplayFocusSwipe: () -> Boolean = { false },
    private val onRows: (String) -> Unit = {},
) {
    private val main = Handler(Looper.getMainLooper())

    @JavascriptInterface fun open(value: String) = CardActions.open(context, value)

    @JavascriptInterface fun launch(packageName: String) = CardActions.launch(context, packageName)

    /** R17: the shell sets data-theme from this on load; GenerativeSurface pushes later flips. */
    @JavascriptInterface fun theme(): String = if (LumoPalette.dark) "dark" else "light"

    @JavascriptInterface fun nativeFocusSwipes(): Boolean = nativeFocusSwipes

    @JavascriptInterface fun action(id: String, jsonString: String) {
        val payload = runCatching { JSONObject(jsonString) }.getOrDefault(JSONObject())
        if (CardActions.skill(context, id, payload.optString("id"))) return
        // Typed-card actions live in one table shared with Ask's native cards.
        if (CardActions.perform(context, id, payload.optString("id"))) return
        when (id) {
            // The user's own words for a ride card's place (its inline Change field; Ask's native card calls RideCompare directly).
            "ride.retarget" -> RideCompare.retarget(context, payload.optString("id").take(80), payload.optString("text").take(80))
            "proposal.approve" -> OrchestratorStore.decide(payload.optString("id"), true)
            "proposal.dismiss" -> OrchestratorStore.decide(payload.optString("id"), false)
            "nc.open" -> LumoBus.publish("shade.open", "surface" to "notifications")
            "moment.act" -> MomentActions.perform(context, payload.optString("id"))
            "moment.dismiss" -> HomeDismissals.dismissMoment(context, payload.optString("id"))
            // L's route: Notes opens the page (ShellScaffold routes it even while the Notes sheet is closed).
            "agent.resume" -> if (!context.phoneLocked()) LumoBus.publish("agent.resume")
            "page.open" -> payload.optString("id").takeIf(NotePageFormat::validId)?.let { LumoBus.publish("page.open", "id" to it) }
            // Only a numeric event target from the trusted feed. Recheck the owning account before the native handoff.
            "home.calendar.open" -> payload.optString("id").toLongOrNull()?.takeIf { it > 0 && !context.phoneLocked() }?.let { event ->
                if (runCatching { CalendarSources.allowsEvent(context, event, TestData.shown(context)) }.getOrDefault(false)) {
                    CardActions.open(context, ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, event).toString())
                }
            }
            // The page's horizontal scrollers (shell.html), for the pager's edge hand-off; geometry only, no content.
            "hscroll.rows" -> onRows(payload.optString("rows").take(2_000))
            // C·2's Focus page once FocusRuntime registers with FocusLink; until then, Search for the title.
            "focus.open" -> payload.optString("id").let { id ->
                if (FocusLink.provider?.open(context, id) != true) FocusStore.list(context).firstOrNull { it.id == id }?.let { search(it.title) }
            }
            "focus.replay_swipe" -> {
                val from = payload.optString("from").takeIf(String::isNotEmpty)
                val step = payload.optInt("step")
                main.post {
                    if (nativeFocusSwipes && mayReplayFocusSwipe() && FocusRuntime.unlocked(context)) {
                        val current = FocusTabs.snapshot(FocusStore.list(context), FocusRuntime.active.value)
                        FocusTabs.neighbor(current, from, step)?.let { FocusRuntime.select(context, it.selected) }
                    }
                }
            }
            "home.shortcut" -> LumoBus.publish("home.shortcut", "id" to payload.optString("id").take(48))
            "home.capture" -> LumoBus.publish("home.capture")
            "home.setup" -> if (!context.phoneLocked()) when (payload.optString("id")) {
                // Opens the place the user grants it; Lumo never grants or changes a setting itself.
                "calendar" -> context.startActivity(Intent(context, ConnectorsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                "notifications" -> context.startActivity(Intent(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                else -> Unit
            }
            "focus.add" -> HomeEditor.open(HomeEdit.AddFocus)
            "focus.options" -> FocusControls.open(context, payload.optString("id"))
            "notes.work" -> NotesRoute.openWorkNotes()
            "focus.exit" -> FocusRuntime.exit()
            // Force run (the user's tap): the Home composer now, skipping debounce and "nothing changed".
            "home.refresh" -> HomeRefresh.runNow(context)
            "page.state" -> payload.optBoolean("open").let { open -> main.post { GenerativeState.setPageOpen(open) } }
            // For you suggestions: the question/title/query was built by Kotlin (ProactiveGrouping), never by the page.
            "ask.about" -> payload.optString("id").take(160).takeIf(String::isNotBlank)?.let { LumoBus.publish("ask", "text" to it) }
            "focus.create" -> payload.optString("id").take(60).takeIf(String::isNotBlank)?.let { FocusStore.add(context, it) }
            "search.open" -> payload.optString("id").take(120).takeIf(String::isNotBlank)?.let(::search)
            // An OpenUI card's tool call, link, Ask hand-off or height (openui.js); the bridge is main-thread only.
            "ui.query", "ui.open", "ui.ask", "ui.height" -> ui?.let { bridge -> main.post { bridge.handle(id, jsonString.take(4_000)) } }
            else -> return
        }
    }

    /** An OpenUI editor's choices (synchronous: a lexicon lookup, never the network). */
    @JavascriptInterface fun options(type: String, query: String, near: String): String = openUiOptions(context, type, query.take(60), near.take(8))

    @JavascriptInterface fun search(query: String) {
        val intent = Intent(context, MainActivity::class.java).putExtra("genui_search", query.take(240))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        runCatching { context.startActivity(intent) }
    }
}

