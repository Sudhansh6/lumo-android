package com.sudhansh6.lumo

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Only display text for public device results. A transcript cannot become a live search grant. */
@Serializable
data class ArchivedSearch(val rows: List<Row>, val omitted: Boolean = false, val unavailable: Boolean = false) {
    @Serializable
    data class Row(val title: String, val subtitle: String, val source: String)

    internal fun valid(): Boolean = rows.size <= 5 && rows.all {
        it.source in savedSources && it.title.isNotBlank() && clean(it.title, 160) == it.title && clean(it.subtitle, 140) == it.subtitle
    }

    companion object {
        private val savedSources = setOf("apps", "settings")
        private fun clean(value: String, limit: Int) = value.filterNot(Char::isISOControl).trim().take(limit).trimEnd()
        internal fun from(result: SubmittedSearch.Result, query: String): ArchivedSearch? {
            if (result.focusId != null) return null
            val rows = result.hits.mapNotNull { hit ->
                if (hit.source !in savedSources) null
                else Row(clean(hit.title.ifBlank { hit.source }, 160),
                    clean(excerpt(hit.body.replace('\n', ' '), query = query), 140), hit.source)
            }.take(5)
            return ArchivedSearch(rows, omitted = rows.size < result.hits.size, unavailable = result.unavailable)
                .takeIf(ArchivedSearch::valid)
        }

        internal fun encode(value: ArchivedSearch): String? =
            value.takeIf(ArchivedSearch::valid)?.let { Json.encodeToString(it) }?.takeIf { it.length <= 5_000 }

        internal fun decode(value: String): ArchivedSearch? =
            value.takeIf { it.length <= 5_000 }?.let { runCatching { Json.decodeFromString<ArchivedSearch>(it) }.getOrNull() }
                ?.takeIf(ArchivedSearch::valid)
    }
}
