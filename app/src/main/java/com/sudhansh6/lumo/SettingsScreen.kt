package com.sudhansh6.lumo

import android.Manifest
import android.app.AppOpsManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Process
import android.provider.Settings
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Settings' pages; the root lists them. Each change saves itself ([SettingsSaver]); there is no Save button. */
/** A Settings page to open next (Search's "Sources" hit); Settings takes it once. */
internal object SettingsRoute {
    val pending = kotlinx.coroutines.flow.MutableStateFlow<SettingsPage?>(null)
    fun request(page: SettingsPage?) { pending.value = page }
}

internal enum class SettingsPage(val title: String) {
    AI("Models"), PRIVACY("Privacy"), SOURCES("Sources"), VOICE("Voice"), PHONE("Phone"), DISPLAY("Display & search"),
    LAUNCHER("Launcher project"), ANALYTICS("Analytics"), DIAGNOSTICS("Diagnostics")
}

@Composable
fun SettingsScreen(onClose: () -> Unit, onRefresh: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val saver = remember { SettingsSaver(scope, { SettingsStore.read(context) }, { SettingsStore.write(context, it) }) }
    val editor = remember { SettingsEditor(SettingsStore.read(context), saver) }
    val connections = remember { mutableStateMapOf<AiProviderKind, ProviderConnection>() }
    var page by rememberSaveable { mutableStateOf<SettingsPage?>(null) }
    val routed by SettingsRoute.pending.collectAsState()
    LaunchedEffect(routed) {
        val target = routed ?: return@LaunchedEffect
        SettingsRoute.pending.value = null
        // Sources is its own activity, opened exactly as the Settings row opens it.
        if (target == SettingsPage.SOURCES) context.startActivity(Intent(context, ConnectorsActivity::class.java)
            .putExtra(ConnectorsActivity.EXTRA_DEBUG_SHOW_LOCKED, BuildConfig.DEBUG))
        else page = target
    }
    var message by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var cloudConsent by remember { mutableStateOf(SettingsStore.cloudConsent(context)) }
    var reviewCloud by remember { mutableStateOf(false) }
    var confirmClearSettings by remember { mutableStateOf(false) }
    var mindOpen by remember { mutableStateOf(false) }
    var activityOpen by remember { mutableStateOf(false) }
    var voiceLanguagesOpen by remember { mutableStateOf(false) }
    var preferredLanguages by remember { mutableStateOf(SpeechLanguages.read(context)) }
    // Leaving by any route (Back, Home, the app pausing) writes what is still waiting for its debounce.
    DisposableEffect(Unit) { onDispose { saver.flush() } }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { saver.flush() }
    LaunchedEffect(page) { message = null; error = null }
    if (mindOpen) {
        MindScreen(onClose = { mindOpen = false })
        return
    }
    if (activityOpen) {
        AgentsScreen(onClose = { activityOpen = false })
        return
    }
    if (voiceLanguagesOpen) {
        VoiceLanguagesScreen(preferredLanguages, { values ->
            SpeechLanguages.write(context, values)
            preferredLanguages = values
        }, onClose = { voiceLanguagesOpen = false })
        return
    }
    AnimatedContent(
        targetState = page,
        transitionSpec = {
            val forward = targetState != null
            (slideInHorizontally(tween(260)) { if (forward) it / 4 else -it / 4 } + fadeIn(tween(200)))
                .togetherWith(slideOutHorizontally(tween(260)) { if (forward) -it / 4 else it / 4 } + fadeOut(tween(160)))
        },
        label = "settings-page"
    ) { current ->
        LumoPage(current?.title ?: "Settings", onBack = { saver.flush(); if (current == null) onClose() else page = null }) {
            if (current == null) RootPage(cloudConsent.enabled, onMind = { mindOpen = true }, onPage = {
                if (it == SettingsPage.SOURCES) context.startActivity(Intent(context, ConnectorsActivity::class.java)
                    .putExtra(ConnectorsActivity.EXTRA_DEBUG_SHOW_LOCKED, BuildConfig.DEBUG))
                else page = it
            })
            else {
                when (current) {
                    SettingsPage.AI -> SettingsAiPage(editor, connections, cloudConsent, onAllow = { kind ->
                        if (!SettingsStore.allowProvider(context, kind)) error = "Couldn't allow ${kind.label}. Turn on Cloud AI in Privacy first."
                        cloudConsent = SettingsStore.cloudConsent(context)
                    })
                    SettingsPage.PRIVACY -> PrivacyPage(cloudConsent, onReview = { reviewCloud = true }, onTurnOff = {
                        scope.launch {
                            val saved = withContext(Dispatchers.IO) { SettingsStore.revokeCloudConsent(context) }
                            cloudConsent = SettingsStore.cloudConsent(context)
                            if (!saved) error = "Cloud AI was turned off, but the change couldn't be saved."
                        }
                    })
                    SettingsPage.SOURCES -> Unit // Opens the one Sources activity directly from Settings.
                    SettingsPage.VOICE -> VoicePage(editor, connections, cloudConsent, preferredLanguages, onLanguages = { voiceLanguagesOpen = true })
                    SettingsPage.PHONE -> PhoneRoleSettings()
                    SettingsPage.DISPLAY -> DisplayPage(editor, onMessage = { message = it })
                    SettingsPage.LAUNCHER -> LauncherProjectSettings()
                    SettingsPage.ANALYTICS -> ModelAnalyticsPage()
                    SettingsPage.DIAGNOSTICS -> DiagnosticsPage(editor.settings, onRunBrain = onRefresh, onActivity = { activityOpen = true }, onClear = { confirmClearSettings = true })
                }
            }
            message?.let { Text(it, style = LumoType.footnote, color = LumoPalette.Label2) }
            (saver.failure ?: error)?.let { Text(it, style = LumoType.footnote, color = LumoPalette.Danger) }
        }
    }

    if (reviewCloud) CloudAiReviewDialog(context, cloudConsent.sources, cloudConsent.providers, onDismiss = { reviewCloud = false }) { preview, providers ->
        scope.launch {
            val saved = withContext(Dispatchers.IO) { SettingsStore.confirmCloudConsent(context, preview, providers) }
            cloudConsent = SettingsStore.cloudConsent(context)
            if (saved) reviewCloud = false else error = "Cloud AI is still off. The review could not be saved."
        }
    }
    if (confirmClearSettings) {
        AlertDialog(
            onDismissRequest = { confirmClearSettings = false },
            title = { Text("Clear AI settings?") },
            text = { Text("This removes saved provider keys and model choices.") },
            confirmButton = {
                TextButton(onClick = {
                    editor.reset(AiSettings())
                    SettingsStore.clear(context)
                    cloudConsent = SettingsStore.cloudConsent(context)
                    connections.clear()
                    message = "AI settings cleared."
                    error = null
                    confirmClearSettings = false
                }) { Text("Clear", color = LumoPalette.Danger) }
            },
            dismissButton = { TextButton(onClick = { confirmClearSettings = false }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun RootPage(cloudOn: Boolean, onMind: () -> Unit, onPage: (SettingsPage) -> Unit) {
    val context = LocalContext.current
    LumoComponents.InsetGroup { SettingActionRow("Lumo's mind", "", onClick = onMind) }
    LumoComponents.InsetGroup {
        SettingsPage.entries.forEachIndexed { index, page ->
            if (index > 0) SettingDivider()
            val value = when (page) {
                SettingsPage.AI -> "Text models"
                SettingsPage.PRIVACY -> if (cloudOn) "Cloud AI on" else "Cloud AI off"
                SettingsPage.VOICE -> SettingsStore.liveProvider(context)?.label.orEmpty()
                else -> ""
            }
            SettingActionRow(page.title, value, onClick = { onPage(page) })
        }
    }
    val version = remember { runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull().orEmpty() }
    SettingsFootnote("Lumo $version \u00b7 Changes save as you make them.")
}

@Composable
private fun PrivacyPage(cloudConsent: CloudConsent, onReview: () -> Unit, onTurnOff: () -> Unit) {
    val context = LocalContext.current
    SettingsSection("Cloud AI") {
        // One control: the switch is the state. Turning it on goes through the review; turning it off is
        // immediate. While on, one row says what is sent and opens the same review to change it.
        SettingSwitch("Cloud AI", cloudConsent.enabled) { on -> if (on) onReview() else onTurnOff() }
        if (cloudConsent.enabled) {
            SettingDivider()
            val sources = CloudSource.entries.filter { it in cloudConsent.sources }.joinToString(", ") { it.label }.ifEmpty { "None" }
            val providers = AiProviderKind.entries.filter { it in cloudConsent.providers }.joinToString(", ") { it.label }
            SettingActionRow("Sent to $providers", sources, onClick = onReview)
        }
        SettingsFootnote("Keys are stored encrypted on this phone and never logged.")
    }
    SettingsSection("Permissions") {
        PermissionRow("System logs", permissionState(context, "logs"))
        SettingDivider()
        PermissionRow("Microphone", permissionState(context, "mic"))
        SettingDivider()
        PermissionRow("Overlay", permissionState(context, "overlay"))
    }
}

@Composable
private fun VoicePage(
    editor: SettingsEditor, connections: SnapshotStateMap<AiProviderKind, ProviderConnection>,
    cloudConsent: CloudConsent, preferredLanguages: List<String>, onLanguages: () -> Unit
) {
    SettingsSection("Transcription") {
        SettingActionRow("Voice notes", "On this phone · Whisper")
        SettingDivider()
        val languageSummary = when (preferredLanguages.size) {
            0 -> "Automatic"
            1 -> SpeechLanguages.label(preferredLanguages.first())
            else -> "${preferredLanguages.size} preferred"
        }
        SettingActionRow("Languages", languageSummary, onClick = onLanguages)
    }
    SettingsSection("Live voice") {
        LiveProviderRows(cloudConsent) { kind ->
            val fields = if (kind == AiProviderKind.GEMINI) AiProviderTabs.gemini else AiProviderTabs.openAi
            val connection = connections[kind] ?: ProviderConnection()
            SettingDivider()
            if (kind == AiProviderKind.GEMINI) {
                var picking by remember { mutableStateOf(false) }
                val model = editor.settings.geminiLiveModel
                SettingActionRow("Live model", model?.removePrefix("models/") ?: "Automatic",
                    if (connection.models.isNotEmpty() || model != null) ({ picking = true }) else null)
                if (connection.models.isEmpty() && model == null) SettingsFootnote("Check the connection below to see available Live models.")
                if (picking) ModelPickerDialog("Live model", connection.models, allowNone = true, noneLabel = "Automatic",
                    onDismiss = { picking = false }) { selected ->
                    editor.set { it.copy(geminiLiveModel = selected) }
                    picking = false
                }
            } else {
                SettingActionRow("Live model", OpenAiLiveWire.MODEL)
            }
            SettingDivider()
            ProviderTab(fields, editor, connection) { connections[kind] = it }
        }
    }
}

@Composable
private fun DisplayPage(editor: SettingsEditor, onMessage: (String) -> Unit) {
    val context = LocalContext.current
    val decisionRevision by DecisionModelDownload.revision.collectAsState()
    val decisionInstalled = remember(decisionRevision) { DecisionModelDownload.isInstalled(context) }
    SettingsSection("Appearance") {
        val options = LumoPalette.Appearance.entries
        SettingsTabs(options.map { it.label }, options.indexOf(LumoPalette.appearance), onSelect = { LumoPalette.choose(context, options[it]) },
            modifier = Modifier.padding(LumoSpace.inset))
    }
    BannerSettingsSection()
    InboxSettingsSection()
    SettingsSection("Notes") {
        SettingSwitch("Link previews", editor.settings.linkPreviews) { on -> editor.set { it.copy(linkPreviews = on) } }
    }
    SettingsSection("Search") {
        SettingSwitch("Search by meaning", editor.settings.embeddingsEnabled) { on -> editor.set { it.copy(embeddingsEnabled = on) } }
        SettingsFootnote(EmbeddingFacts.searchByMeaning(editor.settings.embeddingsEnabled))
    }
    SettingsSection("Notification understanding") {
        SettingActionRow("Optional second pass \u00b7 ${DecisionModelDownload.DISPLAY_SIZE}",
            if (decisionInstalled) "Installed" else "Download", if (decisionInstalled) null else ({
                DecisionModelDownload.enqueue(context)
                onMessage("Download queued for unmetered Wi-Fi.")
            }))
        SettingsFootnote("Checks uncertain notifications again while charging with the screen off. Notification text stays on this phone.")
    }
    SettingsSection("Home") {
        SettingActionRow("Restore default view", "Restore", onClick = {
            onMessage(if (File(context.filesDir, "view.json").delete()) "Default view restored." else "Default view is already active.")
        })
    }
}

@Composable
private fun DiagnosticsPage(settings: AiSettings, onRunBrain: () -> Unit, onActivity: () -> Unit, onClear: () -> Unit) {
    val context = LocalContext.current
    var showDeveloperCommands by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    var checkingMind by remember { mutableStateOf(false) }
    var mindHealth by remember { mutableStateOf<MindDeviceRuntime.Health?>(null) }
    DiagnosticRows()
    SettingsSection("Troubleshooting tools") {
        BrainRunRow("Run Home now", onRunBrain)
        SettingDivider()
        SettingActionRow("Background activity", "View", onClick = onActivity)
        SettingDivider()
        SettingActionRow("Check on-device Mind", if (checkingMind) "Checking…" else "Run",
            onClick = if (checkingMind) null else ({
                checkingMind = true
                mindHealth = null
                scope.launch {
                    try {
                        mindHealth = withContext(Dispatchers.IO) { MindDeviceRuntime.check(context) }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        LumoLog.record(LogEvent.MIND_DEVICE_RUNTIME_FAILED, failure = failure)
                        mindHealth = MindDeviceRuntime.Health.UNAVAILABLE
                    } finally {
                        checkingMind = false
                    }
                }
            }))
        mindHealth?.let { SettingsFootnote(it.label) }
    }
    DeveloperSettingsSection(modelKeySet = listOf(settings.apiKey, settings.openAiKey, settings.openRouterKey).any { it.isNotBlank() }, decisionsKeySet = settings.openRouterKey.isNotBlank())
    SettingsSection("Advanced") {
        SettingActionRow("Developer access commands", if (showDeveloperCommands) "Hide" else "Show", onClick = { showDeveloperCommands = !showDeveloperCommands })
        if (showDeveloperCommands) {
            HorizontalDivider(thickness = LumoSpace.hairline, color = LumoPalette.Separator)
            DeveloperCommand("System logs", "adb shell pm grant ${context.packageName} android.permission.READ_LOGS")
            DeveloperCommand("Microphone", "adb shell pm grant ${context.packageName} android.permission.RECORD_AUDIO")
            DeveloperCommand("Calendar", "adb shell pm grant ${context.packageName} android.permission.READ_CALENDAR")
            DeveloperCommand("Notification access", "adb shell cmd notification allow_listener ${context.packageName}/${context.packageName}.LumoNotificationListener")
            DeveloperCommand("Overlay", "adb shell appops set ${context.packageName} SYSTEM_ALERT_WINDOW allow")
        }
        SettingDivider()
        SettingActionRow("Clear AI settings", "Clear", onClick = onClear, valueColor = LumoPalette.Danger)
    }
}

/**
 * The Cloud AI review (sources + Home prompt preview), saved only on confirm. Settings' switch and Ask's
 * "Allow cloud AI…" (QA Q18) open this same dialog in place; [onDone] says whether consent was saved.
 */
@Composable
internal fun CloudAiConsentDialog(onDone: (saved: Boolean) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val initial = remember { SettingsStore.cloudConsent(context) }
    CloudAiReviewDialog(context, initial.sources, initial.providers, onDismiss = { onDone(false) }) { preview, providers ->
        scope.launch { if (withContext(Dispatchers.IO) { SettingsStore.confirmCloudConsent(context, preview, providers) }) onDone(true) }
    }
}

@Composable
private fun CloudAiReviewDialog(
    context: Context, initial: Set<CloudSource>, initialProviders: Set<AiProviderKind>,
    onDismiss: () -> Unit, onConfirm: (CloudHomeReview, Set<AiProviderKind>) -> Unit
) {
    var selected by remember { mutableStateOf(initial) }
    var providers by remember { mutableStateOf(initialProviders) }
    var preview by remember { mutableStateOf<CloudHomeReview?>(null) }
    LaunchedEffect(selected) {
        preview = null
        val requested = selected
        preview = withContext(Dispatchers.IO) {
            runCatching { ContextBuilder.reviewCloudHome(context, requested) }.getOrElse {
                if (it is kotlinx.coroutines.CancellationException) throw it
                CloudHomeReview(requested, emptyMap(), null, false)
            }
        }
    }
    val current = preview?.takeIf { it.selected == selected }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Allow cloud AI?") },
        text = {
            Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(LumoSpace.compact)) {
                Text("Choose what Lumo can send. Codes and passwords stay on this phone; names and identifiers are masked before anything is sent.",
                    style = LumoType.subhead, color = LumoPalette.Label2)
                AiProviderKind.entries.forEach { kind ->
                    SettingSwitch(kind.destination, kind in providers, horizontalPadding = 0.dp) { on ->
                        providers = if (on) providers + kind else providers - kind
                    }
                }
                HorizontalDivider()
                Text("Text and decisions use only OpenRouter with zero data retention. Direct Gemini and OpenAI are only for Live voice.",
                    style = LumoType.subhead, color = LumoPalette.Label2)
                CloudSource.entries.forEach { source ->
                    SettingSwitch(source.label, source in selected, horizontalPadding = 0.dp) { on ->
                        selected = if (on) selected + source else selected - source
                    }
                }
                if (selected.any { it !in CloudSource.notHome }) {
                    HorizontalDivider()
                    Text("Home preview", style = LumoType.headline, color = LumoPalette.Label)
                    Text(current?.prompt?.value ?: if (current == null) "Checking…" else "Nothing passed the check.",
                        style = LumoType.body, color = LumoPalette.Label2)
                }
            }
        },
        // The user's choice is the authority: confirm once the local review has run, even if no sample passed.
        confirmButton = { TextButton(enabled = current != null && selected.isNotEmpty() && providers.isNotEmpty(), onClick = { current?.let { onConfirm(it, providers) } }) { Text("Allow selected sources") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
private fun VoiceLanguagesScreen(selected: List<String>, onChange: (List<String>) -> Unit, onClose: () -> Unit) {
    val languages = remember {
        val collator = java.text.Collator.getInstance()
        SpeechLanguages.codes.map { it to SpeechLanguages.label(it) }
            .sortedWith { a, b -> collator.compare(a.second, b.second) }
    }
    LumoPage("Transcription languages", onBack = onClose, scroll = false,
        subtitle = "Voice notes stay in the spoken language. Choose up to ${SpeechLanguages.MAX_PREFERRED} languages to prefer when detection is uncertain.") {
        LazyColumn(Modifier.weight(1f), contentPadding = pageBottomPadding()) {
            items(languages, key = { it.first }) { (code, label) ->
                val checked = code in selected
                LumoComponents.ListRow(title = label, trailing = {
                    Switch(
                        checked = checked,
                        enabled = checked || selected.size < SpeechLanguages.MAX_PREFERRED,
                        onCheckedChange = { on -> onChange(if (on) selected + code else selected - code) }
                    )
                })
                SettingDivider()
            }
        }
    }
}

private fun permissionState(context: Context, type: String): Boolean = when (type) {
    "mic" -> ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    "calendar" -> ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED
    "overlay" -> Settings.canDrawOverlays(context)
    "notifications" -> Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners")
        ?.split(':')?.contains(android.content.ComponentName(context, LumoNotificationListener::class.java).flattenToString()) == true
    "logs" -> runCatching {
        val ops = context.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        ops.checkOpNoThrow("android:read_logs", Process.myUid(), context.packageName) == AppOpsManager.MODE_ALLOWED
    }.getOrDefault(false)
    else -> false
}
