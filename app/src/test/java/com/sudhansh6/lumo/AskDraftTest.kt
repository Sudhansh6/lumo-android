package com.sudhansh6.lumo

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AskDraftTest {
    @Test fun privateDraftsStayPrivateUntilCleared() {
        val draft = AskDraft().edited("call +1 555 0100").edited("call them")
        assertTrue(draft.privatePhone)
        assertFalse(draft.savable().privatePhone)
        assertFalse(draft.edited("").privatePhone)
    }
}
