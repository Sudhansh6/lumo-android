package com.sudhansh6.lumo

import android.content.Context
import android.util.AtomicFile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.Locale
import java.util.UUID

/** A topic the user pinned to Home (Brain.ai FocusSpace card): a trip, a project, a person. */
@Serializable
data class Focus(val id: String, val title: String, val createdAt: Long, val pinned: Boolean = true,
                 val tripScope: FocusTripScope? = null)

/** Structured, user-reviewed metadata, persisted atomically with the Focus; no source grants. */
@Serializable
data class FocusTripScope internal constructor(val destination: String, val start: String, val end: String) {
    internal fun dates(): FocusDates? {
        val first = runCatching { java.time.LocalDate.parse(start) }.getOrNull() ?: return null
        val last = runCatching { java.time.LocalDate.parse(end) }.getOrNull() ?: return null
        return FocusDates(first, last).takeIf { last in first..first.plusDays(45) }
    }

    internal companion object {
        private val place = Regex("""[\p{L}][\p{L}\p{M} .,'’&-]{1,79}""")
        private val iso = Regex("""20\d{2}-\d{2}-\d{2}""")
        fun validate(destination: String, start: String, end: String): FocusTripScope? {
            val clean = destination.trim()
            if (!place.matches(clean) || !iso.matches(start) || !iso.matches(end)) return null
            return FocusTripScope(clean, start, end).takeIf { it.dates() != null }
        }
    }
}

/** What a Focus collection says about itself on Home: one line (its summary) and an optional live chip. */
data class FocusSummary(val line: String, val liveChip: String? = null, val travel: Boolean = false, val includes: String? = null)

/**
 * The one seam between Home's Focus cards and C·2's Focus collections (docs/INTERFACE.md "Focus: live collections").
 * C's FocusRuntime registers [provider] once; Home then shows its summary and a tap opens its full-screen Focus page.
 * Until then Home displays the pin without evidence. Search results are not a source grant.
 */
object FocusLink {
    interface Provider {
        /** Called off the main thread while Home builds; must not read providers synchronously for long. */
        fun summary(focus: Focus, now: java.time.ZonedDateTime): FocusSummary?
        /** From the user's tap only. True when the Focus page opened. */
        fun open(context: Context, id: String): Boolean
    }

    @Volatile var provider: Provider? = null
}

/** Pure focus-list edits (unit tested): at most [MAX] focuses, no blank or duplicate titles. */
internal object FocusRules {
    const val MAX = 6
    const val MAX_TITLE = 48

    fun clean(title: String) = title.replace(Regex("\\s+"), " ").trim().take(MAX_TITLE)

    fun add(list: List<Focus>, title: String, now: Long, id: String = UUID.randomUUID().toString(),
            tripScope: FocusTripScope? = null): List<Focus>? {
        val clean = clean(title)
        if (clean.isEmpty() || list.size >= MAX || list.any { FocusProfiles.sameIntent(it.title, clean) || it.title.equals(clean, ignoreCase = true) }) return null
        if (tripScope != null && FocusTripScope.validate(tripScope.destination, tripScope.start, tripScope.end) != tripScope) return null
        return list + Focus(id, clean, now, tripScope = tripScope)
    }

    fun rename(list: List<Focus>, id: String, title: String): List<Focus>? {
        val clean = clean(title)
        if (clean.isEmpty() || list.none { it.id == id } || list.any { it.id != id && (FocusProfiles.sameIntent(it.title, clean) || it.title.equals(clean, ignoreCase = true)) }) return null
        return list.map { if (it.id == id) it.copy(title = clean) else it }
    }

    fun togglePin(list: List<Focus>, id: String): List<Focus>? = list.takeIf { it.any { focus -> focus.id == id } }
        ?.map { if (it.id == id) it.copy(pinned = !it.pinned) else it }

    fun delete(list: List<Focus>, id: String): List<Focus>? = list.filterNot { it.id == id }.takeIf { it.size != list.size }

    fun restore(list: List<Focus>, removal: FocusRemoval, token: String, now: Long): List<Focus>? {
        if (token != removal.token || now >= removal.expiresAt || list.size >= MAX ||
            list.any { it.id == removal.focus.id || it.title.equals(removal.focus.title, ignoreCase = true) }) return null
        return list.toMutableList().apply { add(removal.position.coerceIn(0, size), removal.focus) }
    }

    /**
     * A card line from the search index's hits for the focus title: how many related things, then the best one
     * ("5 related · Goa packing list"). Null when nothing matched. Apps, settings and contacts are not "related".
     */
    fun indexLine(hits: List<SearchHit>, focusTitle: String? = null): String? {
        val related = hits.filter { hit ->
            val eligible = when (hit.source) {
                "context", "web" -> isDirectChat(hit)
                else -> hit.source in indexSources
            }
            eligible && (focusTitle == null || matches(focusTitle, "${hit.title} ${hit.body}"))
        }
            .map { NoteText.inline(it.title).replace(Regex("\\s+"), " ").trim() }.filter(String::isNotEmpty)
            .distinctBy { it.lowercase(Locale.ROOT) }
        val title = related.firstOrNull()?.take(40) ?: return null
        return if (related.size == 1) "Related: $title" else "${related.size} related · $title"
    }

    // "web": sites in Settings → Sources (WhatsApp Web chats included), indexed by WebSourceIndex.
    val indexSources = setOf("notes", "calendar", "context", "sms", "files", "web")
    // Source identity is known; whether an email is a newsletter is not. Until B's understanding can
    // positively identify relevant personal mail, only the chat connector supplies Focus evidence.
    val indexWebSources = setOf(ConnectorIds.WHATSAPP)

    fun isDirectChat(hit: SearchHit): Boolean = when (hit.source) {
        "context" -> indexWebSources.any { hit.id.startsWith("message:web:$it:") }
        "web" -> WebMessages.messagesUrl(hit.path)
        else -> false
    }

    private val separators = Regex("[^\\p{L}\\p{N}]+")
    private fun words(text: String) = text.lowercase(Locale.ROOT).split(separators)

    /** Match whole meaningful terms, never one partial word or just one half of a multiword focus name. */
    fun matches(title: String, evidence: String): Boolean {
        val terms = keywords(title)
        if (terms.isEmpty()) return false
        val seen = words(evidence).toSet()
        return terms.all(seen::contains)
    }

    fun keywords(title: String): List<String> = words(title.removePrefix("[Test] "))
        .filter { it.length >= 3 && it !in stopWords }.distinct()

    private val stopWords = setOf("the", "and", "for", "with", "my", "our", "plan", "plans", "project", "trip", "about", "from", "this", "that")
}

internal data class FocusRemoval(val focus: Focus, val position: Int, val token: String, val expiresAt: Long)

/** home/focus.json. Edits publish view.updated so Home rebuilds at once. */
object FocusStore {
    private val json = Json { ignoreUnknownKeys = true }
    private val lock = Any()
    private val removal = MutableStateFlow<FocusRemoval?>(null)
    internal val undoRequests = removal.asStateFlow()
    private val revision = MutableStateFlow(0L)
    internal val revisions = revision.asStateFlow()

    private fun publish() {
        revision.update { it + 1 }
        LumoBus.publish("view.updated", "source" to "focus")
    }
    private const val UNDO_MS = 12_000L

    private fun file(context: Context) = AtomicFile(File(context.filesDir, "home/focus.json"))

    // An absent file means no Focuses. Home is a separate unscoped tab, not a stored record.
    internal fun decodeSaved(raw: String?): List<Focus> = raw?.let {
        runCatching { json.decodeFromString<List<Focus>>(it) }.getOrNull()
    }.orEmpty().take(FocusRules.MAX)

    fun list(context: Context): List<Focus> = synchronized(lock) {
        decodeSaved(runCatching { file(context).readFully().decodeToString() }.getOrNull())
    }

    // Old releases reserved this id for a generated tab. A user-created Focus always has a UUID.
    internal const val LEGACY_WORK_ID = "work"

    fun add(context: Context, title: String) = edit(context) { list ->
        if (list.any { FocusProfiles.sameIntent(it.title, title) }) null else FocusRules.add(list, title, System.currentTimeMillis())
    }
    internal fun addTrip(context: Context, title: String, trip: FocusTripScope) = edit(context) { list ->
        FocusRules.add(list, title, System.currentTimeMillis(), tripScope = trip)
    }
    fun rename(context: Context, id: String, title: String, expectedTitle: String? = null) = edit(context) { list ->
        if (expectedTitle != null && list.none { it.id == id && it.title == expectedTitle }) null
        else FocusRules.rename(list, id, title)
    }
    fun togglePin(context: Context, id: String) = edit(context) { FocusRules.togglePin(it, id) }
    fun delete(context: Context, id: String) = edit(context) { FocusRules.delete(it, id) }

    internal fun setPinned(context: Context, focus: Focus, pinned: Boolean) = edit(context) { list ->
        if (focus !in list || focus.pinned == pinned) null else FocusRules.togglePin(list, focus.id)
    }

    internal fun finishMerge(context: Context, keep: Focus, other: Focus, save: () -> Unit) = edit(context) { list ->
        if (keep.id == other.id || keep !in list || other !in list) null else {
            save()
            FocusRules.delete(list, other.id)
        }
    }

    fun deleteWithUndo(context: Context, id: String, expectedTitle: String? = null): Boolean =
        removeWithUndo(context, id, expectedTitle) != null

    internal fun removeWithUndo(context: Context, id: String, expectedTitle: String?): FocusRemoval? {
        val removed = synchronized(lock) {
            val current = list(context)
            val position = current.indexOfFirst { it.id == id && (expectedTitle == null || it.title == expectedTitle) }.takeIf { it >= 0 } ?: return@synchronized null
            val next = FocusRules.delete(current, id) ?: return@synchronized null
            writeAtomic(file(context), json.encodeToString(next))
            FocusRemoval(current[position], position, UUID.randomUUID().toString(), System.currentTimeMillis() + UNDO_MS).also { removal.value = it }
        }
        if (removed != null) publish()
        return removed
    }

    internal fun pendingUndo(now: Long): FocusRemoval? = synchronized(lock) {
        if (removal.value?.expiresAt?.let { now >= it } == true) removal.value = null
        removal.value
    }

    fun undoDelete(context: Context, token: String): Boolean {
        val restored = synchronized(lock) {
            val now = System.currentTimeMillis()
            val pending = pendingUndo(now) ?: return@synchronized false
            val next = FocusRules.restore(list(context), pending, token, now) ?: return@synchronized false
            writeAtomic(file(context), json.encodeToString(next))
            removal.value = null
            true
        }
        if (restored) publish()
        return restored
    }

    private fun edit(context: Context, change: (List<Focus>) -> List<Focus>?): Boolean {
        val changed = synchronized(lock) {
            val next = change(list(context)) ?: return@synchronized false
            writeAtomic(file(context), json.encodeToString(next))
            true
        }
        if (changed) publish()
        return changed
    }
}

/**
 * The user's steering line for Home (Muse's feed prompt): plain words, shown and edited under "How this is made".
 * The cloud composer reads it as untrusted preference text; the local Home is fixed rules and says so.
 */
object HomeSteering {
    const val DEFAULT = "Put what needs me first: today's plans, people, money and travel. Keep it quiet and quick to skim."
    const val MAX = 200
    private fun file(context: Context) = AtomicFile(File(context.filesDir, "home/steering.txt"))

    fun read(context: Context): String = runCatching { file(context).readFully().decodeToString().trim() }.getOrNull()?.takeIf(String::isNotEmpty) ?: DEFAULT

    fun write(context: Context, text: String): Boolean {
        val clean = text.replace(Regex("\\s+"), " ").trim().take(MAX).ifEmpty { DEFAULT }
        if (clean == read(context)) return false
        writeAtomic(file(context), clean)
        LumoBus.publish("view.updated", "source" to "steering")
        return true
    }
}

/** Moments the user set aside with "Not now" on Home (home/dismissed_moments.json, last 50 ids). */
object HomeDismissals {
    private const val MAX = 50
    private val json = Json { ignoreUnknownKeys = true }
    private val lock = Any()
    private fun file(context: Context) = AtomicFile(File(context.filesDir, "home/dismissed_moments.json"))

    fun moments(context: Context): Set<String> = synchronized(lock) {
        runCatching { json.decodeFromString<List<String>>(file(context).readFully().decodeToString()) }.getOrDefault(emptyList()).toSet()
    }

    fun dismissMoment(context: Context, id: String) {
        if (id.isBlank()) return
        synchronized(lock) { writeAtomic(file(context), json.encodeToString((moments(context).toList() - id + id).takeLast(MAX))) }
        LumoBus.publish("view.updated", "source" to "moment")
    }
}

private fun writeAtomic(target: AtomicFile, text: String) {
    target.baseFile.parentFile?.mkdirs()
    val out = target.startWrite()
    try {
        out.write(text.encodeToByteArray())
        target.finishWrite(out)
    } catch (failure: Exception) {
        target.failWrite(out)
        throw failure
    }
}
