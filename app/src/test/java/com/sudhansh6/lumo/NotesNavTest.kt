package com.sudhansh6.lumo

import java.time.LocalDate
import java.time.YearMonth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P0 Journal interaction pass: every tappable element in Journal/Notes does one predictable thing, Back returns
 * to where the user came from (one stack, no double pushes), and the journal has one hierarchy. Invented data only.
 */
class NotesNavTest {
    private val day = LocalDate.of(2026, 11, 17)
    private fun reduce(nav: NotesNav, control: NotesControl, outside: Boolean = false) = NotesControls.reduce(nav, control, outside)
    private fun page(id: String) = NotesView.Page(id)
    private fun nav(vararg views: NotesView) = NotesNav(views.toList())

    // --- One control, one outcome ---

    @Test fun savedChatOpensFromJournalAndBackReturnsToTheCollection() {
        val collection = reduce(NotesNav(), NotesControl.Crumb(NotesView.SavedChats)).nav
        val opened = reduce(collection, NotesControl.PageRow("p-test-saved")).nav
        assertEquals(page("p-test-saved"), opened.overlay)
        assertEquals(collection, reduce(opened, NotesControl.Back).nav)
        assertEquals(NotesNav(), reduce(collection, NotesControl.Back).nav)
    }

    @Test fun pageRowOpensExactlyThatPage() {
        val out = reduce(NotesNav(), NotesControl.PageRow("p-test-a"))
        assertEquals(listOf(page("p-test-a")), out.nav.stack)
        assertEquals(page("p-test-a"), out.nav.overlay)
        assertEquals(NotesEffect.None, out.effect)
    }

    @Test fun pageLinkInsideNotesPushesOnTopOfWhereTheUserIs() {
        val out = reduce(nav(page("p-test-a")), NotesControl.PageLink("p-test-b"))
        assertEquals(listOf(page("p-test-a"), page("p-test-b")), out.nav.stack)
        assertFalse(out.nav.outside)
    }

    @Test fun pageLinkFromOutsideStartsAFreshVisitAndBackLeavesNotes() {
        val out = reduce(nav(page("p-stale")), NotesControl.PageLink("p-test-b"), outside = true)
        assertEquals(listOf(page("p-test-b")), out.nav.stack)
        assertTrue(out.nav.outside)
        val back = reduce(out.nav, NotesControl.Back)
        assertEquals(NotesEffect.Leave, back.effect)
        assertTrue(back.nav.stack.isEmpty())
    }

    @Test fun aDoubleTapOrAnEchoedRequestPushesOnce() {
        val once = reduce(NotesNav(), NotesControl.PageLink("p-test-a")).nav
        val twice = reduce(once, NotesControl.PageLink("p-test-a")).nav
        assertEquals(listOf(page("p-test-a")), twice.stack)
        assertEquals(once, reduce(once, NotesControl.PageRow("p-test-a")).nav)
    }

    @Test fun crumbOpensTheViewItNamesAndBackReturnsToThePage() {
        val onPage = nav(page("p-test-child"))
        val up = reduce(onPage, NotesControl.Crumb(page("p-test-parent")))
        assertEquals(page("p-test-parent"), up.nav.top)
        assertEquals(onPage, reduce(up.nav, NotesControl.Back).nav)
    }

    @Test fun journalCrumbShowsTheJournalAndBackReturnsToThePage() {
        val onPage = nav(page("p-test-a"))
        val journal = reduce(onPage, NotesControl.Crumb(NotesView.Journal(null)))
        assertEquals(NotesView.Journal(null), journal.nav.top)
        assertNull("the journal tab shows, nothing over it", journal.nav.overlay)
        assertEquals(onPage, reduce(journal.nav, NotesControl.Back).nav)
    }

    @Test fun spaceTitleOpensTheSpacesOwnPage() {
        assertEquals(listOf(page("p-test-space")), reduce(NotesNav(), NotesControl.SpaceTitle("p-test-space")).nav.stack)
    }

    @Test fun backPopsOneLevelThenLeaves() {
        val deep = nav(page("p-test-space"), page("p-test-a"), page("p-test-b"))
        val one = reduce(deep, NotesControl.Back)
        assertEquals(nav(page("p-test-space"), page("p-test-a")), one.nav)
        val two = reduce(one.nav, NotesControl.Back)
        assertEquals(nav(page("p-test-space")), two.nav)
        val three = reduce(two.nav, NotesControl.Back)
        assertEquals(NotesNav(), three.nav)
        assertEquals(NotesEffect.None, three.effect)
        assertEquals(NotesEffect.Leave, reduce(three.nav, NotesControl.Back).effect)
    }

    @Test fun backOntoAPushedJournalReturnsToItsDay() {
        val stack = nav(page("p-test-a"), NotesView.Journal(day), page("p-test-b"))
        val out = reduce(stack, NotesControl.Back)
        assertEquals(NotesView.Journal(day), out.nav.top)
        assertEquals(NotesEffect.ScrollToDay(day), out.effect)
    }

    @Test fun monthScrollsTheJournalAndNeverOpensAMonthPage() {
        val out = reduce(NotesNav(), NotesControl.Month(YearMonth.of(2026, 10), LocalDate.of(2026, 10, 30)))
        assertEquals(NotesNav(), out.nav)
        assertEquals(NotesEffect.ScrollToDay(LocalDate.of(2026, 10, 30)), out.effect)
    }

    @Test fun thisMonthTogglesTheFilter() {
        assertEquals(NotesOutcome(NotesNav(), NotesEffect.ToggleThisMonth), reduce(NotesNav(), NotesControl.ThisMonth))
    }

    @Test fun todayScrollsToTodayWithoutNavigating() {
        val stack = nav(page("p-test-a"), NotesView.Journal(day))
        assertEquals(NotesOutcome(stack, NotesEffect.ScrollToToday), reduce(stack, NotesControl.Today))
    }

    @Test fun chevronExpandsInPlace() {
        val stack = NotesNav() // A Space tab's tree is visible without an overlay.
        assertEquals(NotesOutcome(stack, NotesEffect.ToggleRow("p-test-a")), reduce(stack, NotesControl.Chevron("p-test-a")))
    }

    @Test fun naming_asksForTheNameWithoutNavigating() {
        NameKind.entries.forEach { kind ->
            val out = reduce(nav(page("p-test-a")), NotesControl.Name(kind, "p-test-a"))
            assertEquals(kind.name, nav(page("p-test-a")), out.nav)
            assertEquals(kind.name, NotesEffect.AskName(kind, "p-test-a"), out.effect)
        }
    }

    @Test fun aNewSubpageOpens() {
        assertEquals(nav(page("p-test-a"), page("p-test-new")), reduce(nav(page("p-test-a")), NotesControl.Created(NameKind.SUBPAGE, "p-test-new")).nav)
    }

    @Test fun slashPageInsertsTheLinkAndStaysInTheText() {
        val out = reduce(NotesNav(), NotesControl.Created(NameKind.SLASH_PAGE, "p-test-new"))
        assertEquals(NotesNav(), out.nav)
        assertEquals(NotesEffect.InsertLink("p-test-new"), out.effect)
    }

    @Test fun aNewSpaceShowsItsTabAndRenameStaysPut() {
        val space = reduce(nav(page("p-test-a")), NotesControl.Created(NameKind.SPACE, "p-test-space"))
        assertEquals(NotesNav(), space.nav)
        assertEquals(NotesEffect.ShowSpace("p-test-space"), space.effect)
        assertEquals(NotesOutcome(nav(page("p-test-a"))), reduce(nav(page("p-test-a")), NotesControl.Created(NameKind.RENAME, "p-test-a")))
    }

    @Test fun moveOpensThePicker() {
        assertEquals(NotesEffect.PickMove("p-test-a"), reduce(nav(page("p-test-a")), NotesControl.Move("p-test-a")).effect)
    }

    @Test fun deleteDropsThePageFromHistoryWithNoRepeatLeft() {
        val stack = nav(page("p-test-a"), page("p-test-b"), page("p-test-a"), page("p-test-c"))
        val out = reduce(stack, NotesControl.Delete(setOf("p-test-b", "p-test-c")))
        assertEquals(nav(page("p-test-a")), out.nav)
    }

    @Test fun aDayFromOutsideScrollsTheJournalAndBackLeaves() {
        val out = reduce(nav(page("p-stale")), NotesControl.ShowDay(day), outside = true)
        assertEquals(NotesNav(), out.nav)
        assertEquals(NotesEffect.ScrollToDay(day), out.effect)
        assertEquals(NotesEffect.Leave, reduce(out.nav, NotesControl.Back).effect)
    }

    @Test fun aDayFromAPageIsPushedSoBackReturnsToThePage() {
        val out = reduce(nav(page("p-test-a")), NotesControl.ShowDay(day))
        assertEquals(nav(page("p-test-a"), NotesView.Journal(day)), out.nav)
        assertEquals(nav(page("p-test-a")), reduce(out.nav, NotesControl.Back).nav)
    }

    @Test fun aDayRequestCarriesItsDayAndScrollsOnlyThroughNotes() {
        NotesRoute.openDay(day)
        val request = NotesRoute.requests.value!!
        assertEquals(NotesRoute.JOURNAL, request.id)
        assertEquals(day, request.day)
        assertNull("no second scroll path: the journal scrolls once, from NotesScreen's dispatch", NotesRoute.days.value)
        NotesRoute.consume(request)
        assertNull(NotesRoute.requests.value)
    }

    @Test fun writePillLandsOnTodayWithNothingOverIt() {
        assertEquals(NotesOutcome(NotesNav(), NotesEffect.WriteToday), reduce(nav(page("p-test-a"), page("p-test-b")), NotesControl.Write))
    }

    @Test fun aWholeJourneyRetracesExactly() {
        var state = NotesNav()
        val path = listOf(
            NotesControl.SpaceTitle("p-test-space"), NotesControl.PageRow("p-test-a"), NotesControl.PageLink("p-test-b"),
            NotesControl.Crumb(NotesView.Journal(null)), NotesControl.PageLink("p-test-c")
        )
        val seen = mutableListOf(state)
        path.forEach { state = reduce(state, it).nav; seen += state }
        seen.asReversed().drop(1).forEach { expected -> state = reduce(state, NotesControl.Back).nav; assertEquals(expected, state) }
        assertEquals(NotesEffect.Leave, reduce(state, NotesControl.Back).effect)
    }

    // --- One hierarchy ---

    private fun notePage(id: String, title: String, parent: String?, order: Int, body: String = "") =
        NotePage(id = id, title = title, parent = parent, order = order, space = "p-test-root", body = body, updatedAt = 0, source = null, privacy = "local")

    private val journalPages = listOf(
        notePage("p-test-root", "Daily Journal", null, 0),
        notePage("p-test-oct", "October 2026", "p-test-root", 1, body = "[Trip](lumo-page:p-test-trip)\n\n_3 blocks of this month weren't downloaded from Notion yet._"),
        notePage("p-test-nov", "November 2026", "p-test-root", 0, body = "[Test] loose Notion text"),
        notePage("p-test-dec", "December 2026", "p-test-root", 2),
        notePage("p-test-trip", "Trip", "p-test-oct", 0),
        notePage("p-test-plan", "Plan", "p-test-nov", 0),
        notePage("p-test-day1", "Day one", "p-test-plan", 0),
        notePage("p-test-loose", "Reading list", "p-test-root", 3)
    )
    private val tree = NotePageTree(journalPages, "p-test-root")
    private val root = journalPages[0]

    @Test fun journalPagesListEveryPageOnceWithoutRootOrMonthLevels() {
        val items = NotesHierarchy.journalList(tree, root, expanded = setOf("p-test-plan")) { it.toString() }
        val rows = items.filterIsInstance<JournalListItem.Row>().map { it.row.page.id }
        assertEquals(listOf("p-test-loose", "p-test-plan", "p-test-day1", "p-test-trip"), rows)
        assertTrue("no root or month row", rows.none { it in setOf("p-test-root", "p-test-oct", "p-test-nov", "p-test-dec") })
        assertEquals(items.size, items.map { it.key }.distinct().size)
        // Months are labels, newest first; an empty month has none.
        assertEquals(listOf(null, YearMonth.of(2026, 11), YearMonth.of(2026, 10)), items.filterIsInstance<JournalListItem.Section>().map { it.month })
        // November's loose Notion text gets a notes row; October's links-and-notice body doesn't.
        assertEquals(listOf("p-test-nov"), items.filterIsInstance<JournalListItem.Notes>().map { it.page.id })
        assertEquals(1, items.filterIsInstance<JournalListItem.Row>().first { it.row.page.id == "p-test-day1" }.row.depth)
    }

    @Test fun theJournalRootListsItsPagesThroughTheHiddenMonths() {
        val children = NotesHierarchy.visibleChildren(tree, root, journal = true).map { it.id }
        assertEquals(setOf("p-test-plan", "p-test-trip", "p-test-loose"), children.toSet())
        assertEquals(children.size, children.distinct().size)
    }

    @Test fun aChildShownInTheBodyIsNotListedAgain() {
        val parent = notePage("p-test-p", "Parent", "p-test-root", 9, body = "See [Kid](lumo-page:p-test-k1) inline.")
        val pages = journalPages + parent + notePage("p-test-k1", "Kid", "p-test-p", 0) + notePage("p-test-k2", "Other", "p-test-p", 1)
        val t = NotePageTree(pages, "p-test-root")
        assertEquals(listOf("p-test-k2"), NotesHierarchy.visibleChildren(t, parent, journal = true).map { it.id })
    }

    @Test fun journalCrumbsSkipRootAndMonths() {
        val crumbs = NotesHierarchy.crumbs(tree, "p-test-day1", journal = true) { it.title }
        assertEquals(listOf(NotesCrumb("Journal", NotesView.Journal(null)), NotesCrumb("Plan", page("p-test-plan"))), crumbs)
        val spaceCrumbs = NotesHierarchy.crumbs(tree, "p-test-day1", journal = false) { it.title }
        assertEquals(listOf("Daily Journal", "November 2026", "Plan"), spaceCrumbs.map { it.label })
    }

    @Test fun journalMovesOfferPagesNotMonths() {
        val targets = NotesHierarchy.moveTargets(tree, "p-test-day1", journal = true).map { it.page.id }
        assertTrue(targets.none { it in setOf("p-test-oct", "p-test-nov", "p-test-dec") })
        assertTrue("p-test-root" in targets && "p-test-trip" in targets)
        // "Journal" files the page under its own month.
        assertEquals("p-test-nov", NotesHierarchy.moveParent(tree, "p-test-day1", "p-test-root", journal = true))
        assertEquals("p-test-trip", NotesHierarchy.moveParent(tree, "p-test-day1", "p-test-trip", journal = true))
    }

    // --- Wiring: each composable's tap goes through its control (no Compose test harness in this module) ---
}
