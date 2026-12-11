package com.sudhansh6.lumo

import org.junit.Assert.*
import org.junit.Test

class HomeDefaultTest {
    @Test fun missingStoreRendersOnlyHomeAndAllowsOptInFocuses() {
        val saved = FocusStore.decodeSaved(null)
        assertTrue(saved.isEmpty())
        val tabs = HomeRenderer.focusTabs(emptyList(), null, null)
        assertEquals(1, "role=\"tab\"".toRegex().findAll(tabs).count())
        assertTrue(tabs.contains("aria-selected=\"true\" data-action=\"focus.exit\">Home"))
        assertFalse(tabs.contains("data-action=\"focus.open\""))
        assertTrue(tabs.contains("data-action=\"focus.add\""))
        assertEquals("Work", FocusRules.add(saved, "Work", 1, "custom-work")?.single()?.title)
    }

    @Test fun upgradeReadsExistingFocusesWithoutRenamingReorderingOrUnpinning() {
        val saved = FocusStore.decodeSaved("""[
            {"id":"trip","title":"Weekend trip","createdAt":1,"pinned":true},
            {"id":"work","title":"My Work","createdAt":2,"pinned":true},
            {"id":"studio","title":"Studio","createdAt":3,"pinned":false}
        ]""")
        assertEquals(listOf("trip", "work", "studio"), saved.map { it.id })
        assertEquals(listOf("Weekend trip", "My Work", "Studio"), saved.map { it.title })
        assertEquals(listOf(true, true, false), saved.map { it.pinned })
    }

    @Test fun pageImportDoesNotSelectANameOrMixWithOtherActions() {
        val example = AskWorkImport.EXAMPLE
        assertEquals(AskLocalActionRegistry.ImportWork, AskWorkImport.action(example, scoped = false))
        assertEquals(AskLocalActionRegistry.GuardedWork, AskWorkImport.action(example, scoped = true))
        assertEquals(AskLocalActionRegistry.GuardedWork, AskWorkImport.action("$example and open Calendar", scoped = false))
        assertNull(AskWorkImport.action("Open Calendar", scoped = false))
    }
}
