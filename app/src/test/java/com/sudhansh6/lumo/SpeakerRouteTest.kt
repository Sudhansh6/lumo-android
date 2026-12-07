package com.sudhansh6.lumo

import android.telecom.Call
import android.telecom.CallAudioState.ROUTE_BLUETOOTH as bt
import android.telecom.CallAudioState.ROUTE_EARPIECE as ear
import android.telecom.CallAudioState.ROUTE_SPEAKER as speaker
import android.telecom.CallAudioState.ROUTE_WIRED_HEADSET as wired
import org.junit.Assert.*
import org.junit.Test

class SpeakerRouteTest {
    private val all = ear or bt or wired or speaker
    private val active = CallControls("a", Call.STATE_ACTIVE)
    private fun ready(route: Int = ear, mask: Int = all) = SpeakerRoute().observe("a", route, mask)
    private fun SpeakerRoute.tap(id: String) = request(id, turnOn = !on)
    private fun foreground(vararg calls: CallControls) = speakerCallId(calls.sortedBy { callPriority(it.state) })

    @Test fun onlyAnUnambiguousForegroundCallCanRoutePhoneAudio() {
        for (state in listOf(Call.STATE_CONNECTING, Call.STATE_DIALING, Call.STATE_ACTIVE)) {
            assertEquals("a", foreground(active.copy(state = state), CallControls("b", Call.STATE_HOLDING)))
        }
        for (state in listOf(Call.STATE_RINGING, Call.STATE_SELECT_PHONE_ACCOUNT, Call.STATE_NEW,
            Call.STATE_HOLDING, Call.STATE_DISCONNECTING, Call.STATE_DISCONNECTED)) {
            assertNull(foreground(active.copy(state = state)))
        }
        assertNull(foreground(active, CallControls("waiting", Call.STATE_RINGING)))
        assertNull(foreground(active, CallControls("account", Call.STATE_SELECT_PHONE_ACCOUNT)))
        assertNull(foreground(active, CallControls("dialing", Call.STATE_DIALING)))
        assertNull(foreground())
        assertFalse(isVisibleCall(Call.STATE_ACTIVE, hasParent = true))
        assertFalse(isVisibleCall(Call.STATE_DISCONNECTED, hasParent = false))
        assertTrue(isVisibleCall(Call.STATE_ACTIVE, hasParent = false))
    }

    @Test fun missingAudioUnsupportedSpeakerAndNoReturnRouteStayVisibleButDisabled() {
        val waiting = SpeakerRoute().observe("a", null, 0)
        assertEquals("Speaker not ready", waiting.label)
        assertSame(waiting, waiting.tap("a"))
        val noSpeaker = ready(ear, ear or bt)
        assertEquals("Speaker unavailable", noSpeaker.label)
        assertFalse(noSpeaker.canChange)
        val noReturn = ready(speaker, speaker)
        assertEquals("Speaker on", noReturn.label)
        assertFalse(noReturn.canChange)
        assertEquals("No other audio route is available.", noReturn.explanation)
        assertTrue(noReturn.observe("a", speaker, speaker or ear).canChange)
    }

    @Test fun requestIsSingleFlightAndOnlyObservedAudioChangesTheToggle() {
        val off = ready()
        assertSame(off, off.tap("stale"))
        val pending = off.tap("a")
        assertEquals(speaker, pending.pending!!.target)
        assertFalse(pending.on)
        assertFalse(pending.canChange)
        assertEquals("Turning speaker on…", pending.label)
        assertSame(pending, pending.tap("a"))
        assertSame(pending.pending, pending.observe("a", ear, all).pending)
        val on = pending.observe("a", speaker, all)
        assertNull(on.pending)
        assertTrue(on.on)
        assertSame(on, on.request("a", turnOn = true)) // repeated old tap after a fast confirmation
        assertEquals("Speaker on", on.label)
        val external = on.observe("a", wired, all)
        assertEquals("Speaker off", external.label)
        assertFalse(external.on)
    }

    @Test fun offRestoresSupportedPreviousRouteOrAnActualSupportedFallback() {
        val on = ready(bt).tap("a").observe("a", speaker, all)
        assertEquals(bt, on.tap("a").pending!!.target)
        val fallback = on.observe("a", speaker, ear or wired or speaker).tap("a")
        assertEquals(wired, fallback.pending!!.target)
        assertTrue(fallback.on)
        assertEquals("Turning speaker off…", fallback.label)
        // The OS can select a different private route in the interim; speaker is now off.
        val settled = fallback.observe("a", ear, ear or speaker)
        assertNull(settled.pending)
        assertFalse(settled.on)
        assertNull(settled.explanation)
        assertEquals(bt, ready(speaker, bt or speaker).tap("a").pending!!.target)
    }

    @Test fun synchronousRefusalAndSilentTimeoutAreRetryableWithoutInventingSuccess() {
        val attempt = ready().tap("a")
        val request = attempt.pending!!
        for ((failed, reason) in listOf(
            attempt.rejected(request) to "The phone couldn’t change the audio route.",
            attempt.timedOut(request) to "The phone hasn’t confirmed the audio change.",
        )) {
            assertFalse(failed.on)
            assertTrue(failed.canChange)
            assertEquals("Speaker off · Try again", failed.label)
            assertEquals(reason, failed.explanation)
            val retry = failed.tap("a")
            assertNull(retry.explanation)
            assertNotSame(request, retry.pending)
            assertSame(retry, retry.timedOut(request))
            val lateSuccess = failed.observe("a", speaker, all)
            assertTrue(lateSuccess.on)
            assertNull(lateSuccess.explanation)
        }
    }

    @Test fun targetRemovedDuringRequestBecomesUnavailableWithoutFakingAChange() {
        val attempt = ready().tap("a")
        val lost = attempt.observe("a", ear, ear or wired)
        assertNull(lost.pending)
        assertFalse(lost.canChange)
        assertFalse(lost.on)
        assertEquals("Speaker unavailable", lost.label)
        assertNotNull(lost.explanation)
        val restored = lost.observe("a", ear, all)
        assertTrue(restored.canChange)
        assertEquals(speaker, restored.tap("a").pending!!.target)
    }

    @Test fun changingCallOrLosingOwnershipDropsPendingHistoryAndOldTimeouts() {
        val attempt = ready(bt).tap("a")
        for (next in listOf(
            attempt.observe("b", speaker, all),                                  // new foreground call
            attempt.observe(null, ear, all).observe("a", speaker, all),           // waiting call came and went
            SpeakerRoute().observe("a", speaker, all),                            // fresh service binding
        )) {
            val newCall = next.tap(next.callId!!)
            assertEquals(wired, newCall.pending!!.target) // no stale Bluetooth preference
            assertSame(newCall, newCall.timedOut(attempt.pending!!))
            assertNull(newCall.explanation)
        }
        val gone = attempt.observe(null, null, 0)
        assertNull(gone.callId)
        assertNull(gone.pending)
        assertSame(gone, gone.tap("a"))
    }
}
