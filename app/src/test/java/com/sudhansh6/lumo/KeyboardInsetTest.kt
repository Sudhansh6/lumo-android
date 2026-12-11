package com.sudhansh6.lumo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import java.io.File

import org.junit.Test

/**
 * The keyboard inset has one source and one consumer per surface. The shell is edge to edge with
 * adjustResize and no FLAG_FULLSCREEN, so `WindowInsets.ime` is right on every API level. A second
 * source (imePadding, safeDrawing/safeContent, a manual bring-into-view that makes the system pan) or
 * FLAG_FULLSCREEN (API 29 then ignores adjustResize and stops dispatching IME insets) brings back the
 * double lift and the first-keystroke jump (Search, 19 Nov).
 */
class KeyboardInsetTest {
    private val sources = File("src/main/java/com/sudhansh6/lumo").listFiles { f -> f.extension == "kt" }!!.toList()

    private fun hits(pattern: Regex, files: List<File> = sources) = files.flatMap { file ->
        file.readLines().mapIndexedNotNull { i, line ->
            val code = line.trim().takeUnless { it.startsWith("*") || it.startsWith("/*") }?.substringBefore("//") ?: ""
            if (pattern.containsMatchIn(code)) "${file.name}:${i + 1}: ${line.trim()}" else null
        }
    }

    @Test fun onlyTheDockedInputAndTheEditorSheetsReadTheImeInset() {
        assertTrue("source dir not found", sources.isNotEmpty())
        val consumers = setOf("DockedInput.kt", "NotesScreen.kt", "NotePageEditor.kt", "NotePageViews.kt")
        assertEquals(emptyList<String>(), hits(Regex("""WindowInsets\.ime\b"""), sources.filter { it.name !in consumers }))
    }

    @Test fun noSecondKeyboardInsetSource() {
        val banned = Regex("""\bimePadding\(|WindowInsets\.safe(Drawing|Content)(?!\.only\(WindowInsetsSides\.Top\))|bringIntoViewRequester\(|getWindowVisibleDisplayFrame""")
        assertEquals(emptyList<String>(), hits(banned))
    }

    @Test fun theShellIsNotFullscreenByWindowFlag() {
        val styles = File("src/main/res/values/styles.xml").readText()
        assertFalse("windowFullscreen breaks adjustResize/IME insets on API 29", Regex("""<item name="android:windowFullscreen">\s*true""").containsMatchIn(styles))
        // WindowManager.LayoutParams.FLAG_FULLSCREEN breaks IME resize. Reading the decor's
        // SYSTEM_UI_FLAG_FULLSCREEN on API 29 checks immersive state, not the window flag.
        val windowFlag = Regex("""\bFLAG_FULLSCREEN\b""")
        assertTrue(windowFlag.containsMatchIn("window.addFlags(LayoutParams.FLAG_FULLSCREEN)"))
        assertFalse(windowFlag.containsMatchIn("View.SYSTEM_UI_FLAG_FULLSCREEN"))
        assertEquals(emptyList<String>(), hits(windowFlag))
    }
}
