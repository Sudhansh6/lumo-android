package com.sudhansh6.lumo

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow

internal data class LiveUiState(
    val recording: Boolean,
    val status: String,
    val locked: Boolean,
    val exchanges: List<LiveExchange>,
    val showAiDot: Boolean,
    val speaking: Boolean,
    val error: LiveErrorUi?
)

internal data class LiveErrorUi(val message: String, val action: String = "Retry")

internal fun LiveFailure.liveMessage(provider: AiProviderKind?): String = if (provider != AiProviderKind.OPENAI) message else when (this) {
    LiveFailure.QUOTA -> "OpenAI’s audio quota is exhausted."
    LiveFailure.UNAVAILABLE -> "OpenAI voice is temporarily unavailable."
    LiveFailure.KEY -> "OpenAI rejected the configured key."
    LiveFailure.ACCESS -> "This OpenAI key is not allowed to start Realtime sessions."
    LiveFailure.MODEL -> "This OpenAI key cannot use realtime audio."
    LiveFailure.SETUP, LiveFailure.REJECTED -> "OpenAI voice couldn’t start."
    LiveFailure.CLOSED -> "OpenAI closed the voice session."
    LiveFailure.NETWORK -> "Couldn’t reach OpenAI."
    LiveFailure.RESPONSE -> "OpenAI didn’t send a spoken reply."
    LiveFailure.FORMAT -> "OpenAI sent an unsupported audio format."
    LiveFailure.PROVIDER -> "Add an OpenAI key in Settings › AI."
    else -> message
}

internal fun visibleLiveError(failure: LiveFailure?, locked: Boolean, starting: Boolean): LiveErrorUi? =
    visibleLiveError(failure, locked, starting, null)

internal fun visibleLiveError(failure: LiveFailure?, locked: Boolean, starting: Boolean, provider: AiProviderKind?): LiveErrorUi? =
    failure?.takeUnless { locked || starting }?.let { LiveErrorUi(it.liveMessage(provider), provider?.let { kind -> "Retry ${kind.label}" } ?: "Retry") }

/** Presentation only: marking the model's activity does not control capture or playback. */
internal fun liveStatusShowsAiDot(connection: SpeechConversationState.Connection, turn: SpeechConversationState.Turn, muted: Boolean): Boolean =
    (connection == SpeechConversationState.Connection.STREAMING || connection == SpeechConversationState.Connection.OFFLINE) &&
        (!muted || turn == SpeechConversationState.Turn.WAITING_FOR_REPLY || turn == SpeechConversationState.Turn.PLAYING_REPLY)

@Composable
internal fun LiveScreen(
    state: LiveUiState, provider: AiProviderKind?, level: Float, cards: List<AskCard>, cue: LiveLocalTools.Cue?, muted: Boolean,
    save: Boolean, canTalk: Boolean, starting: Boolean, onStart: () -> Unit, onOffline: () -> Unit,
    onMute: () -> Unit, onSave: (Boolean) -> Unit, onEnd: () -> Unit, onClose: () -> Unit, onCue: () -> Unit,
    onRetry: () -> Unit
) {
    val quiet = LumoComponents.PillVariant.Quiet
    val primary = LumoComponents.PillVariant.Primary
    val secondary = LumoComponents.PillVariant.Secondary
    Column(Modifier.fillMaxSize().background(LumoPalette.Canvas).systemBarsPadding().padding(LumoSpace.inset)) {
        LumoComponents.PillButton("Close", quiet, onClose, Modifier.align(Alignment.End))
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(LumoSpace.inset)) {
            val status = state.error?.message ?: state.status
            if (status.isNotEmpty()) {
                Row(
                    modifier = Modifier.align(Alignment.CenterHorizontally).padding(vertical = LumoSpace.inset),
                    horizontalArrangement = Arrangement.spacedBy(LumoSpace.compact),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (state.showAiDot && state.error == null) LumoComponents.AiDot(
                        label = if (state.speaking) "Lumo is speaking" else "AI active",
                        size = LumoComponents.AiDotSize.Presence,
                        active = true,
                        voiceLevel = level
                    )
                    Text(if (state.recording && !state.locked && provider != null) "$status · ${provider.label}" else status,
                        style = LumoType.footnote, color = LumoPalette.Label2)
                }
            }
            for (exchange in state.exchanges) {
                if (exchange.user.isNotEmpty()) Text(liveTail(exchange.user, 220), style = LumoType.title2,
                    color = LumoPalette.Label2, maxLines = 4, overflow = TextOverflow.Ellipsis)
                if (exchange.model.isNotEmpty()) Text(liveTail(exchange.model, 350), style = LumoType.title1,
                    color = LumoPalette.Label, maxLines = 7, overflow = TextOverflow.Ellipsis)
            }
            cards.take(3).forEach { card ->
                LumoComponents.InsetGroup {
                    Column(Modifier.padding(LumoSpace.inset), verticalArrangement = Arrangement.spacedBy(LumoSpace.compact)) {
                        Text(card.header, style = LumoType.subhead, color = LumoPalette.Label2)
                        card.rows.take(4).forEach { row ->
                            Text(row.title, style = LumoType.body, color = LumoPalette.Label, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            if (row.source.isNotBlank()) Text(row.source, style = LumoType.footnote, color = LumoPalette.Label2,
                                maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
            if (cue != null && !state.locked) LumoComponents.PillButton(when (cue) {
                is LiveLocalTools.Cue.App -> "Open ${cue.title}"
                is LiveLocalTools.Cue.Note -> "Review journal note"
                is LiveLocalTools.Cue.OpenFocus -> "Open ${cue.title}"
            }, quiet, onCue)
        }
        if (state.recording) {
            if (!state.locked) LumoComponents.PillButton(if (save) "Save to journal · On" else "Save to journal · Off",
                quiet, { onSave(!save) }, Modifier.align(Alignment.CenterHorizontally))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(LumoSpace.small)) {
                LumoComponents.PillButton(if (muted) "Unmute" else "Mute", secondary, onMute, Modifier.weight(1f))
                LumoComponents.PillButton("End", primary, onEnd, Modifier.weight(1f))
            }
        } else if (!state.locked) {
            if (!canTalk && provider != null && !starting) Text(
                "Set up ${provider.label} in Settings › AI and allow Agent chats and voice transcripts for ${provider.label} in Privacy.",
                Modifier.padding(vertical = LumoSpace.small), style = LumoType.footnote, color = LumoPalette.Label2
            )
            LumoComponents.PillButton(state.error?.action ?: if (canTalk && provider != null) "Talk with ${provider.label}" else "Set up ${provider?.label ?: "Live"}", primary,
                if (state.error != null) onRetry else onStart, Modifier.fillMaxWidth(), enabled = !starting)
            LumoComponents.PillButton("Use offline", quiet, onOffline, Modifier.align(Alignment.CenterHorizontally), enabled = !starting)
        }
    }
}

