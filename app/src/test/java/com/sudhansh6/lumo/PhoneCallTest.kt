package com.sudhansh6.lumo

import android.telecom.Call
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element

class PhoneCallTest {
    @Test fun callWaitingTakesPriorityButDoesNotReplaceTheOriginalCall() {
        val held = CallControls("a", Call.STATE_HOLDING, true)
        val active = CallControls("b", Call.STATE_ACTIVE)
        val ringing = CallControls("c", Call.STATE_RINGING)
        val calls = listOf(held, active, ringing).sortedBy { callPriority(it.state) }
        assertEquals(listOf(ringing, active, held), calls)
        assertEquals(active, calls.filterNot { it.id == ringing.id }.first())
        assertTrue(ringing.ringing); assertFalse(ringing.connected); assertTrue(held.connected)
        assertEquals("Connecting", publicCallTitle(Call.STATE_CONNECTING))
    }

    @Test fun explicitNotesQuestionNeverFetchesCallerHistoryOrTextsInstead() {
        with(PhoneCallContext) {
            assertEquals(PhoneCallContext.QuestionKind.NOTES, questionKind("Find my notes for the last meeting"))
            assertEquals(PhoneCallContext.QuestionKind.MESSAGE, questionKind("What was the last text?"))
            assertEquals(PhoneCallContext.QuestionKind.HISTORY, questionKind("When did we last speak?"))
            assertEquals(PhoneCallContext.QuestionKind.CALLER, questionKind("Who's calling?"))
            assertEquals(PhoneCallContext.QuestionKind.NOTES, questionKind("Hotel reservation"))
            assertEquals(PhoneCallContext.QuestionKind.NOTES, questionKind("What is my flight number?"))
        }
    }

    @Test fun telecomEligibilityAndSeparateKeyguardBoundary() {
        val root = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File("src/main/AndroidManifest.xml"))
        fun entries(tag: String) = root.getElementsByTagName(tag).let { nodes -> (0 until nodes.length).map { nodes.item(it) as Element } }
        fun entry(tag: String, name: String) = entries(tag).single { it.getAttribute("android:name") == ".$name" }
        fun children(el: Element, tag: String) = el.getElementsByTagName(tag).let { nodes -> (0 until nodes.length).map { nodes.item(it) as Element } }
        val filters = children(entry("activity", "DialerActivity"), "intent-filter").filter { filter ->
            children(filter, "action").any { it.getAttribute("android:name") == "android.intent.action.DIAL" }
        }
        assertTrue(filters.any { children(it, "data").isEmpty() })
        assertTrue(filters.any { children(it, "data").any { data -> data.getAttribute("android:scheme") == "tel" } })
        val service = entry("service", "LumoInCallService")
        assertEquals("android.permission.BIND_INCALL_SERVICE", service.getAttribute("android:permission"))
        assertFalse(children(service, "meta-data").any { it.getAttribute("android:name") == "android.telecom.IN_CALL_SERVICE_RINGING" && it.getAttribute("android:value") == "true" })
        for (name in listOf("InCallActivity", "CallControlsActivity")) {
            val activity = entry("activity", name)
            assertEquals("false", activity.getAttribute("android:exported"))
            assertEquals("true", activity.getAttribute("android:excludeFromRecents"))
            assertEquals(name == "CallControlsActivity", activity.getAttribute("android:showWhenLocked") == "true")
        }
        assertEquals("false", entry("receiver", "PhoneActionReceiver").getAttribute("android:exported"))
    }
}
