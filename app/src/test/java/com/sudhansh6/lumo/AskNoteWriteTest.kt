package com.sudhansh6.lumo

import android.content.Context
import android.content.ContextWrapper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.LocalDate

class AskNoteWriteTest {
    @get:Rule val tmp = TemporaryFolder()
    private val day = LocalDate.parse("2026-11-21")
    private class Store : NoteWriteStore {
        var clock = LocalDate.parse("2026-11-21"); var open = true; var body = ""; var writes = 0; var ignore = false
        val items = mutableListOf<NotePage>(); val mapped = mutableSetOf<String>()
        override fun unlocked() = open
        override fun today() = clock
        override fun day(date: LocalDate) = body
        override fun appendDay(date: LocalDate, before: String, content: String): Boolean {
            writes++; if (!ignore) body = appendedNoteBody(body, content); return true
        }
        override fun pages() = items.toList()
        override fun mappedIds() = mapped.toSet()
        override fun save(page: NotePage, create: Boolean) { writes++; if (!ignore) { items.removeAll { it.id == page.id }; items += page } }
    }
    private fun plan(s: Store, q: AskNoteIntent) = NoteWriteTool.plan(s, q)
    private fun proposal(s: Store, q: AskNoteIntent) = (plan(s, q) as NoteWritePlan.Review).value.proposal
    private fun page(id: String, title: String, parent: NotePage? = null, source: String? = null) =
        NotePage(id, title, parent?.id, 0, parent?.space ?: id, "keep", 1, source, NotePageFormat.PRIVACY_LOCAL)



    @Test fun ambiguousTargetsNeedFullPathAndSyncedTreesAreNeverWritable() {
        val s = Store(); val a = page("p-a", "Personal"); val b = page("p-b", "Work"); val c = page("p-c", "Project", a)
        val imported = page("p-imported", "Imported", source = "notion"); val nested = page("p-nested", "Nested", imported)
        s.items += listOf(a, b, c, page("p-d", "Project", b), imported, nested)
        val clarify = plan(s, AskNoteIntent(AskNoteIntent.Destination.Named("Project"), "milk")) as NoteWritePlan.Question
        assertTrue(clarify.text.contains("Personal › Project")); assertTrue(clarify.text.contains("Work › Project"))
        val p = (NoteWriteTool.plan(s, clarify.answer("Work › Project")) as NoteWritePlan.Review).value.proposal
        assertEquals("Notes › Work › Project", p.target.label)
        assertTrue(plan(s, AskNoteIntent(AskNoteIntent.Destination.Named("Nested"), "milk")) is NoteWritePlan.Question)
        s.mapped += "p-b"; assertEquals(NoteWriteState.STALE, NoteWriteTool.apply(s, p, false)); assertEquals(0, s.writes)
        s.mapped.clear(); assertEquals(NoteWriteState.SAVED, NoteWriteTool.apply(s, p, false)); assertEquals("keep\n\nmilk", s.items.single { it.id == "p-d" }.body)
    }

    @Test fun retryVerifiesBeforeAnotherMutationAndStaleOrLockedNeverWrites() {
        val s = Store(); s.body = "![voice](voice/demo.m4a)\nTranscript.  \n"; val before = s.body
        val p = proposal(s, AskNoteIntent(AskNoteIntent.Destination.Today, "new line")); assertEquals(0, s.writes); assertEquals("Notes › Journal › $day", p.target.label)
        s.open = false; assertEquals(NoteWriteState.LOCKED, NoteWriteTool.apply(s, p, false)); assertTrue(plan(s, AskNoteIntent(AskNoteIntent.Destination.Today, "x")) is NoteWritePlan.Message)
        s.open = true; s.clock = day.plusDays(1); assertEquals(NoteWriteState.STALE, NoteWriteTool.apply(s, p, false)); assertEquals(0, s.writes)
        s.clock = day; s.body += "more"; assertEquals(NoteWriteState.STALE, NoteWriteTool.apply(s, p, false)); s.body = before
        s.ignore = true; assertEquals(NoteWriteState.FAILED, NoteWriteTool.apply(s, p, false)); assertEquals(before, s.body)
        s.ignore = false; assertEquals(NoteWriteState.SAVED, NoteWriteTool.apply(s, p, true)); assertEquals(before + "\nnew line", s.body)
        assertEquals(NoteWriteState.SAVED, NoteWriteTool.apply(s, p, true)); assertEquals(2, s.writes)
        assertEquals(NoteBody.structure(before), NoteBody.structure(s.body))
    }

    @Test fun freshLocalPageHasNoRemoteParentAndRetryDoesNotCreateAnother() {
        val s = Store(); s.items += page("p-remote", "Ideas", source = "notion")
        val p = proposal(s, AskNoteIntent(AskNoteIntent.Destination.Fresh("Ideas"), "oats")); assertEquals(NoteWriteOperation.CREATE, p.operation)
        assertEquals(NoteWriteState.SAVED, NoteWriteTool.apply(s, p, false)); assertEquals(NoteWriteState.SAVED, NoteWriteTool.apply(s, p, true))
        assertEquals(2, s.writes); assertEquals(3, s.items.size)
        val stored = s.items.single { it.id == (p.target as NoteWriteTarget.NewPage).id }
        assertEquals(NOTE_WRITE_SPACE, stored.parent); assertEquals(NotePageFormat.PRIVACY_LOCAL, stored.privacy); assertNotNull(stored.source)
        assertNull(s.items.single { it.id == stored.parent }.parent)
        // Exercise the real Notion discovery/push logic on the resulting tree. No transport exists in this test.
        val calls = mutableListOf<String>()
        val remote = java.lang.reflect.Proxy.newProxyInstance(NotionRemote::class.java.classLoader, arrayOf(NotionRemote::class.java)) { _, method, _ ->
            calls += method.name
            check(method.name == "changed" || method.name == "page")
            if (method.name == "page") null else emptyList<kotlinx.serialization.json.JsonObject>()
        } as NotionRemote
        val pages = object : LumoPages {
            override fun all() = s.pages()
            override fun save(page: NotePage, expected: NotePage?) = error("unexpected sync merge")
            override fun edited(id: String) = false
            override fun repair(before: List<NotePage>, after: List<NotePage>) = error("unexpected repair")
        }
        val report = NotionSyncEngine(remote, pages).run(NotionSyncState(spaceRoots = setOf("remote"))).second
        assertEquals(listOf("changed", "page"), calls); assertTrue(report.finished); assertEquals(0, report.written)
    }





    @Test fun realJournalFilePreservesEveryEmbedAndEarlierDay() {
        val root = tmp.newFolder(); val now = LocalDate.now(); val yesterday = now.minusDays(1)
        val file = File(root, "pages/journal.md").apply { requireNotNull(parentFile).mkdirs(); writeText("@$yesterday\nunchanged\n\n@$now\n![voice](voice/fixture.m4a)\nTranscript.  \n") }
        val ctx = object : ContextWrapper(null) { override fun getFilesDir() = root; override fun getApplicationContext() = this }
        val before = file.readText(); val hash = NotePageFormat.sha(NoteStore.reviewedDay(ctx, now)); assertEquals(before, file.readText())
        // The file and projection are real. Substitute only the Android SQLite index sink.
        val indexed = mutableListOf<JournalBlock>()
        assertTrue(NoteStore.appendReviewedDay(ctx, now, hash, "Reviewed text") { _, block -> indexed += block })
        assertTrue(indexed.single().text.contains("Reviewed text"))
        assertEquals(before + "\nReviewed text", file.readText()); assertFalse(NoteStore.appendReviewedDay(ctx, now, hash, "Reviewed text"))
        assertEquals(Journal.parse(before).structure(), Journal.parse(file.readText()).structure())
    }
}
