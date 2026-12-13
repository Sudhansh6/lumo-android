package com.sudhansh6.lumo

import android.content.Context
import androidx.work.WorkInfo
import androidx.work.WorkManager
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import java.net.URI
import java.util.Locale

/** The first shared capability dispatch for direct Chat, offline Voice, Home and Sources inputs.
 * This is a local router, not a source, model prompt, or way for webpage content to submit instructions.
 */
internal object MindClient {
    data class Request(val query: String, val statusOnly: Boolean, val explicitWebsite: Boolean = false)
    enum class Resolution { EXACT, MISSING, AMBIGUOUS }
    data class Match(val resolution: Resolution, val source: WebSource? = null)
    private val command = Regex("""(?:please )?(refresh|sync|check sync for|check refresh for) (.+)""")
    private val spaces = Regex("""\s+""")

    private fun normalized(text: String) = text.trim().lowercase(Locale.ROOT).replace(spaces, " ")

    fun parse(text: String): Request? {
        if (text.length !in 5..160 || text.any(Char::isISOControl)) return null
        val raw = normalized(text).trimEnd('!', '?', '.')
        val match = command.matchEntire(raw) ?: return null
        val action = match.groupValues[1]
        val query = match.groupValues[2].removeSuffix(" please").trim()
        // This is an explicitly named linked source, not a URL fetch, quote, batch, or compound instruction.
        if (query.isEmpty() || query.length > 120 || query.any { it in "/?@#;=\\" }) return null
        val named = query.removePrefix("the ").removePrefix("website ").removeSuffix(" source").trim()
        if (named.isEmpty()) return null
        return Request(named, action.startsWith("check "), action.startsWith("check ") ||
            query.startsWith("website ") || query.startsWith("the website ") || query.endsWith(" source"))
    }

    fun resolve(request: Request, sources: List<WebSource>): Match {
        val queries = setOf(request.query, request.query.removePrefix("the ").removeSuffix(" source"))
        val found = sources.filter { source ->
            if (!WebSourceIds.isSafe(source.id) || !WebUrls.permitsCapture(source.url) || source.id != WebSourceIds.forUrl(source.url)) return@filter false
            val host = runCatching { URI(source.url).host }.getOrNull()?.lowercase(Locale.ROOT) ?: return@filter false
            val aliases = setOf(host, host.removePrefix("www."), normalized(source.title))
            queries.any { it.isNotBlank() && it in aliases }
        }
        return when (found.size) {
            1 -> Match(Resolution.EXACT, found.single())
            0 -> Match(Resolution.MISSING)
            else -> Match(Resolution.AMBIGUOUS)
        }
    }

    fun canHandle(text: String): Boolean = MindLocalCheckpoint.receiptQuery(text) ||
        MindMemoryJobs.isReviewRequest(text) || MindRecall.query(text) != null || parse(text) != null

    /** Caller must supply direct user input, never a model tool argument. */
    suspend fun handle(context: Context, text: String, focusActive: Boolean, client: MindBackbone.Client): String? {
        val result = dispatch(context, text, focusActive)
        if (result != null && !focusActive && !TestData.shown(context)) MindBackbone.local(context, client)
        return result
    }

    private suspend fun dispatch(context: Context, text: String, focusActive: Boolean): String? {
        if (MindLocalCheckpoint.receiptQuery(text)) return if (focusActive) null else MindLocalCheckpoint.summary(context)
        MindRecall.query(text)?.let { topic ->
            if (focusActive) return "Open Home to ask about memories outside this Focus."
            if (TestData.shown(context)) return "Saved memories aren’t available in this demo."
            return MindRuntime.recall(context, topic)
        }
        if (MindMemoryJobs.isReviewRequest(text)) {
            if (focusActive) return "Open Home or Mind settings to review memories outside this Focus."
            return MindMemoryJobs.requestFromClient(context)
        }
        val request = parse(text) ?: return null
        if (focusActive) return if (request.explicitWebsite) "Open Home or Sources to refresh a linked website outside this Focus." else null
        if (context.phoneLocked() || TestData.shown(context)) return "Website refresh isn’t available here."
        val matched = resolve(request, WebSources.all(context))
        val source = matched.source ?: return when (matched.resolution) {
            Resolution.AMBIGUOUS -> "More than one linked website matches. Choose the exact connection in Sources."
            else -> if (request.explicitWebsite) "No linked website matches. Use the exact name or domain shown in Sources." else null
        }
        if (request.statusOnly) return status(context, source)
        return refresh(context, source)
    }

    /** Only exact locally linked records can enter this port; the worker rechecks the link generation again. */
    suspend fun refresh(context: Context, source: WebSource): String =
        if (ConnectorScheduler.requestWebsiteRefresh(context, source)) "Refresh queued. You can check its progress in Sources."
        else "Couldn’t queue that website refresh. Check the connection in Sources."

    private suspend fun status(context: Context, source: WebSource): String {
        val live = WebSources.get(context, source.id)
        if (context.phoneLocked() || live?.addedAt != source.addedAt) return "That source is no longer available."
        val work = try {
            withTimeoutOrNull(2_000) {
                WorkManager.getInstance(context.applicationContext)
                    .getWorkInfosForUniqueWorkFlow(ConnectorScheduler.manualName(source.id)).first()
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) { null } ?: return "Couldn’t check that refresh. Check Sources."
        if (work.any { it.state == WorkInfo.State.RUNNING }) return "That website is refreshing."
        if (work.any { !it.state.isFinished }) return "That website refresh is queued."
        val latest = WebSources.get(context, source.id)
        if (latest == null || context.phoneLocked() || latest.addedAt != source.addedAt) return "That source is no longer available."
        val completed = work.singleOrNull { it.id.toString() == latest.mindRefreshJob && it.state == WorkInfo.State.SUCCEEDED }
        return if (completed == null) "No recent refresh result for that website."
        else MindSourceJobs.Phase.entries.firstOrNull { it.completion != null && it.name == latest.mindRefreshResult }?.label
            ?: "No recent refresh result for that website."
    }
}
