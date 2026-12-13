package com.sudhansh6.lumo

import android.content.ContextWrapper
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SubmittedSearchTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun submittedAppLabelWithoutItsTrailingColonFindsTheSameApp() = runBlocking {
        val play = SearchHit("play", "Play Store", "com.android.vending", "apps")
        val result = SubmittedSearch.lookup(1, "play store:", null) { text, _ ->
            assertEquals("play store", text)
            AppMatcher.rank(AppMatcher.entries(listOf(play)), text)
        }
        assertEquals("Play Store", result?.hits?.singleOrNull()?.title)
    }

    @Test fun oneSubmittedTurnRunsLocalSearchAndWaitsForPresentation() {
        val dir = tmp.newFolder()
        val context = object : ContextWrapper(null) {
            override fun getFilesDir(): File = dir
            override fun getApplicationContext() = this
        }
        val scheduler = TestCoroutineScheduler()
        val scope = CoroutineScope(StandardTestDispatcher(scheduler))
        val queries = mutableListOf<String>()
        val sample = SearchHit("test", "[Test] Local note", "private result", "notes")
        try {
            val session = AskSession(context, scope,
                prepareSubmittedSearch = { _, id, q, focus -> queries += q; SubmittedSearch.Result(id, focus, listOf(sample)) },
                canShowSubmittedSearch = { true })
            val draft = AskDraft().edited("Where is the gate?")
            assertTrue(queries.isEmpty())
            session.sendDraft(draft)
            session.sendDraft(draft) // Second submit while the first is waiting is ignored, including a repeated Enter.
            scheduler.runCurrent()
            assertEquals(listOf(draft.text), queries)
            assertEquals(1, session.turns.count { it.role == AskRole.USER })
            assertEquals(AskTurnState.PENDING, session.turns.last().state)
            assertEquals(listOf(sample), session.submittedSearch?.hits)
            assertFalse(session.turns.any { sample.body in it.text })
            session.stop() // No fake provider and no network: cancel while waiting for the displayed UI.
            scheduler.runCurrent()
            assertFalse(session.busy)
        } finally { scope.cancel() }
    }

    @Test fun lookupPassesScopeAndBoundsResultsWhilePrivateInputNeverSearches() = runBlocking {
        val hits = List(10) { SearchHit("id-$it", "title", "body", "notes") }
        val result = SubmittedSearch.lookup(42, "  gate  ", "trip") { text, scope ->
            assertEquals("gate", text)
            assertEquals("trip", scope)
            hits
        }
        assertEquals(5, result?.hits?.size)
        assertEquals(42L, result?.turnId)
        assertNull(SubmittedSearch.lookup(43, "call 4155550100", null) { _, _ -> error("Private query must not search") })
        assertTrue(SubmittedSearch.lookup(44, "gate", null) { _, _ -> error("index unavailable") }?.unavailable == true)
    }
}
