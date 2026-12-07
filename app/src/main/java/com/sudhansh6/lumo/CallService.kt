package com.sudhansh6.lumo

import android.content.Intent
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.telecom.Call
import android.telecom.CallAudioState
import android.telecom.InCallService
import android.telecom.PhoneAccountHandle
import android.telecom.TelecomManager
import android.telecom.VideoProfile
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.UUID

/** No caller identity in the public controls, notification, or its immutable action intents. */
internal data class CallControls(val id: String, val state: Int, val canHold: Boolean = false) {
    val ringing get() = state == Call.STATE_RINGING
    val connected get() = state == Call.STATE_ACTIVE || state == Call.STATE_HOLDING
}

internal data class PhoneCall(val controls: CallControls, val number: String?, val displayName: String?,
    val connectedAt: Long, val emergency: Boolean, val accounts: List<PhoneAccountHandle> = emptyList())
internal enum class PhoneAction { Answer, Decline, End, Hold, Mute }

internal object CallSession {
    var owner by mutableStateOf<LumoInCallService?>(null)
        private set
    val calls get() = owner?.snapshots.orEmpty()
    val audio get() = owner?.audio
    val speaker get() = owner?.speaker

    fun attach(service: LumoInCallService) { owner = service }
    fun clear(service: LumoInCallService) { if (owner === service) owner = null }
    fun act(id: String, action: PhoneAction) { owner?.act(id, action) }
    fun requestSpeaker(id: String, turnOn: Boolean) { owner?.requestSpeaker(id, turnOn) }
    fun tone(id: String, digit: Char) { owner?.tone(id, digit) }
    fun selectAccount(id: String, account: PhoneAccountHandle) { owner?.selectAccount(id, account) }
}

/** Ringing/call waiting wins; removing that call reveals the original call rather than losing it. */
internal fun callPriority(state: Int) = when (state) {
    Call.STATE_RINGING -> 0
    Call.STATE_SELECT_PHONE_ACCOUNT, Call.STATE_CONNECTING, Call.STATE_DIALING -> 1
    Call.STATE_ACTIVE -> 2
    Call.STATE_HOLDING -> 3
    else -> 4
}

@Suppress("DEPRECATION")
class LumoInCallService : InCallService() {
    private data class Entry(val id: String, val callback: Call.Callback)
    private val tracked = linkedMapOf<Call, Entry>()
    private val main = Handler(Looper.getMainLooper())
    private var notice: Pair<String, Boolean>? = null
    private var stoppingTone: Runnable? = null

    internal var snapshots by mutableStateOf(emptyList<PhoneCall>())
        private set
    internal var audio by mutableStateOf<CallAudioState?>(null)
        private set
    internal var speaker by mutableStateOf(SpeakerRoute())
        private set

    // Let Android use its fallback dialer if we are not the user's selected phone app.
    override fun onBind(intent: Intent): IBinder? = if (holdsPhoneRole())
        super.onBind(intent)?.also { CallSession.attach(this) } else null

    override fun onCallAdded(call: Call) {
        super.onCallAdded(call)
        if (call in tracked) return
        val callback = object : Call.Callback() {
            override fun onStateChanged(call: Call, state: Int) = refresh()
            override fun onDetailsChanged(call: Call, details: Call.Details) = refresh()
            override fun onChildrenChanged(call: Call, children: MutableList<Call>) = refresh()
            override fun onParentChanged(call: Call, parent: Call?) = refresh()
        }
        tracked[call] = Entry(UUID.randomUUID().toString(), callback)
        call.registerCallback(callback, main)
        refresh()
        // An outgoing call is user initiated. Incoming calls use Android's full-screen/heads-up policy.
        if (call.state != Call.STATE_RINGING && call.state != Call.STATE_HOLDING && call.parent == null) openControls()
    }

    override fun onCallRemoved(call: Call) {
        tracked.remove(call)?.let { call.unregisterCallback(it.callback) }
        if (tracked.isEmpty()) audio = null
        refresh()
        super.onCallRemoved(call)
    }

    override fun onCallAudioStateChanged(audioState: CallAudioState) {
        super.onCallAudioStateChanged(audioState)
        if (CallSession.owner !== this) return
        audio = audioState
        refresh()
    }
    override fun onBringToForeground(showDialpad: Boolean) { openControls(showDialpad) }

    private fun refresh() {
        if (CallSession.owner !== this) return
        snapshots = if (!holdsPhoneRole()) emptyList() else tracked.mapNotNull { (call, entry) ->
            if (!isVisibleCall(call.state, hasParent = call.parent != null)) return@mapNotNull null
            val d = call.details
            val emergency = d.hasProperty(Call.Details.PROPERTY_NETWORK_IDENTIFIED_EMERGENCY_CALL)
            val number = d.handle?.takeIf { it.scheme == "tel" && d.handlePresentation == TelecomManager.PRESENTATION_ALLOWED }?.schemeSpecificPart
            val name = d.callerDisplayName?.takeIf { d.handlePresentation == TelecomManager.PRESENTATION_ALLOWED &&
                d.callerDisplayNamePresentation == TelecomManager.PRESENTATION_ALLOWED }
            val accounts = if (call.state == Call.STATE_SELECT_PHONE_ACCOUNT)
                d.intentExtras?.getParcelableArrayList<PhoneAccountHandle>(android.telecom.Call.AVAILABLE_PHONE_ACCOUNTS).orEmpty() else emptyList()
            PhoneCall(CallControls(entry.id, call.state, d.can(Call.Details.CAPABILITY_HOLD)), number, name,
                d.connectTimeMillis, emergency, accounts)
        }.sortedBy { callPriority(it.controls.state) }
        // Bootstrap only until Telecom supplies audio. Call/detail refreshes never replace a callback with a getter.
        if (audio == null && snapshots.isNotEmpty()) audio = callAudioState
        speaker = speaker.observe(speakerCallId(snapshots.map { it.controls }), audio?.route, audio?.supportedRouteMask ?: 0)
        val current = snapshots.firstOrNull()?.controls
        val key = current?.let { it.id to it.ringing }
        if (key == notice) return
        notice = key
        PhoneNotifications.cancel(this)
        if (current != null && !PhoneNotifications.show(this, current) && current.ringing) openControls()
    }

    private fun openControls(showDialpad: Boolean = false) {
        if (CallSession.owner !== this || !holdsPhoneRole() || snapshots.isEmpty()) return
        val target = if (phoneLocked()) CallControlsActivity::class.java else InCallActivity::class.java
        runCatching { startActivity(Intent(this, target).putExtra("dialpad", showDialpad)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)) }
    }

    private fun resolve(id: String): Call? = if (!holdsPhoneRole()) null else tracked.entries.firstOrNull { it.value.id == id }?.key

    internal fun act(id: String, action: PhoneAction) {
        val call = resolve(id) ?: return
        runCatching {
            when (action) {
                PhoneAction.Answer -> if (call.state == Call.STATE_RINGING) call.answer(VideoProfile.STATE_AUDIO_ONLY)
                PhoneAction.Decline -> if (call.state == Call.STATE_RINGING) call.reject(false, null)
                PhoneAction.End -> if (call.state !in listOf(Call.STATE_RINGING, Call.STATE_DISCONNECTING, Call.STATE_DISCONNECTED)) call.disconnect()
                PhoneAction.Hold -> if (call.details.can(Call.Details.CAPABILITY_HOLD)) {
                    if (call.state == Call.STATE_HOLDING) call.unhold() else if (call.state == Call.STATE_ACTIVE) call.hold()
                }
                PhoneAction.Mute -> audio?.let { setMuted(!it.isMuted) }
            }
            Unit
        }
    }

    internal fun requestSpeaker(id: String, turnOn: Boolean) {
        if (CallSession.owner !== this) return
        // The tap can predate a waiting call, a new conference parent, a disconnect, or loss of the role.
        refresh()
        val next = speaker.request(id, turnOn)
        if (next === speaker) return
        val request = next.pending ?: return
        speaker = next
        try {
            setAudioRoute(request.target)
        } catch (_: RuntimeException) {
            speaker = speaker.rejected(request)
            return
        }
        // API 29 has no result from setAudioRoute. Only Telecom's observed audio confirms the switch.
        main.postDelayed({
            if (CallSession.owner === this && speaker.pending === request) {
                refresh()
                speaker = speaker.timedOut(request)
            }
        }, 3_000L)
    }

    internal fun selectAccount(id: String, account: PhoneAccountHandle) {
        val call = resolve(id) ?: return
        if (call.state == Call.STATE_SELECT_PHONE_ACCOUNT && CallSession.calls.any { it.controls.id == id && account in it.accounts }) {
            runCatching { call.phoneAccountSelected(account, false) }
        }
    }

    internal fun tone(id: String, digit: Char) {
        val call = resolve(id) ?: return
        if (call.state != Call.STATE_ACTIVE || digit !in "1234567890*#") return
        stoppingTone?.let { main.removeCallbacks(it); it.run() }
        runCatching { call.playDtmfTone(digit) }
        stoppingTone = Runnable { runCatching { call.stopDtmfTone() }; stoppingTone = null }.also { main.postDelayed(it, 150L) }
    }

    private fun releaseSession() {
        stoppingTone?.let { main.removeCallbacks(it); it.run() }
        tracked.forEach { (call, entry) -> call.unregisterCallback(entry.callback) }
        tracked.clear()
        main.removeCallbacksAndMessages(null)
        snapshots = emptyList(); audio = null; speaker = SpeakerRoute(); notice = null
        if (CallSession.owner === this) {
            CallSession.clear(this)
            PhoneNotifications.cancel(this)
        }
    }

    override fun onUnbind(intent: Intent): Boolean {
        releaseSession()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        releaseSession()
        super.onDestroy()
    }
}
