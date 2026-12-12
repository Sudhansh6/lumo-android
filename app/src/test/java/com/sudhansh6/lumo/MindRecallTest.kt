package com.sudhansh6.lumo

import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MindRecallTest {
    @get:Rule val temp = TemporaryFolder()
    private val now = 1_800_000_000_000L

    private fun save(files: File, utterance: String, at: Long = now): MindCandidate {
        val fact = requireNotNull(MindLearning.request(utterance, at))
        val key = MindFiles.stage(files, fact)!!
        MindFiles.consolidate(files, key, fact, at)
        return fact
    }

    @Test fun onlyExplicitMemoryLookupsAreKeptLocal() {
        assertEquals("breakfast", MindRecall.query("what do you remember about breakfast??"))
        assertEquals("breakfast", MindRecall.query("Recall my breakfast."))
        assertNull(MindRecall.query("Recall Bayes's theorem"))
        assertNull(MindRecall.query("What happened at breakfast?"))
        assertNull(MindRecall.query("What do you remember about https://example.test?"))
        assertTrue(MindClient.canHandle("what have you learned about breakfast"))
    }

    @Test fun currentMemoryStoreFeedsRecallAndForgettingWinsImmediately() {
        val files = temp.newFolder()
        val active = save(files, "Remember that I prefer tea for breakfast")
        save(files, "Remember that I prefer orange juice for lunch", now + 1)
        val prompt = MindRecall.query("What do you remember about breakfast?")!!
        val first = MindRecall.matching(prompt, MindFiles.activeMemories(files, now + 2), now + 2)
        assertEquals(active.id, first.single().id)
        assertEquals("breakfast: tea", MindRecall.summarize(first))
        assertTrue(MindRecall.matching("unrelated", MindFiles.activeMemories(files, now + 2), now + 2).isEmpty())
        save(files, "Forget my preference for breakfast", now + 3)
        assertTrue(MindRecall.matching(prompt, MindFiles.activeMemories(files, now + 3), now + 3).isEmpty())
    }
}
