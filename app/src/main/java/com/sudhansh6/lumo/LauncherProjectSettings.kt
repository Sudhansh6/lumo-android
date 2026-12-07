package com.sudhansh6.lumo

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class ProjectReview(val base: UiConfigSnapshot, val config: UiConfig)

internal sealed interface LauncherProjectSample {
    val title: String
    data class Home(val config: UiConfig) : LauncherProjectSample { override val title = "Preview Home" }

    companion object {
        fun changed(old: UiConfig, next: UiConfig): LauncherProjectSample? =
            Home(next).takeIf { LauncherProject.homeChanged(old, next) }
    }
}

@Composable
internal fun LauncherProjectSettings() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = remember(context) { UiConfigStore.shared(context.applicationContext.filesDir) }
    val current by store.state.collectAsState()
    var loaded by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<ProjectReview?>(null) }
    var sample by remember { mutableStateOf<LauncherProjectSample?>(null) }
    var status by remember { mutableStateOf<String?>(null) }
    var undo by remember { mutableStateOf<Long?>(null) }
    var busy by remember { mutableStateOf(false) }
    LaunchedEffect(store) { store.load(); loaded = true }

    fun review(base: UiConfigSnapshot, next: UiConfig) {
        pending = ProjectReview(base, next).takeUnless { next == base.config }
        status = if (pending == null) "No changes to preview." else null
    }
    val importProject = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            busy = true
            pending = null
            try {
                val base = store.load()
                val next = withContext(Dispatchers.IO) {
                    val raw = context.contentResolver.openInputStream(uri)?.use { input ->
                        val bytes = ByteArray(LauncherProject.MAX_BYTES + 1)
                        var length = 0
                        while (length < bytes.size) {
                            val read = input.read(bytes, length, bytes.size - length)
                            if (read <= 0) break
                            length += read
                        }
                        require(length in 1..LauncherProject.MAX_BYTES)
                        bytes.decodeToString(endIndex = length, throwOnInvalidSequence = true)
                    } ?: error("No document")
                    LauncherProject.apply(base.config, raw)
                }
                review(base, next)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { status = "That file isn’t a valid launcher project. Nothing changed." }
            finally { busy = false }
        }
    }
    val exportProject = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) scope.launch {
            busy = true
            try {
                val content = LauncherProject.export(store.load().config)
                withContext(Dispatchers.IO) {
                    context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(content.encodeToByteArray()) } ?: error("No document")
                }
                status = "Exported launcher project."
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { status = "Couldn’t export the launcher project." }
            finally { busy = false }
        }
    }
    if (!loaded) return
    LumoComponents.InsetGroup {
        LumoComponents.ListRow("Preview Home", trailingValue = current.config.homePage.layout.label, divider = true,
            enabled = !busy, onClick = { sample = LauncherProjectSample.Home(current.config) })
        LumoComponents.ListRow("Import project", divider = true, enabled = !busy, onClick = { importProject.launch(arrayOf("application/json", "text/plain")) })
        LumoComponents.ListRow("Export project", divider = true, enabled = !busy, onClick = { exportProject.launch("lumo-launcher.json") })
        LumoComponents.ListRow("Restore default launcher", enabled = !busy, onClick = { review(current, LauncherProject.restore(current.config)) })
    }
    status?.let { Text(it, style = LumoType.subhead, color = LumoPalette.Label2) }
    undo?.takeIf { it == current.revision }?.let { revision ->
        LumoComponents.PillButton("Undo", LumoComponents.PillVariant.Quiet, {
            if (!busy && !context.phoneLocked()) scope.launch {
                busy = true
                try {
                    val restored = store.undo(revision)
                    if (restored != null) LumoBus.publish("view.updated", "source" to "interface")
                    status = if (restored == null) "The launcher has changed since then." else "Restored the previous launcher."
                    undo = null
                } catch (_: java.io.IOException) { status = "Couldn’t undo. Nothing changed." }
                finally { busy = false }
            }
        }, enabled = !busy)
    }
    pending?.let { proposal ->
        val stale = proposal.base.revision != current.revision
        Column(verticalArrangement = Arrangement.spacedBy(LumoSpace.small)) {
            Text("Review launcher changes", style = LumoType.title2, color = LumoPalette.Label)
            val changes = remember(proposal) { AskInterface.describe(proposal.base.config, proposal.config).rows }
            changes.forEach { change ->
                Text(change.title, style = LumoType.headline, color = LumoPalette.Label)
                Text(change.source, style = LumoType.subhead, color = LumoPalette.Label2)
            }
            if (stale) Text("The launcher changed. Import the file again.", style = LumoType.subhead, color = LumoPalette.Label2)
            if (!stale) LauncherProjectSample.changed(proposal.base.config, proposal.config)?.let { preview ->
                LumoComponents.PillButton(preview.title, LumoComponents.PillVariant.Quiet, { sample = preview })
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(LumoSpace.compact)) {
                LumoComponents.PillButton("Apply", LumoComponents.PillVariant.Primary, {
                    if (!busy && !context.phoneLocked()) scope.launch {
                        busy = true
                        try {
                            val saved = store.update(proposal.base.revision) {
                                require(!context.phoneLocked())
                                proposal.config
                            }
                            if (saved != null) {
                                undo = saved.revision
                                LumoBus.publish("view.updated", "source" to "interface")
                                status = "Launcher updated."
                            }
                            pending = null
                        } catch (_: IllegalArgumentException) { status = "Couldn’t apply this preview. Nothing changed." }
                        catch (_: java.io.IOException) { status = "Couldn’t save the launcher. Nothing changed." }
                        finally { busy = false }
                    }
                }, enabled = !busy && !stale)
                LumoComponents.PillButton("Cancel", LumoComponents.PillVariant.Quiet, { pending = null }, enabled = !busy)
            }
        }
    }
    sample?.let { LauncherProjectPreviewDialog(it) { sample = null } }
}

/** Same page renderers, but synthetic data and no native actions. */
@Composable
internal fun LauncherProjectPreviewDialog(sample: LauncherProjectSample, onClose: () -> Unit) {
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(LumoPalette.Canvas).padding(LumoSpace.inset)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(sample.title, Modifier.weight(1f), style = LumoType.title2, color = LumoPalette.Label)
                LumoComponents.PillButton("Done", LumoComponents.PillVariant.Quiet, onClose)
            }
            Text("Sample content", style = LumoType.footnote, color = LumoPalette.Label2)
            val modifier = Modifier.weight(1f).fillMaxWidth()
            when (sample) {
                is LauncherProjectSample.Home -> LauncherPreviewSurface(sample.config, modifier)
            }
        }
    }
}
