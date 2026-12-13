package com.sudhansh6.lumo

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** A display-only local lookup for an explicitly submitted turn. Results never enter the provider transcript. */
internal object SubmittedSearch {
    data class Result(val turnId: Long, val focusId: String?, val hits: List<SearchHit>, val unavailable: Boolean = false)

    suspend fun prepare(context: Context, turnId: Long, query: String, focusId: String?): Result? {
        if (context.phoneLocked()) return null
        return lookup(turnId, query, focusId) { text, id ->
            withContext(Dispatchers.IO) {
                val onlyIds = id?.let { FocusSearch.indexIds(FocusSearch.items(context, it)) }
                SearchRepository.search(context, text, limit = LIMIT, onlyIds = onlyIds)
            }.takeUnless { context.phoneLocked() }
        }
    }

    suspend fun lookup(turnId: Long, query: String, focusId: String?,
                       find: suspend (String, String?) -> List<SearchHit>?): Result? {
        val bounded = query.trim().take(180).trimEnd()
        // Normalize an unfinished label for retrieval only, not the text the person sent.
        val text = bounded.removeSuffix(":").trimEnd().takeIf { it.any(Char::isLetter) } ?: bounded
        if (text.isEmpty() || AskPhoneParser.privateText(query)) return null
        return try { find(text, focusId)?.let { Result(turnId, focusId, it.take(LIMIT)) } }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { Result(turnId, focusId, emptyList(), unavailable = true) }
    }

    private const val LIMIT = 5
}
