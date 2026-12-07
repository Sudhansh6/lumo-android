package com.sudhansh6.lumo

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SettingsAutosaveTest {
    private val scope = TestScope()
    private var stored = AiSettings()
    private val writes = mutableListOf<AiSettings>()
    private var failNext = false
    private val saver = SettingsSaver(scope, { stored }, {
        if (failNext) { failNext = false; error("keystore busy") }
        stored = it; writes += it
    })

    @Test fun switchesSaveAtOnce() {
        saver.now { it.copy(linkPreviews = false) }
        assertEquals(1, writes.size)
        assertFalse(stored.linkPreviews)
    }

    @Test fun typingSavesOnceAfterTheDebounceWithTheLatestValue() {
        "sk-abc".indices.forEach { i -> val v = "sk-abc".take(i + 1); saver.soon { it.copy(openAiKey = v) } }
        scope.advanceTimeBy(SettingsSaver.DEBOUNCE_MS - 1); scope.runCurrent()
        assertTrue(writes.isEmpty())
        scope.advanceTimeBy(2); scope.runCurrent()
        assertEquals(1, writes.size)
        assertEquals("sk-abc", stored.openAiKey)
    }

    @Test fun doneBlurOrBackWritesTypedTextWithoutWaiting() {
        saver.soon { it.copy(apiKey = "AIza") }
        saver.flush() // IME Done, focus loss, Back, dispose, pause
        assertEquals("AIza", stored.apiKey)
        scope.advanceTimeBy(SettingsSaver.DEBOUNCE_MS * 2); scope.runCurrent()
        assertEquals(1, writes.size)
        assertFalse(saver.hasPending)
    }

    @Test fun eachSaveAppliesOnlyTheUsersChangesToWhatIsStoredNow() {
        saver.soon { it.copy(openAiModel = "gpt-5.2") }
        stored = stored.copy(websiteUrl = "", gmailEmail = "me@example.com") // another writer, meanwhile
        saver.now { it.copy(linkPreviews = false) }
        assertEquals("me@example.com", stored.gmailEmail)
        assertEquals("gpt-5.2", stored.openAiModel)
        assertFalse(stored.linkPreviews)
    }

    @Test fun aFailedSaveKeepsTheChangesAndRetries() {
        failNext = true
        saver.now { it.copy(openAiKey = "sk-1") }
        assertNotNull(saver.failure)
        assertTrue(saver.hasPending)
        saver.now { it.copy(apiKey = "AIza") }
        assertNull(saver.failure)
        assertEquals("sk-1", stored.openAiKey)
        assertEquals("AIza", stored.apiKey)
    }

    @Test fun clearingDropsUnwrittenTyping() {
        val editor = SettingsEditor(stored, saver)
        editor.type { it.copy(openAiKey = "sk-half") }
        editor.reset(AiSettings())
        scope.advanceTimeBy(SettingsSaver.DEBOUNCE_MS * 2); scope.runCurrent()
        assertTrue(writes.isEmpty())
        assertEquals("", editor.settings.openAiKey)
    }

    @Test fun theEditorShowsChangesBeforeTheyAreWritten() {
        val editor = SettingsEditor(stored, saver)
        editor.type { it.copy(openAiKey = "sk-x") }
        assertEquals("sk-x", editor.settings.openAiKey)
        assertTrue(writes.isEmpty())
        editor.commit()
        assertEquals("sk-x", stored.openAiKey)
    }
}
