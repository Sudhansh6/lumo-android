package com.sudhansh6.lumo

import android.telecom.Call
import android.telecom.CallAudioState.ROUTE_BLUETOOTH
import android.telecom.CallAudioState.ROUTE_EARPIECE
import android.telecom.CallAudioState.ROUTE_SPEAKER
import android.telecom.CallAudioState.ROUTE_WIRED_HEADSET

internal fun isVisibleCall(state: Int, hasParent: Boolean) = !hasParent && state != Call.STATE_DISCONNECTED

// Telecom routes audio for the phone, not for an individual Call. Never guess between two calls.
internal fun speakerCallId(foregroundFirst: List<CallControls>): String? {
    fun eligible(call: CallControls) = when (call.state) {
        Call.STATE_DIALING, Call.STATE_CONNECTING, Call.STATE_ACTIVE -> true
        else -> false
    }
    val first = foregroundFirst.firstOrNull() ?: return null
    return first.id.takeIf { eligible(first) && foregroundFirst.count(::eligible) == 1 }
}

private val privateRoutes = listOf(ROUTE_WIRED_HEADSET, ROUTE_EARPIECE, ROUTE_BLUETOOTH)

/** Only observe() changes the confirmed route. Each request is its own timeout identity. */
internal data class SpeakerRoute(
    val callId: String? = null,
    val route: Int? = null,
    private val supported: Int = 0,
    private val previous: Int? = null,
    val pending: Request? = null,
    private val failure: String? = null,
) {
    class Request(val target: Int)

    private fun supports(candidate: Int) = supported and candidate != 0
    private val target: Int? get() = when {
        route == ROUTE_SPEAKER -> previous?.takeIf(::supports) ?: privateRoutes.firstOrNull(::supports)
        route in privateRoutes && supports(ROUTE_SPEAKER) -> ROUTE_SPEAKER
        else -> null
    }
    val canChange get() = target != null && pending == null
    val on get() = route == ROUTE_SPEAKER
    val label: String get() = when {
        pending != null -> if (pending.target == ROUTE_SPEAKER) "Turning speaker on…" else "Turning speaker off…"
        route !in privateRoutes && !on -> "Speaker not ready"
        !on && target == null -> "Speaker unavailable"
        else -> (if (on) "Speaker on" else "Speaker off") + if (failure != null && canChange) " · Try again" else ""
    }
    val explanation: String? get() = when {
        on && target == null -> "No other audio route is available."
        failure != null -> failure
        else -> null
    }

    fun observe(id: String?, actual: Int?, mask: Int): SpeakerRoute {
        if (id == null) return SpeakerRoute()
        val privateRoute = actual?.takeIf { it in privateRoutes }
        if (callId != id) return SpeakerRoute(id, actual, mask, previous = privateRoute)
        val next = copy(route = actual, supported = mask, previous = privateRoute ?: previous)
        return when {
            // If Telecom chooses another headset, speaker is still confirmed off. Don't offer to retry an off switch by turning it on.
            pending != null && (actual == pending.target || (pending.target != ROUTE_SPEAKER && privateRoute != null)) ->
                next.copy(pending = null, failure = null)
            pending != null && !next.supports(pending.target) -> next.copy(pending = null, failure = "The audio route became unavailable.")
            actual != route -> next.copy(failure = null)
            else -> next
        }
    }

    fun request(id: String, turnOn: Boolean): SpeakerRoute {
        if (id != callId || pending != null || turnOn == on) return this
        return target?.let { copy(pending = Request(it), failure = null) } ?: this
    }

    fun rejected(request: Request) = fail(request, "The phone couldn’t change the audio route.")
    fun timedOut(request: Request) = fail(request, "The phone hasn’t confirmed the audio change.")

    private fun fail(request: Request, reason: String): SpeakerRoute =
        if (pending === request) copy(pending = null, failure = reason) else this
}
