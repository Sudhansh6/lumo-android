package com.sudhansh6.lumo

import android.app.Activity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * "Use this phone's Google account": pick an account (or re-allow [email]'s), grant gmail.readonly, read the address,
 * add the account and start its first sync. Returns the action to call from a row.
 */
@Composable
internal fun rememberGoogleConnect(onMessage: (String) -> Unit, onChanged: () -> Unit): (String?) -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    suspend fun finish(result: AuthorizationResult) {
        val token = result.accessToken ?: return onMessage("Google didn't grant access to Gmail.")
        val added = withContext(Dispatchers.IO) { runCatching { GmailApiSync.profileEmail(token) }.getOrNull()?.let { EmailAccounts.addGoogle(context, it) } }
        if (added == null) onMessage("Lumo couldn't read the Gmail address. Try again.")
        else { ConnectorScheduler.syncNow(context, added.id); onMessage("Linked ${added.email}. Reading the last 30 days.") }
        onChanged()
    }
    val consent = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { response ->
        scope.launch {
            val data = response.data ?: return@launch onMessage(GmailFailure.NO_AUTH_RESULT)
            val result = try {
                Identity.getAuthorizationClient(context).getAuthorizationResultFromIntent(data)
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                return@launch onMessage(GmailFailure.token(error))
            }
            finish(result)
        }
    }
    return remember(context) {
        { email ->
            val activity = generateSequence(context) { (it as? android.content.ContextWrapper)?.baseContext }.filterIsInstance<Activity>().firstOrNull()
            if (activity != null) scope.launch {
                val result = runCatching { Identity.getAuthorizationClient(activity).authorize(GoogleAccountAuth.request(email)).awaitResult() }.getOrElse { error ->
                    if (error is CancellationException) throw error
                    onMessage(GmailFailure.token(error))
                    return@launch
                }
                val pending = result.pendingIntent
                if (result.hasResolution() && pending != null) consent.launch(IntentSenderRequest.Builder(pending.intentSender).build()) else finish(result)
            }
        }
    }
}

/** A Lumo text field: group fill, radius 12, label3 placeholder, tint cursor; no outline. */
@Composable
internal fun SourceField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    keyboard: KeyboardType = KeyboardType.Text,
    secret: Boolean = false,
) {
    LumoTextFields.BasicTextField(
        value = value,
        onValueChange = onValueChange,
        singleLine = true,
        textStyle = LumoType.body.copy(color = LumoPalette.Label),
        keyboardOptions = KeyboardOptions(keyboardType = keyboard),
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
        modifier = Modifier.fillMaxWidth(),
        decorationBox = { field ->
            Box(
                Modifier.fillMaxWidth().heightIn(min = LumoSpace.searchFieldHeight)
                    .background(LumoPalette.Canvas, RoundedCornerShape(LumoRadii.insetGroup))
                    .padding(horizontal = LumoSpace.small),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (value.isEmpty()) Text(placeholder, style = LumoType.body, color = LumoPalette.Label3)
                field()
            }
        },
    )
}

/** Inline form for an IMAP account (provider presets fill the server). [email] prefills a "new app password" fix. */
@Composable
internal fun AddEmailAccount(email: String = "", onDone: (EmailAccount?) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var address by remember { mutableStateOf(email) }
    var host by remember { mutableStateOf("") }
    var port by remember { mutableStateOf("993") }
    var password by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    val preset = EmailPresets.forEmail(address)
    Column(verticalArrangement = Arrangement.spacedBy(LumoSpace.compact)) {
        SourceField(address, { address = it.trim() }, "Email address", KeyboardType.Email)
        if (preset != null) {
            Text("${preset.name}: create an app password at ${preset.passwordHelp}.", style = LumoType.footnote, color = LumoPalette.Label2)
        } else if (address.contains('@')) {
            SourceField(host, { host = it.trim() }, "IMAP server, e.g. imap.example.com", KeyboardType.Uri)
            SourceField(port, { port = it.filter(Char::isDigit).take(5) }, "Port (SSL)", KeyboardType.Number)
        }
        SourceField(password, { password = it }, "App password", KeyboardType.Password, secret = true)
        if (error.isNotBlank()) Text(error, style = LumoType.footnote, color = LumoPalette.Label2)
        Row(horizontalArrangement = Arrangement.spacedBy(LumoSpace.compact)) {
            LumoComponents.PillButton("Save and sync", LumoComponents.PillVariant.Secondary, enabled = address.contains('@') && password.isNotBlank(), onClick = {
                val server = preset?.host ?: host
                val serverPort = preset?.port ?: port.toIntOrNull() ?: 993
                scope.launch {
                    val added = withContext(Dispatchers.IO) {
                        val existing = EmailAccounts.get(context, EmailIds.forEmail(address))
                        EmailAccounts.add(context, address, server, serverPort, password, existing?.folders?.map { it.name } ?: listOf("INBOX"))
                    }
                    if (added == null) error = "Check the address and the server name." else onDone(added)
                }
            })
            LumoComponents.PillButton("Cancel", LumoComponents.PillVariant.Quiet, onClick = { onDone(null) })
        }
    }
}

/** Folders (IMAP) or labels (Gmail) to read; INBOX first. Loading needs the network. */
@Composable
internal fun FolderPicker(account: EmailAccount, onDismiss: () -> Unit, onMessage: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var available by remember { mutableStateOf<List<Pair<String, String>>?>(null) }
    var failed by remember { mutableStateOf("") }
    var chosen by remember { mutableStateOf(account.folders.map { it.name }.toSet()) }
    LaunchedEffect(account.id) {
        val result = withContext(Dispatchers.IO) {
            runCatching {
                if (account.google) GmailApiSync.labels(context, account)
                else EmailSync.listFolders(account.host, account.port, account.email, EmailAccounts.password(context, account.id).orEmpty()).map { it to it }
            }
        }
        result.onSuccess { list -> available = list + account.folders.filter { f -> list.none { it.first == f.name } }.map { it.name to it.title.ifBlank { it.name } } }
            .onFailure { failed = if (account.google) GmailFailure.network(it) else EmailFailure.reason(it, account.host, account.port) }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = LumoPalette.Elevated,
        title = { Text(if (account.google) "Labels to read" else "Folders to read", style = LumoType.headline, color = LumoPalette.Label) },
        text = {
            Column {
                when {
                    failed.isNotBlank() -> Text(failed, style = LumoType.subhead, color = LumoPalette.Label2)
                    available == null -> Text("Loading…", style = LumoType.subhead, color = LumoPalette.Label2)
                    else -> available.orEmpty().take(60).forEach { (name, title) ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = name in chosen, onCheckedChange = { on -> chosen = if (on) chosen + name else chosen - name },
                                colors = CheckboxDefaults.colors(checkedColor = LumoPalette.Tint, uncheckedColor = LumoPalette.Label3, checkmarkColor = LumoPalette.Canvas))
                            Text(title, style = LumoType.callout, color = LumoPalette.Label)
                        }
                    }
                }
            }
        },
        confirmButton = {
            LumoComponents.PillButton("Save", LumoComponents.PillVariant.Quiet, enabled = chosen.isNotEmpty() && available != null, onClick = {
                val names = available.orEmpty().filter { it.first in chosen }
                scope.launch {
                    withContext(Dispatchers.IO) { EmailAccounts.setFolders(context, account.id, names) }
                    ConnectorScheduler.syncNow(context, account.id)
                    onMessage("Reading ${WebSourceStatus.count(names.size, if (account.google) "labels" else "folders")} from ${account.email}.")
                    onDismiss()
                }
            })
        },
        dismissButton = { LumoComponents.PillButton("Cancel", LumoComponents.PillVariant.Quiet, onClick = onDismiss) },
    )
}
