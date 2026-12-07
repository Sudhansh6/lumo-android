package com.sudhansh6.lumo

/*
 * ShellNav: the app's one navigation stack (P0 "editing a focus resets to Home"). Every surface the
 * user can be on is an entry; opening pushes, Back pops to exactly where the user was, and only the
 * HOME key/gesture clears it. Data (view.updated, Focus edits, moments, calendar, sync) never reaches
 * this reducer: it has no intent for it, so a data change can only re-render in place. ShellScaffold
 * renders the stack and is the only place that changes it. Pure Kotlin: tested without a device.
 * Notes keeps its own inner stack (L's NotesNav) inside the one Notes entry.
 */

/** A surface the user can be on. [layer] is its z-order in the shell (higher draws above). */
internal sealed interface ShellEntry {
    val layer: Int

    /** A pager page reached by navigation (Ask from a Review, Search from a link), not by a swipe. */
    data class Page(val page: ShellPage) : ShellEntry { override val layer get() = 0 }
    /** Full-screen routes over the pager. */
    data object Apps : ShellEntry { override val layer get() = 1 }
    data object Settings : ShellEntry { override val layer get() = 1 }
    data object Activity : ShellEntry { override val layer get() = 1 }
    /** The Notes sheet; its pages and journal are NotesNav's, inside it. */
    data object Notes : ShellEntry { override val layer get() = 2 }
    /** Notification Center or Lumo Control. */
    data class Shade(val surface: ShadeSurface) : ShellEntry { override val layer get() = 3 }
    /** A Focus's one ⋯ sheet (enter or exit, edit, pin, delete). A Focus itself is Home scoped (FocusRuntime.active), not an entry. */
    data class FocusOptions(val id: String) : ShellEntry { override val layer get() = 4 }
    /** HomeEditor's docked field (add a Focus or edit Home's steering line). */
    data object Editor : ShellEntry { override val layer get() = 4 }

    val isRoute get() = this is Apps || this is Settings || this is Activity
}

/**
 * The stack. [root] is the pager page at the bottom (moved by swipes); [stack] the entries above it,
 * oldest first. An entry that opened under something drawn above it (Settings from Lumo Control,
 * Ask from Settings) starts a new group ([covers]): it hides what was showing, and Back shows that
 * again exactly as it was.
 */
internal data class ShellNav(
    val root: ShellPage = ShellPage.HOME,
    val stack: List<ShellEntry> = emptyList(),
    val covers: List<Boolean> = emptyList()
) {
    init { require(stack.size == covers.size) }

    val top: ShellEntry? get() = stack.lastOrNull()

    private val groupStart: Int get() = covers.lastIndexOf(true).coerceAtLeast(0)

    /** The entries showing now: the top group (a covering Page marker itself is not a surface). */
    val visible: List<ShellEntry> get() = stack.drop(groupStart).filterNot { it is ShellEntry.Page }

    /** The pager page showing: the newest Page entry's, else [root]. */
    val page: ShellPage get() = (stack.lastOrNull { it is ShellEntry.Page } as ShellEntry.Page?)?.page ?: root

    /** The full-screen route showing, if any (the newest visible one). */
    val route: ShellEntry? get() = visible.lastOrNull { it.isRoute }
    val notesOpen: Boolean get() = ShellEntry.Notes in visible
    val shade: ShadeSurface? get() = (visible.lastOrNull { it is ShellEntry.Shade } as ShellEntry.Shade?)?.surface
    val editorOpen: Boolean get() = ShellEntry.Editor in visible
    val optionsFor: String? get() = (visible.lastOrNull { it is ShellEntry.FocusOptions } as ShellEntry.FocusOptions?)?.id

    /** Back does something (at Home with nothing open it does nothing: the launcher never exits). */
    val canGoBack: Boolean get() = stack.isNotEmpty() || root != ShellPage.HOME

    fun reduce(intent: ShellIntent): ShellNav = when (intent) {
        is ShellIntent.Open -> open(intent.entry)
        ShellIntent.Back -> back()
        ShellIntent.Home -> ShellNav()
        is ShellIntent.Swiped -> swiped(intent.page)
        is ShellIntent.Closed -> closed(intent.matches)
        is ShellIntent.Prune -> prune(intent.dead)
        // The pager turns to Home unseen under the rising sheet (DES-3), so closing Notes shows Home.
        ShellIntent.NoteFromSearch -> when {
            top is ShellEntry.Page -> copy(stack = stack.dropLast(1) + ShellEntry.Page(ShellPage.HOME))
            stack.isEmpty() -> copy(root = ShellPage.HOME)
            else -> this
        }.open(ShellEntry.Notes)
    }

    private fun push(entry: ShellEntry, cover: Boolean) = copy(stack = stack + entry, covers = covers + cover)

    private fun open(entry: ShellEntry): ShellNav {
        if (top == entry) return this // one tap, one push; a request echoed twice is still one
        val showing = visible
        return when {
            entry is ShellEntry.Page -> when {
                // At the bottom with nothing open: just that page, as a swipe would.
                stack.isEmpty() -> copy(root = entry.page)
                // A page over nothing else: replace it.
                top is ShellEntry.Page && showing.isEmpty() -> copy(stack = stack.dropLast(1) + entry)
                // Over open surfaces: cover them; Back shows them again.
                else -> push(entry, cover = true)
            }
            // Lumo Control ↔ Notification Center: the same shade, the other surface.
            entry is ShellEntry.Shade && top is ShellEntry.Shade -> copy(stack = stack.dropLast(1) + entry)
            // Opening under something drawn above it would be invisible: cover it instead.
            else -> push(entry, cover = showing.any { it.layer > entry.layer || (it.layer == entry.layer && it.layer >= 2) })
        }
    }

    private fun back(): ShellNav = when {
        stack.isNotEmpty() -> copy(stack = stack.dropLast(1), covers = covers.dropLast(1))
        root != ShellPage.HOME -> copy(root = ShellPage.HOME)
        else -> this
    }

    /** The user swiped the pager (only possible with nothing open over it). */
    private fun swiped(page: ShellPage): ShellNav = when {
        visible.isNotEmpty() -> this
        top is ShellEntry.Page -> copy(stack = stack.dropLast(1) + ShellEntry.Page(page))
        stack.isEmpty() -> copy(root = page)
        else -> this
    }

    /** A surface closed itself (dragged down, its own close button or Back): the newest visible match leaves. */
    private fun closed(matches: (ShellEntry) -> Boolean): ShellNav {
        val start = groupStart
        val index = stack.indices.lastOrNull { it >= start && stack[it] !is ShellEntry.Page && matches(stack[it]) } ?: return this
        return without(setOf(index))
    }

    /** Explicitly invalid surfaces (such as a Focus's sheet when locked) leave; data changes never prune. */
    private fun prune(dead: (ShellEntry) -> Boolean): ShellNav = without(stack.indices.filter { dead(stack[it]) }.toSet())

    /** The stack minus [indices]; a removed group's start passes its cover to the next entry, so groups keep their bounds. */
    private fun without(indices: Set<Int>): ShellNav {
        if (indices.isEmpty()) return this
        val nextCovers = covers.toMutableList()
        for (i in indices.sortedDescending()) if (covers[i]) (i + 1 until stack.size).firstOrNull { it !in indices }?.let { nextCovers[it] = true }
        val keep = stack.indices.filterNot { it in indices }
        return copy(stack = keep.map { stack[it] }, covers = keep.map { nextCovers[it] })
    }
}

/** Everything that can change where the user is. There is deliberately no intent for a data change. */
internal sealed interface ShellIntent {
    data class Open(val entry: ShellEntry) : ShellIntent
    /** System Back, a back chevron, or a surface's close button. */
    data object Back : ShellIntent
    /** The HOME key/gesture: everything closes, Home's page. */
    data object Home : ShellIntent
    /** The pager settled on [page] after the user's swipe. */
    data class Swiped(val page: ShellPage) : ShellIntent
    /** A surface closed itself (a drag, its own Back): the newest visible entry matching leaves. */
    class Closed(val matches: (ShellEntry) -> Boolean) : ShellIntent
    /** Entries for things that no longer exist leave the stack. */
    class Prune(val dead: (ShellEntry) -> Boolean) : ShellIntent
    /** Search's "New note": Notes rises over Search and Home is under it when it closes. */
    data object NoteFromSearch : ShellIntent
}
