package com.sudhansh6.lumo

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LauncherCueGateTest {
    @get:Rule val dir = TemporaryFolder()
    private val gate = LauncherCueGate()
    private val calendar = LauncherEvidenceId.Calendar(7, 100, 200)
    private val notice = LauncherEvidenceId.Notification("post", 90)
    private val source = "w-${"a".repeat(24)}"
    private val web = LauncherEvidenceId.Web("web:$source:c:${"b".repeat(24)}", 90)

    @Test fun aGrantChangeBetweenIOAndMainPreventsTheHandoff() {
        val eventTap = gate.begin(calendar)
        gate.calendarChanged()
        assertFalse(gate.finish(eventTap) { error("deselected calendar opened") })

        val webTap = gate.begin(web)
        gate.webChanged(source)
        assertFalse(gate.finish(webTap) { error("unlinked source opened") })

        val replacement = gate.begin(notice)
        gate.notificationChanged(notice.key)
        assertFalse(gate.finish(replacement) { error("replacement post opened") })
    }

    @Test fun anUnrelatedChangeDoesNotHideTheOtherRuleOrStartAnAction() {
        val tap = gate.begin(web)
        gate.calendarChanged()
        gate.notificationChanged(notice.key)
        gate.webChanged("w-${"c".repeat(24)}")
        assertTrue(gate.finish(tap) { true })
        assertFalse(gate.finish(tap) { error("replayed tap") })
    }

    @Test fun switchingBeforeDispatchCannotOpenThePreviousRowOrCancelTheNewTap() {
        val first = gate.begin(calendar)
        val next = gate.begin(notice)
        assertFalse(gate.finish(first) { error("obsolete tap") })
        assertTrue(gate.finish(next) { true })
    }

    @Test fun pausingThenResumingNeverRevivesAnInFlightTap() {
        val files = dir.newFolder()
        val tap = launcherCueGate.begin(calendar)
        try {
            MindFiles.setPaused(files, true)
            MindFiles.setPaused(files, false)
            assertFalse(launcherCueGate.finish(tap) { error("tap survived a pause") })
        } finally { launcherCueGate.finish(tap) }
    }
}
