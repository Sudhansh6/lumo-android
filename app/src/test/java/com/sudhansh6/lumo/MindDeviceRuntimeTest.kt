package com.sudhansh6.lumo

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MindDeviceRuntimeTest {
    @Test fun healthCheckPhrasesStayOutsideLocalChatRouting() {
        assertFalse(MindClient.canHandle(" Check   Mind runtime? "))
        assertFalse(MindClient.canHandle("Check local Mind runtime"))
        assertFalse(MindClient.canHandle("I don't want to check Mind runtime"))
        assertTrue(MindClient.canHandle("refresh the example website source"))
    }
}
