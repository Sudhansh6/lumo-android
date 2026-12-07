package com.sudhansh6.lumo

import org.junit.Assert.assertEquals
import org.junit.Test

class ActivityProjectionTest {
    @Test fun eachCurrentJobIsShownAndTerminalRowsHideOlderStarts() {
        val now = 1_000_000L
        val rows = listOf(
            ActivityRunRecord("finished", "ViewComposer", "complete", now),
            ActivityRunRecord("cancelled", "MemorySkill", "cancelled", now),
            ActivityRunRecord("failed", "InboxTriageSkill", "failed", now),
            ActivityRunRecord("finished", "ViewComposer", "running", now - 100),
            ActivityRunRecord("cancelled", "MemorySkill", "running", now - 200),
            ActivityRunRecord("failed", "InboxTriageSkill", "running", now - 300),
            ActivityRunRecord("current-a", "ViewComposer", "running", now - 500),
            ActivityRunRecord("current-a", "ViewComposer", "running", now - 600),
            ActivityRunRecord("current-b", "TranscribeSkill", "running", now - 800),
            ActivityRunRecord("abandoned", "MemorySkill", "running", now - 100_000)
        )
        assertEquals(listOf("Updating Home", "Transcribing a note"), activeActivityRuns(rows, now).map { it.title })
    }

    @Test fun signalsCollapseToNamedCountsAndIgnoreUnrecognizedTopics() {
        assertEquals(
            listOf("Device changes" to 1, "Screen and clock" to 2, "Source updates" to 2),
            activitySignalGroups(listOf("notification.posted", "battery.changed", "screen.changed", "time.tick", "calendar.changed", "agent.proposal", "custom"))
        )
    }
}
