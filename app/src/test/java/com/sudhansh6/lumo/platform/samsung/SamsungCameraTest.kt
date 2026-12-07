package com.sudhansh6.lumo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SamsungCameraTest {
    /** Debloating must never cost camera quality or features: no camera dependency is ever disabled. */
    @Test fun debloatNeverDisablesACameraDependency() {
        val log = File("../docs/debloat/DEBLOAT.md")
        assertTrue("docs/debloat/DEBLOAT.md not found", log.exists())
        val disabled = Regex("""\bdisabled ([a-z0-9_.]+)""").findAll(log.readText()).map { it.groupValues[1] }.toSet()
        assertEquals(emptySet<String>(), disabled intersect SamsungCamera.PROTECTED.toSet())
    }
}
