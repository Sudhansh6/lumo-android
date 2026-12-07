package com.sudhansh6.lumo

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Test

/** DES-4 audit of the Notification Center surface (LumoInbox): geometry, icons, type, motion. */
class InboxDesignTest {
    @Test
    fun separatorsStartAtEachRowsTextColumn() {
        // The same contract as LumoComponents.ListRow: inset + leading glyph + gap.
        assertEquals(LumoSpace.inset + LumoSpace.iconRow + LumoSpace.small, InboxMetrics.digestTextStart)
        assertEquals(InboxMetrics.rowInset + InboxMetrics.avatar + InboxMetrics.gap, InboxMetrics.needsTextStart)
        assertEquals(64.dp, InboxMetrics.needsTextStart)
        assertEquals(InboxMetrics.rowInset, InboxMetrics.plainTextStart)
        // Rows and Lumo banners (NotificationCard) share one inset.
        assertEquals(16.dp, InboxMetrics.rowInset)
    }

    @Test
    fun spacingIsOnTheFourDpGrid() {
        listOf(InboxMetrics.rowInset, InboxMetrics.rowVertical, InboxMetrics.gap, InboxMetrics.pillHorizontal, InboxMetrics.pillGap, InboxMetrics.pillHeight)
            .forEach { assertEquals("$it", 0f, it.value % 4f, 0f) }
    }

    @Test
    fun digitsUseLumosFaceNotSystemMonospace() {
        assertEquals("tnum", InboxMetrics.digits.fontFeatureSettings)
        assertEquals(LumoType.title1.fontFamily, InboxMetrics.digits.fontFamily)
    }
}
