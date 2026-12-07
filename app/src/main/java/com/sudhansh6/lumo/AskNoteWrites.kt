package com.sudhansh6.lumo

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDate

/** Ordered local action dispatch. Parsing never executes a tool. Each owner receives a typed call, never UI text. */
internal object AskLocalActionRegistry {
    sealed interface Call
    data class Notes(val request: AskNoteIntent) : Call
    data class FocusEdit(val command: AskFocus.Command) : Call
    data object Memory : Call
    data object ImportWork : Call
    data object GuardedWork : Call
    data class Level(val intent: LevelIntent) : Call
    data class Phone(val intent: AskPhoneIntent) : Call
    data class TripBoundary(val message: String) : Call
    data class PlanTrip(val trip: AskTrip) : Call


}

internal interface AskNoteClient {
    suspend fun prepare(request: AskNoteIntent): NoteWritePlan
    suspend fun apply(proposal: NoteWriteProposal, retry: Boolean): NoteWriteState
}

/** The phone adapter is the only executor. Notes owns persistence and index updates, never the Ask renderer. */
internal class PhoneNoteWrites(private val app: Context) : AskNoteClient, NoteWriteStore {
    override fun unlocked() = FocusRuntime.unlocked(app)
    override fun today(): LocalDate = LocalDate.now()
    override fun day(date: LocalDate) = NoteStore.reviewedDay(app, date)
    override fun appendDay(date: LocalDate, before: String, content: String) =
        unlocked() && date == today() && NoteStore.appendReviewedDay(app, date, before, content)
    override fun pages() = NoteStore.allPages(app)
    override fun mappedIds(): Set<String> {
        check(!NotionStore.running)
        return NotionStore.mappedPageIds(app) + listOfNotNull(NotesShown.page) // The open editor can hold unsaved text.
    }
    override fun save(page: NotePage, create: Boolean) {
        check(unlocked() && !NotionStore.running)
        if (create) {
            // importPages is the safe local put used by the existing reviewed evidence-save path.
            check(page.source == NOTE_WRITE_SOURCE && !File(app.filesDir, "pages/${page.id}.md").exists())
            check(NoteStore.importPages(app, listOf(page)).added == 1)
        } else check(NoteStore.savePageBody(app, page.id, page.body, reviewedLocalOnly = true) != null)
    }
    override suspend fun prepare(request: AskNoteIntent) = withContext(Dispatchers.IO) {
        synchronized(NoteStore) {
            val result = NoteWriteTool.plan(this@PhoneNoteWrites, request)
            if (unlocked()) result else NoteWritePlan.Message(NoteWriteTool.LOCKED)
        }
    }
    override suspend fun apply(proposal: NoteWriteProposal, retry: Boolean) = withContext(Dispatchers.IO) {
        synchronized(NoteStore) { NoteWriteTool.apply(this@PhoneNoteWrites, proposal, retry) }
    }
}

/** Session-only review. Buttons carry just the current reply id, never supplied text or a mutable target. */
internal class AskNoteWrites {
    private var review by mutableStateOf<Pair<Long, NoteWriteReview>?>(null)
    fun at(id: Long) = review?.takeIf { it.first == id }?.second
    fun forget() { review = null }

    fun supersede(report: (Long, String) -> Unit) {
        review?.let { (id, value) -> if (value.state in actionable) report(id, cancelledText(value)) }
        forget()
    }
    fun show(id: Long, result: NoteWritePlan): String {
        return when (result) {
            is NoteWritePlan.Message -> result.text
            is NoteWritePlan.Question -> result.text
            is NoteWritePlan.Review -> {
                review = id to result.value
                val p = result.value.proposal
                val op = if (p.operation == NoteWriteOperation.CREATE) "Create" else "Append to"
                "$op ${p.target.label}\n\n${p.content}"
            }
        }
    }
    private fun cancelledText(review: NoteWriteReview) = if (review.unverifiedAttempt) "Save not verified. Check Notes." else "Note not applied."
    fun cancel(id: Long): String? {
        val old = at(id)?.takeIf { it.state in actionable } ?: return null
        forget(); return cancelledText(old)
    }
    fun begin(id: Long): NoteWriteReview? {
        val old = at(id)?.takeIf { it.state in actionable } ?: return null
        review = id to old.copy(state = NoteWriteState.APPLYING)
        return old
    }
    fun finish(id: Long, state: NoteWriteState): String? {
        val old = at(id)?.takeIf { it.state == NoteWriteState.APPLYING } ?: return null
        review = id to old.copy(state = state, unverifiedAttempt = old.unverifiedAttempt || state == NoteWriteState.FAILED)
        return when (state) {
            NoteWriteState.SAVED -> "Saved to ${old.proposal.target.label}."
            NoteWriteState.STALE -> "The destination changed. Ask again to review the current note."
            else -> null // Retain the original preview for a safe retry.
        }
    }
    companion object { private val actionable = setOf(NoteWriteState.REVIEW, NoteWriteState.FAILED, NoteWriteState.LOCKED) }
}
