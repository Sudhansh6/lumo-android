package com.sudhansh6.lumo

import android.content.Context
import android.util.AtomicFile
import java.io.File
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** The working Agent thread is private app state, not a Notes page or an indexed source. */
internal class AskThreadStore(private val context: Context) {
    fun load(): List<AskTurn> = runCatching {
        SettingsStore.decryptContextRecord(file(context).readFully().decodeToString())?.let(AskThreadSnapshot::decode).orEmpty()
    }.getOrDefault(emptyList())

    fun save(turns: List<AskTurn>, scoped: Boolean) {
        val file = file(context)
        val before = file.baseFile.exists()
        val snapshot = AskThreadSnapshot.encode(turns, scoped)
        if (snapshot == null) file.delete() else {
            val bytes = SettingsStore.encryptContextRecord(snapshot).encodeToByteArray()
            val output = file.startWrite()
            try { output.write(bytes); file.finishWrite(output) }
            catch (failure: Exception) { file.failWrite(output); throw failure }
        }
        if (before != (snapshot != null)) LumoBus.publish(CHANGED)
    }

    companion object {
        const val CHANGED = "agent.thread.changed"
        private fun file(context: Context) = AtomicFile(File(context.noBackupFilesDir, "agent-thread-v1"))
        fun available(context: Context): Boolean = !context.phoneLocked() && file(context).baseFile.exists()
    }
}

/** The compact Search panel is an entry aid, not a recurring card on follow-ups. */
internal object AskSearchEntry {
    fun shouldShow(turns: List<AskTurn>, fromLauncherSearch: Boolean = false): Boolean =
        fromLauncherSearch || turns.none { it.role == AskRole.USER }
}

/** Bounded, non-executable transcript. No action payloads, draft text, tool inputs, or private phone turns. */
internal object AskThreadSnapshot {
    @Serializable
    private data class Line(
        val user: Boolean,
        val text: String,
        val search: ArchivedSearch? = null,
        val app: ArchivedAppCue? = null,
        val ui: String = "",
        val allowHistory: Boolean = false,
        val stopped: Boolean = false,
    )

    fun encode(turns: List<AskTurn>, scoped: Boolean): String? {
        val eligible = turns.filterNot { it.phonePrivate || it.role == AskRole.USER && AskPhoneParser.privateText(it.text) }.takeLast(100)
        if (eligible.none { it.role == AskRole.USER }) return null
        val lines = eligible.map { turn ->
            val user = turn.role == AskRole.USER
            val text = if (user) turn.text else buildList {
                if (turn.text.isNotBlank()) add(turn.text)
                turn.card?.let { card ->
                    if (card.header.isNotBlank()) add(card.header)
                    card.rows.forEach { add(listOf(it.title, it.source).filter(String::isNotBlank).joinToString(" · ")) }
                    card.typed?.let { addAll(AskArchive.details(it)) }
                }
                if (turn.state == AskTurnState.FAILED) add(turn.error ?: "Lumo couldn't answer just now.")
            }.joinToString("\n")
            val stopped = turn.stopped || turn.state in setOf(AskTurnState.PENDING, AskTurnState.STREAMING)
            Line(user, text.take(12_000),
                search = turn.archivedSearch.takeIf { user },
                app = if (!user && !stopped) turn.archivedAppCue ?: ArchivedAppCue.from(turn.cue) else null,
                ui = if (!user && !stopped) turn.ui.takeIf { it.length <= 12_000 }.orEmpty() else "",
                allowHistory = !scoped && user && turn.directlySubmitted && !turn.localOnly && !turn.noteAction && !stopped && text.length <= 12_000,
                stopped = stopped)
        }
        return Json.encodeToString(lines)
    }

    fun decode(record: String): List<AskTurn> =
        Json.decodeFromString<List<Line>>(record).takeLast(100).mapIndexed { index, line ->
            AskTurn(index + 1L, if (line.user) AskRole.USER else AskRole.LUMO, line.text,
                ui = line.ui, directlySubmitted = line.allowHistory, localOnly = !line.allowHistory,
                stopped = line.stopped, archived = true, archivedAppCue = line.app?.takeIf(ArchivedAppCue::valid),
                archivedSearch = line.search)
        }
}
