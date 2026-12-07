package com.sudhansh6.lumo

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

/** Settings diagnostics and provider settings share the real operation state, including overlapping taps. */
@Composable
internal fun BrainRunRow(title: String, onRun: () -> Unit) {
    val state by BrainRunner.state.collectAsState()
    SettingActionRow(title, if (state.phase.running) "Running…" else "Run", onClick = onRun)
    val line = state.phase.line ?: "No Home refresh in this session."
    val finishedAt = state.finishedAt?.let { " · ${HomeRefresh.time(it)}" }.orEmpty()
    SettingsFootnote(line + finishedAt, LumoPalette.Label2)
    state.detail?.let { SettingsFootnote(it, LumoPalette.Label2) }
}

/** Home's one quiet line when its last run failed (or while a forced run is going), with Retry. Nothing otherwise. */
@Composable
internal fun HomeCloudLine(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val state by BrainRunner.state.collectAsState()
    val running = state.phase.running
    if (!state.manual || (!running && state.phase != BrainRunState.FAILED)) return
    val text = state.phase.line ?: return
    Row(modifier.padding(horizontal = LumoSpace.inset), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(LumoSpace.small)) {
        Text(text, Modifier.weight(1f, fill = false), style = LumoType.footnote, color = LumoPalette.Label2, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (!running) {
            LumoComponents.PillButton("Retry", LumoComponents.PillVariant.Quiet, { HomeRefresh.runNow(context) })
        }
    }
}

internal enum class BrainRunState(val line: String? = null) {
    IDLE, RUNNING("Refreshing Home…"), ALREADY_RUNNING("Home is already refreshing."),
    FINISHED("Finished refreshing Home."), FRESH("Home is already up to date."),
    NO_GENERATED_CARDS("The model had nothing new to add. Home kept its current cards."),
    LOCKED("Unlock your phone to refresh Home."),
    CONSENT_OFF("Cloud AI is off. Home stayed on this phone."),
    NO_SOURCE("No Home sources are allowed in Cloud AI."),
    NO_PERMISSION("Lumo doesn’t have permission to read the selected sources."),
    NO_PROVIDER("No configured Home provider is allowed in Cloud AI."),
    NO_APPROVED_ITEMS("No recent items passed the privacy check for a cloud summary."),
    CLOUD_BLOCKED("Cloud AI blocked this refresh. Home kept its last view."),
    NO_MODEL("Choose a Home provider with a key and model in Settings."),
    APPROVAL_REQUIRED("Updating Home needs approval."),
    FAILED("Home couldn’t refresh. Try again."), STOPPED("The refresh stopped before it finished.");

    val running get() = this == RUNNING || this == ALREADY_RUNNING
}

/** One in-process owner for foreground calls and workers. Overlap never waits to start a second run. */
internal data class BrainRefreshStatus(val phase: BrainRunState = BrainRunState.IDLE, val detail: String? = null,
    val manual: Boolean = false, val finishedAt: Long? = null)

internal class BrainRunGate {
    private val current = MutableStateFlow(BrainRefreshStatus())
    val state = current.asStateFlow()

    fun detail(line: String) = synchronized(this) {
        if (current.value.phase.running) current.value = current.value.copy(detail = line)
    }

    suspend fun run(origin: UsageOrigin, work: suspend () -> BrainRunState): BrainRunState {
        synchronized(this) {
            if (current.value.phase.running) {
                if (origin == UsageOrigin.USER) current.value = current.value.copy(phase = BrainRunState.ALREADY_RUNNING, manual = true)
                return BrainRunState.ALREADY_RUNNING
            }
            current.value = BrainRefreshStatus(BrainRunState.RUNNING, manual = origin == UsageOrigin.USER)
        }
        var result = BrainRunState.FAILED
        try {
            result = withContext(origin) { work() }
            return result
        } catch (cancelled: CancellationException) {
            result = BrainRunState.STOPPED
            throw cancelled
        } finally {
            synchronized(this) {
                val progress = current.value
                val detail = progress.detail.takeIf { result in setOf(BrainRunState.FINISHED, BrainRunState.FAILED, BrainRunState.NO_GENERATED_CARDS) }
                current.value = BrainRefreshStatus(result, detail, progress.manual, System.currentTimeMillis())
            }
        }
    }
}
