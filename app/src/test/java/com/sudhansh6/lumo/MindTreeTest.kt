package com.sudhansh6.lumo

import org.junit.Assert.assertEquals
import org.junit.Test

class MindTreeTest {
    private fun dir(path: String, bytes: Long = 0) = MindFile(path, bytes, isDirectory = true, readOnly = false)
    private fun file(path: String, bytes: Long = 1) = MindFile(path, bytes, isDirectory = false, readOnly = false)

    @Test
    fun activityFindsOnlyRecentReceiptDaysNotFilesFromOtherSections() {
        val days = (1..9).map { file("episodes/2026-12-0$it.md") }
        val inputs = days + listOf(dir("episodes/2026-12-10.md"), file("skills/2026-12-11.md"),
            file("episodes/folder/2026-12-12.md"), file("episodes/private.md"), days.last())
        assertEquals((9 downTo 3).map { "episodes/2026-12-0$it.md" }, MindTree.activityDays(inputs))
    }

    @Test
    fun activityPresentsOnlyKnownCompletedContentFreeReceipts() {
        val receipt = MindTree.activityReceipts("""
            # Episodes
            - 2026-12-11T06:15:07Z | action | memory_added | ASK | completed
            - 2026-12-11T06:27:10Z | action | skill_run | NONE | completed
            - 2026-12-11T06:29:07Z | action | [Test] private content | NONE | completed
            - 2026-12-11T06:30:07Z | action | memory_added | [Test] private content | completed
            - 2026-12-11T06:31:07Z | action | skill_run | NONE | failed
            - 2026-12-11T06:32:07Z | action | skill_run | NONE | completed | [Test] private content
        """.trimIndent())
        assertEquals(listOf("Memory added", "Skill completed"), receipt.map { it.action })
        assertEquals(listOf(MindSource.ASK, null), receipt.map { it.source })
        assertEquals(java.time.Instant.parse("2026-12-11T06:15:07Z"), receipt.first().at)
        assertEquals(emptyList<MindActivityReceipt>(), MindTree.activityReceipts("# Episodes"))
    }

    @Test
    fun handBacksSortFirstThenRoleOrder() {
        fun agent(role: MindAgentRole, state: MindAgentState) = MindAgent(role, state, role.name, "", 0)
        val sorted = MindTree.agents(listOf(
            agent(MindAgentRole.EXECUTOR, MindAgentState.IDLE),
            agent(MindAgentRole.CURATOR, MindAgentState.WAITING_FOR_YOU),
            agent(MindAgentRole.PLANNER, MindAgentState.RUNNING),
            agent(MindAgentRole.WATCHERS, MindAgentState.PAUSED)
        ))
        assertEquals(listOf(MindAgentRole.CURATOR, MindAgentRole.PLANNER, MindAgentRole.WATCHERS, MindAgentRole.EXECUTOR), sorted.map { it.role })
    }

    @Test
    fun skillsMergeEveryKindIntoOneListWithPlainDetails() {
        fun home(id: String, section: String, enabled: Boolean = true) = Skill(id, "[Test] $id", emptyList(), SkillShow(section), enabled = enabled)
        val routine = home("digest", "none").copy(run = SkillRun("[Test] Sum up mail", "daily 08:00"))
        fun learned(id: String, status: MindSkillStatus, runs: Int) =
            MindSkill(id, "[Test] $id", "", status, null, null, runs, 0, null, listOf("Turn on silent mode", "Open Wi-Fi settings"))
        val reader = Recipe("https://rides.example", Recipes.RIDE_QUOTES.id, emptyList(), emptyList(), "", "", status = RecipeStatus.STALE)

        val rows = MindTree.skills(
            listOf(home("orders", "needs"), home("apps", "none"), home("coming", "coming", enabled = false)), listOf(routine),
            listOf(learned("quiet", MindSkillStatus.CONFIRMED, 3), learned("wifi", MindSkillStatus.SUGGESTED, 0)), listOf(reader to "[Test] Rides"))

        assertEquals(listOf("digest", "wifi", "orders", "apps", "coming", "quiet", reader.id), rows.map { it.id })
        assertEquals(listOf(true, true, false, false, false, false, false), rows.map { it.suggested })
        assertEquals(listOf(
            "Suggested routine · tap to review",
            "Learned: turn on silent mode then open Wi-Fi settings · tap to review",
            "Shows in Needs you", "Works behind Home", "Off",
            "Learned: turn on silent mode then open Wi-Fi settings · ran 3 times",
            "Reads ride fares and pickup times · Needs a fix"
        ), rows.map { it.detail })
        assertEquals("[Test] Rides", rows.last().title)
        assertEquals(MindSkillRow.Kind.RECIPE, rows.last().kind)
    }
}
