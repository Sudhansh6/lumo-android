package com.sudhansh6.lumo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MindPolicyTest {
    private val now = 12 * 86_400_000L
    private val normal = HomeSignalPolicy()
    private val everyone = CloudSource.entries.toSet()

    @Test fun queuedRoutineRefreshKeepsTheSelectingNetworkRestriction() {
        val mobile = WebSites.DEFAULT.copy(network = "any")
        val wifi = WebSites.DEFAULT.copy(network = "wifi")
        assertEquals(androidx.work.NetworkType.UNMETERED, MindPolicy.websiteWorkNetwork(WebSchedule.UNMETERED, mobile))
        assertEquals(androidx.work.NetworkType.UNMETERED, MindPolicy.websiteWorkNetwork(WebSchedule.WAKE, wifi))
        assertEquals(androidx.work.NetworkType.CONNECTED, MindPolicy.websiteWorkNetwork(WebSchedule.WAKE, mobile))
        assertEquals(androidx.work.NetworkType.CONNECTED, MindPolicy.websiteWorkNetwork(WebSchedule.ANY, mobile))
    }

    @Test fun modelEvidenceUsesExactScopeAndNeverFallsBackForUnknownSources() {
        val native = Item("notification:1", "notification", at = now - 1, facts = setOf("home_message"))
        val mail = Item("mail:1", "mail", at = now - 1)
        assertEquals(CloudSource.NOTIFICATIONS, MindPolicy.modelEvidence(native, normal, now, everyone))
        assertEquals(CloudSource.MAIL, MindPolicy.modelEvidence(mail, normal, now, everyone))
        assertNull(MindPolicy.modelEvidence(native, normal, now, setOf(CloudSource.MAIL)))
        assertNull(MindPolicy.modelEvidence(native.copy(source = "unknown"), normal, now, everyone))
    }

    @Test fun staleMutedAndLocallyAuthoredItemsNeverBecomeModelEvidence() {
        val recent = Item("notification:1", "notification", at = now - 1, facts = setOf("home_message"))
        assertNull(MindPolicy.modelEvidence(recent.copy(at = now - 48 * 3_600_000L), normal, now, everyone))
        assertNull(MindPolicy.modelEvidence(recent.copy(facts = recent.facts + "muted"), normal, now, everyone))
        assertNull(MindPolicy.modelEvidence(recent.copy(source = "web", facts = setOf("authored_record")), normal, now, everyone))
    }

    @Test fun sourceProgressAndDuplicatesDoNotInvalidateHomeButChangedEvidenceDoes() {
        assertNull(LauncherWake.from(WEB_SOURCES_EVENT))
        assertNull(LauncherWake.from(NativeNoticeIngress.DISPLAY_CHANGED))
        assertEquals(LauncherWake.SOURCE, LauncherWake.from("context.web"))
        assertEquals(LauncherWake.SOURCE, LauncherWake.from("notification.removed"))
        assertEquals(LauncherWake.SOURCE, LauncherWake.from("notification.posted"))
    }

    @Test fun websiteRefreshDoesNotTrustStaleNetworkOrUnknownWorker() {
        val source = WebSource("test", "https://example.com/")
        assertEquals(false, MindPolicy.automaticWebsiteRefresh(source, WebSites.DEFAULT, WebSchedule.UNMETERED, true, now))
        assertEquals(false, MindPolicy.automaticWebsiteRefresh(source, WebSites.DEFAULT, "unknown", false, now))
        assertEquals(false, MindPolicy.websiteDue(source.copy(lastTriedAt = now + 1), WebSites.DEFAULT, now))
    }

    @Test fun routineWorkDoesNotNeedARedundantRefreshProbeAndCooldownWins() {
        fun unnecessary(): Boolean = error("No device read should be required")
        assertEquals(MindPolicy.Wake.QUIET, MindPolicy.homeWake(999, 7, true, true, true, ::unnecessary))
        assertEquals(MindPolicy.Wake.ROUTINE, MindPolicy.homeWake(3_600_000, 8, false, false, true, ::unnecessary))
        assertEquals(MindPolicy.Wake.DECISION_ESCALATED, MindPolicy.homeWake(3_600_000, 8, true, false, false, ::unnecessary))
        assertEquals(MindPolicy.Wake.PERIODIC_REVIEW, MindPolicy.homeWake(6 * 3_600_000, 8, false, false, false) { true })
    }
}
