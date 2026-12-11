package com.sudhansh6.lumo

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible

internal object AskWorkImport {
    const val EXAMPLE = "Import a Notion page"

    /** The native action never consumes a page title from chat or from a cloud tool. */
    fun action(text: String, scoped: Boolean): AskLocalActionRegistry.Call? = when {
        text.equals(EXAMPLE, ignoreCase = true) && !scoped -> AskLocalActionRegistry.ImportWork
        text.equals(EXAMPLE, ignoreCase = true) || text.startsWith("$EXAMPLE ", ignoreCase = true) -> AskLocalActionRegistry.GuardedWork
        else -> null
    }
}

internal enum class WorkDestination(val label: String) {
    TAB("Open saved page"), CHOOSE("Choose Notion page"), CONNECT("Connect Notion"), FILE("Choose Markdown file"), REVIEW("Review matching pages"), REPAIR("Check Notion access"), LOAD("Load page")
}

/** Content-free result. Only native review navigation can see candidate IDs; never retained in the transcript. */
internal data class WorkReply(val text: String, val destinations: List<WorkDestination> = emptyList(),
                             val generation: Long = -1, val matches: List<String> = emptyList()) {
    companion object {
        val unsupported = WorkReply("Nothing was imported. To import a page, ask “Import a Notion page” outside a Focus. Enter connection details only in Sources.")
        val direct = WorkReply("Type the import request in Agent on your unlocked phone.")
        val failed = WorkReply("Couldn’t verify a new copy. Check the saved page and try again.", listOf(WorkDestination.TAB))
        fun from(state: WorkState, generation: Long): WorkReply = when (state) {
            WorkState.Disconnected -> WorkReply("Notion isn’t linked. Connect it to read a specific page, or choose a Markdown export.", listOf(WorkDestination.CONNECT, WorkDestination.FILE), generation)
            WorkState.NeedsTitle -> WorkReply("Choose the exact title of the Notion page you want to copy.", listOf(WorkDestination.CHOOSE), generation)
            WorkState.NotFound -> WorkReply("No shared page matches that title. Check its title and access in Notion.", listOf(WorkDestination.REPAIR, WorkDestination.TAB))
            WorkState.AccessLost, WorkState.Mismatch -> WorkReply("Notion access or the page changed. Check the connection and share the exact page before trying again.", listOf(WorkDestination.REPAIR, WorkDestination.TAB))
            WorkState.Locked -> WorkReply("Unlock your phone, then ask again to import the page.")
            WorkState.Disabled -> WorkReply("Private imports are unavailable. Leave Test data mode or check the phone’s read policy, then ask again.")
            WorkState.NotLoaded, WorkState.Failed -> failed
            is WorkState.Ambiguous -> WorkReply("Multiple shared pages have that title. Choose the matching page link.", listOf(WorkDestination.REVIEW), generation, state.ids)
            is WorkState.Saved -> WorkReply(if (state.offline) "Notion couldn’t be reached. The previous copy is still available." else "Saved a read-only copy on this device.", listOf(WorkDestination.TAB))
        }
    }
}

internal fun interface AskWorkReader { suspend fun importPage(): WorkReply }

/** Decide before touching credentials or reading any snapshot; a denied or offline read is never a new copy. */
internal fun importExactWorkPage(generation: Long, blocked: WorkState?, linked: () -> Boolean, load: () -> WorkState): WorkReply =
    WorkReply.from(blocked ?: if (linked()) load() else WorkState.Disconnected, generation)

internal class PhoneWorkReader(private val app: Context) : AskWorkReader {
    override suspend fun importPage(): WorkReply {
        return runInterruptible(Dispatchers.IO) {
            // Do not browse Notion from a model tool or a chat label. Search and refresh are only
            // initiated by the user in the native panel after selecting the exact page title.
            val generation = SavedNotionStore.generation.value
            val status = SavedNotionStore.status(app)
            when (status) {
                WorkState.NotLoaded -> WorkReply.from(WorkState.NeedsTitle, generation)
                is WorkState.Saved -> WorkReply("Open or refresh the saved page on this device.", listOf(WorkDestination.TAB), generation)
                else -> WorkReply.from(status, generation)
            }
        }
    }
}
