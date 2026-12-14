package com.sudhansh6.lumo

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.text.input.KeyboardType
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.URI
import java.text.DateFormat
import java.util.Date

/** Settings → Sources: the one surface for websites Lumo reads (docs/SPEC.md). */
class ConnectorsActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (BuildConfig.DEBUG && intent.getBooleanExtra(EXTRA_DEBUG_SHOW_LOCKED, false)) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        }
        val work = intent.getBooleanExtra(WORK, false)
        if (!work) ConnectorScheduler.ensureScheduled(this)
        setContent { LumoTheme {
            if (work) WorkSourceScreen(onClose = { finish() }) else ConnectorsScreen(onClose = { finish() })
        } }
    }

    override fun onResume() {
        super.onResume()
        if (!intent.getBooleanExtra(WORK, false)) ConnectorScheduler.syncIfDue(this)
    }

    companion object {
        const val EXTRA_DEBUG_SHOW_LOCKED = "debug_show_when_locked"
        private const val WORK = "work_read_only"
        internal fun workIntent(c: Context) = Intent(c, ConnectorsActivity::class.java).putExtra(WORK, true)
    }
}

/** Native detail of the same Sources connection. This entry never schedules sync or asks for write access. */
@Composable
private fun WorkSourceScreen(onClose: () -> Unit) {
    val context = LocalContext.current
    var message by remember { mutableStateOf("") }
    var manage by remember { mutableStateOf(false) }
    if (manage) { ConnectorsScreen(onClose = { manage = false }); return }
    LumoPage("Notion · Saved page", onBack = onClose, modifier = Modifier.background(LumoPalette.Canvas)) {
        if (message.isNotBlank()) Text(message, style = LumoType.subhead, color = LumoPalette.Label2)
        val blocked = SavedNotionStore.blocked(context)
        if (blocked != null || NotionStore.linked(context)) {
            Text(blocked?.let { WorkReply.from(it, -1).text } ?: "In Notion, share the page you want to read with the integration connected in Lumo Settings → Sources. Then enter the exact page title in Lumo.",
                style = LumoType.body, color = LumoPalette.Label2)
            if (blocked == null) LumoComponents.PillButton("Open Sources", LumoComponents.PillVariant.Secondary, onClick = { manage = true })
        } else NotionSetupForm(onClose, { message = it }, readOnly = true, onImport = { generation ->
            NotesRoute.openWork(WorkDestination.LOAD, generation, emptyList()); onClose()
        })
    }
}

@Composable
fun ConnectorsScreen(onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current
    val presentationStore = remember(context) { UiConfigStore.shared(context.filesDir) }
    val config by presentationStore.state.collectAsState()
    LaunchedEffect(presentationStore) { presentationStore.load() }
    var rows by remember { mutableStateOf(emptyList<SourceRow>()) }
    var imports by remember { mutableStateOf(emptyMap<String, ImportStat>()) }
    var notion by remember { mutableStateOf<NotionRowInput?>(null) }
    var accounts by remember { mutableStateOf(emptyList<EmailAccount>()) }
    var sources by remember { mutableStateOf(emptyList<WebSource>()) }
    var latestMindRefresh by remember { mutableStateOf<MindSourceJobs.Phase?>(null) }
    var editing by remember { mutableStateOf<String?>(null) }
    var expanded by remember { mutableStateOf<String?>(null) }
    var adding by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var removing by remember { mutableStateOf<SourceRow?>(null) }
    var isolatedPrompt by remember { mutableStateOf<Pair<WebSource, SourceAction>?>(null) }
    var readerReview by remember { mutableStateOf<WebSource?>(null) }
    var folders by remember { mutableStateOf<EmailAccount?>(null) }
    var chooseNotionSpaces by remember { mutableStateOf(false) }
    val close = {
        if (adding) { adding = false; editing = null; expanded = null; message = "" } else onClose()
    }

    // Everything the rows show comes from the registries, read fresh each time (no cached or legacy rows).
    suspend fun refresh(withImports: Boolean = false) {
        val previous = imports
        val loaded = withContext(Dispatchers.IO) {
            EmailAccounts.migrateOnce(context)
            val stats = if (withImports) SourceImports.stats(context) else previous
            Triple(WebSources.all(context) to WebSites.all(context), EmailAccounts.all(context), stats) to
                NotionRowInput(NotionStore.linked(context), NotionStore.running, NotionStore.state(context), workOnly = !NotionStore.linked(context) && NotionStore.workLinked(context))
        }.let { (triple, notionInput) -> notion = notionInput; triple }
        latestMindRefresh = withContext(Dispatchers.IO) { MindSourceJobs.latest(context) }
        sources = loaded.first.first
        accounts = loaded.second
        imports = loaded.third
        val isolated = withContext(Dispatchers.IO) {
            sources.filter { IsolatedBrowserLinks.read(context, it.id) != null }.map(WebSource::id).toSet()
        }
        val reviewable = withContext(Dispatchers.IO) {
            val configured = presentationStore.state.value.config.authoredConnectors
            if (context.phoneLocked() || FocusRuntime.active.value != null || TestData.shown(context)) emptySet()
            else loaded.first.first.asSequence().filter {
                (it.id !in configured || it.publicReaderRepair != null) && ReaderBrowser.eligible(context, it)
            }.map(WebSource::id).toSet()
        }
        rows = SourceRegistry.rows(loaded.first.second, sources, accounts, imports, System.currentTimeMillis(), notion, isolated,
            testSignIn = BuildConfig.DEBUG, reviewableSources = reviewable)
    }
    fun refreshSoon() { scope.launch { refresh() } }
    val connectGoogle = rememberGoogleConnect(onMessage = { message = it }, onChanged = ::refreshSoon)
    var importKind by remember { mutableStateOf("") }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            SourceImports.open(context, uri)
            message = if (importKind == SourceRegistry.IMPORT_CHAT) "Importing the ChatGPT export into Notes." else "Importing into Notes."
        }
    }

    fun signIn(source: WebSource) {
        context.startActivity(Intent(context, ConnectorLoginActivity::class.java)
            .putExtra(ConnectorLoginActivity.EXTRA_ID, source.id)
            .putExtra(ConnectorLoginActivity.EXTRA_URL, source.url)
            .putExtra(ConnectorLoginActivity.EXTRA_SHOW_HINT, source.state != WebSourceState.SYNCED)
            .putExtra(ConnectorLoginActivity.EXTRA_DEBUG_SHOW_LOCKED, BuildConfig.DEBUG))
    }

    fun act(row: SourceRow, action: SourceAction) {
        if (action != row.primary && action !in row.secondary) return
        if (action == SourceAction.SYNC_NOW && row.status == SourceStatus.SYNCING) return
        val target = row.target
        when (action) {
            SourceAction.LINK_QR, SourceAction.SIGN_IN, SourceAction.OPEN_WEBSITE -> when (target) {
                is SourceTarget.Web -> sources.firstOrNull { it.id == target.id }?.let(::signIn)
                is SourceTarget.Site -> scope.launch {
                    val added = withContext(Dispatchers.IO) { WebSources.add(context, target.url) }
                    if (added != null) signIn(added) else message = "Lumo couldn't add ${row.title}."
                    refresh()
                }
                else -> Unit
            }
            SourceAction.GOOGLE_ACCOUNT -> connectGoogle(null)
            SourceAction.ALLOW_GOOGLE -> connectGoogle((target as? SourceTarget.Email)?.address)
            SourceAction.ADD_EMAIL, SourceAction.NEW_PASSWORD, SourceAction.ADD_WEBSITE,
            SourceAction.CONNECT_NOTION, SourceAction.NOTION_TOKEN -> editing = if (editing == row.key) null else row.key
            SourceAction.IMPORT -> {
                importKind = (target as? SourceTarget.Import)?.kind.orEmpty()
                picker.launch(arrayOf("application/zip", "application/json", "text/*", "application/octet-stream"))
            }
            SourceAction.SYNC_NOW -> if (target is SourceTarget.Notion) {
                NotionScheduler.syncNow(context)
                message = ""
                refreshSoon()
            } else {
                val id = when (target) { is SourceTarget.Web -> target.id; is SourceTarget.Email -> target.id; else -> null }
                if (id != null) {
                    ConnectorScheduler.syncNow(context, id)
                    message = ""
                    refreshSoon()
                }
            }
            SourceAction.REVIEW_READER -> (target as? SourceTarget.Web)?.let { selected ->
                readerReview = sources.singleOrNull { it.id == selected.id }
            }
            SourceAction.FOLDERS -> folders = accounts.firstOrNull { it.id == (target as? SourceTarget.Email)?.id }
            SourceAction.NOTION_SPACES -> chooseNotionSpaces = true
            SourceAction.ISOLATED_SIGN_IN, SourceAction.CLEAR_ISOLATED ->
                (target as? SourceTarget.Web)?.let { selected ->
                    sources.singleOrNull { it.id == selected.id }?.let { isolatedPrompt = it to action }
                }
            SourceAction.UNLINK -> removing = row
        }
    }

    LaunchedEffect(Unit) {
        LumoBus.events.collect { if (it.type == MindSourceJobs.UPDATED || it.type == "context.web" || it.type == WEB_SOURCES_EVENT || it.type == "context.email" || it.type == "context.notion") refresh() }
    }
    // Live while visible: states, counts and interrupted syncs update without leaving the screen.
    LaunchedEffect(lifecycle) {
        lifecycle.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            refresh(withImports = true)
            while (true) { delay(LIVE_REFRESH_MS); refresh() }
        }
    }

    val time = { at: Long -> DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(at)) }
    val (connected, available) = rows.map { SourceRegistry.present(it, config.config.sourcePresentation[it.key]) }.partition { it.connected }
    val closeForm: () -> Unit = { editing = null; refreshSoon() }
    val toggle: (SourceRow) -> Unit = { row ->
        expanded = if (expanded == row.key) null else row.key
        editing = null
    }
    // Add source is its own page: its own scroll, and Back returns to Sources.
    key(adding) { LumoPage(if (adding) "Add source" else "Sources", onBack = close, modifier = Modifier.background(LumoPalette.Canvas)) {
        if (message.isNotBlank()) Text(message, style = LumoType.footnote, color = LumoPalette.Label2)
        if (adding) {
            PracticeSourceGroup(adding = true, onMessage = { message = it })
            available.groupBy { row -> when (row.target) {
                SourceTarget.NewEmail -> "Email"
                is SourceTarget.Import -> "Imports"
                else -> "Services and websites"
            } }.forEach { (name, choices) ->
                SourceGroup(name, choices, time, expanded, editing, toggle, ::act) { row -> SourceForm(row, closeForm) { message = it } }
            }
        } else {
            latestMindRefresh?.takeUnless { context.phoneLocked() }?.let {
                Text(it.label, style = LumoType.footnote, color = LumoPalette.Label2)
            }
            LumoComponents.InsetGroup {
                LumoComponents.ListRow("Add source", chevron = true, onClick = { adding = true; editing = null; expanded = null; message = "" })
            }
            if (connected.isNotEmpty()) {
                val ordered = connected.sortedBy { it.status !in setOf(SourceStatus.ERROR, SourceStatus.NOT_LINKED) }
                SourceGroup("Connections", ordered, time, expanded, editing, toggle, ::act) { row -> SourceForm(row, closeForm) { message = it } }
            }
            PracticeSourceGroup(adding = false, onMessage = { message = it })
            CalendarSourcesGroup()
            PhoneSourcesGroup()
        }
    } }

    readerReview?.let { source -> SourceReaderReview(source, onClose = { readerReview = null; refreshSoon() }) }
    folders?.let { account -> FolderPicker(account, onDismiss = { folders = null; refreshSoon() }, onMessage = { message = it }) }
    if (chooseNotionSpaces) NotionSpacePicker(onDismiss = { chooseNotionSpaces = false; refreshSoon() }, onMessage = { message = it })
    isolatedPrompt?.let { (source, action) ->
        val clear = action == SourceAction.CLEAR_ISOLATED
        AlertDialog(
            onDismissRequest = { isolatedPrompt = null },
            title = { Text(if (clear) "Remove test sign-in?" else "Test website sign-in?") },
            text = {
                Text(if (clear) "This removes the test sign-in from this phone. Your connection stays linked. If you linked a device, you can also remove it in the service’s account settings."
                else "This opens a separate browser for this source. Sign in yourself if you choose. Your existing login stays untouched, and Lumo won’t read or send anything from this browser in the background.")
            },
            confirmButton = {
                LumoComponents.PillButton(if (clear) "Remove test sign-in" else "Open website",
                    LumoComponents.PillVariant.Primary, onClick = {
                    isolatedPrompt = null
                    scope.launch {
                        val link = withContext(Dispatchers.IO) {
                            if (clear) IsolatedBrowserLinks.revoke(context, source.id)
                            else IsolatedBrowserLinks.acquire(context, source)
                        }
                        if (link == null || context.phoneLocked()) message = "Couldn’t open the test sign-in."
                        else IsolatedBrowserActivity.open(context, link)
                    }
                })
            },
            dismissButton = { LumoComponents.PillButton("Cancel", LumoComponents.PillVariant.Quiet, onClick = { isolatedPrompt = null }) }
        )
    }
    removing?.let { row ->
        UnlinkDialog(row, onDismiss = { removing = null }) {
            removing = null
            scope.launch {
                val targetWeb = row.target as? SourceTarget.Web
                if (targetWeb != null && withContext(Dispatchers.IO) { IsolatedBrowserLinks.read(context, targetWeb.id) != null }) {
                    message = "Remove the test sign-in before unlinking."
                    return@launch
                }
                val ok = withContext(Dispatchers.IO) {
                    when (val target = row.target) {
                        is SourceTarget.Web -> WebSources.remove(context, target.id)
                        is SourceTarget.Email -> { EmailAccounts.remove(context, target.id); true }
                        SourceTarget.Notion -> { NotionScheduler.unlink(context); true }
                        else -> true
                    }
                }
                if (row.target is SourceTarget.Web) startForget(context)
                message = if (ok) "Unlinked ${row.title}." else "Unlinked ${row.title}. Some files couldn't be deleted yet; Lumo will retry."
                refresh()
            }
        }
    }
}

private const val LIVE_REFRESH_MS = 4_000L

/** System-backed sources are managed here too; granting access still uses Android's own settings. */
@Composable
private fun PhoneSourcesGroup() {
    val context = LocalContext.current
    var open by remember { mutableStateOf(false) }
    fun settings(action: String, data: Uri? = null) {
        runCatching { context.startActivity(Intent(action).apply { this.data = data }) }
    }
    LumoComponents.InsetGroup {
        LumoComponents.ListRow("On this phone", chevron = !open, onClick = { open = !open })
        if (open) {
            val notifications = androidx.core.app.NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)
            LumoComponents.ListRow("Notifications", trailingValue = if (notifications) "Allowed" else "Not allowed", chevron = true,
                divider = true, onClick = { settings(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS) })
            LumoComponents.ListRow("App access", subtitle = "Contacts, texts and call history", chevron = true,
                onClick = { settings(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")) })
        }
    }
}

/** The phone's calendar accounts Lumo may read (CalendarSources). */
@Composable
private fun CalendarSourcesGroup() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var discovery by remember { mutableStateOf<CalendarSources.Discovery?>(null) }
    var selected by remember { mutableStateOf(emptySet<String>()) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    suspend fun refresh() {
        val (status, keys) = withContext(Dispatchers.IO) { CalendarSources.discover(context) to CalendarSources.selected(context) }
        discovery = status
        selected = keys
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { scope.launch { refresh() } }
    LaunchedEffect(lifecycle, context) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            refresh()
            LumoBus.events.collect { if (it.type == "calendar.changed") refresh() }
        }
    }
    fun openSettings(intent: Intent) {
        runCatching { context.startActivity(intent) }.onFailure { error = true }
    }
    Column(verticalArrangement = Arrangement.spacedBy(LumoSpace.headerToGroup)) {
        LumoComponents.SectionHeader("Calendar")
        val status = discovery
        if (status?.availability != CalendarSources.Availability.READY) {
            LumoComponents.InsetGroup {
                when (status?.availability) {
                    null -> LumoComponents.ListRow("Checking phone calendars…")
                    CalendarSources.Availability.PERMISSION_NEEDED -> {
                        LumoComponents.ListRow("Allow calendar access", subtitle = "Choose which synced accounts Lumo can read next.", chevron = true,
                            divider = true, onClick = { permission.launch(android.Manifest.permission.READ_CALENDAR) })
                        LumoComponents.ListRow("App permissions", chevron = true, onClick = { openSettings(Intent(
                            android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))) })
                    }
                    CalendarSources.Availability.NO_SYNCED_CALENDARS -> {
                        LumoComponents.ListRow("No calendars synced to this phone",
                            subtitle = "Add a phone account or turn on its Calendar sync.", chevron = true, divider = true,
                            onClick = { openSettings(Intent(android.provider.Settings.ACTION_SYNC_SETTINGS)) })
                        LumoComponents.ListRow("Check again", onClick = { scope.launch { refresh() } })
                    }
                    CalendarSources.Availability.PROVIDER_UNAVAILABLE -> LumoComponents.ListRow("Couldn't read phone calendars",
                        subtitle = "Tap to check again.", chevron = true, onClick = { scope.launch { refresh() } })
                    CalendarSources.Availability.READY -> Unit
                }
            }
        } else {
            val accounts = status.accounts
            LumoComponents.InsetGroup {
                accounts.forEachIndexed { index, account ->
                    if (index > 0) HorizontalDivider(Modifier.padding(start = LumoSpace.inset), thickness = LumoSpace.hairline, color = LumoPalette.Separator)
                    val allowed = account.key in selected
                    Row(Modifier.fillMaxWidth().padding(horizontal = LumoSpace.inset, vertical = LumoSpace.small), verticalAlignment = Alignment.CenterVertically) {
                        Text(account.label, Modifier.weight(1f), style = LumoType.body, color = LumoPalette.Label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        LumoComponents.PillButton(if (allowed) "Stop using" else "Use", LumoComponents.PillVariant.Quiet, enabled = !saving, onClick = {
                            saving = true
                            scope.launch {
                                val (saved, keys) = withContext(Dispatchers.IO) {
                                    CalendarSources.setAllowed(context, account.key, !allowed) to CalendarSources.selected(context)
                                }
                                error = !saved
                                selected = keys
                                saving = false
                            }
                        })
                    }
                }
            }
            LumoComponents.InsetGroup {
                LumoComponents.ListRow("Manage phone accounts", subtitle = "Add another account or check Calendar sync.", chevron = true,
                    onClick = { openSettings(Intent(android.provider.Settings.ACTION_SYNC_SETTINGS)) })
            }
        }
        if (error) Text("That calendar change didn’t go through. Try again.", style = LumoType.footnote, color = LumoPalette.Label2)
    }
}

@Composable
private fun SourceGroup(
    title: String,
    rows: List<SourceRow>,
    time: (Long) -> String,
    expanded: String?,
    editing: String?,
    onToggle: (SourceRow) -> Unit,
    onAction: (SourceRow, SourceAction) -> Unit,
    form: @Composable (SourceRow) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(LumoSpace.headerToGroup)) {
        LumoComponents.SectionHeader(title)
        LumoComponents.InsetGroup {
            rows.forEachIndexed { index, row ->
                val isOpen = expanded == row.key
                LumoComponents.ListRow(row.title, trailingValue = row.statusLabel.takeIf { row.connected },
                    trailingColor = if (row.status == SourceStatus.ERROR) LumoPalette.Danger else LumoPalette.Label2,
                    chevron = !isOpen, onClick = { onToggle(row) },
                    divider = index < rows.lastIndex && !isOpen && row.signInPrompt == null)
                if (!isOpen) row.signInPrompt?.let { action ->
                    Column(Modifier.fillMaxWidth().padding(horizontal = LumoSpace.inset, vertical = LumoSpace.small),
                        verticalArrangement = Arrangement.spacedBy(LumoSpace.tight)) {
                        if (row.reason.isNotBlank()) Text(row.reason, style = LumoType.subhead, color = LumoPalette.Label2)
                        LumoComponents.PillButton(action.label, LumoComponents.PillVariant.Secondary, onClick = { onAction(row, action) })
                    }
                    if (index < rows.lastIndex) HorizontalDivider(Modifier.padding(start = LumoSpace.inset), thickness = LumoSpace.hairline, color = LumoPalette.Separator)
                }
                if (isOpen) {
                    SourceRowView(row, time, onAction, actions = editing != row.key)
                    if (editing == row.key) Column(Modifier.padding(start = LumoSpace.inset, end = LumoSpace.inset, bottom = LumoSpace.small)) { form(row) }
                    if (index < rows.lastIndex) HorizontalDivider(Modifier.padding(start = LumoSpace.inset), thickness = LumoSpace.hairline, color = LumoPalette.Separator)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SourceRowView(row: SourceRow, time: (Long) -> String, onAction: (SourceRow, SourceAction) -> Unit, actions: Boolean = true) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = LumoSpace.inset, vertical = LumoSpace.small),
        verticalArrangement = Arrangement.spacedBy(LumoSpace.compact)
    ) {
        SourceRegistry.facts(row, time).takeIf(String::isNotBlank)?.let { Text(it, style = LumoType.footnote, color = LumoPalette.Label2) }
        if (row.reason.isNotBlank()) Text(row.reason, style = LumoType.subhead, color = LumoPalette.Label2)
        Text(row.detail, style = LumoType.footnote, color = LumoPalette.Label3, maxLines = 2, overflow = TextOverflow.Ellipsis)
        // Live activity (R10): what Lumo is doing while it reads this source, and how the last read in this session went.
        (row.target as? SourceTarget.Web)?.let { web ->
            val run = SourceActivity.runs.collectAsState().value[web.id]
            if (run != null && run.lines.isNotEmpty()) Column(verticalArrangement = Arrangement.spacedBy(LumoSpace.hairline)) {
                run.lines.forEachIndexed { i, line ->
                    val current = run.running && i == run.lines.lastIndex
                    Text("↳ $line" + if (current) "…" else "", style = LumoType.footnote, color = if (current) LumoPalette.Label else LumoPalette.Label2)
                }
            }
        }
        // An open form has its own buttons; the button that opened it would only repeat them.
        if (actions) FlowRow(horizontalArrangement = Arrangement.spacedBy(LumoSpace.compact), verticalArrangement = Arrangement.spacedBy(LumoSpace.compact)) {
            val syncing = row.status == SourceStatus.SYNCING && row.primary == SourceAction.SYNC_NOW
            LumoComponents.PillButton(if (syncing) "Syncing…" else row.primary.label, LumoComponents.PillVariant.Secondary, enabled = !syncing, onClick = { onAction(row, row.primary) })
            row.secondary.filter { it != SourceAction.UNLINK }.forEach { action ->
                val busy = action == SourceAction.SYNC_NOW && row.status == SourceStatus.SYNCING
                LumoComponents.PillButton(if (busy) "Syncing…" else action.label, LumoComponents.PillVariant.Quiet,
                    enabled = !busy, onClick = { onAction(row, action) })
            }
            if (SourceAction.UNLINK in row.secondary) Box {
                var manage by remember(row.key) { mutableStateOf(false) }
                LumoComponents.PillButton("Manage", LumoComponents.PillVariant.Quiet, onClick = { manage = true })
                DropdownMenu(expanded = manage, onDismissRequest = { manage = false }, containerColor = LumoPalette.Elevated) {
                    DropdownMenuItem(text = { Text(SourceAction.UNLINK.label, color = LumoPalette.Danger) },
                        onClick = { manage = false; onAction(row, SourceAction.UNLINK) })
                }
            }
        }
    }
}

/** A destructive plain action: danger text, 52 dp touch height. */
@Composable
private fun DangerText(label: String, onClick: () -> Unit) {
    Box(Modifier.heightIn(min = LumoSpace.actionHeight).clickable(onClick = onClick).padding(horizontal = LumoSpace.compact), contentAlignment = Alignment.Center) {
        Text(label, style = LumoType.headline, color = LumoPalette.Danger, maxLines = 1, softWrap = false)
    }
}

/** The inline form a row opens: a website address, or an email account (new, or a new app password). */
@Composable
private fun SourceForm(row: SourceRow, onDone: () -> Unit, onMessage: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    if (row.target == SourceTarget.Notion) {
        NotionSetupForm(onDone, onMessage, readOnly = !NotionStore.linked(context) && NotionStore.workLinked(context))
        return
    }
    when (row.primary) {
        SourceAction.ADD_WEBSITE -> {
            var url by remember { mutableStateOf("") }
            Column(verticalArrangement = Arrangement.spacedBy(LumoSpace.compact)) {
                SourceField(url, { url = it }, "https://example.com/page", KeyboardType.Uri)
                Row(horizontalArrangement = Arrangement.spacedBy(LumoSpace.compact)) {
                    LumoComponents.PillButton("Add", LumoComponents.PillVariant.Secondary, enabled = url.isNotBlank(), onClick = {
                        val input = url
                        scope.launch {
                            val added = withContext(Dispatchers.IO) { WebSources.add(context, input) }
                            if (added == null) onMessage("Lumo reads https:// pages. ChatGPT chats come in through Import, not as a website.")
                            else { ConnectorScheduler.syncNow(context, added.id); onMessage("Added ${hostOf(added.url)}. Reading it now."); onDone() }
                        }
                    })
                    LumoComponents.PillButton("Cancel", LumoComponents.PillVariant.Quiet, onClick = onDone)
                }
            }
        }
        SourceAction.ADD_EMAIL, SourceAction.NEW_PASSWORD -> AddEmailAccount(email = (row.target as? SourceTarget.Email)?.address.orEmpty()) { added ->
            if (added != null) { ConnectorScheduler.syncNow(context, added.id); onMessage("Linked ${added.email}. Reading the last 30 days.") }
            onDone()
        }
        else -> Unit
    }
}

@Composable
private fun UnlinkDialog(row: SourceRow, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    val target = row.target
    val saved = WebSourceStatus.count(row.count ?: 0, row.noun)
    val body = when {
        target == SourceTarget.Notion -> "Removes the Notion connection and its saved read-only copy from this phone."
        target is SourceTarget.Email && target.google -> "Deletes its $saved from this phone and from Search. You can also remove Lumo at myaccount.google.com/permissions."
        target is SourceTarget.Email -> "Deletes its $saved from this phone and from Search, and its app password."
        row.linkedDevice ->
            "Deletes its $saved from this phone and from Search, and signs Lumo out. On your main phone, also remove Lumo from Linked devices."
        else -> "Deletes its $saved from this phone and from Search, and signs Lumo out of the site."
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = LumoPalette.Elevated,
        title = { Text("Unlink ${row.title}?", style = LumoType.headline, color = LumoPalette.Label) },
        text = { Text(body, style = LumoType.subhead, color = LumoPalette.Label2) },
        confirmButton = { DangerText("Unlink", onConfirm) },
        dismissButton = { LumoComponents.PillButton("Cancel", LumoComponents.PillVariant.Quiet, onClick = onDismiss) },
    )
}

/** Imports: counts of imported Spaces, and handing a picked file to the share/import path (ShareActivity). */
internal object SourceImports {
    fun stats(context: Context): Map<String, ImportStat> {
        val pages = NoteStore.allPages(context).filter { it.source == "import" && it.parent != null }
        val chat = ChatExport.spaceId()
        val shared = SharePages.spaceId()
        fun stat(list: List<NotePage>) = ImportStat(list.size, list.maxOfOrNull { it.updatedAt } ?: 0L)
        return mapOf(
            SourceRegistry.IMPORT_CHAT to stat(pages.filter { it.space == chat }),
            SourceRegistry.IMPORT_FILES to stat(pages.filter { it.space != chat && it.space != shared }),
        )
    }

    fun open(context: Context, uri: Uri) {
        val type = context.contentResolver.getType(uri) ?: "application/octet-stream"
        context.startActivity(Intent(context, ShareActivity::class.java)
            .setAction(Intent.ACTION_SEND).setType(type).putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
    }
}

const val WEB_SOURCES_EVENT = "web.sources"

/** "Follow in Lumo" from any app's share sheet: the first https link in the shared text becomes a source. */
class WebFollowActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val text = intent.takeIf { it.action == Intent.ACTION_SEND }?.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
        val url = WebUrls.firstIn(text)
        if (url == null) {
            android.widget.Toast.makeText(this, "Share a web link (https://…) to follow it.", android.widget.Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        Thread {
            val added = runCatching { WebSources.add(applicationContext, url) }.getOrNull()
            if (added != null) ConnectorScheduler.syncNow(applicationContext, added.id)
            runOnUiThread {
                android.widget.Toast.makeText(
                    this,
                    if (added != null) "Following ${hostOf(added.url)}. Manage it in Settings → Sources." else "Lumo could not follow that link.",
                    android.widget.Toast.LENGTH_SHORT
                ).show()
                finish()
            }
        }.start()
    }
}

private fun hostOf(url: String) = runCatching { URI(url).host }.getOrNull().orEmpty().removePrefix("www.")

/** Applies a Remove's "sign out of this site" in the WebView process now, rather than at the next sync. */
private fun startForget(context: Context) {
    runCatching { context.startService(Intent(context, ConnectorWebSyncService::class.java)) }
}
