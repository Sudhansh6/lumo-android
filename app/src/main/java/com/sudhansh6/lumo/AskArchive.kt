package com.sudhansh6.lumo

import android.content.Context
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Ask's chats: local Notes pages under one "Chats" page in the Journal, the main notes (never a Space of their own,
 * so never a tab; source "ask", so never Notion-created). A chat started inside a Focus also shows in that Focus.
 * Ask's history lists them, and reopening one makes it the current chat again.
 */
internal object AskArchive {
    const val SAVE_ERROR = "Couldn't save to Notes. Your chat is still here."
    /** The "Chats" page in the Journal. The same id was once its own Space; [moveIntoJournal] moves those chats. */
    private const val CHATS = "p-lumo-saved-chats"
    private const val UI_FENCE = "```openui"
    private const val APP_FENCE = "```lumo-app-cue-v1"
    private val APP_TAIL = Regex("""(?:^|\n)$APP_FENCE\n([^\n]{1,512})\n```[ \t]*\z""")
    private const val SEARCH_FENCE = "```lumo-search-summary-v1"
    private val SEARCH_TAIL = Regex("""(?:^|\n)$SEARCH_FENCE\n([^\n]{1,5000})\n```[ \t]*\z""")
    private const val FOCUS_PREFS = "chat_focus"

    fun pages(id: String, turns: List<AskTurn>, now: Long, journal: String): List<NotePage> {
        require(NotePageFormat.validId(id) && id != CHATS)
        val archivable = turns.filterNot { it.phonePrivate }
        val first = archivable.firstOrNull { it.role == AskRole.USER && it.text.isNotBlank() } ?: return emptyList()
        val title = first.text.lineSequence().first().trim().take(80)
        val body = archivable.mapNotNull { turn ->
            val lines = buildList {
                if (turn.text.isNotBlank()) add(turn.text)
                if (turn.role == AskRole.USER) turn.archivedSearch?.let(ArchivedSearch::encode)?.let {
                    add("$SEARCH_FENCE\n$it\n```")
                }
                turn.card?.let { card ->
                    if (card.header.isNotBlank()) add(card.header)
                    card.rows.forEach { add(listOf(it.title, it.source).filter(String::isNotBlank).joinToString(" · ")) }
                    card.typed?.let { addAll(details(it)) }
                }
                // A card-only answer (a checklist, flights) is its OpenUI program: kept so the chat reopens with the card.
                if (turn.ui.isNotBlank() && "\n```" !in turn.ui) add("${if (isEmpty()) "\n" else ""}$UI_FENCE\n${turn.ui.trim()}\n```")
                if (turn.stopped) add("Stopped")
                if (turn.state == AskTurnState.FAILED) add(turn.error ?: "Lumo couldn't answer just now.")
                if (turn.state == AskTurnState.NO_MODEL) add("No model configured.")
                if (turn.role == AskRole.LUMO && turn.state == AskTurnState.DONE && !turn.stopped) {
                    val app = turn.archivedAppCue?.takeIf(ArchivedAppCue::valid) ?: ArchivedAppCue.from(turn.cue)
                    app?.let { add("${if (isEmpty()) "\n" else ""}$APP_FENCE\n${Json.encodeToString(it)}\n```") }
                }
            }
            if (lines.isEmpty()) null else "**${if (turn.role == AskRole.USER) "You" else "Lumo"}:** ${lines.joinToString("\n")}"
        }.joinToString("\n\n").replace("\r\n", "\n")
        val root = NotePage(CHATS, "Chats", journal, 0, journal, "", 0, "ask", NotePageFormat.PRIVACY_LOCAL)
        return listOf(root, root.copy(id = id, title = title, parent = CHATS, body = body, updatedAt = now))
    }

    // Archive visible facts, not thoughts, action payloads, notification keys or hidden link targets.
    internal fun details(card: TypedCard): List<String> {
        fun rows(items: List<TypedCard.TripRow>) = items.map { listOf(it.time, it.title, it.detail).filter(String::isNotBlank).joinToString(" · ") }
        fun product(item: TypedCard.Product) = listOfNotNull(item.title, item.price, item.store).joinToString(" · ")
        return (when (card) {
            is TypedCard.Flight -> listOfNotNull(card.flightNo, card.fromLine, card.toLine, card.day, card.departs, card.arrives,
                card.terminal?.let { "Terminal $it" }, card.gate?.let { "Gate $it" }, card.leaveBy)
            is TypedCard.Trip -> listOf(card.title, card.dayLine) + rows(card.rows)
            is TypedCard.ScheduleConflict -> listOf(card.overlap) + rows(card.rows)
            is TypedCard.Ride -> listOfNotNull(card.pickup, card.drop, card.leaveBy)
            is TypedCard.ProductSheet -> listOf(product(card.item))
            is TypedCard.ProductGrid -> listOf(card.title) + card.items.map(::product)
            is TypedCard.Restaurant -> listOfNotNull(card.name, card.cuisine, card.distance, card.address, card.deal)
            is TypedCard.Package -> listOfNotNull(card.title, card.carrier, card.steps.getOrNull(card.current), card.detail)
            is TypedCard.Bill -> listOf(card.title, card.due)
            is TypedCard.RideCompare -> listOf(card.header, card.place) + card.rows.map { listOfNotNull(it.app, it.fare, it.detail).joinToString(" · ") }
            is TypedCard.Done -> listOfNotNull(card.title, card.detail)
        } + card.source).filter(String::isNotBlank)
    }

    fun isChat(page: NotePage): Boolean =
        page.parent == CHATS && page.id != CHATS && page.source == "ask" && page.privacy == NotePageFormat.PRIVACY_LOCAL

    /** Saved chats, newest first. */
    fun list(context: Context): List<NotePage> {
        val journal = moveIntoJournal(context)
        return NoteStore.pages(context, journal).filter { it.parent == CHATS }.sortedByDescending { it.updatedAt }
    }

    /** Chats started inside [focusId], newest first. */
    fun inFocus(context: Context, focusId: String): List<NotePage> {
        val prefs = context.getSharedPreferences(FOCUS_PREFS, Context.MODE_PRIVATE)
        return list(context).filter { prefs.getString(it.id, null) == focusId }
    }

    /** Chats saved before they lived in the Journal sat in their own "Saved chats" Space (a Notes tab): move them once. */
    private fun moveIntoJournal(context: Context): String {
        val journal = JournalPages.ensureSpace(context).id
        val old = NoteStore.pages(context, CHATS)
        if (old.isNotEmpty()) NoteStore.importPages(context, old.map {
            if (it.id == CHATS) it.copy(title = "Chats", parent = journal, space = journal) else it.copy(space = journal)
        })
        return journal
    }

    /** A saved page back as a chat to continue: each "**You:**"/"**Lumo:**" block is one turn (cards come back as their saved text). */
    fun turns(body: String, firstId: Long): List<AskTurn> =
        body.split(Regex("\n\n(?=\\*\\*(?:You|Lumo):\\*\\* )")).mapNotNull { block ->
            val role = when {
                block.startsWith("**You:** ") -> AskRole.USER
                block.startsWith("**Lumo:** ") -> AskRole.LUMO
                else -> return@mapNotNull null
            }
            block.substringAfter(":** ").takeIf(String::isNotBlank)?.let { role to it }
        }.mapIndexed { i, (role, saved) ->
            val searchMarker = if (role == AskRole.USER) SEARCH_TAIL.find(saved) else null
            val search = searchMarker?.groupValues?.get(1)?.let(ArchivedSearch::decode)
            val visible = if (search == null || searchMarker == null) saved else saved.removeRange(searchMarker.range).trimEnd()
            val marker = if (role == AskRole.LUMO) APP_TAIL.find(saved) else null
            val app = marker?.groupValues?.get(1)?.let {
                runCatching { Json.decodeFromString<ArchivedAppCue>(it) }.getOrNull()?.takeIf(ArchivedAppCue::valid)
            }
            val transcript = if (marker == null) visible else visible.removeRange(marker.range).trimEnd()
            val ui = Regex("""(?ms)^$UI_FENCE\n(.*?)\n```$""").find(transcript)
            val text = if (ui == null) transcript else transcript.removeRange(ui.range).trim()
            AskTurn(firstId + i, role, text, ui = if (role == AskRole.LUMO) ui?.groupValues?.get(1).orEmpty() else "",
                archived = true, archivedAppCue = app, archivedSearch = search)
        }

    fun delete(context: Context, id: String) {
        if (id != CHATS) NoteStore.deletePages(context, setOf(id))
    }

    /** Saves into the Journal; [focusId], the Focus the chat was started in, adds it to that Focus too. */
    fun save(context: Context, id: String, turns: List<AskTurn>, focusId: String? = null): Boolean {
        val pages = pages(id, turns, System.currentTimeMillis(), moveIntoJournal(context))
        if (pages.isEmpty()) return false
        if (focusId != null) context.getSharedPreferences(FOCUS_PREFS, Context.MODE_PRIVATE).edit().putString(id, focusId).apply()
        // Stable id for retries. Verify the stored body, not the import counts (an identical retry is skipped).
        NoteStore.importPages(context, pages)
        val stored = NoteStore.page(context, id) ?: return false
        return stored.privacy == NotePageFormat.PRIVACY_LOCAL && stored.body == pages.last().body
    }
}
