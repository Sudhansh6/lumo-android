package com.sudhansh6.lumo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** P0 "editing a focus resets to Home": the one app-wide stack (ShellNav). Pure; no device. */
class ShellNavTest {
    private fun ShellNav.go(vararg intents: ShellIntent) = intents.fold(this) { nav, intent -> nav.reduce(intent) }
    private fun open(entry: ShellEntry) = ShellIntent.Open(entry)
    private fun closed(entry: ShellEntry) = ShellIntent.Closed { it == entry }
    private val focusA = ShellEntry.Apps

    @Test
    fun aFocusIsHomeScopedNotAScreen() {
        // No Focus entry on the stack: entering a Focus scopes Home (FocusRuntime.active); its ⋯ is the only Focus overlay.
        assertFalse(ShellEntry::class.sealedSubclasses.any { it.simpleName == "Focus" })
        val options = ShellNav().go(open(ShellEntry.FocusOptions("a")))
        assertNull(options.route)
        assertEquals(ShellNav(), options.go(closed(ShellEntry.FocusOptions("a"))))
        // Its edits are the one docked editor's data, with no navigation effect of their own.
        val focus = Focus("a", "[Test] Pottery workshop", 1)
        val profile = FocusProfiles.local(focus.title, FocusSources.terms(focus.title))
        val updated = requireNotNull(FocusDetailEdit(FocusField.INCLUDES, profile.editText(), "Kiln shelves").applyTo(profile))
        assertEquals(listOf("Kiln shelves"), updated.entities)
    }

    @Test
    fun dataNeverNavigates() {
        // There is no data intent. Pruning is reserved for explicit invalidation such as locking.
        val nav = ShellNav().go(open(ShellEntry.Settings), open(focusA), open(ShellEntry.Notes))
        assertSame(nav, nav.reduce(ShellIntent.Prune { false }))
        val intents = ShellIntent::class.sealedSubclasses.map { it.simpleName }.toSet()
        assertEquals(setOf("Open", "Back", "Home", "Swiped", "Closed", "Prune", "NoteFromSearch"), intents)
    }

    @Test
    fun backPopsToExactlyWhereTheUserWas() {
        // Settings → (a Review asks) Ask: Ask covers Settings; Back shows Settings again, over Home.
        val settings = ShellNav().go(open(ShellEntry.Settings))
        val ask = settings.go(open(ShellEntry.Page(ShellPage.ASK)))
        assertEquals(ShellPage.ASK, ask.page)
        assertNull(ask.route)
        val back = ask.go(ShellIntent.Back)
        assertEquals(settings, back)
        assertEquals(ShellPage.HOME, back.page)
        assertEquals(ShellEntry.Settings, back.route)
        // Apps → a page link → Notes over Apps; Back (Notes' Leave) → Apps.
        val notes = ShellNav().go(open(focusA), open(ShellEntry.Notes))
        assertTrue(notes.notesOpen)
        assertEquals(focusA, notes.route)
        assertEquals(ShellNav().go(open(focusA)), notes.go(closed(ShellEntry.Notes)))
        // A route → another route → Back → the first.
        assertEquals(ShellNav().go(open(focusA)), ShellNav().go(open(focusA), open(ShellEntry.Activity), ShellIntent.Back))
    }

    @Test
    fun aSurfaceOpenedUnderTheShadeCoversItAndBackReopensIt() {
        val nc = ShellNav().go(open(ShellEntry.Shade(ShadeSurface.NOTIFICATIONS)))
        val settings = nc.go(open(ShellEntry.Settings)) // Lumo Control's Settings tile, or a notification's route
        assertNull("the shade yields", settings.shade)
        assertEquals(ShellEntry.Settings, settings.route)
        // The shade closing because Settings covered it is not the user closing it.
        assertEquals(settings, settings.go(ShellIntent.Closed { it is ShellEntry.Shade }))
        assertEquals(ShadeSurface.NOTIFICATIONS, settings.go(ShellIntent.Back).shade)
        // Lumo Control ↔ Notification Center is one shade, not two entries.
        assertEquals(listOf<ShellEntry>(ShellEntry.Shade(ShadeSurface.CONTROLS)), nc.go(open(ShellEntry.Shade(ShadeSurface.CONTROLS))).stack)
    }

    @Test
    fun onlyTheHomeKeyClearsTheStack() {
        val deep = ShellNav().go(open(ShellEntry.Settings), open(ShellEntry.Page(ShellPage.ASK)), open(focusA), open(ShellEntry.Notes), open(ShellEntry.Editor))
        assertEquals(ShellNav(), deep.go(ShellIntent.Home))
        assertFalse(ShellNav().canGoBack)
        assertEquals(ShellNav(), ShellNav().go(ShellIntent.Back)) // Back at Home does nothing
    }

    @Test
    fun swipesMoveThePagerLayer() {
        val search = ShellNav().go(ShellIntent.Swiped(ShellPage.SEARCH))
        assertEquals(ShellPage.SEARCH, search.page)
        assertTrue(search.canGoBack)
        assertEquals(ShellNav(), search.go(ShellIntent.Back))
        // A swipe can't happen under an open surface; if a settle reports one, nothing moves.
        val settings = ShellNav().go(open(ShellEntry.Settings))
        assertSame(settings, settings.reduce(ShellIntent.Swiped(ShellPage.ASK)))
        // On a covering page (Ask over Settings) a swipe home keeps what waits under it.
        val swiped = settings.go(open(ShellEntry.Page(ShellPage.ASK)), ShellIntent.Swiped(ShellPage.HOME))
        assertEquals(ShellPage.HOME, swiped.page)
        assertEquals(settings, swiped.go(ShellIntent.Back))
    }

    @Test
    fun newNoteFromSearchLeavesHomeUnderNotes() {
        val nav = ShellNav().go(ShellIntent.Swiped(ShellPage.SEARCH), ShellIntent.NoteFromSearch)
        assertTrue(nav.notesOpen)
        assertEquals(ShellPage.HOME, nav.page)
        assertEquals(ShellNav(), nav.go(closed(ShellEntry.Notes)))
    }

    @Test
    fun goneThingsLeaveWithoutMovingAnythingElse() {
        val nav = ShellNav().go(open(ShellEntry.Settings), open(ShellEntry.Page(ShellPage.ASK)), open(focusA))
        val pruned = nav.reduce(ShellIntent.Prune { it == focusA })
        assertEquals(ShellNav().go(open(ShellEntry.Settings), open(ShellEntry.Page(ShellPage.ASK))), pruned)
        // A pruned group start passes its cover on, so what waited under it stays hidden.
        val covered = ShellNav().go(open(ShellEntry.Shade(ShadeSurface.NOTIFICATIONS)), open(focusA), open(ShellEntry.Activity))
        val left = covered.reduce(ShellIntent.Prune { it == focusA })
        assertEquals(ShellEntry.Activity, left.route)
        assertNull(left.shade)
        assertEquals(ShadeSurface.NOTIFICATIONS, left.go(ShellIntent.Back).shade)
    }

    @Test
    fun aRequestEchoedTwiceIsOnePush() {
        assertEquals(1, ShellNav().go(open(focusA), open(focusA)).stack.size)
        assertEquals(2, ShellNav().go(open(focusA), open(ShellEntry.Notes), open(ShellEntry.Notes)).stack.size)
    }



}
