package com.sudhansh6.lumo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files
import java.time.Instant
import java.time.ZoneId

class MindFilesTest {
    @get:Rule val temp = TemporaryFolder()
    private val now = Instant.parse("2026-11-19T08:00:00Z").toEpochMilli()

    @Test fun bootstrapsTheTreeAndSizesOnlyTheAppPrivateEntries() {
        val dir = temp.newFolder()
        MindFiles.initialize(dir)
        MindFiles.replaceDocs(dir, mapOf("handoff/old.md" to "stale\n"))
        MindFiles.replaceDocs(dir, mapOf("design/spec.md" to "A spec\n")) // a doc dropped from the APK disappears
        assertTrue(!File(dir, "mind/docs/handoff/old.md").exists())
        val outside = File(dir, "outside.txt").apply { writeText("PRIVATE") }
        Files.createSymbolicLink(File(dir, "mind/docs/outside.md").toPath(), outside.toPath())
        val model = MindFiles.content(dir, now)
        val tree = model.files.associateBy { it.relativePath }
        for (path in listOf("system", "memories/people", "memories/places", "memories/routines", "memories/prefs", "episodes", "skills", "docs")) {
            assertTrue(tree[path]?.isDirectory == true)
        }
        assertTrue(tree.getValue("system").sizeBytes in 1..2047)
        assertEquals(7L, tree.getValue("docs").sizeBytes)
        assertTrue(tree.getValue("docs/design/spec.md").readOnly)
        assertFalse(tree.containsKey("docs/outside.md"))
        assertTrue(model.memories.isEmpty())
        assertTrue(model.skills.isEmpty())
    }

    @Test fun passiveEventsNeverCreateFilesOrReadBackOldSignals() {
        val dir = temp.newFolder()
        listOf("notification.posted", "ask.turn", "note.edited", "note.saved", "transcript.ready", "calendar.changed",
            "context.web", "mind.imported", "view.updated", "time.tick", "third-party PRIVATE_CANARY").forEach {
            MindFiles.recordEvent(dir, it, now)
        }
        assertTrue(dir.listFiles()!!.isEmpty())
        assertEquals(MindSignal(MindSource.IMPORT, now), MindFiles.content(dir, now).recentSignal)
        val file = File(dir, "mind/episodes/2026-11-19.md")
        val legacy = "# Episodes\n\n- ${Instant.ofEpochMilli(now)} | event | notification.posted | NOTIFICATION | recorded\n"
        file.writeText(legacy)
        MindFiles.setPaused(dir, true)
        assertFalse(MindFiles.recordEvent(dir, "note.edited", now + 1))
        MindFiles.setPaused(dir, false)
        assertEquals(null, MindFiles.content(dir, now + 2).recentSignal)
        assertEquals(legacy, file.readText())
        assertEquals(listOf(file), file.parentFile!!.listFiles()!!.toList())
    }

    @Test fun onlyCompletedAutomationRunsAppendAndNeverReplaceOldHistory() {
        val dir = temp.newFolder()
        MindFiles.initialize(dir)
        val day = Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault()).toLocalDate()
        val file = File(dir, "mind/episodes/$day.md")
        val legacy = "# Episodes\n\n- existing row from an earlier release\n"
        file.writeText(legacy)
        MindFiles.recordSkillRun(dir, now, succeeded = false)
        MindFiles.recordSkillRun(dir, now, succeeded = true)
        MindFiles.setPaused(dir, true)
        MindFiles.recordSkillRun(dir, now + 1, succeeded = true)
        assertEquals("$legacy- ${Instant.ofEpochMilli(now)} | action | skill_run | NONE | completed\n", file.readText())
    }

    @Test fun memoryProjectionIncludesMetadataAndOmitsExpiredEntries() {
        val dir = temp.newFolder()
        writeMemory(dir, "fresh", "note", now + 100L)
        writeMemory(dir, "expired", "ask", now)
        val item = MindFiles.content(dir, now).memories.single()
        assertEquals("fresh", item.id)
        assertEquals(MindSource.NOTE, item.source)
        assertEquals(MindMemoryStatus.SUGGESTED, item.status)
        assertEquals(now + 100L, item.expiresAtMillis)
        assertTrue(MindFiles.editMemory(dir, item.id, "Edited fact", confirm = true, now + 1L))
        val changed = MindFiles.content(dir, now + 1L).memories.single()
        assertEquals("Edited fact", changed.text)
        assertEquals(MindMemoryStatus.CONFIRMED, changed.status)
        assertFalse(MindFiles.editMemory(dir, item.id, "Edited fact", confirm = true, now + 2L))
        val episodes = File(dir, "mind/episodes")
        assertEquals(listOf("- ${Instant.ofEpochMilli(now + 1L)} | action | memory_updated | NOTE | completed"),
            episodes.listFiles()!!.single().readLines().filter { it.startsWith("- ") })
        assertTrue(MindFiles.content(dir, now + 100L).memories.isEmpty())
        MindFiles.forgetSourceIds(dir, MindSource.NOTE, now + 100L)
        assertTrue(episodes.listFiles()!!.isEmpty())
    }

    @Test fun forgettingASourceDoesNotTouchTheOriginalOrAnotherSource() {
        val dir = temp.newFolder()
        writeMemory(dir, "from-calendar", "calendar", now + 1000)
        writeMemory(dir, "from-note", "note", now + 1000)
        // Upgrade fixture: preserve the existing, explicitly requested forget behavior for old files.
        File(dir, "mind/episodes/2026-11-19.md").writeText("# Episodes\n\n" +
            "- ${Instant.ofEpochMilli(now)} | event | calendar.changed | CALENDAR | recorded\n" +
            "- ${Instant.ofEpochMilli(now)} | event | note.edited | NOTE | recorded\n")
        val original = File(dir, "journal.md").apply { writeText("Original") }
        assertEquals(1, MindFiles.forgetSource(dir, MindSource.CALENDAR))
        assertEquals(listOf("from-note"), MindFiles.content(dir, now).memories.map { it.id })
        val episode = File(dir, "mind/episodes/2026-11-19.md").readText()
        assertFalse(episode.contains("calendar.changed"))
        assertTrue(episode.contains("note.edited"))
        assertEquals("Original", original.readText())
    }

    @Test fun projectsLegacyDisabledSkillWithoutAllowingExecution() {
        val dir = temp.newFolder()
        MindFiles.initialize(dir)
        File(dir, "mind/skills/standup/SKILL.md").apply {
            parentFile?.mkdirs()
            writeText("---\nstatus: disabled\ntitle: Standup\ntrigger: Thursday\nlastRun: $now\nlastOutcome: Needs review\nsuccessCount: 1\nfailureCount: 2\ndisabledReason: Repeated failure\n---\nLocal steps\n")
        }
        val skill = MindFiles.content(dir, now).skills.single()
        assertEquals(MindSkillStatus.DISABLED, skill.status)
        assertEquals("Needs review", skill.lastOutcome)
        assertEquals(2, skill.failureCount)
        assertTrue(MindFiles.ADVANCED_LEARNING_ENABLED)
        assertEquals(null, MindSkills.plan(MindFiles.readyRoot(dir), skill.id))
    }

    private fun writeMemory(dir: File, id: String, source: String, expires: Long) {
        MindFiles.initialize(dir)
        File(dir, "mind/memories/$id.md").writeText(
            "---\ntitle: Sample\nsource: $source\ncreated: $now\nupdated: $now\nexpires: $expires\nconfidence: 0.8\nstatus: suggested\n---\nA local fact\n"
        )
    }
}
