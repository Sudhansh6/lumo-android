package com.sudhansh6.lumo

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun MindLearningControls(model: MindReadModel) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var chooseSource by remember { mutableStateOf(false) }
    var forget by remember { mutableStateOf<MindSource?>(null) }
    var busy by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf("") }
    Column(Modifier.padding(horizontal = LumoSpace.small)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(LumoSpace.small)) {
            Text("Pause learning", style = LumoType.body, color = LumoPalette.Label)
            Switch(checked = model.learningPaused, onCheckedChange = { paused -> scope.launch { MindRuntime.setLearningPaused(context, paused) } })
        }
        Text("Agent saves a memory when you ask it to remember. Episodes record memory changes you request and skills you run successfully, without their contents.",
            style = LumoType.footnote, color = LumoPalette.Label2)
        model.recentSignal?.let { signal ->
            val time = android.text.format.DateFormat.getTimeFormat(context).format(java.util.Date(signal.atMillis))
            Text("Last seen this session: ${MindTree.sourceLabel(signal.source)} · $time today", style = LumoType.footnote, color = LumoPalette.Label2)
        }
        Text(if (model.silentRoutineHidden) "You deleted the silent-mode routine. It won’t be suggested again."
            else if (model.silentDays == 0) "Turning on silent mode in Control Center on three different days in a week suggests a routine."
            else "Silent mode in Control Center: ${model.silentDays} of the last 7 days. Three days qualify for review.",
            style = LumoType.footnote, color = LumoPalette.Label2)
        TextButton(enabled = !busy && !model.learningPaused, onClick = {
            scope.launch {
                busy = true
                try { result = MindRuntime.consolidateNow(context) }
                finally { busy = false }
            }
        }) { Text(if (busy) "Reviewing…" else if (model.pendingCount > 0) "Review memories now (${model.pendingCount})" else "Review memories now",
            color = if (!busy && !model.learningPaused) LumoPalette.Tint else LumoPalette.Label3) }
        TextButton(onClick = { chooseSource = true }) { Text("Forget by source") }
        DropdownMenu(expanded = chooseSource, onDismissRequest = { chooseSource = false }) {
            MindSource.entries.forEach { source ->
                DropdownMenuItem(text = { Text(MindTree.sourceLabel(source)) }, onClick = { chooseSource = false; forget = source })
            }
        }
        if (result.isNotEmpty()) Text(result, style = LumoType.subhead, color = LumoPalette.Label2)
    }
    forget?.let { source ->
        val label = MindTree.sourceLabel(source)
        AlertDialog(onDismissRequest = { forget = null }, title = { Text("Forget memories from $label?") },
            text = { Text("Lumo will remove what it learned from this source. Original items won’t change.") },
            confirmButton = { TextButton(onClick = {
                forget = null
                scope.launch { MindRuntime.forgetSource(context, source); result = "Forgot learned data from $label" }
            }) { Text("Forget") } }, dismissButton = { TextButton(onClick = { forget = null }) { Text("Cancel") } })
    }
}

@Composable
internal fun MindMemoryEditor(memory: MindMemory, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var text by remember(memory.id, memory.updatedAtMillis) { mutableStateOf(memory.text) }
    Column(verticalArrangement = Arrangement.spacedBy(LumoSpace.small)) {
        Text("From ${MindTree.sourceLabel(memory.source)}", style = LumoType.subhead, color = LumoPalette.Label2)
        OutlinedTextField(value = text, onValueChange = { text = it.take(8_000) }, label = { Text("Memory") })
        TextButton(enabled = text.isNotBlank() && text != memory.text, onClick = { scope.launch { MindRuntime.editMemory(context, memory.id, text) } }) { Text("Save edit") }
        if (memory.status == MindMemoryStatus.SUGGESTED) {
            TextButton(enabled = text == memory.text, onClick = { scope.launch { MindRuntime.confirmMemory(context, memory.id) } }) { Text("Confirm memory") }
        }
        TextButton(onClick = { scope.launch { if (MindRuntime.deleteMemory(context, memory.id)) onBack() } }) { Text("Delete memory") }
    }
}

@Composable
internal fun MindSystemEditor(path: String) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var text by remember(path) { mutableStateOf<String?>(null) }
    var result by remember(path) { mutableStateOf("") }
    androidx.compose.runtime.LaunchedEffect(path) { text = MindRuntime.readFile(context, path) }
    Column(verticalArrangement = Arrangement.spacedBy(LumoSpace.small)) {
        text?.let { value ->
            OutlinedTextField(value = value, onValueChange = { if (it.encodeToByteArray().size <= 950) text = it }, label = { Text("Local text") })
            TextButton(enabled = value.isNotBlank(), onClick = {
                scope.launch { result = if (MindRuntime.editSystemFile(context, path, value)) "Saved on this phone" else "Couldn’t save" }
            }) { Text("Save edit") }
        }
        if (result.isNotBlank()) Text(result, style = LumoType.subhead, color = LumoPalette.Label2)
    }
}

@Composable
internal fun MindSkillEditor(skill: MindSkill, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var running by remember(skill.id) { mutableStateOf(false) }
    var title by remember(skill.id, skill.title) { mutableStateOf(skill.title) }
    var result by remember(skill.id) { mutableStateOf("") }
    Column(verticalArrangement = Arrangement.spacedBy(LumoSpace.small)) {
        skill.steps.forEachIndexed { i, step -> Text("${i + 1}. $step", style = LumoType.body, color = LumoPalette.Label) }
        (skill.disabledReason ?: result.ifBlank { skill.lastOutcome }).takeUnless { it.isNullOrBlank() }?.let {
            Text(it, style = LumoType.subhead, color = LumoPalette.Label2)
        }
        if (skill.status != MindSkillStatus.DISABLED && skill.steps.isNotEmpty()) {
            OutlinedTextField(value = title, onValueChange = { title = it.take(120) }, label = { Text("Name") }, singleLine = true)
            TextButton(enabled = title.isNotBlank() && title != skill.title && !running, onClick = { scope.launch { MindRuntime.editSkillTitle(context, skill.id, title) } }) { Text("Save name") }
        }
        when (skill.status) {
            MindSkillStatus.SUGGESTED -> TextButton(onClick = { scope.launch { MindRuntime.confirmSkill(context, skill.id) } }) { Text("Confirm") }
            MindSkillStatus.CONFIRMED -> TextButton(enabled = !running && skill.steps.isNotEmpty(), onClick = {
                val activity = context.findActivity() ?: return@TextButton
                scope.launch {
                    running = true
                    try {
                        result = when (MindRuntime.runSkill(activity, skill.id)) {
                            MindRunResult.COMPLETED -> "Completed"
                            MindRunResult.FAILED -> "A step was unavailable"
                            MindRunResult.NOT_AVAILABLE -> "Not available right now"
                        }
                    } finally { running = false }
                }
            }) { Text("Run now") }
            MindSkillStatus.DISABLED -> Unit
        }
        TextButton(enabled = !running, onClick = { scope.launch { if (MindRuntime.deleteSkill(context, skill.id)) onBack() } }) {
            Text(if (skill.status == MindSkillStatus.SUGGESTED) "Dismiss suggestion" else "Delete")
        }
    }
}

/**
 * A Home skill: on/off and what it shows, through UiConfigStore's versioned edits with Undo. A routine the agent
 * suggested shows its plan and Apply instead (nothing runs until then).
 */
@Composable
internal fun HomeSkillEditor(skill: Skill, suggested: Boolean, onApplied: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = remember { UiConfigStore.shared(context.filesDir) }
    val snapshot by store.state.collectAsState()
    var error by remember(skill.id) { mutableStateOf<String?>(null) }
    fun save(next: Skill, after: suspend () -> Unit = {}) = scope.launch {
        try {
            store.update(snapshot.revision) { it.copy(skills = UiConfigStore.applyEdits(it.skills, listOf(SkillEdit("upsert", next.id, next)), origin = UiConfigStore.origin("Made in Settings"))) }
            after()
            LumoBus.publish("view.updated", "source" to "skills")
        } catch (_: Exception) { error = "Couldn't save that. Try again." }
    }
    if (suggested) SettingsSection("Suggested routine") {
        SettingsFootnote("Review the routine below before applying. Cloud AI and the existing privacy guard still apply.", LumoPalette.Label2)
        SettingDivider()
        SettingActionRow("Apply", "", onClick = { save(skill) {
            withContext(Dispatchers.IO) { MemoryStore.updateSkillState(context) { s -> s.copy(pending = s.pending.filterNot { it.id == skill.id }) } }
            onApplied()
        } })
    } else SettingsSection("On Home") {
        SettingSwitch("On", skill.enabled) { save(skill.copy(enabled = it)) }
        SettingDivider()
        SettingsFootnote(listOfNotNull(skill.window?.routine ?: "Matching items", MindTree.sectionLabel(skill.show.section),
            skill.show.actions.joinToString { it.label.ifBlank { it.tool } }.ifBlank { null }, skill.into?.let { "Focus: $it" }).joinToString(" · "))
        if (snapshot.revision > 0) {
            SettingDivider()
            SettingActionRow("Undo latest change", "Undo", onClick = { scope.launch {
                if (store.undo(snapshot.revision) == null) error = "That change can no longer be undone."
                else LumoBus.publish("view.updated", "source" to "skills")
            } })
        }
    }
    error?.let { Text(it, style = LumoType.footnote, color = LumoPalette.Danger) }
    MindSkillContentSections(MindSkillDetail.home(skill))
}

/** A site reader (RecipeRunner): its status and last error; Delete. Lumo rewrites a broken one on its next run. */
@Composable
internal fun RecipeEditor(recipe: Recipe, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    Column(verticalArrangement = Arrangement.spacedBy(LumoSpace.small)) {
        Text(ApiErrorBody.redact(RecipeLabels.status(recipe, System.currentTimeMillis())), style = LumoType.subhead, color = LumoPalette.Label2)
        TextButton(onClick = { scope.launch { withContext(Dispatchers.IO) { RecipeRunner.book(context).delete(recipe.id) }; onBack() } }) { Text("Delete") }
    }
    MindSkillContentSections(MindSkillDetail.reader(recipe))
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
