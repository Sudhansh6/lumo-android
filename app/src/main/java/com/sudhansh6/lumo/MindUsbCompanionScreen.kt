package com.sudhansh6.lumo

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun MindUsbCompanionScreen(onBack: () -> Unit) {
    val app = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var pin by remember { mutableStateOf("") }
    var token by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var connected by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf("") }
    fun run(action: () -> MindUsbCompanion.Status) {
        if (busy) return
        busy = true
        scope.launch {
            val status = withContext(Dispatchers.IO) { action() }
            when (status) {
                MindUsbCompanion.Status.PAIRED -> { connected = true; pin = ""; token = ""; result = "Pairing saved on this phone." }
                MindUsbCompanion.Status.UNPAIRED -> { connected = false; result = "Not paired." }
                MindUsbCompanion.Status.CHECKED -> result = "Pi Durable test receipt recorded."
                MindUsbCompanion.Status.REPLAY_CHECKED -> result = "Pi Durable returned the same receipt. No duplicate recorded."
                MindUsbCompanion.Status.TEST_EXPIRED -> result = "No current test to replay. Run a new test."
                MindUsbCompanion.Status.LOCKED -> result = "Unlock this phone to continue."
                MindUsbCompanion.Status.UNAVAILABLE -> result = "Could not verify the USB companion. Check the connection and pairing."
            }
            busy = false
        }
    }
    LaunchedEffect(Unit) {
        connected = withContext(Dispatchers.IO) { MindUsbCompanion.state(app) == MindUsbCompanion.Status.PAIRED }
    }
    LumoPage("Pi Durable companion", onBack, subtitle = "USB pilot · synthetic checks only") {
        Column(Modifier.fillMaxWidth()) {
            Text("Requires a locally running Pi Durable host and a USB tunnel. No notifications or other source data are sent.")
            if (!connected) {
                OutlinedTextField(pin, { pin = it.trim().lowercase().take(64) }, label = { Text("Certificate fingerprint") }, singleLine = true)
                OutlinedTextField(token, { token = it.trim().lowercase().take(64) }, label = { Text("Pairing token") },
                    singleLine = true, visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
                Button(onClick = { val p = pin; val t = token; run { MindUsbCompanion.pair(app, p, t) } },
                    enabled = !busy && pin.length == 64 && token.length == 64) { Text("Save pairing") }
            } else {
                Button(onClick = { run { MindUsbCompanion.check(app, false) } }, enabled = !busy) { Text("Run synthetic Mind check") }
                Button(onClick = { run { MindUsbCompanion.check(app, true) } }, enabled = !busy) { Text("Replay previous check") }
                Button(onClick = { run { MindUsbCompanion.disconnect(app) } }, enabled = !busy) { Text("Disconnect companion") }
            }
            if (busy) Text("Checking…")
            if (result.isNotBlank()) Text(result)
        }
    }
}
