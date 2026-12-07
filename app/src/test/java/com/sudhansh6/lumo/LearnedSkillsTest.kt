package com.sudhansh6.lumo

import org.junit.Assert.assertEquals
import org.junit.Test

class LearnedSkillsTest {
    private fun skill(id: String, app: String = "com.battery", title: String = "charged", origin: String = "", from: String? = null) =
        Skill(id, id, listOf(SkillMatch(source = "notification", app = app, title = title, from = from)), SkillShow("needs"), origin = origin)

    @Test fun `a near-duplicate of a learned skill updates it`() {
        val current = listOf(skill("charge-reminder", origin = "Learned by Lumo · Dec 5"))
        val out = LearnedSkills.retarget(current, listOf(SkillEdit("upsert", "battery-full", skill("battery-full", title = "fully charged"))))
        assertEquals("charge-reminder", out.single().id)
        assertEquals("charge-reminder", out.single().skill!!.id)
        assertEquals("fully charged", out.single().skill!!.match.single().title)
    }

    @Test fun `duplicates in one batch collapse into the first`() {
        val out = LearnedSkills.retarget(emptyList(), listOf(SkillEdit("upsert", "a", skill("a")), SkillEdit("upsert", "b", skill("b", title = "100%"))))
        assertEquals(listOf("a", "a"), out.map { it.id })
    }

    @Test fun `user skills, other apps and other senders stay separate`() {
        val current = listOf(skill("mine", origin = "Made in Settings"), skill("mom", app = "com.whatsapp", from = "Mom", origin = "Learned by Lumo · Dec 5"))
        val edits = listOf(SkillEdit("upsert", "new-battery", skill("new-battery")),
            SkillEdit("upsert", "work-group", skill("work-group", app = "com.whatsapp", from = "Work")))
        assertEquals(listOf("new-battery", "work-group"), LearnedSkills.retarget(current, edits).map { it.id })
    }
}
