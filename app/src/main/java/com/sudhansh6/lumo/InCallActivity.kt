package com.sudhansh6.lumo

import android.app.KeyguardManager
import android.content.Intent
import android.os.Bundle
import android.telecom.Call
import android.telecom.TelecomManager
import android.text.format.DateUtils
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Android never displays this window over the keyguard. No private data enters an Intent or saved state. */
class InCallActivity : ComponentActivity() {
    private var resumed by mutableStateOf(false)
    private var dialpad by mutableStateOf(false)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        dialpad = intent.getBooleanExtra("dialpad", false)
        val preview = BuildConfig.DEBUG && intent.getBooleanExtra(EXTRA_DEBUG_PREVIEW, false)
        val previewActive = intent.getStringExtra(EXTRA_DEBUG_STATE) == "active"
        setContent { LumoTheme {
            if (resumed) {
                val calls = if (preview) listOf(PhoneCall(CallControls("preview", if (previewActive) Call.STATE_ACTIVE else Call.STATE_RINGING),
                    null, "Call preview", 0L, false)) else CallSession.calls
                val call = calls.firstOrNull()
                if (call == null || phoneLocked() || (!preview && !holdsPhoneRole())) {
                    LaunchedEffect(Unit) { finish() }
                } else key(call.controls.id, call.number, call.emergency) {
                    PrivateCallScreen(call, calls.drop(1), preview, dialpad, onDialpad = { dialpad = it })
                }
            }
        } }
    }
    override fun onResume() { super.onResume(); resumed = true }
    override fun onPause() { resumed = false; super.onPause() }
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); setIntent(intent); dialpad = intent.getBooleanExtra("dialpad", false) }
    companion object {
        const val EXTRA_DEBUG_PREVIEW = "debug_call_preview"
        const val EXTRA_DEBUG_STATE = "debug_call_state"
    }
}

/** Safe to show when locked. The entire tree below accepts only generic controls, never caller data. */
class CallControlsActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        if (savedInstanceState == null) answerIfRequested(intent)
        setContent { LumoTheme {
            val controls = CallSession.calls.firstOrNull()?.controls
            if (controls == null || !holdsPhoneRole()) LaunchedEffect(Unit) { finish() }
            else Column(Modifier.fillMaxSize().background(LumoPalette.Canvas).padding(LumoSpace.inset),
                verticalArrangement = Arrangement.spacedBy(LumoSpace.small)) {
                Spacer(Modifier.weight(1f))
                Text(publicCallTitle(controls.state), style = LumoType.largeTitle, color = LumoPalette.Label)
                Text("Unlock for caller details.", style = LumoType.body, color = LumoPalette.Label2)
                Spacer(Modifier.weight(1f))
                CallActions(controls, enabled = true)
                LumoComponents.PillButton("Unlock for details", LumoComponents.PillVariant.Quiet, {
                    if (!phoneLocked()) openPrivate() else getSystemService(KeyguardManager::class.java)?.requestDismissKeyguard(this@CallControlsActivity,
                        object : KeyguardManager.KeyguardDismissCallback() { override fun onDismissSucceeded() { openPrivate() } })
                }, Modifier.fillMaxWidth())
            }
        } }
    }
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); setIntent(intent); answerIfRequested(intent) }
    private fun answerIfRequested(intent: Intent) {
        if (intent.action == PhoneAction.Answer.name) intent.data?.takeIf { it.scheme == "lumo-call" }?.schemeSpecificPart?.let { CallSession.act(it, PhoneAction.Answer) }
    }
    override fun onResume() { super.onResume(); if (!phoneLocked()) openPrivate() }
    private fun openPrivate() {
        if (isFinishing || phoneLocked() || !holdsPhoneRole() || CallSession.calls.isEmpty()) return
        startActivity(Intent(this, InCallActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        finish()
    }
}

internal fun publicCallTitle(state: Int) = when (state) {
    Call.STATE_RINGING -> "Incoming call"
    Call.STATE_HOLDING -> "On hold"
    Call.STATE_ACTIVE -> "In call"
    Call.STATE_DIALING -> "Calling"
    Call.STATE_SELECT_PHONE_ACCOUNT -> "Choose a calling account"
    Call.STATE_DISCONNECTING, Call.STATE_DISCONNECTED -> "Ending call"
    else -> "Connecting"
}

@Composable
private fun CallActions(call: CallControls, enabled: Boolean) {
    if (enabled) SpeakerControl(call.id)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(LumoSpace.small), verticalAlignment = Alignment.CenterVertically) {
        val end = if (call.ringing) "Decline" else "End call"
        PressSurface(onClick = { if (enabled) CallSession.act(call.id, if (call.ringing) PhoneAction.Decline else PhoneAction.End) },
            shape = CircleShape, modifier = Modifier.weight(1f).heightIn(min = LumoSpace.actionHeight), color = LumoPalette.Group,
            contentAlignment = Alignment.Center) {
            Text(end, style = LumoType.headline, color = LumoPalette.Danger)
        }
        if (call.ringing) LumoComponents.PillButton("Answer", LumoComponents.PillVariant.Primary,
            { CallSession.act(call.id, PhoneAction.Answer) }, Modifier.weight(1f), enabled = enabled)
        else if (call.connected && call.canHold) LumoComponents.PillButton(if (call.state == Call.STATE_HOLDING) "Resume" else "Hold",
            LumoComponents.PillVariant.Secondary, { CallSession.act(call.id, PhoneAction.Hold) }, Modifier.weight(1f), enabled = enabled)
    }
}

// Both call windows use exactly the same control. It accepts only an opaque call ID.
@Composable
private fun SpeakerControl(callId: String) {
    val state = CallSession.speaker?.takeIf { it.callId == callId } ?: return
    LumoComponents.PillButton(state.label,
        if (state.on) LumoComponents.PillVariant.Secondary else LumoComponents.PillVariant.Quiet,
        { CallSession.requestSpeaker(callId, turnOn = !state.on) }, Modifier.fillMaxWidth().semantics {
            role = Role.Button
            if (!state.canChange) disabled()
        }, enabled = state.canChange)
    state.explanation?.let { Text(it, style = LumoType.footnote, color = LumoPalette.Label2,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
}

@Composable
private fun PrivateCallScreen(call: PhoneCall, otherCalls: List<PhoneCall>, preview: Boolean, dialpad: Boolean, onDialpad: (Boolean) -> Unit) {
    val context = LocalContext.current
    val controls = call.controls
    var facts by remember { mutableStateOf(CallerFacts()) }
    LaunchedEffect(call.number, call.emergency) {
        if (!preview) facts = withContext(Dispatchers.IO) { PhoneCallContext.load(context, call) }
    }
    val title = facts.contact ?: call.displayName ?: call.number ?: "Unknown caller"
    val input = rememberDockedInputState()
    val scope = rememberCoroutineScope()
    var draft by remember { mutableStateOf("") }
    var reply by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val ask = !preview && controls.connected && !call.emergency
    val submit: () -> Unit = {
        val question = draft.trim()
        if (ask && question.isNotEmpty() && !busy && PhoneCallContext.allowed(context)) {
            busy = true; input.dismiss(); draft = ""
            scope.launch {
                try {
                    val result = withContext(Dispatchers.IO) { PhoneCallContext.answer(context, question, call, facts) }
                    if (PhoneCallContext.allowed(context)) reply = result
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { reply = "Couldn't read the information on this phone." }
                finally { busy = false }
            }
        }
    }
    val scroll = rememberScrollState()
    DismissDockedInputOnDrag(input, scroll.interactionSource)
    Column(Modifier.fillMaxSize().background(LumoPalette.Canvas)) {
        Column(Modifier.weight(1f).fillMaxWidth().dismissesDockedInput(input).verticalScroll(scroll).padding(LumoSpace.inset),
            verticalArrangement = Arrangement.spacedBy(LumoSpace.headerToGroup)) {
            Spacer(Modifier.height(LumoSpace.section))
            CallStatus(call)
            Text(if (call.emergency) "Emergency call" else title, style = LumoType.largeTitle, color = LumoPalette.Label,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (!call.emergency && call.number != null && title != call.number) Text(call.number, style = LumoType.body, color = LumoPalette.Label2)
            if (!call.emergency && (facts.previous != null || facts.message != null)) {
                Spacer(Modifier.height(LumoSpace.small))
                LumoComponents.SectionHeader("For this call")
                LumoComponents.InsetGroup {
                    facts.previous?.let { LumoComponents.ListRow("Previous call", subtitle = it, divider = facts.message != null) }
                    facts.message?.let { LumoComponents.ListRow("Latest text", subtitle = it) }
                }
            }
            if (call.accounts.isNotEmpty()) LumoComponents.InsetGroup {
                call.accounts.forEachIndexed { i, account ->
                    val label = remember(account) { runCatching { context.getSystemService(TelecomManager::class.java)?.getPhoneAccount(account)?.label?.toString() }.getOrNull() }
                    LumoComponents.ListRow(label ?: "Account ${i + 1}", onClick = { CallSession.selectAccount(controls.id, account) })
                }
            }
            otherCalls.filter { it.controls.state == Call.STATE_HOLDING }.forEach { held ->
                LumoComponents.ListRow("Call on hold", subtitle = held.displayName ?: held.number,
                    trailingValue = if (held.controls.canHold) "Resume" else null,
                    onClick = if (held.controls.canHold) ({ CallSession.act(held.controls.id, PhoneAction.Hold) }) else null)
            }
            if (controls.connected && dialpad) DtmfPad(controls.id)
            if (ask && reply != null) {
                Spacer(Modifier.height(LumoSpace.small))
                LumoComponents.SectionHeader("On this phone")
                Text(reply.orEmpty(), style = LumoType.body, color = LumoPalette.Label)
            }
        }
        Column(Modifier.fillMaxWidth().padding(horizontal = LumoSpace.inset, vertical = LumoSpace.compact),
            verticalArrangement = Arrangement.spacedBy(LumoSpace.compact)) {
            if (controls.connected && !preview) {
                val audio = CallSession.audio
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(LumoSpace.compact)) {
                    if (audio != null) {
                        LumoComponents.FilterChip("Mute", audio.isMuted, { CallSession.act(controls.id, PhoneAction.Mute) }, Modifier.weight(1f))
                    }
                    if (controls.state == Call.STATE_ACTIVE) LumoComponents.FilterChip("Keypad", dialpad, { input.dismiss(); onDialpad(!dialpad) }, Modifier.weight(1f))
                }
            }
            CallActions(controls, !preview)
        }
        if (ask && !dialpad) DockedInput(value = draft, onValueChange = { draft = it.take(180) }, onSubmit = submit,
            placeholder = if (busy) "Looking on this phone…" else "Ask about this call or your notes", state = input, maxLines = 2,
            trailing = { if (draft.isNotBlank() && !busy) DockedInputButton(Icons.Rounded.ArrowUpward, "Ask", LumoPalette.Tint, LumoPalette.Canvas, submit) })
    }
}

@Composable
private fun CallStatus(call: PhoneCall) {
    val label = publicCallTitle(call.controls.state)
    var elapsed by remember(call.connectedAt) { mutableStateOf("") }
    LaunchedEffect(call.connectedAt, call.controls.connected) {
        if (call.connectedAt > 0 && call.controls.connected) while (true) {
            val ms = (System.currentTimeMillis() - call.connectedAt).coerceAtLeast(0)
            elapsed = DateUtils.formatElapsedTime(ms / 1000)
            delay(1000 - ms % 1000)
        }
    }
    Text(if (elapsed.isEmpty() || !call.controls.connected) label else "$label · $elapsed",
        style = LumoType.subhead.copy(fontFeatureSettings = "tnum"), color = LumoPalette.Label2)
}

@Composable
private fun DtmfPad(id: String) {
    LumoComponents.InsetGroup {
        "123456789*0#".chunked(3).forEach { row ->
            Row(Modifier.fillMaxWidth()) {
                row.forEach { digit -> LumoComponents.PillButton(digit.toString(), LumoComponents.PillVariant.Quiet,
                    { CallSession.tone(id, digit) }, Modifier.weight(1f)) }
            }
        }
    }
}
