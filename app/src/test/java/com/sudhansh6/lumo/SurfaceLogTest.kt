package com.sudhansh6.lumo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** SURFACE_SHOWN's mapping: the top settled layer wins; nothing is reported mid-motion. */
class SurfaceLogTest {
    private fun shell(
        page: ShellPage? = ShellPage.HOME,
        notes: SheetValue? = SheetValue.CLOSED,
        shade: SheetValue? = SheetValue.CLOSED,
        surface: ShadeSurface = ShadeSurface.NOTIFICATIONS,
        settings: Boolean = false,
        other: Boolean = false
    ) = SurfaceLog.shell(page, notes, shade, surface, settings, other)

    @Test fun pagesMapOneToOne() {
        assertEquals(Surface.HOME, shell())
        assertEquals(Surface.ASK, shell(page = ShellPage.ASK))
        assertEquals(Surface.SEARCH, shell(page = ShellPage.SEARCH))
    }

    @Test fun theTopSettledLayerWins() {
        assertEquals(Surface.INBOX, shell(page = ShellPage.ASK, shade = SheetValue.OPEN))
        assertEquals(Surface.CONTROL, shell(shade = SheetValue.OPEN, surface = ShadeSurface.CONTROLS))
        assertEquals(Surface.INBOX, shell(notes = SheetValue.OPEN, shade = SheetValue.OPEN))
        assertEquals(Surface.NOTES, shell(notes = SheetValue.OPEN, settings = true))
        assertEquals(Surface.SETTINGS, shell(settings = true))
    }

    @Test fun nothingWhileMovingOrOnAScreenOutsideTheEnum() {
        assertNull(shell(page = null))
        assertNull(shell(shade = null))
        assertNull(shell(notes = null))
        assertNull(shell(other = true))
    }
}
