package com.sudhansh6.lumo

import androidx.compose.foundation.lazy.LazyListItemInfo
import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.File
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Synthetic layout snapshots in LazyColumn coordinates. No note store or device. */
class JournalStickyHeadingTest {
    private val nov = LocalDate.parse("2026-11-01")
    private val oct = nov.minusDays(1)
    private data class Row(override val index: Int, override val key: Any, override val offset: Int, override val size: Int) : LazyListItemInfo
    private fun layout(vararg rows: Row, count: Int = 9, start: Int = 0, height: Int = 600) = object : LazyListLayoutInfo {
        override val visibleItemsInfo = rows.toList()
        override val totalItemsCount = count
        override val viewportStartOffset = start
        override val viewportEndOffset = start + height
        override val viewportSize = IntSize(320, height)
    }

    @Test fun anIncomingHeaderDoesNotClaimTheLastPixelOfTheOutgoingDateInEitherDirection() {
        val start = -12 // also exercise nonzero content insets
        fun crossing(dy: Int) = layout(Row(1, nov, start - 48 + dy, 48), Row(5, oct, start + dy, 63), start = start)
        for (dy in listOf(1, 0, -1, 0, 1)) {
            assertEquals(if (dy > 0) nov else oct, journalPinnedDay(crossing(dy)))
        }
        assertNull(journalPinnedDay(layout(Row(0, "gap", 0, 28), Row(1, nov, 28, 48))))
    }

    @Test fun anEditOrPageAppendWhichReusesAnIndexCannotRenameTheMeasuredHeader() {
        assertEquals(nov, journalPinnedDay(layout(Row(3, nov, 0, 48), Row(4, "tall run", -400, 800))))
        assertEquals(oct, journalPinnedDay(layout(Row(3, oct, 0, 63), Row(4, "block", -9, 90))))
    }

    @Test fun aShortLastDayGetsExactlyEnoughSpaceToReachThePinLineAfterAJump() {
        fun clearance(bodyHeight: Int, height: Int = 600) = journalEndClearance(layout(
            Row(6, "gap", 145, 28), Row(7, oct, 173, 55), Row(8, "body", 228, bodyHeight), height = height
        ), oct, 96)
        assertEquals(500, clearance(45)) // 600 - (55 + 45), not the old fixed 96
        assertEquals(300, clearance(245)) // reflow / edit
        assertEquals(200, clearance(45, height = 300)) // IME / viewport resize
        assertEquals(96, clearance(900)) // normal bottom clearance for a tall last day
    }

    @Test fun offscreenRowsAndAnUnloadedTailAreNotTreatedAsZeroHeight() {
        val partial = layout(Row(5, oct, 0, 55), Row(8, "last", 45, 40))
        assertEquals(96, journalEndClearance(partial, oct, 96))
        assertEquals(96, journalEndClearance(partial, null, 96))
        assertEquals(96, journalEndClearance(layout(Row(5, nov, 0, 48)), oct, 96))
    }

    @Test fun aPageReturnInTheSameVisitKeepsItsDateAndAHiddenRequestWaits() = runBlocking {
        val landings = mutableListOf<String>()
        val requests = flowOf(false to null, true to null, false to null, true to null, false to oct, true to oct, true to null)
        landJournalVisit(requests, { landings += "jump $it" }, { landings += "consume $it" }) { landings += "today" }
        assertEquals(listOf("today", "jump $oct", "consume $oct"), landings)
    }

    @Test fun aSlowJumpIsNotAcknowledgedUntilLandingAndANewerJumpWins() = runBlocking {
        val requests = MutableStateFlow<Pair<Boolean, LocalDate?>>(true to nov)
        val paging = CompletableDeferred<Unit>()
        val landed = CompletableDeferred<LocalDate>()
        val consumed = mutableListOf<LocalDate>()
        val job = launch {
            landJournalVisit(requests, { day ->
                if (day == nov) { paging.complete(Unit); awaitCancellation() }
                landed.complete(day)
            }, { assertTrue(landed.isCompleted); consumed += it }) { error("must not land on today") }
        }
        try {
            withTimeout(2_000) {
                paging.await()
                assertTrue(consumed.isEmpty())
                requests.value = true to oct
                assertEquals(oct, landed.await())
            }
        } finally { job.cancelAndJoin() }
        assertEquals(listOf(oct), consumed)
    }

}
