package com.sudhansh6.lumo

import kotlinx.serialization.json.JsonArray
import org.junit.Assert.*
import org.junit.Test
import java.time.ZonedDateTime

class HomeLayoutTest {


    @Test fun commandsChangeDisplayOrderAndHideTheSectionAndItsHeaderFact() {
        val local = LocalHome(skills = listOf(
            SkillHit(Skill("coming", "[Test] Calendar", listOf(SkillMatch()), SkillShow("coming")), listOf(Item("[Test] event", "calendar", title = "[Test] Lantern delivery", at = 1))),
            SkillHit(Skill("updates", "[Test] Update", listOf(SkillMatch()), SkillShow("updates")), listOf(Item("[Test] update", "notification", title = "[Test] Greenhouse update", at = 1)))))
        val moved = UiConfig(homeSections = listOf(UiHomeSection(UiHomeSectionId.COMING_UP), UiHomeSection(UiHomeSectionId.RECENT_UPDATES)))
        val now = ZonedDateTime.now()
        val reordered = HomeRenderer.render(now, local, moved.homeSections)
        assertTrue(reordered.indexOf("Coming up</h2>") in 1 until reordered.indexOf("Updates</h2>"))
        assertEquals(1, "Lantern delivery".toRegex().findAll(reordered).count())
        assertFalse(reordered.contains("Lantern delivery soon"))
        val hidden = moved.copy(homeSections = moved.homeSections.map { if (it.id == UiHomeSectionId.COMING_UP) it.copy(visible = false) else it })
        val output = HomeRenderer.render(now, local, hidden.homeSections)
        assertFalse(output.contains("Lantern delivery"))
        assertTrue(output.contains("Greenhouse update"))
    }



    @Test fun migrationKeepsAnExistingLayoutAndKeepsOptionalLinksOffByDefault() {
        val legacy = UiConfig(homeSections = listOf(UiHomeSection(UiHomeSectionId.RECENT_NOTES),
            UiHomeSection(UiHomeSectionId.GENERATED, false), UiHomeSection(UiHomeSectionId.READING)))
        val migrated = HomeLayout.migrateV1(legacy).homeSections
        assertEquals(UiHomeSectionId.RECENT_NOTES, migrated.first().id)
        assertFalse(migrated.first { it.id == UiHomeSectionId.COMING_UP }.visible)
        assertFalse(migrated.last().visible)
        assertEquals(migrated.size, migrated.distinctBy { it.id }.size)
    }

    @Test fun aLongRowActionMovesUnderTheGistSoTheTitleKeepsItsWidth() {
        fun row(label: String) = HomeRenderer.render(ZonedDateTime.now(), LocalHome(skills = listOf(SkillHit(
            Skill("[Test] arrive", "[Test] Arrive", listOf(SkillMatch()), SkillShow("needs", actions = listOf(SkillAction("open", label = label)))),
            listOf(Item("[Test] welcome", "device", title = "[Test] Welcome to the venue", at = 1))))))
        assertTrue(row("Ride home").contains("<span class=\"need-action\"><button"))
        assertFalse(row("Ride").contains("need-action"))
    }
}
