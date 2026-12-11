package com.sudhansh6.lumo

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Notion setup under its Sources row: how to make the token, then paste it. The token is checked, then encrypted. */
internal object NotionSetup {
    val steps = listOf(
        "Open notion.so/my-integrations and choose New integration: type Internal, your workspace.",
        "Under Capabilities, turn on Read content, Update content and Insert content.",
        "Copy the Internal Integration Secret.",
        "In Notion, open a page › ••• › Connections › add the integration to make that page visible to Lumo.",
        "Paste the secret below. After connecting, choose which pages to sync as spaces.",
    )
}

@Composable
internal fun NotionSetupForm(onDone: () -> Unit, onMessage: (String) -> Unit, readOnly: Boolean = false,
                             onImport: ((Long) -> Unit)? = null) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var token by remember { mutableStateOf("") }
    var revealed by remember { mutableStateOf(false) }
    var checking by remember { mutableStateOf(false) }
    val generation = remember { SavedNotionStore.generation.value }
    val steps = if (readOnly) listOf(
        "In Notion, create an internal integration with Read content only at notion.so/my-integrations.",
        "Open the Notion page you want to read and add the integration under Connections.",
        "Paste its secret here, not in Agent. Only this page is copied; workspace sync stays off."
    ) else NotionSetup.steps
    Column(verticalArrangement = Arrangement.spacedBy(LumoSpace.compact)) {
        steps.forEachIndexed { index, step ->
            Text("${index + 1}. $step", style = LumoType.subhead, color = LumoPalette.Label2)
        }
        SettingInputRow("Secret", token, { token = it }, onCommit = {}, secret = true, revealed = revealed, onReveal = { revealed = !revealed })
        Row(horizontalArrangement = Arrangement.spacedBy(LumoSpace.compact)) {
            LumoComponents.PillButton(if (checking) "Checking…" else if (onImport != null) "Connect and import" else "Connect", LumoComponents.PillVariant.Secondary, enabled = token.isNotBlank() && !checking, onClick = {
                val input = token.trim()
                checking = true
                scope.launch {
                    var linkedGeneration = -1L
                    val problem = withContext(Dispatchers.IO) {
                        try {
                            if (readOnly) check(SavedNotionStore.blocked(context) == null)
                            val me = NotionClient(OkHttpNotionTransport(input)).me()
                            ensureActive()
                            if (readOnly) synchronized(NotionStore) {
                                require(me.str("object") == "user" && me.str("type") == "bot")
                                NotionStore.saveWorkGrant(context, input, generation)
                                linkedGeneration = SavedNotionStore.generation.value
                            } else {
                                NotionStore.saveToken(context, input)
                                val workspace = me.obj("bot")?.str("workspace_name")
                                NotionStore.saveState(context, NotionStore.state(context).copy(workspace = workspace, lastError = null))
                            }
                            null
                        } catch (c: CancellationException) { throw c }
                        catch (e: Exception) {
                            if (readOnly) "Couldn’t verify read access. Check the connection and try again."
                            else if (e is NotionException) e.reason else "Couldn’t reach Notion. Try again."
                        }
                    }
                    checking = false
                    if (problem != null) onMessage(problem)
                    else if (readOnly) {
                        token = ""
                        if (onImport != null) onImport(linkedGeneration)
                        else { onMessage("Linked Notion for read-only page imports."); onDone() }
                    } else {
                        token = ""
                        onMessage("Linked Notion. Open Notion in Sources and choose the spaces to sync.")
                        onDone()
                    }
                }
            })
            LumoComponents.PillButton("Cancel", LumoComponents.PillVariant.Quiet, enabled = !checking, onClick = onDone)
        }
    }
}
