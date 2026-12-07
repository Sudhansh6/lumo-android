package com.sudhansh6.lumo

import java.time.LocalDate

internal sealed interface NoteWriteTarget {
    val label: String
    data class JournalDay(val date: LocalDate) : NoteWriteTarget { override val label = "Notes › Journal › $date" }
    data class Page(val id: String, val query: String, override val label: String) : NoteWriteTarget
    data class NewPage(val id: String, val title: String) : NoteWriteTarget { override val label = "Notes › $SPACE_TITLE › $title" }
}
internal enum class NoteWriteOperation { APPEND, CREATE }
internal data class NoteWriteProposal(val target: NoteWriteTarget, val content: String, val before: String, val after: String) {
    val operation get() = if (target is NoteWriteTarget.NewPage) NoteWriteOperation.CREATE else NoteWriteOperation.APPEND
}
internal enum class NoteWriteState { REVIEW, APPLYING, SAVED, FAILED, STALE, LOCKED }
internal data class NoteWriteReview(val proposal: NoteWriteProposal, val state: NoteWriteState = NoteWriteState.REVIEW,
                                   val unverifiedAttempt: Boolean = false)
internal sealed interface NoteWritePlan {
    data class Review(val value: NoteWriteReview) : NoteWritePlan
    data class Question(val text: String, val request: AskNoteIntent, val slot: Slot) : NoteWritePlan {
        enum class Slot { TEXT, NAME, NEW_NAME }
        fun answer(s: String) = when (slot) {
            Slot.TEXT -> request.copy(body = s)
            Slot.NAME -> request.copy(destination = AskNoteIntent.Destination.Named(s))
            Slot.NEW_NAME -> request.copy(destination = AskNoteIntent.Destination.Fresh(s))
        }
    }
    data class Message(val text: String) : NoteWritePlan
}

private const val SPACE_TITLE = "Ask notes"
internal const val NOTE_WRITE_SPACE = "p-lumo-ask-notes"
internal const val NOTE_WRITE_SOURCE = "ask-note"

/** Closed set of local capabilities, backed by NoteStore. There is no remote, replace or delete primitive. */
internal interface NoteWriteStore {
    fun unlocked(): Boolean
    fun today(): LocalDate
    fun day(date: LocalDate): String
    fun appendDay(date: LocalDate, before: String, content: String): Boolean
    fun pages(): List<NotePage>
    fun mappedIds(): Set<String>
    fun save(page: NotePage, create: Boolean)
}

internal object NoteWriteTool {
    const val actionKind = ActionPolicy.JOURNAL_WRITE
    const val LOCKED = "Use Notes on your unlocked phone outside Test data mode."
    const val LOCAL = "I can only add text to your journal or a local Notes page. Nothing was changed."
    private fun hash(s: String) = NotePageFormat.sha(s)
    private fun fingerprint(p: NotePage) = NotePageFormat.contentHash(p)

    private class Catalog(val all: List<NotePage>, val remote: Set<String>) {
        val byId = all.associateBy { it.id }
        fun path(p: NotePage): String? {
            val seen = mutableSetOf<String>()
            val names = mutableListOf<String>()
            var node = p
            while (seen.add(node.id)) {
                if (node.space != p.space || node.id in remote || node.privacy != NotePageFormat.PRIVACY_LOCAL ||
                    node.source !in setOf(null, NOTE_WRITE_SOURCE) || node.title.isBlank()) return null
                names.add(node.title)
                val parent = node.parent ?: return names.asReversed().joinToString(" › ").takeIf { node.id == p.space }
                node = byId[parent] ?: return null
            }
            return null
        }
        fun matches(name: String) = all.mapNotNull { p -> path(p)?.takeIf { value ->
            p.title.equals(name, true) || value.equals(name.removePrefix("Notes › "), true)
        }?.let { p to it } }
        fun readySpace(): Boolean {
            if (NOTE_WRITE_SPACE in remote) return false
            val root = byId[NOTE_WRITE_SPACE] ?: return true
            return root.source == NOTE_WRITE_SOURCE && root.parent == null && path(root) == SPACE_TITLE
        }
    }
    private fun NoteWriteStore.catalog() = Catalog(pages(), mappedIds())
    internal fun root() = NotePage(NOTE_WRITE_SPACE, SPACE_TITLE, null, 0, NOTE_WRITE_SPACE, "", 0, NOTE_WRITE_SOURCE, NotePageFormat.PRIVACY_LOCAL)
    private fun fresh(t: NoteWriteTarget.NewPage, text: String) = NotePage(t.id, t.title, NOTE_WRITE_SPACE, 0, NOTE_WRITE_SPACE, text, 0, NOTE_WRITE_SOURCE, NotePageFormat.PRIVACY_LOCAL)

    fun plan(store: NoteWriteStore, req: AskNoteIntent, id: () -> String = PageLinks::newId): NoteWritePlan {
        if (!store.unlocked()) return NoteWritePlan.Message(LOCKED)
        val dest = req.destination
        val text = req.body.trim().replace("\r\n", "\n")
        if (dest == AskNoteIntent.Destination.Unsupported) return NoteWritePlan.Message(LOCAL)
        if (dest == AskNoteIntent.Destination.Cancel) return NoteWritePlan.Message("No further changes requested.")
        if (text.isBlank()) return NoteWritePlan.Question("What text should I add?", req, NoteWritePlan.Question.Slot.TEXT)
        if (text.length > 16_000 || text.any { it.isISOControl() && it !in "\n\t" } || text.lineSequence().any(NoteBody::opensStructure))
            return NoteWritePlan.Message("Use plain note text, up to 16,000 characters. Nothing was changed.")
        fun review(t: NoteWriteTarget, before: String, after: String) =
            NoteWritePlan.Review(NoteWriteReview(NoteWriteProposal(t, text, before, after)))
        val result = when (dest) {
            AskNoteIntent.Destination.Today -> {
                val day = store.today(); val body = store.day(day)
                review(NoteWriteTarget.JournalDay(day), hash(body), hash(appendedNoteBody(body, text)))
            }
            is AskNoteIntent.Destination.Named -> {
                val catalog = store.catalog(); val matches = catalog.matches(dest.name)
                val paths = matches.map { "Notes › ${it.second}" }.distinct()
                val ambiguous = catalog.all.count { it.title.equals(dest.name, true) } > 1
                val match = matches.singleOrNull()?.takeUnless { ambiguous } ?: return NoteWritePlan.Question(when {
                    matches.isEmpty() -> "I couldn’t find a writable local page with that name. Which local page should I use?"
                    paths.size < matches.size -> "Two local pages have the same path. Rename one in Notes or give me a different local page."
                    else -> "Which local page did you mean? Give its full path:\n" + paths.take(8).joinToString("\n")
                }, req, NoteWritePlan.Question.Slot.NAME)
                val (p, path) = match
                review(NoteWriteTarget.Page(p.id, dest.name, "Notes › $path"), fingerprint(p), fingerprint(p.copy(body = appendedNoteBody(p.body, text))))
            }
            is AskNoteIntent.Destination.Fresh -> {
                if (dest.name.isBlank() || dest.name.length > 120 || dest.name.any(Char::isISOControl)) return NoteWritePlan.Question("What should I call the new page?", req, NoteWritePlan.Question.Slot.NEW_NAME)
                val catalog = store.catalog(); val target = NoteWriteTarget.NewPage(id(), dest.name)
                if (!catalog.readySpace() || target.id in catalog.byId || target.id in catalog.remote) return NoteWritePlan.Message(LOCAL)
                review(target, "", fingerprint(fresh(target, text)))
            }
            AskNoteIntent.Destination.Cancel, AskNoteIntent.Destination.Unsupported -> return NoteWritePlan.Message(LOCAL)
        }
        return if (store.unlocked()) result else NoteWritePlan.Message(LOCKED)
    }

    /** Real adapter holds NoteStore's lock across re-resolution, comparison, mutation and independent readback. */
    fun apply(store: NoteWriteStore, p: NoteWriteProposal, retry: Boolean): NoteWriteState {
        if (!store.unlocked()) return NoteWriteState.LOCKED
        val t = p.target
        fun current(): String? = when (t) {
            is NoteWriteTarget.JournalDay -> if (t.date == store.today()) hash(store.day(t.date)) else null
            is NoteWriteTarget.Page -> store.catalog().let { c -> c.matches(t.query).singleOrNull()?.takeIf {
                it.first.id == t.id && "Notes › ${it.second}" == t.label && c.all.count { page -> page.title.equals(t.query, true) } <= 1
            }?.first?.let(::fingerprint) }
            is NoteWriteTarget.NewPage -> store.catalog().let { c ->
                if (!c.readySpace() || t.id in c.remote) null else c.byId[t.id]?.let { page ->
                    fingerprint(page).takeIf { page.source == NOTE_WRITE_SOURCE && c.path(page) == "$SPACE_TITLE › ${t.title}" }
                } ?: if (t.id !in c.byId) "" else null
            }
        }
        val observed = current()
        if (retry && observed == p.after) return if (store.unlocked()) NoteWriteState.SAVED else NoteWriteState.LOCKED
        if (observed != p.before) return NoteWriteState.STALE
        if (!store.unlocked()) return NoteWriteState.LOCKED
        when (t) {
            is NoteWriteTarget.JournalDay -> if (!store.appendDay(t.date, p.before, p.content)) return if (store.unlocked()) NoteWriteState.STALE else NoteWriteState.LOCKED
            is NoteWriteTarget.Page -> {
                val page = store.pages().single { it.id == t.id }
                store.save(page.copy(body = appendedNoteBody(page.body, p.content), updatedAt = System.currentTimeMillis()), false)
            }
            is NoteWriteTarget.NewPage -> {
                if (store.pages().none { it.id == NOTE_WRITE_SPACE }) store.save(root(), true)
                store.save(fresh(t, p.content).copy(updatedAt = System.currentTimeMillis()), true)
            }
        }
        return if (current() == p.after && store.unlocked()) NoteWriteState.SAVED else NoteWriteState.FAILED
    }
}
