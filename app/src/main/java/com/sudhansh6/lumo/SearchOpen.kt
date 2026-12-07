package com.sudhansh6.lumo

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * Where a Search result opens. Note and journal results open in Notes (the page, or the journal at that
 * day), never a preview dialog; recorded voice and video stay in Lumo's own player.
 */
internal object SearchOpen {
    fun isMedia(hit: SearchHit): Boolean = hit.path.endsWith(".m4a") || hit.path.endsWith(".mp4")

    fun isPage(hit: SearchHit): Boolean = hit.id.startsWith("page:")

    /** A note or journal result that is not a page and not media: it opens in Notes at its day. */
    fun isJournal(hit: SearchHit): Boolean = hit.source == "notes" && !isPage(hit) && !isMedia(hit)

    /**
     * The journal day [hit] belongs to: `note:journal-<date>` is a day block; `note:<id>` is a stored block
     * ([createdAt] looks it up, off the main thread); `journal:<millis>:<hash>` is a legacy journal line.
     * Null when the hit names no day.
     */
    fun day(hit: SearchHit, createdAt: (blockId: String) -> Long?, zone: ZoneId = ZoneId.systemDefault()): LocalDate? {
        val id = hit.id
        val millis = when {
            id.startsWith(DAY_BLOCK) -> return runCatching { LocalDate.parse(id.removePrefix(DAY_BLOCK)) }.getOrNull()
            id.startsWith("note:") -> createdAt(id.removePrefix("note:"))
            id.startsWith("journal:") -> id.removePrefix("journal:").substringBefore(':').toLongOrNull()
            else -> null
        } ?: return null
        return Instant.ofEpochMilli(millis).atZone(zone).toLocalDate()
    }

    /** Only opaque tel: rows written by the call-history index, never a URI supplied to Android's resolver. */
    fun callHistoryNumber(hit: SearchHit): String? = if (hit.source == "call_log" && hit.path.startsWith("tel:"))
        LumoPhoneEntry.canonical(hit.path.removePrefix("tel:")) else null

    private const val DAY_BLOCK = "note:journal-"
}

/** These exact navigation names reserve one slot, even if a ranking pass discarded the app at its limit. */
internal object PhoneSearch {
    private val names = setOf("phone", "lumo phone", "dialer")
    fun requested(query: String) = query.trim().lowercase(java.util.Locale.ROOT) in names

    /** Identify the OEM phone, not every launcher activity in an OEM contacts/phone package. */
    fun labelSystem(external: List<SearchHit>, systemPackage: String?, launchPath: () -> String?): List<SearchHit> {
        val system = external.filter { it.body == systemPackage }
        val phone = system.singleOrNull() ?: system.firstOrNull { it.title.equals("phone", true) || it.title.equals("dialer", true) }
            ?: if (system.isNotEmpty()) launchPath()?.let { path -> system.find { it.path == path } } else null
        return if (phone == null) external else external.map { if (it.id == phone.id) it.copy(title = "System phone") else it }
    }

    /** An app's usage row ("Maps · App use") only repeats the app already shown as an icon or row. */
    fun withoutRepeatedApps(hits: List<SearchHit>, apps: List<SearchHit>): List<SearchHit> {
        val titles = apps.map { it.title.lowercase() }.toSet()
        return hits.filterNot { it.source == "app_session" && it.title.lowercase() in titles }
    }

    fun finish(query: String, phone: SearchHit?, ranked: List<SearchHit>, limit: Int): List<SearchHit> {
        val shown = withoutRepeatedApps(ranked, ranked.filter { it.source == "apps" })
        return if (phone != null && requested(query)) (listOf(phone) + shown.filterNot { it.id == phone.id }).take(limit)
        else shown.take(limit)
    }
}
