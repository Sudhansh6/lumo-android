package com.sudhansh6.lumo

import android.content.ContextWrapper
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NoteStoreMigrationTest {
    @Test fun openingAnEmptyStoreWritesTodayAndExposesAnEditableLine() {
        val root = kotlin.io.path.createTempDirectory("lumo-empty-journal-").toFile()
        try {
            val today = LocalDate.parse("2026-11-05")
            val opened = NoteStore.ensureToday(FilesContext(root), today)
            val editor = opened.parts(today).filterIsInstance<JournalPart.Text>().single()

            assertEquals("@2026-11-05\n\n", File(root, "pages/journal.md").readText())
            assertEquals("", editor.text)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun backsUpLegacyPagesBeforeMakingTheJournalCanonical() {
        val root = kotlin.io.path.createTempDirectory("lumo-journal-").toFile()
        try {
            val pages = File(root, "pages").apply { mkdirs() }
            val voiceDir = File(root, "notes/voice").apply { mkdirs() }
            val createdAt = LocalDate.parse("2026-11-05").atTime(9, 0).atZone(ZoneId.of("UTC")).toInstant().toEpochMilli()
            val text = JournalBlock(id = "old-text", text = "Typed note", createdAt = createdAt)
            val voice = JournalBlock(id = "voice-id", kind = NoteKind.VOICE, createdAt = createdAt + 60_000, mediaPath = "notes/voice/clip.m4a")
            File(pages, "old-text.json").writeText(Json.encodeToString(text))
            File(pages, "voice-id.json").writeText(Json.encodeToString(voice))
            File(voiceDir, "clip.m4a").writeBytes(byteArrayOf(1))
            File(voiceDir, "clip.txt").writeText("Transcript words")
            val index = File(root, "notes/index.jsonl").apply { parentFile?.mkdirs() }
            index.writeText(
                Json.encodeToString(NoteIndexEntry("text", "pages/old-text.json", "2026-11-05T09:00:00Z", "old-text")) + "\n" +
                    Json.encodeToString(NoteIndexEntry("voice", "notes/voice/clip.m4a", "2026-11-05T09:01:00Z", "voice-id")) + "\n"
            )

            val journal = NoteStore.readJournal(FilesContext(root), LocalDate.parse("2026-11-06"))
            val backup = File(pages, "journal-migration-backup")

            assertTrue(journal.serialize().contains("Typed note"))
            assertTrue(journal.serialize().contains("![voice](voice/clip.m4a)\nTranscript words"))
            assertTrue(File(pages, "journal.md").isFile)
            assertTrue(File(backup, "old-text.json").isFile)
            assertTrue(File(backup, "voice-id.json").isFile)
            assertTrue(File(backup, "notes-index.jsonl").isFile)
            assertFalse(File(pages, "old-text.json").exists())
            assertTrue(File(pages, "voice-id.json").exists())
            assertFalse(index.readText().contains("old-text.json"))
        } finally {
            root.deleteRecursively()
        }
    }

    private class FilesContext(private val directory: File) : ContextWrapper(null) {
        override fun getFilesDir(): File = directory
    }
}
