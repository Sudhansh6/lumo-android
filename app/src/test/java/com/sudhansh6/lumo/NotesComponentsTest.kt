package com.sudhansh6.lumo

import androidx.compose.ui.graphics.vector.VectorGroup
import androidx.compose.ui.graphics.vector.VectorPath
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Notes draws with the shared stroke icon set (LumoIcons + N's NoteIcons), never filled Material icons. */
class NotesComponentsTest {
    private val notesFiles = listOf("NotesScreen.kt", "NotePageViews.kt", "NoteBlocksUi.kt", "JournalDays.kt", "WritePill.kt", "JournalEditor.kt")


    @Test fun noteIconsMatchTheSharedGrid() {
        val names = NoteIcons.all.map { it.first }
        assertEquals(names.size, names.toSet().size)
        NoteIcons.all.forEach { (name, icon) ->
            assertEquals(name, LumoIcons.GridSizeDp.toFloat(), icon.viewportWidth)
            assertEquals(name, LumoIcons.GridSizeDp.toFloat(), icon.viewportHeight)
            val paths = paths(icon.root)
            assertTrue("$name draws something", paths.isNotEmpty())
            paths.forEach { assertEquals(name, LumoIcons.StrokeWidthDp, it.strokeLineWidth) }
        }
    }


    private fun paths(group: VectorGroup): List<VectorPath> = group.flatMap { node ->
        when (node) { is VectorPath -> listOf(node); is VectorGroup -> paths(node); else -> emptyList() }
    }
}
