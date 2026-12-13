package com.sudhansh6.lumo

import java.time.LocalDate
import java.time.YearMonth

/*
 * Notes navigation (U28 P0 "every control does one thing"): one back stack over the tab layer (Journal | Spaces),
 * and one hierarchy. The Journal is the day feed with its month picker; its pages live under it (Journal → Pages,
 * grouped by month) and nowhere else. Month pages stay in storage (the Notion import, Notion sync) but are never
 * a level the user walks through. Pure: NotesScreen renders [NotesNav] and sends every tap through [NotesControls].
 */

/** A view pushed over the tabs. */
internal sealed interface NotesView {
    data class Page(val id: String) : NotesView
    /** Journal → Pages: the journal's pages, grouped by month. */
    data object JournalPages : NotesView
    data object SavedChats : NotesView
    /** The journal feed itself, reached from a page (the "Journal" crumb): Back returns to that page. [day] null = where it was. */
    data class Journal(val day: LocalDate?) : NotesView
}

/**
 * The back stack. Empty = the tabs. [outside]: the bottom entry came from outside Notes (Search, Ask, a card),
 * so Back from it leaves Notes instead of landing on a journal the user never opened.
 */
internal data class NotesNav(val stack: List<NotesView> = emptyList(), val outside: Boolean = false) {
    val top: NotesView? get() = stack.lastOrNull()

    /** What covers the tabs: a page or the journal pages; null when the tabs (or a pushed journal) show. */
    val overlay: NotesView? get() = top?.takeIf { it !is NotesView.Journal }

    /** Never the same view twice in a row (a double tap, a request echoed twice): one tap, one push. */
    fun push(view: NotesView): NotesNav = if (top == view) this else copy(stack = stack + view)

    /** Deleted pages leave the stack; what was under them shows, with no repeat left behind. */
    fun without(ids: Set<String>): NotesNav {
        val kept = stack.filterNot { it is NotesView.Page && it.id in ids }
            .fold(emptyList<NotesView>()) { acc, view -> if (acc.lastOrNull() == view) acc else acc + view }
        return NotesNav(kept, outside && kept.isNotEmpty() && kept.first() == stack.firstOrNull())
    }
}

/** Every tappable thing in Journal and Notes. Each maps to exactly one outcome in [NotesControls.reduce]. */
internal sealed interface NotesControl {
    /** A page row (Space tree, Journal → Pages, a page's child pages, a month's "notes" row). */
    data class PageRow(val id: String) : NotesControl
    /**
     * A page link in a journal day or page body: an inline chip or a whole-line preview card (both publish
     * "page.open"; ShellScaffold → NotesRoute), or a page hit from Search/Ask/a card ([NotesControls.reduce] fromOutside).
     */
    data class PageLink(val id: String) : NotesControl
    /** A breadcrumb: the view it names. */
    data class Crumb(val view: NotesView) : NotesControl
    /** A Space's title on its tab: the Space's own page. */
    data class SpaceTitle(val id: String) : NotesControl
    /** System Back, the back chevron, or the edge-swipe back gesture. */
    data object Back : NotesControl
    /** A month in the month picker: the journal scrolls to that month's latest day. */
    data class Month(val month: YearMonth, val latest: LocalDate) : NotesControl
    /** "This month" in the month picker: a filter toggle. */
    data object ThisMonth : NotesControl
    /** The "Today ↑" chip. */
    data object Today : NotesControl
    /** A page row's chevron: expands or collapses it in place. */
    data class Chevron(val id: String) : NotesControl
    /** "+" beside the tabs, "New subpage"/"New page" (overflow or list), "Rename" (overflow), "/" → Page. */
    data class Name(val kind: NameKind, val target: String?) : NotesControl
    /** The name field's Done: the created page opens (a "/" → Page link stays in the text instead). */
    data class Created(val kind: NameKind, val id: String) : NotesControl
    /** Overflow "Move": the picker; overflow "Delete": the page goes (undo bar), Back history drops it. */
    data class Move(val id: String) : NotesControl
    data class Delete(val ids: Set<String>) : NotesControl
    /** A day request (Search's journal hit). */
    data class ShowDay(val day: LocalDate) : NotesControl
    /** The Write pill opened Notes to write. */
    data object Write : NotesControl
}

internal enum class NameKind { SPACE, SUBPAGE, RENAME, SLASH_PAGE }

/** What a control asks the screen to do besides changing the stack. */
internal sealed interface NotesEffect {
    data object None : NotesEffect
    /** Back with nothing to go back to: Notes closes. */
    data object Leave : NotesEffect
    data class ScrollToDay(val day: LocalDate) : NotesEffect
    data object ScrollToToday : NotesEffect
    data object ToggleThisMonth : NotesEffect
    data class ToggleRow(val id: String) : NotesEffect
    data class AskName(val kind: NameKind, val target: String?) : NotesEffect
    data class PickMove(val id: String) : NotesEffect
    /** "/" → Page made a page: its link goes into the text that asked; nothing navigates. */
    data class InsertLink(val id: String) : NotesEffect
    /** The new Space's tab. */
    data class ShowSpace(val id: String) : NotesEffect
    /** Today, ready to write (Write pill). */
    data object WriteToday : NotesEffect
}

internal data class NotesOutcome(val nav: NotesNav, val effect: NotesEffect = NotesEffect.None)

internal object NotesControls {
    /**
     * The one action of [control] from [nav]. [fromOutside]: a page or day request that arrived while Notes
     * wasn't showing (Search, Ask, a card, a notification).
     */
    fun reduce(nav: NotesNav, control: NotesControl, fromOutside: Boolean = false): NotesOutcome = when (control) {
        is NotesControl.PageRow -> open(nav, NotesView.Page(control.id), fromOutside)
        is NotesControl.PageLink -> open(nav, NotesView.Page(control.id), fromOutside)
        is NotesControl.SpaceTitle -> open(nav, NotesView.Page(control.id), fromOutside)
        is NotesControl.Crumb -> NotesOutcome(nav.push(control.view), (control.view as? NotesView.Journal)?.day?.let(NotesEffect::ScrollToDay) ?: NotesEffect.None)
        NotesControl.Back -> back(nav)
        is NotesControl.Month -> NotesOutcome(nav, NotesEffect.ScrollToDay(control.latest))
        NotesControl.ThisMonth -> NotesOutcome(nav, NotesEffect.ToggleThisMonth)
        NotesControl.Today -> NotesOutcome(nav, NotesEffect.ScrollToToday)
        is NotesControl.Chevron -> NotesOutcome(nav, NotesEffect.ToggleRow(control.id))
        is NotesControl.Name -> NotesOutcome(nav, NotesEffect.AskName(control.kind, control.target))
        is NotesControl.Created -> when (control.kind) {
            NameKind.SPACE -> NotesOutcome(NotesNav(), NotesEffect.ShowSpace(control.id))
            NameKind.SUBPAGE -> NotesOutcome(nav.push(NotesView.Page(control.id)))
            NameKind.SLASH_PAGE -> NotesOutcome(nav, NotesEffect.InsertLink(control.id))
            NameKind.RENAME -> NotesOutcome(nav)
        }
        is NotesControl.Move -> NotesOutcome(nav, NotesEffect.PickMove(control.id))
        is NotesControl.Delete -> NotesOutcome(nav.without(control.ids))
        is NotesControl.ShowDay -> when {
            // From outside, or from the tabs: the journal scrolls to the day; nothing to go back to inside Notes.
            fromOutside || nav.stack.isEmpty() -> NotesOutcome(NotesNav(), NotesEffect.ScrollToDay(control.day))
            else -> NotesOutcome(nav.push(NotesView.Journal(control.day)), NotesEffect.ScrollToDay(control.day))
        }
        NotesControl.Write -> NotesOutcome(NotesNav(), NotesEffect.WriteToday)
    }

    private fun open(nav: NotesNav, view: NotesView, fromOutside: Boolean): NotesOutcome =
        NotesOutcome(if (fromOutside) NotesNav(listOf(view), outside = true) else nav.push(view))

    private fun back(nav: NotesNav): NotesOutcome {
        if (nav.stack.isEmpty() || (nav.outside && nav.stack.size == 1)) return NotesOutcome(NotesNav(), NotesEffect.Leave)
        val popped = nav.copy(stack = nav.stack.dropLast(1))
        // Back onto a pushed journal returns to the day it showed.
        val day = (popped.top as? NotesView.Journal)?.day
        return NotesOutcome(popped, day?.let(NotesEffect::ScrollToDay) ?: NotesEffect.None)
    }
}

/** One crumb: its label and the view it opens. */
internal data class NotesCrumb(val label: String, val view: NotesView)

/** A row of Journal → Pages. */
internal sealed interface JournalListItem {
    val key: String
    /** A month's heading (a label, not a level: nothing to open). */
    data class Section(val month: YearMonth?, val label: String, val container: String) : JournalListItem { override val key = "section:$container" }
    data class Row(val row: PageRow) : JournalListItem { override val key = row.page.id }
    /** A month (or the journal root) page that holds writing of its own (Notion's loose text): opens that page. */
    data class Notes(val page: NotePage, val label: String) : JournalListItem { override val key = "notes:${page.id}" }
}

/** The one hierarchy over a journal Space's tree: root → month pages → pages, with root and months hidden. */
internal object NotesHierarchy {
    /** Month pages: direct children of the root whose title names a month. */
    fun monthIds(tree: NotePageTree): Set<String> =
        tree.children(tree.rootId).filter { JournalPages.monthOf(it.title) != null }.mapTo(linkedSetOf()) { it.id }

    /** Writing of the page's own: not blank once links to its own child pages and import notices are gone. */
    fun hasOwnContent(page: NotePage, childIds: Set<String>): Boolean = page.body.lineSequence().any { raw ->
        val line = raw.trim()
        line.isNotEmpty() && line != "---" && !importNotice.matches(line) &&
            !(pageLink.matchEntire(line)?.let { it.groupValues[2] in childIds } ?: false)
    }

    /** Journal → Pages: pages filed straight under the journal first, then each month's pages, newest month first. */
    fun journalList(tree: NotePageTree, root: NotePage, expanded: Set<String>, monthLabel: (YearMonth) -> String = JournalPages::monthTitle): List<JournalListItem> {
        val out = mutableListOf<JournalListItem>()
        val months = monthIds(tree)
        val rootChildren = tree.children(root.id)
        val loose = rootChildren.filter { it.id !in months }
        if (hasOwnContent(root, rootChildren.mapTo(hashSetOf()) { it.id })) out += JournalListItem.Notes(root, "Journal notes")
        if (loose.isNotEmpty()) {
            if (months.isNotEmpty()) out += JournalListItem.Section(null, "Pages", root.id)
            loose.forEach { page -> out += rows(tree, page, expanded) }
        }
        rootChildren.filter { it.id in months }
            .sortedByDescending { JournalPages.monthOf(it.title) }
            .forEach { month ->
                val ym = JournalPages.monthOf(month.title)!!
                val children = tree.children(month.id)
                val notes = hasOwnContent(month, children.mapTo(hashSetOf()) { it.id })
                if (children.isEmpty() && !notes) return@forEach
                out += JournalListItem.Section(ym, monthLabel(ym), month.id)
                if (notes) out += JournalListItem.Notes(month, "${monthLabel(ym)} notes")
                children.forEach { page -> out += rows(tree, page, expanded) }
            }
        return out
    }

    private fun rows(tree: NotePageTree, page: NotePage, expanded: Set<String>): List<JournalListItem> {
        val count = tree.childCount(page.id)
        val open = count > 0 && page.id in expanded
        val self = JournalListItem.Row(PageRow(page, 0, count, open))
        return listOf(self) + if (open) tree.rows(expanded, page.id).map { JournalListItem.Row(it.copy(depth = it.depth + 1)) } else emptyList()
    }

    /**
     * A page's child pages as its route lists them: the journal root lists its pages through the hidden months;
     * children already shown in the body as a link or preview aren't listed again.
     */
    fun visibleChildren(tree: NotePageTree, page: NotePage, journal: Boolean, linked: Set<String> = linkedIds(page.body)): List<NotePage> {
        val children = if (journal && page.id == tree.rootId) {
            val months = monthIds(tree)
            tree.children(page.id).flatMap { if (it.id in months) tree.children(it.id) else listOf(it) }
        } else tree.children(page.id)
        return children.filter { it.id !in linked }
    }

    /** Crumbs above [id]: a journal page's start with "Journal" (the feed) and skip the root and month pages. */
    fun crumbs(tree: NotePageTree, id: String, journal: Boolean, title: (NotePage) -> String): List<NotesCrumb> {
        val path = tree.ancestors(id)
        if (!journal) return path.map { NotesCrumb(title(it), NotesView.Page(it.id)) }
        val months = monthIds(tree)
        return listOf(NotesCrumb("Journal", NotesView.Journal(null))) +
            path.filter { it.id != tree.rootId && it.id !in months }.map { NotesCrumb(title(it), NotesView.Page(it.id)) }
    }

    /**
     * "Move to…" in the journal: its pages plus "Journal" (the root row, which files the page under its month);
     * month pages aren't targets of their own.
     */
    fun moveTargets(tree: NotePageTree, id: String, journal: Boolean): List<PageRow> {
        val all = tree.moveTargets(id)
        if (!journal) return all
        val months = monthIds(tree)
        return all.filter { it.page.id !in months }.map { row ->
            val monthsAbove = tree.ancestors(row.page.id).count { it.id in months }
            row.copy(depth = (row.depth - monthsAbove).coerceAtLeast(0))
        }
    }

    /** Where a journal move to [target] lands: the root means "the journal", which files under the page's month. */
    fun moveParent(tree: NotePageTree, id: String, target: String, journal: Boolean): String {
        if (!journal || target != tree.rootId) return target
        val months = monthIds(tree)
        return tree.ancestors(id).lastOrNull { it.id in months }?.id ?: target
    }

    /** Pages a body links (inline chips and whole-line previews alike). */
    fun linkedIds(body: String): Set<String> = pageLink.findAll(body).mapTo(hashSetOf()) { it.groupValues[2] }

    private val pageLink = Regex("""\[([^\]]*)]\((?:lumo-page:|lumo://page/)(p-[0-9a-z-]{1,64})\)""")
    /** The Notion import's notes about blocks it couldn't fetch: not writing of the page's own. */
    private val importNotice = Regex("""^_(\d+ blocks of this month|Part of this page) (weren't|wasn't) downloaded from Notion yet\._$""")
}
