package com.sudhansh6.lumo

import android.content.Context

internal object AskFocus {
    enum class Verb { ADD, ADD_TRIP, RENAME, DELETE, MERGE }

    data class Command(val verb: Verb, val first: String, val second: String = "", val trip: FocusTripScope? = null)

    sealed interface Step {
        data class Choose(val command: Command, val candidates: List<Focus>, val first: Focus? = null) : Step
        data class ConfirmDelete(val focus: Focus) : Step
        data class ConfirmTrip(val title: String, val scope: FocusTripScope) : Step
        data class Apply(val command: Command, val first: Focus? = null, val second: Focus? = null) : Step
        data class Undo(val removal: FocusRemoval) : Step
        data class Message(val text: String) : Step
    }

    private val date = Regex("""\b\d{4}-\d{2}-\d{2}\b""")

    /** Exact names beat variants. Never prefer one fuzzy match over another for an edit. */
    fun matches(title: String, focuses: List<Focus>): List<Focus> {
        fun normalized(value: String) = FocusCollection.normalize(value.removePrefix("[Test] "))
        val key = normalized(title)
        if (key.isBlank()) return emptyList()
        val exact = focuses.filter { normalized(it.title) == key }
        if (exact.isNotEmpty()) return exact
        val words = FocusRules.keywords(title)
        val dates = date.findAll(title).map { it.value }.toSet()
        return focuses.filter { focus ->
            val candidates = FocusRules.keywords(focus.title)
            val candidateDates = date.findAll(focus.title).map { it.value }.toSet()
            candidateDates.containsAll(dates) && (FocusProfiles.sameIntent(title, focus.title) || (words.isNotEmpty() && words.all { needle ->
                candidates.any { candidate -> needle == candidate || oneEditApart(needle, candidate) }
            }))
        }
    }

    private fun oneEditApart(a: String, b: String): Boolean {
        if (minOf(a.length, b.length) < 4 || kotlin.math.abs(a.length - b.length) > 1 || !a.all(Char::isLetter) || !b.all(Char::isLetter)) return false
        val index = a.indices.firstOrNull { it >= b.length || a[it] != b[it] } ?: return b.length == a.length + 1
        return when {
            a.length > b.length -> a.drop(index + 1) == b.drop(index)
            b.length > a.length -> a.drop(index) == b.drop(index + 1)
            a.drop(index + 1) == b.drop(index + 1) -> true
            else -> a.getOrNull(index + 1) == b[index] && b.getOrNull(index + 1) == a[index] && a.drop(index + 2) == b.drop(index + 2)
        }
    }

    fun plan(command: Command, focuses: List<Focus>): Step = when (command.verb) {
        Verb.ADD -> Step.Apply(command)
        Verb.ADD_TRIP -> {
            val title = command.first.trim()
            val trip = command.trip
            val validTitle = title.matches(Regex("""[\p{L}\p{N}][\p{L}\p{M}\p{N} .,'’&-]{1,47}"""))
            if (!validTitle || trip == null || FocusTripScope.validate(trip.destination, trip.start, trip.end) != trip ||
                FocusRules.add(focuses, title, 0L, "trip-preview", trip) == null)
                Step.Message("Use a distinct focus name, a destination, and both dates (up to 45 days apart). Nothing changed.")
            else Step.ConfirmTrip(title, trip)
        }
        else -> pick(command, focuses, command.first)
    }

    private fun pick(command: Command, focuses: List<Focus>, title: String, first: Focus? = null): Step {
        val candidates = matches(title, focuses.filterNot { it.id == first?.id })
        return when (candidates.size) {
            0 -> Step.Message("I couldn't find a focus called “$title”.")
            1 -> resolve(command, focuses, candidates.single(), first)
            else -> Step.Choose(command, candidates, first)
        }
    }

    fun choose(step: Step.Choose, focuses: List<Focus>, id: String): Step {
        val chosen = step.candidates.firstOrNull { it.id == id && it in focuses }
        if (chosen == null || step.first?.let { it !in focuses } == true) return Step.Message("That focus changed. Ask again.")
        return resolve(step.command, focuses, chosen, step.first)
    }

    private fun resolve(command: Command, focuses: List<Focus>, chosen: Focus, first: Focus?): Step = when (command.verb) {
        Verb.DELETE -> Step.ConfirmDelete(chosen)
        Verb.MERGE -> if (first == null) pick(command, focuses, command.second, chosen) else Step.Apply(command, first, chosen)
        else -> Step.Apply(command, chosen)
    }

    /** Keep the planning and confirmation rules testable without Android or cloud. */
    interface Store {
        fun add(title: String): Boolean
        fun addTrip(title: String, trip: FocusTripScope): Boolean = false
        fun rename(focus: Focus, title: String): Boolean
        suspend fun merge(keep: Focus, other: Focus): Boolean
        fun delete(focus: Focus): FocusRemoval?
        fun undo(token: String): Boolean
    }

    suspend fun apply(step: Step, store: Store): Step = when (step) {
        is Step.Apply -> {
            val (verb, first, second) = step.command
            val message = when (verb) {
                Verb.ADD -> if (store.add(first)) "Added “${FocusRules.clean(first)}” to Home." else "Couldn't add that focus. Check for a duplicate or a full list."
                Verb.ADD_TRIP -> "Review the trip before creating its focus."
                Verb.RENAME -> if (step.first != null && store.rename(step.first, second)) "Renamed “${step.first.title}” to “${FocusRules.clean(second)}”." else "Couldn't rename that focus. It may have changed, or that name is already in use."
                Verb.MERGE -> if (step.first != null && step.second != null && store.merge(step.first, step.second)) "Merged “${step.second.title}” into “${step.first.title}”." else "Those focuses changed. Ask again."
                Verb.DELETE -> "Confirm which focus to delete first."
            }
            Step.Message(message)
        }
        else -> step
    }

    fun confirmTrip(step: Step.ConfirmTrip, store: Store): Step = Step.Message(
        if (store.addTrip(step.title, step.scope)) "Added “${step.title}”. Lumo can check eligible saved copies without refreshing connected accounts."
        else "Couldn't add that trip focus. It may duplicate a name or the focus list may be full."
    )

    fun confirm(step: Step.ConfirmDelete, store: Store): Step = store.delete(step.focus)?.let(Step::Undo)
        ?: Step.Message("That focus changed. Ask again.")

    fun undo(step: Step.Undo, store: Store): Step = Step.Message(if (store.undo(step.removal.token))
        "Restored “${step.removal.focus.title}”." else "Undo is no longer available.")

    fun deviceStore(context: Context): Store = object : Store {
        override fun add(title: String) = FocusStore.add(context, title)
        override fun addTrip(title: String, trip: FocusTripScope) = FocusStore.addTrip(context, title, trip)
        override fun rename(focus: Focus, title: String) = FocusStore.rename(context, focus.id, title, expectedTitle = focus.title)
        override suspend fun merge(keep: Focus, other: Focus) = FocusRuntime.resolveRelated(context, keep.id, other.id, combine = true, manual = true, expected = keep to other)
        override fun delete(focus: Focus) = FocusStore.removeWithUndo(context, focus.id, expectedTitle = focus.title)
        override fun undo(token: String) = FocusStore.undoDelete(context, token)
    }
}
