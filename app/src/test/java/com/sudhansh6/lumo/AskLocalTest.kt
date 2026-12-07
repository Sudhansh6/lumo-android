package com.sudhansh6.lumo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AskLocalTest {




    @Test
    fun searchKeywordsDropQuestionWords() {
        assertEquals("calendar today", AskLocal.keywords("What's left on my calendar today?"))
        assertFalse(AskLocal.keywords("Where is my passport note").contains("where"))
    }
}
