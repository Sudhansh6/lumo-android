@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package com.sudhansh6.lumo

import android.content.Intent
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.draw.drawBehind
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.layout.onSizeChanged
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.distinctUntilChanged
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import kotlinx.coroutines.withContext
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp

/**
 * Height of the status strip (the orb strip the user prefers), measured live. Pages, routes and the
 * Notes sheet start below it; the shade covers it.
 */
internal val LocalStatusInset = compositionLocalOf { 56.dp }

/**
 * Lumo's root. Layers, bottom to top: pager (Ask | Home | Search), routes, status row, Notes sheet,
 * shade. Home's horizontal gestures default to right → Ask and left → Search, and use the current
 * interface config. Up → Notes and down → Notification Center; top pulls still split left NC/right CC.
 * Each surface registers its Back handler when it appears, so Back always closes only the
 * topmost Lumo surface; at Home with nothing open Back does nothing (the launcher never exits).
 */
@Composable
fun ShellScaffold(
    onRefresh: () -> Unit,
    searchRequest: String?,
    startSettings: Boolean,
    onSearchRequestHandled: () -> Unit,
    onSettingsRequestHandled: () -> Unit,
    shadeRequest: String? = null,
    onShadeRequestHandled: () -> Unit = {},
    homeRequest: Int = 0
) {
    CountRecompositions("Scaffold")
    val context = LocalContext.current
    val view = LocalView.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val pager = remember { ShellPagerState(density, scope) }
    // One Ask thread for the app's lifetime; the Ask page comes and goes with the pager.
    val ask = rememberAskSession()
    val notes = remember { NotesSheetState(density, scope) }
    val shade = remember { ShadeHostState(density, scope) }
    // Hoisted so the shell clock can follow the NC list's scroll.
    val notifications = remember { NotificationCenterState(context) }
    DisposableEffect(Unit) { onDispose { notifications.close() } }
    var searchQuery by remember { mutableStateOf("") }
    var searchSession by remember { mutableIntStateOf(0) }
    // Search's initialFocus: true only when the user tapped an input to get there (Home's bar); a swipe leaves
    // it false. Cleared back Home, with the re-key that starts the next visit.
    var searchByTap by remember { mutableStateOf(false) }
    var statusInset by remember { mutableStateOf(56.dp) }
    val pullZone = with(density) { (statusInset + 12.dp).toPx() }

    // ShellNav: the one place that decides where the user is. Every request below only says what to open;
    // nothing closes everything any more, and no data event reaches it (it has no intent for one).
    var nav by remember { mutableStateOf(if (startSettings) ShellNav().reduce(ShellIntent.Open(ShellEntry.Settings)) else ShellNav()) }
    // The Lumo dot's one state. derivedStateOf: streaming tokens re-read Ask, but the shell recomposes only on a change.
    val brainRun = BrainRunner.state.collectAsState()
    val focusModels = FocusRuntime.models.collectAsState()
    val dot by remember {
        derivedStateOf {
            LumoDot.of(ask.busy, ask.needsReview, brainRun.value.phase.running || focusModels.value.values.any { it.gathering },
                onAsk = nav.page == ShellPage.ASK && nav.route == null)
        }
    }
    val navigate: (ShellIntent) -> Unit = remember { { intent -> nav = nav.reduce(intent) } }
    val configStore = remember(context) { UiConfigStore.shared(context.applicationContext.filesDir) }
    LaunchedEffect(configStore) { configStore.load() }
    // Read the actual stack and transient overlays, not a compositional snapshot of their visibility.
    val swipeOrigin: () -> ShellNav? = {
        nav.takeIf {
            it.visible.isEmpty() && notes.progress == 0f && shade.progress == 0f &&
                HomeEditor.edit == null && FocusControls.requests.value == null
        }
    }
    // A selected tab scopes both Home and Ask. Only an explicit open navigates away from Notes.
    val focusScope by FocusRuntime.active.collectAsState()
    LaunchedEffect(focusScope) {
        val id = focusScope
        if (id == null) ask.detachFocus() else ask.openFocus(id)
    }
    LaunchedEffect(Unit) {
        FocusRuntime.openHomeRequests.collect { id ->
            if (FocusRuntime.active.value == id) navigate(ShellIntent.Home)
        }
    }
    // Lowest priority, registered first: Back pops one entry (each surface's own Back, composed later, runs first).
    // On a scoped Home, HomePage's own Back leaves the Focus.
    BackHandler(enabled = nav.canGoBack) { navigate(ShellIntent.Back) }
    ShellNavSync(nav, navigate, pager, notes, shade, covered = {
        nav.route != null || notes.progress >= 0.999f || shade.progress >= 0.999f
    })

    // A page link from anywhere (Search, Ask, a journal link, a Focus item) opens Notes over where the user is;
    // Notes then shows the page, and Back from it returns there.
    val pageRequest by NotesRoute.requests.collectAsState()
    LaunchedEffect(pageRequest) { if (pageRequest != null) navigate(ShellIntent.Open(ShellEntry.Notes)) }
    // L's route: the one owner of "page.open {id}" (journal chips, page previews, Home, GenUI), composed even
    // while the Notes sheet is not; Notes consumes the request and shows exactly that page.
    LaunchedEffect(Unit) {
        LumoBus.events.filter { it.type == "page.open" }.collect { event -> event.payload["id"]?.let(NotesRoute::open) }
    }
    LaunchedEffect(searchRequest) {
        if (searchRequest != null) {
            searchQuery = searchRequest
            searchSession++
            navigate(ShellIntent.Open(ShellEntry.Page(ShellPage.SEARCH)))
            onSearchRequestHandled()
        }
    }
    // The shade's routes; debug builds also reach them through DebugHooks' "route" (MainActivity → "shell.route").
    val openRoute: (String) -> Unit = { target ->
        when (target) {
            "apps" -> navigate(ShellIntent.Open(ShellEntry.Apps))
            "settings" -> navigate(ShellIntent.Open(ShellEntry.Settings))
            "notes" -> navigate(ShellIntent.Open(ShellEntry.Notes))
            "activity" -> navigate(ShellIntent.Open(ShellEntry.Activity))
            "controls" -> navigate(ShellIntent.Open(ShellEntry.Shade(ShadeSurface.CONTROLS)))
            "notifications" -> navigate(ShellIntent.Open(ShellEntry.Shade(ShadeSurface.NOTIFICATIONS)))
            "ask" -> navigate(ShellIntent.Open(ShellEntry.Page(ShellPage.ASK)))
            "search" -> navigate(ShellIntent.Open(ShellEntry.Page(ShellPage.SEARCH)))
            "home" -> navigate(ShellIntent.Home)
            "live" -> context.startActivity(Intent(context, LiveActivity::class.java))
            else -> {}
        }
    }
    if (BuildConfig.DEBUG) LaunchedEffect(Unit) {
        LumoBus.events.filter { it.type == "shell.route" }.collect { event -> event.payload["target"]?.let { openRoute(it) } }
    }
    // Home only sends the ID of a tapped shortcut. Resolve it from the current config, never from the page.
    LaunchedEffect(context) {
        val tileActions = InterfaceTileActions(context)
        LumoBus.events.filter { it.type == "home.shortcut" || it.type == "home.capture" }.collect { event ->
            if (pager.page != ShellPage.HOME || nav.visible.isNotEmpty()) return@collect
            val config = configStore.load().config
            if (event.type == "home.capture") {
                if (config.homeSections.any { it.id == UiHomeSectionId.QUICK_CAPTURE && it.visible }) {
                    notes.openToWrite()
                    navigate(ShellIntent.Open(ShellEntry.Notes))
                }
                return@collect
            }
            if (config.homeSections.none { it.id == UiHomeSectionId.PINNED_SHORTCUTS && it.visible }) return@collect
            val pin = config.pinnedShortcuts.firstOrNull { it.id == event.payload["id"] } ?: return@collect
            pin.packageName?.let { CardActions.launch(context, it) }
            pin.url?.let { CardActions.open(context, it) }
            pin.actionId?.let { destination ->
                val outcome = tileActions.activate(UiTile(pin.id, UiTileKind.LUMO_ACTION, actionId = destination))
                if (outcome is InterfaceTileOutcome.Navigate) openRoute(outcome.destination.name.lowercase())
            }
        }
    }
    // Any surface opens Ask with a seed by publishing "ask" with the question as "text" (the event log stores
    // "text" as [omitted]): Search's Ask row and Home's "Lumo noticed" Review. The one Ask session answers it.
    LaunchedEffect(Unit) {
        LumoBus.events.filter { it.type == "ask" || it.type == "agent.resume" }.collect { event ->
            if (event.type == "agent.resume") {
                if (!context.phoneLocked() && ask.threadReady && ask.turns.isNotEmpty() && nav.page == ShellPage.HOME && nav.visible.isEmpty()) {
                    ask.historyOpen = false
                    navigate(ShellIntent.Open(ShellEntry.Page(ShellPage.ASK)))
                }
                return@collect
            }
            navigate(ShellIntent.Open(ShellEntry.Page(ShellPage.ASK)))
            val focus = event.payload["focus"]
            if (focus != null) ask.openFocus(focus)
            else ask.open(AskSeed(question = event.payload["text"].orEmpty()))
        }
    }
    LaunchedEffect(startSettings) {
        if (startSettings) {
            navigate(ShellIntent.Open(ShellEntry.Settings))
            onSettingsRequestHandled()
        }
    }
    // The HOME key/gesture re-delivers the launcher intent: like any launcher, the stack clears to Home.
    // It also leaves a Focus: Home means all of Home.
    LaunchedEffect(homeRequest) { if (homeRequest > 0) { FocusRuntime.exit(); navigate(ShellIntent.Home) } }
    // Home's "N more in Notification Center" (QA Q7) and any other in-app surface: "shade.open {surface}".
    LaunchedEffect(Unit) {
        LumoBus.events.filter { it.type == "shade.open" }.collect { event ->
            navigate(ShellIntent.Open(ShellEntry.Shade(shadeSurface(event.payload["surface"]))))
        }
    }
    LaunchedEffect(shadeRequest) {
        if (shadeRequest != null) {
            navigate(ShellIntent.Open(ShellEntry.Shade(shadeSurface(shadeRequest))))
            onShadeRequestHandled()
        }
    }
    // Only security events dismiss a Focus's sheet (FocusRuntime leaves the scope itself on lock);
    // no FocusStore change or view.updated is interpreted as a navigation request.
    LaunchedEffect(Unit) {
        LumoBus.events.filter { it.type == "screen.changed" || it.type == "screen.off" }.collect { event ->
            if (event.type == "screen.off" || !FocusRuntime.unlocked(context)) {
                navigate(ShellIntent.Prune { it is ShellEntry.FocusOptions })
            }
        }
    }
    // Search is pre-composed and stays composed; coming back Home from anywhere (Search, Ask opened from
    // Search, a Focus) starts the next visit fresh (empty query, top of results). The re-key runs at rest,
    // off-screen, never mid-swipe.
    var lastPage by remember { mutableStateOf(pager.page) }
    LaunchedEffect(pager.page) {
        if (pager.page == ShellPage.HOME) {
            searchQuery = ""
            searchByTap = false
            if (lastPage != ShellPage.HOME) searchSession++
        }
        lastPage = pager.page
    }
    // SURFACE_SHOWN (fixed enum, no content) whenever the visible surface settles; docs/gesture-check.sh reads it.
    ReportShellSurface {
        SurfaceLog.shell(
            page = pager.anchored.settledOrNull(pager.dragging),
            notes = notes.anchored.settledOrNull(),
            shade = shade.anchored.settledOrNull(),
            shadeSurface = shade.surface,
            settingsRoute = nav.route == ShellEntry.Settings,
            otherRoute = nav.route != null && nav.route != ShellEntry.Settings
        )
    }

    val clockAnchor = remember { ClockAnchor() }
    CompositionLocalProvider(LocalStatusInset provides statusInset, LocalClockAnchor provides clockAnchor) {
    // The root draws the glow once; Home is transparent above it (see HomePage).
    // Notes is its own sheet over the Home pager. Never let the parent's Initial-pass shade
    // recognizer steal the Notes handle's down gesture just because that pager is still on Home.
    val notesInFront by remember(notes) { derivedStateOf { notes.isVisible } }
    val shadeZone = if (pager.page == ShellPage.HOME && nav.route == null && !notesInFront) pullZone else 0f
    // Agent is an opaque full-page conversation, not another drawer under the launcher clock.
    val showLauncherChrome = nav.visible.isNotEmpty() ||
        nav.page != ShellPage.ASK && pager.page != ShellPage.ASK
    Box(Modifier.fillMaxSize().glowBackground().shadePullZone(shade, shadeZone)) {
        ShellPager(
            pager,
            // Home recedes under every surface: scale 1 → 0.96 with NC, CC or the Notes sheet; the shade's
            // scrim dims it (and on API 31+ it blurs). All per frame in the layer, never a recomposition.
            // No alpha fade on the layer: alpha < 1 over the WebView forced a full-screen offscreen pass
            // every frame (the 17–25 ms frames); with the shade fully open Home is not drawn at all.
            homeLayer = {
                val s = shade.progress
                // Search and Ask are sheets over Home too: it recedes under them the same way.
                val mode = if (pager.width <= 0f) 0f else kotlin.math.abs(pager.offset / pager.width).coerceIn(0f, 1f)
                val k = 1f - (1f - GestureMotion.RECEDE_SCALE) * maxOf(s, notes.progress, mode)
                scaleX = k
                scaleY = k
                // Fully covered (the shade or the Notes sheet open): Home isn't drawn at all.
                alpha = if (s >= 0.999f || notes.progress >= 0.999f) 0f else 1f
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    val blur = 6.dp.toPx() * s
                    renderEffect = if (blur > 0.5f) BlurEffect(blur, blur) else null
                }
            },
            search = {
                key(searchSession) {
                    SearchScreen(
                        searchQuery,
                        onClose = { navigate(ShellIntent.Back) },
                        onOpenSettings = { navigate(ShellIntent.Open(ShellEntry.Settings)) },
                        // One motion, not two (DES-3): the Notes sheet rises over Search and the pager turns
                        // to Home unseen beneath it (ShellNavSync), so closing Notes shows Home.
                        onNewNote = { navigate(ShellIntent.NoteFromSearch) },
                        onPastChats = { ask.historyOpen = true; navigate(ShellIntent.Open(ShellEntry.Page(ShellPage.ASK))) },
                        initialFocus = searchByTap,
                        onSubmitQuery = { draft, acrossSources ->
                            if (!ask.threadReady || ask.busy || ask.saving) false else {
                                if (acrossSources) ask.detachFocus()
                                else FocusRuntime.active.value?.let(ask::openCurrentSearchFocus)
                                ask.historyOpen = false
                                navigate(ShellIntent.Open(ShellEntry.Page(ShellPage.ASK)))
                                ask.sendDraft(draft, fromLauncherSearch = true)
                                true
                            }
                        }
                    )
                }
            },
            home = {
                // Vertical pulls only at rest on Home with nothing above it; once a surface is up, it owns the finger.
                val pullsEnabled = {
                    pager.page == ShellPage.HOME && !pager.anchored.isAnimationRunning && nav.visible.isEmpty() &&
                        notes.progress == 0f && shade.progress == 0f
                }
                HomePage(
                    notes = notes,
                    // One input, one meaning: the bar is Search (docs/SPEC.md).
                    onSearch = { searchByTap = true; navigate(ShellIntent.Open(ShellEntry.Page(ShellPage.SEARCH))) },
                    onHold = {
                        context.startActivity(Intent(context, LiveActivity::class.java)
                            .putExtra(LiveActivity.EXTRA_START_LISTENING, true))
                    },
                    // The Write pill band is Notes' always-available entry (swipe up from it); content scroll stays content scroll.
                    pulls = Modifier.homePulls(pullsEnabled, down = shade.homePull, up = notes.homePull, upZone = WritePillInset),
                    // Ask sits under Home (left page): only then must Home paint its own canvas.
                    opaque = { pager.offset > 0.5f },
                    cueVisible = { pullsEnabled() && !pager.dragging && nav.page == ShellPage.HOME && HomeEditor.edit == null && FocusControls.requests.value == null }
                )
            },
            ask = {
                AskPage(
                    session = ask,
                    onTalk = { context.startActivity(Intent(context, LiveActivity::class.java)) },
                    onClose = { navigate(ShellIntent.Back) }
                )
            }
        )
        // NAV-4: on Home at rest, the lower side edges are Lumo's instead of Android's Back,
        // which does nothing on Home anyway. Elsewhere, and on a scoped Home (Back leaves the Focus), Back keeps the edges.
        HomeEdgeClaims(active = {
            focusScope == null && pager.page == ShellPage.HOME && !pager.anchored.isAnimationRunning && swipeOrigin()?.page == ShellPage.HOME
        })
        // The newest full-screen route showing. Each entry keeps its saved state (scroll, expanded rows) while
        // it waits under another one, so Back returns to it exactly as it was; a popped entry's state goes.
        val saved = rememberSaveableStateHolder()
        val keys = nav.stack.mapIndexed { i, entry -> entryKey(i, entry) }
        var lastKeys by remember { mutableStateOf(emptyList<String>()) }
        LaunchedEffect(keys) { (lastKeys - keys.toSet()).forEach(saved::removeState); lastKeys = keys }
        val topRoute = nav.route
        val routeKey = topRoute?.let { route -> entryKey(nav.stack.lastIndexOf(route), route) }
        AnimatedContent(
            targetState = topRoute to routeKey,
            transitionSpec = { GestureMotion.revealIn(density) togetherWith GestureMotion.revealOut() },
            label = "route"
        ) { (current, key) ->
            if (current != null && key != null) {
                val close: () -> Unit = { navigate(ShellIntent.Closed { it == current }) }
                Box(Modifier.fillMaxSize().background(LumoPalette.Canvas).padding(top = LocalStatusInset.current)) {
                    saved.SaveableStateProvider(key) {
                        when (current) {
                            ShellEntry.Apps -> AppsScreen(close)
                            ShellEntry.Settings -> SettingsScreen(onClose = close, onRefresh = onRefresh)
                            ShellEntry.Activity -> AgentsScreen(close)
                            else -> Unit
                        }
                    }
                }
            }
        }
        // The status row stays visible over pages and routes; the shade covers it.
        // The top pulls (shadePullZone on the root) attach to this strip; its buttons open the same surfaces.
        // Always under the shade (Q19): over Control it used to rise above the backdrop for the orb's Light
        // glow, but a pull from the top edge makes Android 10 show its transient status bar over that same
        // band, so two clocks stacked. The shade's top band stays blank instead.
        if (showLauncherChrome) Box(Modifier.onSizeChanged { statusInset = with(density) { it.height.toDp() } }) {
            StatusStrip(
                dot = dot,
                onDot = { navigate(ShellIntent.Open(if (dot == LumoDot.WORKING) ShellEntry.Activity else ShellEntry.Page(ShellPage.ASK))) },
                onControls = { navigate(ShellIntent.Open(ShellEntry.Shade(ShadeSurface.CONTROLS))) },
                onNotifications = { navigate(ShellIntent.Open(ShellEntry.Shade(ShadeSurface.NOTIFICATIONS))) },
                onSettings = if (nav.page == ShellPage.HOME && nav.visible.isEmpty()) {
                    { navigate(ShellIntent.Open(ShellEntry.Settings)) }
                } else null
            )
        }
        // Search and Ask are sheets: the strip dims behind them as it does behind Notes (draw-only, taps pass through).
        if (showLauncherChrome) Box(Modifier.fillMaxWidth().height(statusInset).drawBehind {
            val mode = if (pager.width <= 0f) 0f else kotlin.math.abs(pager.offset / pager.width).coerceIn(0f, 1f)
            if (mode > 0f) drawRect(LumoPalette.Scrim, alpha = mode)
        })
        NotesSheet(notes)
        ShadeOverlay(
            shade, notifications,
            onRoute = openRoute,
            // "Change something…" text that isn't a device command (an interface edit, a question)
            // goes to the one Ask thread, where K's interface-edit card previews it with Apply/Undo.
            onAsk = { text ->
                navigate(ShellIntent.Open(ShellEntry.Page(ShellPage.ASK)))
                ask.send(text)
            }
        )
        // The one header (Home's, Notification Center's and Lumo Control's), above the shade backdrop, exactly over
        // the strip's ClockSlot. Opening a shade never moves it; in NC it scrolls away with the list. Only the Notes
        // sheet dims it.
        if (showLauncherChrome) ShellClock(
            clockAnchor,
            progress = { if (shade.surface == ShadeSurface.NOTIFICATIONS) shade.progress else 0f },
            scroll = { if (shade.surface == ShadeSurface.NOTIFICATIONS) notifications.clockScroll else 0f },
            dim = { 1f - LumoPalette.Scrim.alpha * notes.progress },
            // The strip's slot is the one TalkBack reads; this only draws over its pixels.
            modifier = Modifier.clearAndSetSemantics {}
        )
        if (pager.page == ShellPage.HOME && nav.visible.isEmpty() && notes.progress == 0f && shade.progress == 0f) {
            FocusUndoSnackbar(Modifier.align(Alignment.BottomCenter).padding(bottom = WritePillInset))
        }
        // Home's quick actions and add/steering editor are overlays; editing an existing Focus stays in its detail.
        FocusOptionsSheet()
        HomeEditorDock()
    }
    }
}

/**
 * Claims the bottom [EdgeClaimHeight] of the left and right screen edges from Android's Back gesture
 * (Android 10 honours at most 200 dp per edge). Draws nothing and takes no touches; the pager under
 * it gets the swipe. [active] is read in a derived state, so shade or sheet motion never recomposes it.
 */
@Composable
private fun BoxScope.HomeEdgeClaims(active: () -> Boolean) {
    val claimed by remember { derivedStateOf(active) }
    if (!claimed) return
    Box(Modifier.align(Alignment.BottomStart).width(EdgeClaimWidth).height(EdgeClaimHeight).systemGestureExclusion())
    Box(Modifier.align(Alignment.BottomEnd).width(EdgeClaimWidth).height(EdgeClaimHeight).systemGestureExclusion())
}

private val EdgeClaimWidth = 32.dp
private val EdgeClaimHeight = 200.dp

private fun shadeSurface(name: String?) = if (name == MainActivity.SHADE_CONTROLS) ShadeSurface.CONTROLS else ShadeSurface.NOTIFICATIONS

/** A stack entry's saved-state key: its position and identity, so the same screen twice keeps two states. */
private fun entryKey(index: Int, entry: ShellEntry) = "$index:$entry"

/**
 * Keeps the shell's surfaces and [ShellNav] in step, both ways. Stack → surfaces: the pager, the Notes
 * sheet, the shade, the editor and the Focus options follow [nav]. Surfaces → stack: what the user did
 * directly (a swipe, a pull, a drag closed, a surface's own Back) reaches the stack once it settles,
 * so a settle never fights a request that is still starting.
 */
@Composable
private fun ShellNavSync(
    nav: ShellNav,
    navigate: (ShellIntent) -> Unit,
    pager: ShellPagerState,
    notes: NotesSheetState,
    shade: ShadeHostState,
    covered: () -> Boolean
) {
    val current by rememberUpdatedState(nav)
    val overlaid = nav.visible.isNotEmpty()
    // A page change under an open surface turns the pager unseen once that surface covers it (DES-3: never
    // two motions at once); with nothing over it, the page turns on the page spring.
    LaunchedEffect(nav.page, overlaid) {
        val target = nav.page
        if (pager.anchored.targetValue == target) return@LaunchedEffect
        if (overlaid) {
            if (nav.route != null) delay(LumoMotion.contentFadeMs + 50L) // the route's reveal finishes first
            pager.turnWhenCovered(target, covered)
        } else pager.animateTo(target)
    }
    LaunchedEffect(nav.notesOpen) {
        val want = if (nav.notesOpen) SheetValue.OPEN else SheetValue.CLOSED
        if (notes.anchored.targetValue != want) if (nav.notesOpen) notes.open() else notes.close()
    }
    LaunchedEffect(nav.shade) {
        val want = nav.shade
        when {
            want == null -> if (shade.anchored.targetValue != SheetValue.CLOSED) shade.close()
            shade.anchored.targetValue == SheetValue.OPEN -> shade.switchTo(want)
            else -> shade.open(want)
        }
    }
    LaunchedEffect(nav.editorOpen) { if (!nav.editorOpen && HomeEditor.edit != null) HomeEditor.close() }
    LaunchedEffect(nav.optionsFor) { if (nav.optionsFor == null && FocusControls.requests.value != null) FocusControls.close() }

    LaunchedEffect(Unit) {
        // A caught programmatic turn can settle back on its starting page. Keep that emission
        // even if it is the same page as before the motion; the stack may now point elsewhere.
        snapshotFlow { pager.anchored.settledOrNull(pager.dragging) }.filterNotNull().collect { page ->
            if (page != current.page) navigate(ShellIntent.Swiped(page))
        }
    }
    LaunchedEffect(Unit) {
        snapshotFlow { notes.anchored.settledOrNull() }.filterNotNull().distinctUntilChanged().collect { value ->
            if (value == SheetValue.OPEN && !current.notesOpen) navigate(ShellIntent.Open(ShellEntry.Notes))
            if (value == SheetValue.CLOSED && current.notesOpen) navigate(ShellIntent.Closed { it == ShellEntry.Notes })
        }
    }
    LaunchedEffect(Unit) {
        snapshotFlow { shade.anchored.settledOrNull()?.let { it to shade.surface } }.filterNotNull().distinctUntilChanged().collect { (value, surface) ->
            if (value == SheetValue.OPEN && current.shade != surface) navigate(ShellIntent.Open(ShellEntry.Shade(surface)))
            if (value == SheetValue.CLOSED && current.shade != null) navigate(ShellIntent.Closed { it is ShellEntry.Shade })
        }
    }
    // Edits are requested from anywhere (the Home page's bridge, a Focus's sheet); each one opens over the screen
    // that asked and closes back to it.
    LaunchedEffect(Unit) {
        snapshotFlow { HomeEditor.edit != null }.distinctUntilChanged().collect { open ->
            if (open && !current.editorOpen) navigate(ShellIntent.Open(ShellEntry.Editor))
            if (!open && current.editorOpen) navigate(ShellIntent.Closed { it == ShellEntry.Editor })
        }
    }
    LaunchedEffect(Unit) {
        FocusControls.requests.collect { id ->
            if (id != null && current.optionsFor != id) navigate(ShellIntent.Open(ShellEntry.FocusOptions(id)))
            if (id == null && current.optionsFor != null) navigate(ShellIntent.Closed { it is ShellEntry.FocusOptions })
        }
    }
}
