package com.sudhansh6.lumo

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class LumoCursorPolicyTest {
    @Test
    fun rawCursorBrushIsConfinedToSharedTextFieldComponent() {
        val sourceRoot = listOf(File("src"), File("app/src")).firstOrNull { File(it, "main/java").isDirectory }
            ?: error("Could not locate app source roots")
        val allowed = File(sourceRoot, "main/java/com/sudhansh6/lumo/LumoTextFields.kt").canonicalFile
        val roots = listOf(File(sourceRoot, "main/java"), File(sourceRoot, "debug/java")).filter(File::isDirectory)
        val violations = roots.flatMap { root ->
            root.walkTopDown().filter { it.isFile && it.extension == "kt" && it.canonicalFile != allowed }.flatMap { file ->
                file.readLines().mapIndexedNotNull { index, line ->
                    if (Regex("\\bcursorBrush\\s*=").containsMatchIn(line)) "${file.relativeTo(sourceRoot)}:${index + 1}" else null
                }
            }.toList()
        }
        assertTrue("raw cursorBrush outside LumoTextFields: ${violations.joinToString()}", violations.isEmpty())
    }
}
