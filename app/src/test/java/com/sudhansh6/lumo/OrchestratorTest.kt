package com.sudhansh6.lumo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.util.concurrent.TimeUnit

class OrchestratorTest {
    @Test
    fun actionPolicyAutoAppliesOnlyReadsDraftsAndLumoOwnedState() {
        listOf(
            ActionPolicy.READ_CONTEXT, ActionPolicy.ANALYZE_CONTEXT, ActionPolicy.TRANSCRIPTION,
            ActionPolicy.SUMMARY, ActionPolicy.HOME_VIEW_UPDATE, ActionPolicy.MEMORY_UPDATE,
            ActionPolicy.SEARCH_INDEX_UPDATE, ActionPolicy.AGENT_SCHEDULE_UPDATE,
            ActionPolicy.LOCAL_REMINDER, ActionPolicy.DRAFT_MESSAGE
        ).forEach { assertEquals("$it must be automatic", ActionDisposition.AUTO, ActionPolicy.decide(it)) }
        listOf(
            ActionPolicy.SEND_EMAIL, ActionPolicy.SEND_MESSAGE, ActionPolicy.CALENDAR_WRITE,
            ActionPolicy.CONTACT_WRITE, ActionPolicy.JOURNAL_WRITE, ActionPolicy.PURCHASE,
            ActionPolicy.WEBSITE_WRITE, ActionPolicy.PLACE_CALL
        ).forEach { assertEquals("$it must require approval", ActionDisposition.APPROVE, ActionPolicy.decide(it)) }
        assertEquals(ActionDisposition.APPROVE, ActionPolicy.decide("unknown_external_action"))
        assertEquals(ActionDisposition.APPROVE, ActionPolicy.decide(null))
    }

    @Test
    fun legacyLocalProposalsBecomeAutomaticButUnknownRemainApprovalGated() {
        listOf("InboxTriageSkill", "TripPlannerSkill", "CalendarPrepSkill", "MemorySkill", "TranscribeSkill", "ViewComposer")
            .forEach { skill -> assertEquals(ActionDisposition.AUTO, ActionPolicy.decide(ActionPolicy.legacyProposalKind(skill, null))) }
        assertEquals(null, ActionPolicy.legacyProposalKind("UnrecognizedSkill", null))
        assertEquals(ActionDisposition.APPROVE, ActionPolicy.decide(ActionPolicy.legacyProposalKind("UnrecognizedSkill", null)))
    }
    @Test
    fun rawNotificationsNeverTriggerAgentsByKeyword() {
        val booking = LumoEvent("notification.posted", mapOf("title" to "[Test] Your flight ticket", "text" to "Booking confirmed"))
        assertTrue(EventHeuristics.targetSkills(booking).isEmpty())
        assertTrue(EventHeuristics.targetSkills(LumoEvent("notification.understanding.changed")).isEmpty())
    }

    @Test
    fun noteAndTranscriptEventsAreTargeted() {
        val voice = LumoEvent("note.saved", mapOf("type" to "voice", "path" to "notes/voice/1.m4a"))
        assertEquals(listOf("TranscribeSkill"), EventHeuristics.targetSkills(voice))
        val trip = LumoEvent("transcript.ready", mapOf("text" to "I should book a hotel for the trip"))
        assertEquals(listOf("TripPlannerSkill", "MemorySkill"), EventHeuristics.targetSkills(trip))
    }

    @Test
    fun editedTripNoteIsRoutedAndIrrelevantStateEventsAreIgnored() {
        val edited = LumoEvent("note.edited", mapOf("text" to "Book a hotel for my trip"))
        assertEquals(listOf("TripPlannerSkill", "MemorySkill"), EventHeuristics.targetSkills(edited))
    }

    @Test
    fun calendarOnlyTriggersForNextFourteenDays() {
        val now = 1_800_000_000_000L
        assertEquals(listOf("CalendarPrepSkill"), EventHeuristics.targetSkills(LumoEvent("calendar.changed", mapOf("nextEventMillis" to (now + TimeUnit.DAYS.toMillis(14)).toString())), now))
        assertTrue(EventHeuristics.targetSkills(LumoEvent("calendar.changed", mapOf("nextEventMillis" to (now + TimeUnit.DAYS.toMillis(15)).toString())), now).isEmpty())
        assertTrue(EventHeuristics.targetSkills(LumoEvent("battery.changed"), now).isEmpty())
    }

    @Test
    fun viewComposerIsNotTriggeredByScreenOrFrequentClockEvents() {
        assertTrue(EventHeuristics.targetSkills(LumoEvent("screen.changed")).isEmpty())
        assertTrue(EventHeuristics.targetSkills(LumoEvent("view.updated")).isEmpty())
        assertTrue(EventHeuristics.targetSkills(LumoEvent("time.tick")).isEmpty())
        assertFalse(EventHeuristics.shouldEnsureFreshView(LumoEvent("screen.changed")))
        assertFalse(EventHeuristics.shouldEnsureFreshView(LumoEvent("time.tick")))
        assertTrue(EventHeuristics.shouldEnsureFreshView(LumoEvent("calendar.changed")))
        assertTrue(EventHeuristics.shouldEnsureFreshView(LumoEvent("note.saved")))
        assertFalse(EventHeuristics.shouldEnsureFreshView(LumoEvent("notification.posted", mapOf("title" to "[Test] New hotel booking"))))
        assertFalse(EventHeuristics.shouldEnsureFreshView(LumoEvent("notification.posted", mapOf("title" to "A daily reminder"))))
    }

    @Test
    fun debounceAllowsFirstAndThenOneAfterWindow() {
        val gate = DebounceGate(250)
        assertTrue(gate.allow("InboxTriageSkill", 1000))
        assertFalse(gate.allow("InboxTriageSkill", 1100))
        assertTrue(gate.allow("InboxTriageSkill", 1250))
        assertTrue(gate.allow("TripPlannerSkill", 1100))
    }

    @Test
    fun hydrogenFallbackOrderIsStableAndOtherModelsDoNotFallback() {
        assertEquals(listOf("gemini-4-hydrogen", "gemini-3.8-flash", "gemini-3.5-flash", "gemini-flash-latest"), GeminiModelPlan.candidates("gemini-4-hydrogen"))
        assertEquals(listOf("mock-chat"), GeminiModelPlan.candidates("mock-chat"))
    }
}
