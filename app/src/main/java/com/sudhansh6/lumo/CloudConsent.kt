package com.sudhansh6.lumo

import android.content.Context

internal enum class CloudSource(val label: String, val bit: Int) {
    CALENDAR("Calendar", 1), NOTIFICATIONS("Notifications", 2), NOTES("Notes and journal", 4), ASK("Agent chats and voice transcripts", 8),
    CONTACTS("Contacts", 16), SMS("Text messages", 32), CALL_LOG("Call history", 64),
    APP_SESSIONS("App usage", 128), COARSE_PLACE("Approximate location", 256), HOME_STEERING("Home instructions", 512),
    FOCUS("Focus titles and approved relevance checks", 1024),
    /** Lumo recipes: a signed-in site's structure only (RecipeSkeleton), so the model can write a reusable script. */
    WEB_RECIPES("Site structure for recipes", 2048), MAIL("Mail", 4096), WEB_MESSAGES("Web messages", 8192);

    companion object {
        /** Sources that never feed Home's prompt: Ask, Focus and recipe writing have their own requests. */
        val notHome = setOf(ASK, FOCUS, WEB_RECIPES)
    }
}

internal data class CloudConsent(
    val enabled: Boolean = false,
    val sources: Set<CloudSource> = emptySet(),
    /** Which providers the chosen sources may go to. Grants saved before providers existed named only Gemini. */
    val providers: Set<AiProviderKind> = setOf(AiProviderKind.GEMINI)
) {
    companion object {
        const val VERSION = 1
        /** [providers] is a bit mask, or -1 for a grant saved before the provider choice existed (Gemini only). */
        fun restore(version: Int, enabled: Boolean, sources: Int, providers: Int = -1): CloudConsent =
            if (version != VERSION) CloudConsent() else CloudConsent(
                enabled, CloudSource.entries.filter { sources and it.bit != 0 }.toSet(),
                if (providers < 0) setOf(AiProviderKind.GEMINI) else AiProviderKind.entries.filter { providers and it.bit != 0 }.toSet()
            )
    }
}

internal fun CloudConsent.allowsLive(kind: AiProviderKind): Boolean = enabled && CloudSource.ASK in sources && kind in providers
internal fun CloudConsent.allowsGeminiLive(): Boolean = allowsLive(AiProviderKind.GEMINI)

/** Session-bound authority, issued only after the separate microphone grant was recorded. */
internal class LiveMicrophoneConsent private constructor(private val context: Context, private val sessionActive: () -> Boolean) {
    fun isActive(): Boolean = sessionActive() && SettingsStore.liveMicrophoneAllowed(context, AiProviderKind.GEMINI)

    companion object {
        fun forSession(context: Context, sessionActive: () -> Boolean): LiveMicrophoneConsent? =
            if (sessionActive() && SettingsStore.liveMicrophoneAllowed(context, AiProviderKind.GEMINI)) {
                LiveMicrophoneConsent(context.applicationContext, sessionActive)
            } else null
    }
}

internal fun PrivacyAssessment.cloudAllow(): GuardedText? =
    egress?.takeIf { it.cloudApproved }

internal class CloudRequestBlocked(val status: String) : IllegalStateException(status)

/** Checked before queuing and again immediately before transport I/O (including fallback attempts). */
internal class CloudRequestGate(private val read: () -> CloudConsent, private val report: (String) -> Unit = {}) {
    fun requireEnabled(): CloudConsent = read().also { if (!it.enabled) block("consent_off") }

    /** Source-only preflight for routing. Not sufficient to write to any destination. */
    fun requireSources(sources: Set<CloudSource>): CloudConsent = requireEnabled().also {
        if (sources.isEmpty() || !it.sources.containsAll(sources)) block("source_off")
    }

    fun requireConsent(sources: Set<CloudSource>, provider: AiProviderKind = AiProviderKind.GEMINI) {
        if (provider !in requireSources(sources).providers) block("provider_off")
        if (requiresAutomaticRoute(sources)) requireAutomaticProvider(provider)
    }

    fun requireAutomaticProvider(provider: AiProviderKind) {
        if (provider != AiProviderKind.OPENROUTER) block("automatic_provider_required")
    }

    fun <T> request(sources: Set<CloudSource>, write: () -> T): T = request(sources, AiProviderKind.GEMINI, write)

    fun <T> request(sources: Set<CloudSource>, provider: AiProviderKind, write: () -> T): T {
        requireConsent(sources, provider)
        return write()
    }

    fun requireTextConsent(sources: Set<CloudSource>, provider: AiProviderKind) {
        requireConsent(sources, provider)
        if (provider != AiProviderKind.OPENROUTER) block("zdr_provider_required")
    }

    fun <T> textRequest(sources: Set<CloudSource>, provider: AiProviderKind, write: () -> T): T {
        requireTextConsent(sources, provider)
        return write()
    }

    /** Decisions always use OpenRouter ZDR. */
    fun requireDecisionConsent(sources: Set<CloudSource>) {
        if (AiProviderKind.OPENROUTER !in requireSources(sources).providers) block("provider_off")
    }

    fun <T> decision(sources: Set<CloudSource>, state: GuardedText, write: () -> T): T {
        requireDecisionConsent(sources)
        requireApproved(state)
        return write()
    }

    fun requireApproved(vararg text: GuardedText) {
        if (text.any { !it.cloudApproved }) block("privacy_not_approved")
    }

    fun requireApprovedMessages(messages: List<AiMessage>) {
        // User text and tool results must pass the privacy guard. A model message may only replay the provider's own
        // turn: no text written on the phone. Unreviewed tool output (show_card) never needs a provider follow-up.
        fun approved(message: AiMessage) = when (message) {
            is AiMessage.User -> message.text.cloudApproved
            is AiMessage.Model -> message.text.isBlank() && message.replay != null
            is AiMessage.ToolResult -> message.approved?.cloudApproved == true
        }
        if (messages.none { it is AiMessage.User } || !messages.all(::approved)) {
            block("privacy_not_approved")
        }
    }

    companion object {
        val automaticProviders = listOf(AiProviderKind.OPENROUTER)
        /** Every collected source, including future sources, requires OpenRouter. */
        fun requiresAutomaticRoute(sources: Set<CloudSource>): Boolean = sources.any {
            it !in setOf(CloudSource.ASK, CloudSource.FOCUS, CloudSource.HOME_STEERING, CloudSource.WEB_RECIPES)
        }
    }

    private fun block(status: String): Nothing {
        report(status)
        throw CloudRequestBlocked(status)
    }
}

internal object CloudEgress {
    @Volatile private var app: Context? = null
    fun attach(context: Context) { app = context.applicationContext }
    val gate = CloudRequestGate({ app?.let(SettingsStore::cloudConsent) ?: CloudConsent() }, report = { status ->
        LumoLog.record(when (status) {
            "consent_off" -> LogEvent.CLOUD_CONSENT_OFF
            "source_off" -> LogEvent.CLOUD_SOURCE_OFF
            "privacy_not_approved" -> LogEvent.CLOUD_UNAPPROVED_CONTENT
            else -> LogEvent.CLOUD_BLOCKED
        })
    })
}
