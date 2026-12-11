package com.sudhansh6.lumo

import org.junit.Assert.assertEquals
import org.junit.Test

class MindTreeTest {
    private fun dir(path: String, bytes: Long = 0) = MindFile(path, bytes, isDirectory = true, readOnly = false)
    private fun file(path: String, bytes: Long = 1) = MindFile(path, bytes, isDirectory = false, readOnly = false)

    private val tree = listOf(
        dir("docs", 8), file("docs/RULES.md", 5), dir("docs/tasks", 3), file("docs/tasks/L.md", 3),
        dir("memories"), dir("memories/people"), dir("skills")
    )

    @Test
    fun closedFoldersHideEverythingBeneath() {
        assertEquals(listOf("docs", "memories", "skills"), MindTree.visible(tree, emptySet()).map { it.relativePath })
        assertEquals(listOf("docs", "docs/RULES.md", "docs/tasks", "memories", "skills"), MindTree.visible(tree, setOf("docs")).map { it.relativePath })
        assertEquals(listOf("docs", "memories", "skills"), MindTree.visible(tree, setOf("docs/tasks")).map { it.relativePath })
        assertEquals(tree.map { it.relativePath }, MindTree.visible(tree, setOf("docs", "docs/tasks", "memories")).map { it.relativePath })
    }

    @Test
    fun depthAndNameComeFromThePath() {
        assertEquals(2, MindTree.depth(file("docs/tasks/L.md")))
        assertEquals(0, MindTree.depth(dir("docs")))
        assertEquals("L.md", MindTree.name(file("docs/tasks/L.md")))
    }

    @Test
    fun sizesUseOneDecimal() {
        assertEquals("512 B", MindTree.size(512))
        assertEquals("3.4 KB", MindTree.size(3482))
        assertEquals("1.5 MB", MindTree.size(1572864))
    }

    @Test
    fun mindFoldersReportActualContentsNotTheSizeOfAnotherProjection() {
        val skills = dir("skills")
        val episodes = dir("episodes")
        assertEquals("No learned files", MindTree.fileMeta(skills, listOf(skills)))
        assertEquals("1 local folder", MindTree.fileMeta(skills, listOf(skills, dir("skills/routine"), file("skills/routine/SKILL.md", 20))))
        assertEquals("No activity yet", MindTree.fileMeta(episodes, listOf(episodes)))
        assertEquals("1 day", MindTree.fileMeta(episodes, listOf(episodes, file("episodes/2026-12-11.md", 70))))
        assertEquals("2 items", MindTree.fileMeta(dir("docs"), tree))
    }

    @Test
    fun episodeViewerOnlyPresentsKnownContentFreeReceipts() {
        val zone = java.time.ZoneId.of("UTC")
        val receipt = MindTree.episodeBody("""
            # Episodes
            - 2026-12-11T06:15:07Z | action | memory_added | ASK | completed
            - 2026-12-11T06:27:10Z | action | skill_run | NONE | completed
            - 2026-12-11T06:29:07Z | action | [Test] private content | NONE | completed
        """.trimIndent(), zone)
        org.junit.Assert.assertTrue(receipt.contains("Memory added · Agent"))
        org.junit.Assert.assertTrue(receipt.contains("Skill completed"))
        org.junit.Assert.assertFalse(receipt.contains("private content"))
        assertEquals("No recorded activity on this day.", MindTree.episodeBody("# Episodes", zone))
    }

    @Test
    fun bodyDropsFrontMatterOnly() {
        assertEquals("Sister.\n", MindTree.body("---\ntitle: Asha\nstatus: suggested\n---\nSister.\n"))
        assertEquals("# Plain\n", MindTree.body("# Plain\n"))
        assertEquals("---\nunterminated", MindTree.body("---\nunterminated"))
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
