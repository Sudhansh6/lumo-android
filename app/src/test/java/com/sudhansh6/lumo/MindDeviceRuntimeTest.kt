package com.sudhansh6.lumo

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MindDeviceRuntimeTest {
    @Test fun onlyExplicitHealthChecksInvokeLocalRuntime() {
        assertTrue(MindDeviceRuntime.accepts(" Check   Mind runtime? "))
        assertTrue(MindDeviceRuntime.accepts("Check local Mind runtime"))
        assertFalse(MindDeviceRuntime.accepts("I don't want to check Mind runtime"))
        assertFalse(MindDeviceRuntime.accepts("Check Mind runtime and send messages"))
        assertFalse(MindDeviceRuntime.accepts("Show mind activity"))
    }
}
