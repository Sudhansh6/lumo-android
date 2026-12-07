package com.sudhansh6.lumo

import android.content.ContextWrapper
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AskArchiveTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun archiveUsesLocalNotesPagesAndSkipsHiddenData() {
        val user = AskTurn(1, AskRole.USER, "[Test] What did I write about saffron?", localOnly = true)
        val reply = AskTurn(2, AskRole.LUMO, "From Notes:", AskCard("Notes", listOf(ReadingItem("Recipe", "Use saffron", "secret-uri"))),
            localOnly = true, thinking = "hidden reasoning")
        val pages = AskArchive.pages("p-testchat", listOf(user, reply), 15, journal = "p-journal")
        assertEquals(2, pages.size)
        assertTrue(pages.all { it.privacy == NotePageFormat.PRIVACY_LOCAL && it.source != null })
        // Chats live in the Journal (the main notes) under one "Chats" page, never a Space of their own.
        assertEquals("p-journal", pages.first().parent)
        assertTrue(pages.all { it.space == "p-journal" })
        assertEquals(pages.first().id, pages.last().parent)
        val files = NotePageFiles(tmp.newFolder())
        pages.forEach { files.write(StoredPage(it, null)) }
        val body = requireNotNull(files.read("p-testchat")).page.body
        assertTrue(body.indexOf("**You:** [Test]") in 0 until body.indexOf("**Lumo:** From Notes:"))
        assertTrue(body.contains("Recipe · Use saffron"))
        assertFalse(body.contains("secret-uri") || body.contains("hidden reasoning"))
    }

    @Test fun aSavedChatReopensAsTheSameTurns() {
        val chat = listOf(AskTurn(1, AskRole.USER, "Plan Sunday"), AskTurn(2, AskRole.LUMO, "Volleyball at 9.\n\nThen lunch."))
        val body = AskArchive.pages("p-chat", chat, 15, journal = "p-journal").last().body
        val reopened = AskArchive.turns(body, firstId = 10)
        assertEquals(chat.map { it.role to it.text }, reopened.map { it.role to it.text })
        assertEquals(listOf(10L, 11L), reopened.map { it.id })
    }

    /** R37: a card-only answer (a checklist, flights) was dropped, so the past chat kept only the questions. */
    @Test fun aCardAnswerReopensWithItsCard() {
        val ui = "root = Stack([Title([\"Packing list\"]), Text(\"Water\")])"
        val chat = listOf(AskTurn(1, AskRole.USER, "make a packing checklist"), AskTurn(2, AskRole.LUMO, "", ui = ui),
            AskTurn(3, AskRole.USER, "flights SFO to LAS"), AskTurn(4, AskRole.LUMO, "Here are flights.", ui = ui))
        val reopened = AskArchive.turns(AskArchive.pages("p-chat", chat, 15, journal = "p-journal").last().body, firstId = 10)
        assertEquals(chat.map { Triple(it.role, it.text, it.ui) }, reopened.map { Triple(it.role, it.text, it.ui) })
    }

    @Test fun attachingAndDetachingFocusKeepsTheThreadAndFailedSaveNeverClearsIt() {
        val dir = tmp.newFolder()
        val ctx = object : ContextWrapper(null) {
            override fun getFilesDir(): File = dir
            override fun getApplicationContext() = this
        }
        val scheduler = TestCoroutineScheduler()
        val scope = CoroutineScope(StandardTestDispatcher(scheduler))
        try {
            val session = AskSession(ctx, scope)
            session.send("[Test] A private question")
            session.stop() // A stopped, unclassified submission is not eligible for later cloud history.
            val thread = session.turns
            assertTrue(thread.single().localOnly)
            val focus = Focus("test", "[Test] Trip", 0)
            session.openFocus("test") { listOf(focus) }
            assertEquals(thread, session.turns)
            assertEquals(focus, session.focusScope)
            session.detachFocus()
            assertEquals(thread, session.turns)
            assertNull(session.focusScope)
            session.saveThenClear { _, _ -> throw IOException("[Test]") }
            scheduler.runCurrent()
            assertEquals(thread, session.turns)
            assertNotNull(session.saveError)
            session.saveThenClear { _, _ -> false }
            scheduler.runCurrent()
            assertEquals(thread, session.turns)
            session.saveThenClear { _, chat -> assertEquals(thread, chat); true }
            scheduler.runCurrent()
            assertTrue(session.turns.isEmpty())
            assertNull(session.saveError)
        } finally { scope.cancel() }
    }
}
