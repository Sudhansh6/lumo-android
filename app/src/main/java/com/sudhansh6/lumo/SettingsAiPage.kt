package com.sudhansh6.lumo

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One provider's Connect result while Settings is open; Voice reads Gemini's models for transcription. */
internal data class ProviderConnection(val models: List<String> = emptyList(), val status: String? = null, val failed: Boolean = false, val connecting: Boolean = false)

/** Where one provider's settings live in [AiSettings]. A new provider is one more entry in [AiProviderTabs.all]. */
internal class ProviderFields(
    val kind: AiProviderKind,
    val key: (AiSettings) -> String,
    val withKey: (AiSettings, String) -> AiSettings,
    val model: (AiSettings) -> String,
    val withModel: (AiSettings, String) -> AiSettings,
    val thinking: (AiSettings) -> ThinkingLevel,
    val withThinking: (AiSettings, ThinkingLevel) -> AiSettings,
    val discover: suspend (key: String) -> List<String>
)

internal object AiProviderTabs {
    private fun gemini(s: AiSettings) = s.copy(providerPreset = "Gemini", baseUrl = ProviderPresets.baseUrl("Gemini"))

    val openAi = ProviderFields(
        AiProviderKind.OPENAI, { it.openAiKey }, { s, v -> s.copy(openAiKey = v) }, { it.openAiModel }, { s, v -> s.copy(openAiModel = v) },
        { it.openAiThinking }, { s, v -> s.copy(openAiThinking = v) },
        { key -> AiRouter.openAiTextModels(ModelDiscovery.connect(ProviderPresets.baseUrl("OpenAI"), key)) }
    )
    val gemini = ProviderFields(
        AiProviderKind.GEMINI, { it.apiKey }, { s, v -> gemini(s).copy(apiKey = v) }, { it.model }, { s, v -> gemini(s).copy(model = v) },
        { it.geminiThinking }, { s, v -> s.copy(geminiThinking = v) },
        // Gemini's own list (GET v1beta/models), not the OpenAI-compat /models that 404s; saved for the daily refresh.
        { key -> withContext(Dispatchers.IO) { GeminiClient.discoverGeminiModels(key) }.also { GeminiModels.save(it) } }
    )

    val openRouter = ProviderFields(
        AiProviderKind.OPENROUTER, { it.openRouterKey }, { s, v -> s.copy(openRouterKey = v) },
        { it.openRouterModel }, { s, v -> s.copy(openRouterModel = v) },
        { it.openRouterThinking }, { s, v -> s.copy(openRouterThinking = v) },
        { _ -> withContext(Dispatchers.IO) { OpenRouterModels.discover() } }
    )

    val all = listOf(openRouter, openAi, gemini)

    /** Picking a model keeps the effort if it supports it, else the nearest one it does. */
    fun pickModel(fields: ProviderFields, settings: AiSettings, model: String): AiSettings {
        val next = fields.withModel(settings, model)
        return fields.withThinking(next, ReasoningChoices.coerce(ReasoningChoices.forModel(fields.kind, model), fields.thinking(next)))
    }

}

/** Settings → AI: one ZDR text path; direct keys are only for realtime Live voice. */
@Composable
internal fun SettingsAiPage(
    editor: SettingsEditor, connections: SnapshotStateMap<AiProviderKind, ProviderConnection>,
    cloudConsent: CloudConsent, onAllow: (AiProviderKind) -> Unit
) {
    val context = LocalContext.current
    val settings = editor.settings
    SettingsSection("Home refresh") {
        BrainRunRow("Run Home now") { HomeRefresh.runNow(context) }
        SettingsFootnote("Home always updates from this phone. A cloud provider can add cards only from the sources you allow.", LumoPalette.Label2)
    }
    // R4: one row per job, each with its own model and effort. Text always goes through OpenRouter (zero retention).
    SettingsSection("Models") {
        if (cloudConsent.enabled && AiProviderKind.OPENROUTER !in cloudConsent.providers) {
            SettingActionRow("Allow OpenRouter for text and decisions", "Allow", { onAllow(AiProviderKind.OPENROUTER) })
            SettingDivider()
        }
        var open by rememberSaveable { mutableStateOf<String?>(null) }
        val listed = connections[AiProviderKind.OPENROUTER]?.models.orEmpty()
        ModelRoles.all.forEach { role ->
            ModelRoleRow(role, editor, listed, open == role.title) { open = if (open == role.title) null else role.title }
            SettingDivider()
        }
        SettingActionRow("Voice notes", "On this phone")
        SettingDivider()
        LiveProviderRows(cloudConsent)
        SettingsFootnote("Text uses only OpenRouter with zero data retention, after codes are dropped and identifiers masked on this phone. Nothing leaves the phone for a job until Cloud AI allows it.", LumoPalette.Label2)
        SettingsFootnote("Keys are stored encrypted on this phone and never logged. Changes save as you make them.")
    }

    val tabs = AiProviderTabs.all.map { if (it.kind.supportsLive) "${it.kind.label} Live" else it.kind.label }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    SettingsTabs(tabs, tab, { tab = it })
    val fields = AiProviderTabs.all[tab.coerceIn(AiProviderTabs.all.indices)]
    SettingsSection(fields.kind.label) {
        ProviderTab(fields, editor, connections[fields.kind] ?: ProviderConnection()) { connections[fields.kind] = it }
        if (fields.kind == AiProviderKind.OPENROUTER) {
            SettingDivider()
            SettingsFootnote("Zero data retention: on")
            SettingActionRow("Credits", "Add OpenRouter credits", {
                context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("https://openrouter.ai/settings/credits")))
            })
            val status by OpenRouterStatus.last.collectAsState()
            val decisionsStatus by OpenRouterStatus.decisions.collectAsState()
            LumoComponents.ListRow("Generation status", subtitle = status)
            SettingDivider()
            LumoComponents.ListRow("Privacy check status", subtitle = decisionsStatus)
            SettingsFootnote("Only zero-retention endpoints are eligible. If none supports your model, the request fails; retention is never weakened.")
        }
    }
}

/** Choosing a destination never grants the microphone. That named approval happens only on the Live surface. */
@Composable
internal fun LiveProviderRows(consent: CloudConsent) {
    val context = LocalContext.current
    var selected by remember { mutableStateOf(SettingsStore.liveProvider(context)) }
    var grant by remember(selected, consent) { mutableStateOf(selected?.let { SettingsStore.liveMicrophoneAllowed(context, it) } == true) }
    var error by remember { mutableStateOf(false) }
    SettingMenuRow("Live voice", selected?.label ?: "Choose a provider", AiProviderKind.entries.filter { it.supportsLive }, { it.label }) { kind ->
        error = !SettingsStore.selectLiveProvider(context, kind)
        selected = SettingsStore.liveProvider(context)
    }
    selected?.let { kind ->
        if (grant) {
            SettingDivider()
            SettingActionRow("${kind.label} Live microphone", "Turn off", {
                error = !SettingsStore.revokeLiveMicrophone(context, kind)
                grant = SettingsStore.liveMicrophoneAllowed(context, kind)
            })
        }
    }
    SettingsFootnote(if (error) "Couldn’t save this change." else "Live uses only the selected provider. Changing it ends an active cloud session. Allow its microphone separately when you start Live.", LumoPalette.Label2)
}

@Composable
private fun ProviderTab(fields: ProviderFields, editor: SettingsEditor, connection: ProviderConnection, onConnection: (ProviderConnection) -> Unit) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val settings = editor.settings
    val kind = fields.kind
    val key = fields.key(settings)
    val model = fields.model(settings)
    var reveal by remember { mutableStateOf(false) }
    val choices = ReasoningChoices.forModel(kind, model)
    // A level the model doesn't take (an older choice, a new model) moves to the nearest one it does.
    LaunchedEffect(kind, model) {
        val level = fields.thinking(editor.settings)
        if (ReasoningChoices.coerce(choices, level) != level) editor.set { fields.withThinking(it, ReasoningChoices.coerce(choices, level)) }
    }

    SettingInputRow("API key", key, { v -> editor.type { fields.withKey(it, v) }; if (connection.status != null) onConnection(connection.copy(status = null, failed = false)) }, editor::commit, secret = true, revealed = reveal, onReveal = { reveal = !reveal })
    SettingActionRow("Paste API key", "Paste", {
        val clipboard = context.getSystemService(android.content.ClipboardManager::class.java)
        clipboard.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()?.trim()?.takeIf(String::isNotEmpty)?.let { pasted ->
            editor.set { fields.withKey(it, pasted) }
            onConnection(connection.copy(status = null, failed = false))
        }
    })
    SettingDivider()
    val connectValue = when {
        key.isBlank() -> "Add a key"
        connection.connecting -> "Checking\u2026"
        connection.failed -> "Try again"
        else -> "Check key"
    }
    SettingActionRow("Connection", connectValue, if (key.isBlank() || connection.connecting) null else ({
        editor.commit()
        onConnection(connection.copy(connecting = true, status = null, failed = false))
        scope.launch {
            val next = try {
                val models = fields.discover(key.trim())
                val count = if (models.size == 1) "1 model found" else "${models.size} models found"
                ProviderConnection(models, "$count. Generation not tested.")
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: CloudRequestBlocked) {
                ProviderConnection(connection.models, "Turn on Cloud AI for ${kind.label} first (Settings \u203a Privacy).", failed = true)
            } catch (e: Exception) {
                ProviderConnection(connection.models, e.message ?: "Couldn't reach ${kind.label}.", failed = true)
            }
            onConnection(next)
        }
    }), valueColor = if (connection.failed) LumoPalette.Danger else null)
    connection.status?.let { SettingsFootnote(it, if (connection.failed) LumoPalette.Danger else LumoPalette.Label2) }
    SettingsFootnote(if (kind == AiProviderKind.OPENROUTER) "Used for every text job above. Choose each job's model in Models."
        else "Used only for realtime Live voice.", LumoPalette.Label2)
}

/** One job that uses a text model; its model and effort live in [AiSettings]. */
internal class ModelRole(
    val title: String, val use: String,
    val model: (AiSettings) -> String, val withModel: (AiSettings, String) -> AiSettings,
    val thinking: ((AiSettings) -> ThinkingLevel)? = null, val withThinking: ((AiSettings, ThinkingLevel) -> AiSettings)? = null
)

internal object ModelRoles {
    val all = listOf(
        ModelRole("Ask", "Everyday questions", { it.openRouterAskModel }, { s, v -> s.copy(openRouterAskModel = v) },
            { it.openRouterAskThinking }, { s, v -> s.copy(openRouterAskThinking = v) }),
        ModelRole("Ask harder", "Think harder, and Home or skill edits", { it.openRouterModel }, { s, v -> s.copy(openRouterModel = v) },
            { it.openRouterThinking }, { s, v -> s.copy(openRouterThinking = v) }),
        ModelRole("Home and background", "Home cards, Focus refresh and learning", { it.openRouterAutomaticModel }, { s, v -> s.copy(openRouterAutomaticModel = v) },
            { it.openRouterAutomaticThinking }, { s, v -> s.copy(openRouterAutomaticThinking = v) }),
        ModelRole("Privacy checks", "Decides what may leave the phone", { it.openRouterDecisionsModel }, { s, v -> s.copy(openRouterDecisionsModel = v) }),
    )

    /** "gpt-6.2-sol · Medium": the model's own name, then its effort when it takes one. */
    fun summary(role: ModelRole, settings: AiSettings): String {
        val model = role.model(settings)
        if (model.isBlank()) return "Not set"
        val name = model.substringAfter('/')
        val choices = ReasoningChoices.forModel(AiProviderKind.OPENROUTER, model)
        val level = role.thinking?.invoke(settings)?.let { ReasoningChoices.coerce(choices, it) }
        return if (level == null || choices.isEmpty()) name else "$name · ${level.label}"
    }
}

@Composable
private fun ModelRoleRow(role: ModelRole, editor: SettingsEditor, listed: List<String>, expanded: Boolean, onToggle: () -> Unit) {
    val settings = editor.settings
    var picking by remember { mutableStateOf(false) }
    LumoComponents.ListRow(role.title, subtitle = role.use, onClick = onToggle,
        trailingValue = ModelRoles.summary(role, settings), trailingColor = LumoPalette.Label2, chevron = true)
    if (!expanded) return
    SettingDivider()
    SettingInputRow("Model ID", role.model(settings), { v -> editor.type { role.withModel(it, v) } }, editor::commit)
    SettingDivider()
    SettingActionRow("Choose from list", if (listed.isEmpty()) "Check key first" else "${listed.size} models",
        if (listed.isEmpty()) null else ({ picking = true }))
    val thinking = role.thinking
    val withThinking = role.withThinking
    if (thinking != null && withThinking != null) {
        SettingDivider()
        val choices = ReasoningChoices.forModel(AiProviderKind.OPENROUTER, role.model(settings))
        if (choices.isEmpty()) SettingActionRow("Reasoning effort", "Not supported by this model", valueColor = LumoPalette.Label3)
        else SettingMenuRow("Reasoning effort", ReasoningChoices.coerce(choices, thinking(settings)).label, choices, { it.label }) { effort ->
            editor.set { withThinking(it, effort) }
        }
    }
    if (picking) ModelPickerDialog(role.title, listed, allowNone = false, onDismiss = { picking = false }) { chosen ->
        chosen?.let { m -> editor.set { s ->
            val next = role.withModel(s, m)
            val t = role.thinking; val w = role.withThinking
            if (t != null && w != null) w(next, ReasoningChoices.coerce(ReasoningChoices.forModel(AiProviderKind.OPENROUTER, m), t(next))) else next
        } }
        picking = false
    }
}

@Composable
internal fun ModelPickerDialog(title: String, models: List<String>, allowNone: Boolean, onDismiss: () -> Unit, onSelect: (String?) -> Unit) {
    var query by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(Modifier.height(LumoSpace.dialogMaxHeight).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(LumoSpace.tight)) {
                if (models.size > 15) OutlinedTextField(value = query, onValueChange = { query = it }, modifier = Modifier.fillMaxWidth(), singleLine = true, label = { Text("Search models") })
                if (allowNone) TextButton(onClick = { onSelect(null) }) { Text("Not set") }
                models.filter { models.size <= 15 || it.contains(query, ignoreCase = true) }.forEach { model ->
                    TextButton(onClick = { onSelect(model) }, modifier = Modifier.fillMaxWidth()) { Text(model, modifier = Modifier.fillMaxWidth()) }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } }
    )
}
