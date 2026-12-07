package com.sudhansh6.lumo

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.runInterruptible
import java.util.Locale

internal object AskWorkImport { const val EXAMPLE = "Import Glean work stuff" }

internal enum class WorkDestination(val label: String) {
    TAB("Open Glean-Work"), CONNECT("Connect Notion"), FILE("Choose Markdown file"), REVIEW("Review matching pages"), REPAIR("Check Notion access"), LOAD("Load page")
}

/** Content-free result. Only native review navigation can see candidate IDs; never retained in the transcript. */
internal data class WorkReply(val text: String, val destinations: List<WorkDestination> = emptyList(),
                             val generation: Long = -1, val matches: List<String> = emptyList()) {
    companion object {
        val unsupported = WorkReply("Nothing was imported. To copy just Glean day-to-day, ask “Import Glean work stuff” outside a Focus. Enter connection details only in Sources.")
        val direct = WorkReply("Type the import request in Ask on your unlocked phone.")
        val failed = WorkReply("Couldn’t verify a new copy. Check Glean-Work and try again.", listOf(WorkDestination.TAB))
        fun from(state: WorkState, generation: Long): WorkReply = when (state) {
            WorkState.Disconnected -> WorkReply("Notion isn’t linked. Connect it to read Glean day-to-day, or choose that page’s Markdown export.", listOf(WorkDestination.CONNECT, WorkDestination.FILE), generation)
            WorkState.NotFound -> WorkReply("No shared page is named Glean day-to-day. Share that page with the Notion connection, then ask again.", listOf(WorkDestination.REPAIR, WorkDestination.TAB))
            WorkState.AccessLost, WorkState.Mismatch -> WorkReply("Notion access or the page changed. Check the connection and share the exact page before trying again.", listOf(WorkDestination.REPAIR, WorkDestination.TAB))
            WorkState.Locked -> WorkReply("Unlock your phone, then ask again to import the page.")
            WorkState.Disabled -> WorkReply("Private imports are unavailable. Leave Test data mode or check the phone’s read policy, then ask again.")
            WorkState.NotLoaded, WorkState.Failed -> failed
            is WorkState.Ambiguous -> WorkReply("More than one shared page is named Glean day-to-day. Choose the matching page link in Glean-Work.", listOf(WorkDestination.REVIEW), generation, state.ids)
            is WorkState.Saved -> WorkReply(if (state.offline) "Notion couldn’t be reached. The previous copy is still in Glean-Work." else "Saved a read-only copy of Glean day-to-day in Glean-Work.", listOf(WorkDestination.TAB))
        }
    }
}

internal fun interface AskWorkReader { suspend fun importPage(): WorkReply }

/** Decide before touching credentials or reading any snapshot; a denied or offline read is never a new copy. */
internal fun importExactWorkPage(generation: Long, blocked: WorkState?, linked: () -> Boolean, load: () -> WorkState): WorkReply =
    WorkReply.from(blocked ?: if (linked()) load() else WorkState.Disconnected, generation)

internal class PhoneWorkReader(private val app: Context) : AskWorkReader {
    override suspend fun importPage(): WorkReply {
        val job = currentCoroutineContext()
        return runInterruptible(Dispatchers.IO) {
            val generation = GleanWorkStore.generation.value
            importExactWorkPage(generation, GleanWorkStore.blocked(app), { NotionStore.workLinked(app) }) {
                GleanWorkStore.pull(app, generation, active = { job.isActive })
            }
        }
    }
}
