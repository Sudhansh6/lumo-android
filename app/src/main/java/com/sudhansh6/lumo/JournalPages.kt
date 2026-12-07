package com.sudhansh6.lumo

import android.content.Context
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
import java.util.Locale

/**
 * One Journal (U28): a Space titled "Journal" or "Daily Journal" (the Notion import) is the journal's page tree,
 * never a tab of its own. Its month pages ("November 2024") hold that month's pages; "/" → Page in a day files the
 * new page under the current month's page, created when missing. Store calls do file I/O: call them off the main thread.
 */
internal object JournalPages {
    const val DEFAULT_TITLE = "Journal"
    private val titles = setOf("journal", "daily journal")
    private const val PREFS = "notes_pages"
    private const val KEY_SPACE = "journal_space"
    private val monthPatterns = listOf("MMMM yyyy", "MMM yyyy", "MMMM, yyyy", "MMM, yyyy", "yyyy MMMM", "yyyy-MM", "MM/yyyy")
    private val monthTitle = DateTimeFormatter.ofPattern("MMMM yyyy", Locale.getDefault())

    /** "Daily Journal", "journal" and "📓 Journal" count; "Journal ideas" doesn't. */
    fun isJournalTitle(title: String): Boolean =
        NotePageTree.iconAndTitle(title).second.trim().replace(Regex("\\s+"), " ").lowercase(Locale.ROOT) in titles

    /** Every Space that belongs to the Journal: the pinned one (even after a rename) and any journal-titled one. */
    fun journalSpaceIds(spaces: List<NoteSpace>, pinned: String?): Set<String> =
        spaces.filter { it.id == pinned || isJournalTitle(it.title) }.mapTo(mutableSetOf()) { it.id }

    /** The journal's own tree: the pinned Space while it exists, else the first journal-titled Space by order. */
    fun pick(spaces: List<NoteSpace>, pinned: String?): NoteSpace? =
        spaces.firstOrNull { it.id == pinned } ?: spaces.sortedBy { it.order }.firstOrNull { isJournalTitle(it.title) }

    /** The month a page title names ("November 2024", "Nov 2024", "2024-11"), or null. Case and an emoji icon are ignored. */
    fun monthOf(title: String): YearMonth? {
        val text = NotePageTree.iconAndTitle(title).second.trim().replace(Regex("\\s+"), " ")
        if (text.isEmpty()) return null
        for (locale in listOf(Locale.ENGLISH, Locale.getDefault()).distinct()) for (pattern in monthPatterns) {
            val format = DateTimeFormatterBuilder().parseCaseInsensitive().appendPattern(pattern).toFormatter(locale)
            runCatching { return YearMonth.parse(text, format) }
        }
        return null
    }

    fun monthTitle(month: YearMonth): String = month.format(monthTitle)

    /** Each month's page in the tree; the shallowest wins when a month title repeats (then sibling order). */
    fun monthPages(tree: NotePageTree, pages: List<NotePage>): Map<YearMonth, NotePage> = pages
        .mapNotNull { page -> monthOf(page.title)?.let { it to page } }
        .sortedWith(compareBy({ tree.ancestors(it.second.id).size }, { it.second.order }))
        .distinctBy { it.first }
        .toMap()

    /**
     * Order for a new month page among the root's month pages: before the first when they run newest first
     * (Notion's usual journal order), else null (append last).
     */
    fun newMonthOrder(months: List<Pair<YearMonth, Int>>, month: YearMonth): Int? {
        val sorted = months.sortedBy { it.second }
        if (sorted.size < 2 || sorted.first().first <= sorted.last().first) return null
        return if (month > sorted.first().first) sorted.first().second - 1 else null
    }

    /** A page link that renders inline in a journal run: brackets and line breaks can't break it. */
    fun linkText(page: NotePage): String {
        val title = page.title.replace(Regex("[\\[\\]]"), " ").replace(Regex("\\s+"), " ").trim().ifEmpty { "Untitled" }
        return "[$title](${PageLinks.SCHEME}${page.id}) "
    }

    // --- Store ---

    /** The journal Space, pinned on first sight so a later rename keeps it the journal (the upgrade migration). */
    fun space(context: Context): NoteSpace? = synchronized(this) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val pinned = prefs.getString(KEY_SPACE, null)
        val space = pick(NoteStore.spaces(context), pinned)
        if (space != null && space.id != pinned) prefs.edit().putString(KEY_SPACE, space.id).apply()
        space
    }

    /** The Journal Space, made when missing: the main notes. */
    fun ensureSpace(context: Context): NoteSpace = synchronized(this) {
        space(context) ?: NoteStore.createSpace(context, DEFAULT_TITLE).let { root ->
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_SPACE, root.id).apply()
            NoteSpace(root.id, root.title, root.order)
        }
    }

    /** Ids of every journal Space, for hiding them from the tabs. */
    fun spaceIds(context: Context): Set<String> {
        val pinned = space(context)?.id
        return journalSpaceIds(NoteStore.spaces(context), pinned)
    }

    /** A new page under [day]'s month page in the journal tree; the Journal Space and the month page are made when missing. */
    fun createPage(context: Context, title: String, day: LocalDate = LocalDate.now()): NotePage? = synchronized(this) {
        val space = ensureSpace(context)
        val month = YearMonth.from(day)
        val pages = NoteStore.pages(context, space.id)
        val tree = NotePageTree(pages, space.id)
        val monthPage = monthPages(tree, pages)[month] ?: run {
            val siblings = tree.children(space.id).mapNotNull { page -> monthOf(page.title)?.let { it to page.order } }
            NoteStore.createSubpage(context, space.id, monthTitle(month), order = newMonthOrder(siblings, month))
        } ?: return null
        NoteStore.createSubpage(context, monthPage.id, title)
    }
}
