package com.sudhansh6.lumo

import org.junit.Assert.*
import java.time.ZonedDateTime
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

    @Test fun exactReviewNeverGuessesAmongProviders() {
        val alternate = WidgetOption(WidgetIdentity(id.pkg, "fixture.calendar.Other"), "Calendar")
        val catalog = listOf(genuine, alternate, imitation)
        assertNull(WidgetHostPolicy.review(catalog, id.pkg))
        assertEquals(genuine, WidgetHostPolicy.review(catalog, "${id.pkg}/${id.component}"))
        assertNull(WidgetHostPolicy.review(catalog, "${id.pkg}/${imitation.identity.component}"))
        assertEquals(genuine, WidgetHostPolicy.review(listOf(genuine, imitation), id.pkg))
        for (invalid in listOf("Calendar", "https://fixture.invalid", "${id.pkg}/../x", "${id.pkg}/.Short", "${id.pkg}/${id.component}?other")) {
            assertNull(WidgetHostPolicy.review(catalog, invalid))
        }
    }

    @Test fun reviewedHomeRuleNeedsFreshEvidenceAndInstalledExactProvider() {
        val clock = ZonedDateTime.parse("2026-11-01T08:15:00Z")
        val at = clock.toInstant().toEpochMilli()
        val evidence = Item("fixture", "notification", app = id.pkg, at = at, title = "Synthetic schedule")
        val action = SkillAction("widget", label = "Not the system label", target = "${id.pkg}/${id.component}")
        val rule = SkillEngine.validate(Skill("widget_fixture", "Calendar setup", listOf(SkillMatch(source = "notification", app = id.pkg)),
            SkillShow("needs", maxAge = 60, actions = listOf(action))))
        val installed = listOf(genuine, imitation)
        val shown = HomeFloor.compose(listOf(evidence), listOf(rule), clock, widgets = installed)
        assertEquals(action, shown.skills.single().skill.show.actions.single())
        val html = HomeRenderer.render(clock, shown)
        assertTrue(html.contains("Review widget"))
        assertFalse(html.contains(action.target))
        assertFalse(html.contains(action.label))
        assertTrue(HomeFloor.compose(listOf(evidence), listOf(rule), clock, widgets = listOf(imitation)).skills.isEmpty())
        assertTrue(HomeFloor.compose(listOf(evidence), listOf(rule), clock.plusSeconds(61), widgets = installed).skills.isEmpty())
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
