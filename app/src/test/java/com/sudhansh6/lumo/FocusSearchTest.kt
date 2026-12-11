package com.sudhansh6.lumo

import org.junit.Assert.assertEquals
import org.junit.Test

class FocusSearchTest {
    @Test fun anEmptyFocusAllowsNoIndexRows() {
        assertEquals(emptySet<String>(), FocusSearch.indexIds(emptyList()))
    }

    @Test fun includesTheCanonicalIndexIdWithoutAddingUnrelatedRows() {
        val hit = SearchHit(id = "notes:hotel", title = "Hotel confirmation", body = "", source = "notes")
        val item = FocusItem(
            id = "focus:hotel", kind = FocusKind.STAY, title = hit.title,
            citation = FocusCitation(AskEvidenceItem("notes", hit.title, "", hit), AskEvidenceScope.notes, keptOnly = false)
        )
        assertEquals(setOf("focus:hotel", "notes:hotel"), FocusSearch.indexIds(listOf(item)))
    }
}
