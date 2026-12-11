package com.sudhansh6.lumo

import org.junit.Assert.assertEquals
import org.junit.Test

class WidgetHostPolicyTest {
    private val id = WidgetIdentity("fixture.calendar", "fixture.calendar.StaticWidget")
    private val genuine = WidgetOption(id, "Calendar")
    private val imitation = WidgetOption(WidgetIdentity("fixture.imitation", "fixture.imitation.StaticWidget"), "Calendar")
    private val pending = WidgetAdd(WidgetPlacement(42, id, "test-focus"), WidgetStep.BIND)
    private val now = 100_000_000L

    @Test fun onlyActualSamePackageNotWidgetLabel() {
        val evidence = listOf(WidgetEvidence(id.pkg, now - 1), WidgetEvidence("Calendar", now))
        assertEquals(listOf(genuine), WidgetHostPolicy.suggestions(listOf(genuine, imitation, genuine), evidence, now, true))
    }

    @Test fun rejectsExpiredFutureLockedAndUninstalled() {
        val evidence = listOf(WidgetEvidence(id.pkg, now - 3_600_001), WidgetEvidence(id.pkg, now + 1))
        assertEquals(emptyList<WidgetOption>(), WidgetHostPolicy.suggestions(listOf(genuine), evidence, now, true))
        assertEquals(emptyList<WidgetOption>(), WidgetHostPolicy.suggestions(listOf(genuine), listOf(WidgetEvidence(id.pkg, now)), now, false))
        assertEquals(emptyList<WidgetOption>(), WidgetHostPolicy.suggestions(listOf(imitation), listOf(WidgetEvidence(id.pkg, now)), now, true))
    }

    @Test fun addNeedsUserApprovalAndExactBoundProvider() {
        assertEquals(WidgetNext.IGNORE, complete(transaction = null))
        assertEquals(WidgetNext.IGNORE, complete(step = WidgetStep.CONFIGURE))
        assertEquals(WidgetNext.CANCEL, complete(approved = false))
        assertEquals(WidgetNext.CANCEL, complete(widgetId = 81))
        assertEquals(WidgetNext.CANCEL, complete(actual = imitation.identity))
        assertEquals(WidgetNext.CANCEL, complete(actual = null))
        assertEquals(WidgetNext.SAVE, complete())
    }

    @Test fun configuredWidgetOnlySavesAfterValidatedSetup() {
        assertEquals(WidgetNext.CONFIGURE, complete(configure = true))
        val configuration = pending.copy(step = WidgetStep.CONFIGURE)
        assertEquals(WidgetNext.CANCEL, complete(transaction = configuration, step = WidgetStep.CONFIGURE, approved = false))
        assertEquals(WidgetNext.SAVE, complete(transaction = configuration, step = WidgetStep.CONFIGURE))
        assertEquals(WidgetNext.CANCEL, complete(transaction = configuration, step = WidgetStep.CONFIGURE, unlocked = false))
        assertEquals(WidgetNext.CANCEL, complete(transaction = configuration, step = WidgetStep.CONFIGURE, scope = false))
    }

    private fun complete(transaction: WidgetAdd? = pending, step: WidgetStep = WidgetStep.BIND,
        widgetId: Int? = 42, approved: Boolean = true, actual: WidgetIdentity? = id,
        configure: Boolean = false, unlocked: Boolean = true, scope: Boolean = true) =
        WidgetHostPolicy.complete(transaction, step, widgetId, approved, actual, configure, unlocked, scope)
}
