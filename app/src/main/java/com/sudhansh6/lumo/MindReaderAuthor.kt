package com.sudhansh6.lumo

import android.content.Context
import java.util.UUID

/** A direct client can request this explicitly scoped, model-free Mind operation. */
internal object MindReaderAuthor {
    private val phrase = Regex("(?i)(?:please )?(?:learn|repair|build) (?:a )?(?:website )?reader for (.{1,120})")

    fun request(text: String): MindClient.Request? {
        if (text.length > 160 || text.any(Char::isISOControl)) return null
        val name = phrase.matchEntire(text.trim().trimEnd('?', '!', '.'))?.groupValues?.get(1)?.trim() ?: return null
        if (name.isBlank() || name.any { it in "/?@#;=\\" }) return null
        return MindClient.Request(name.lowercase(java.util.Locale.ROOT), statusOnly = false, explicitWebsite = true)
    }

    private val reviewPhrase = Regex("(?i)review reader repair for (.{1,120})")

    fun reviewRequest(text: String): MindClient.Request? {
        if (text.length > 160 || text.any(Char::isISOControl)) return null
        val name = reviewPhrase.matchEntire(text.trim().trimEnd('?', '!', '.'))?.groupValues?.get(1)?.trim()
            ?: return null
        if (name.isBlank() || name.any { it in "/?@#;=\\" }) return null
        return MindClient.Request(name.lowercase(java.util.Locale.ROOT), statusOnly = false, explicitWebsite = true)
    }

    data class Proposal(val reply: AskProtocol.Reply, val source: WebSource? = null)
    private fun unavailable(message: String) = Proposal(AskProtocol.Reply(message, null))

    fun prepared(context: Context, request: MindClient.Request, base: UiConfigSnapshot, focusActive: Boolean): Proposal {
        if (focusActive || context.phoneLocked() || TestData.shown(context))
            return unavailable("Open Lumo from Home on the unlocked phone to review a website reader.")
        val source = MindClient.resolve(request, WebSources.all(context)).source
            ?: return unavailable("Use the exact name or domain of one website already linked in Sources.")
        return prepared(context, source, base)
    }

    private fun prepared(context: Context, source: WebSource, base: UiConfigSnapshot): Proposal {
        val draft = source.publicReaderRepair?.takeIf {
            ReaderBrowser.eligible(context, source) &&
                it.current(source, base.config.authoredConnectors[source.id], System.currentTimeMillis())
        } ?: return unavailable("There’s no current repair proposal for this public reader. Nothing changed.")
        return runCatching {
            Proposal(AuthoredConnectorPreview.reviewedChange(base.config, source, draft.replacement,
                "The saved reader stopped matching. The Mind found a replacement with ${draft.checkedRows} verified public records. Apply replaces the mapping; nothing has been changed yet."), source)
        }.getOrElse { unavailable("Lumo couldn’t preview this repair. Nothing changed.") }
    }

    suspend fun preview(context: Context, request: MindClient.Request, base: UiConfigSnapshot, focusActive: Boolean): Proposal {
        if (focusActive || context.phoneLocked() || TestData.shown(context))
            return unavailable("Open Lumo from Home on the unlocked phone to learn a website reader.")
        val source = MindClient.resolve(request, WebSources.all(context)).source
            ?: return unavailable("Use the exact name or domain of one website already linked in Sources.")
        return preview(context, source, base, MindBackbone.Client.AGENT)
    }

    /** Sources already has the exact connection identity. Don't resolve a display name again. */
    suspend fun reviewSource(context: Context, expected: WebSource, base: UiConfigSnapshot): Proposal {
        if (context.phoneLocked() || FocusRuntime.active.value != null || TestData.shown(context))
            return unavailable("Open Lumo from Home on the unlocked phone to review a website reader.")
        val current = WebSources.get(context, expected.id)?.takeIf { it.addedAt == expected.addedAt && it.url == expected.url }
            ?: return unavailable("The source changed. Nothing changed.")
        return if (current.publicReaderRepair != null) prepared(context, current, base)
            else preview(context, current, base, MindBackbone.Client.SOURCES)
    }

    private suspend fun preview(context: Context, source: WebSource, base: UiConfigSnapshot, client: MindBackbone.Client): Proposal {
        if (!ReaderBrowser.eligible(context, source))
            return unavailable("Lumo can learn from a public website here, not a signed-in page. Nothing changed.")
        val now = System.currentTimeMillis()
        val job = MindSourceJobs.Job(UUID.randomUUID(), now, source.addedAt)
        val origin = MindBackbone.Origin(client, setOf(MindBackbone.Trigger.REVIEW))
        suspend fun step(kind: MindCompanionWire.Kind, at: Long) =
            MindDeviceRuntime.localJobStep(context, job.frame(kind, at), MindAdmission.Lane.INTERACTIVE, trace = origin)
        return MindDeviceRuntime.withLocalLease(context) {
            if (step(MindCompanionWire.Kind.SOURCE_BEGIN, now) !=
                MindCompanionWire.Outcome.RUN_LOCAL) return@withLocalLease unavailable("The Mind couldn't start a reader review.")
            val proof = ReaderBrowser.discover(context, source)
            val live = WebSources.get(context, source.id)
            if (context.phoneLocked() || live == null || live.addedAt != source.addedAt ||
                !ReaderBrowser.eligible(context, live) || FocusRuntime.active.value != null ||
                UiConfigStore.shared(context.filesDir).load().revision != base.revision) {
                step(MindCompanionWire.Kind.SOURCE_SKIPPED, System.currentTimeMillis())
                return@withLocalLease unavailable("The phone or source changed. Ask again. Nothing changed.")
            }
            val phase = if (proof == null) MindCompanionWire.Kind.SOURCE_FAILED else MindCompanionWire.Kind.SOURCE_SYNCED
            if (step(phase, System.currentTimeMillis())?.name != phase.name || context.phoneLocked())
                return@withLocalLease unavailable("The Mind couldn't finish a reader review. Nothing changed.")
            if (proof == null) return@withLocalLease unavailable(
                "Lumo couldn't verify a single record list on this public page. Nothing changed.")
            val reader = proof.recipe.copy(publicLinkedAt = source.addedAt)
            val reply = runCatching {
                AuthoredConnectorPreview.reviewedChange(base.config, source, reader,
                    "Lumo found ${proof.verified} records with distinct links on this public page. Apply saves the read-only reader; it won’t sign you in.")
            }.getOrElse { return@withLocalLease unavailable("Lumo couldn't preview this reader. Nothing changed.") }
            Proposal(reply, source.copy(publicReaderRepair = null))
        }
    }

    /** Must be called by InterfaceTools from inside the exact config CAS, never by a model. */
    fun reviewedChange(context: Context, before: UiConfig, after: UiConfig, expected: WebSource?): Boolean {
        fun public(config: UiConfig) = config.authoredConnectors.filterValues { it.publicLinkedAt != 0L }
        if (public(before) == public(after)) return true
        if (expected == null || context.phoneLocked() || FocusRuntime.active.value != null) return false
        val current = WebSources.get(context, expected.id) ?: return false
        val proposed = public(after)[expected.id] ?: return false
        val draft = expected.publicReaderRepair
        return current.url == expected.url && current.addedAt == expected.addedAt &&
            (draft == null || current.publicReaderRepair == draft && draft.replacement == proposed &&
                draft.current(current, before.authoredConnectors[expected.id], System.currentTimeMillis())) &&
            proposed.publicLinkedAt == current.addedAt && ReaderBrowser.eligible(context, current) &&
            public(before).filterKeys { it != expected.id } == public(after).filterKeys { it != expected.id } &&
            before.authoredConnectors.filterKeys { it != expected.id } == after.authoredConnectors.filterKeys { it != expected.id }
    }
}
