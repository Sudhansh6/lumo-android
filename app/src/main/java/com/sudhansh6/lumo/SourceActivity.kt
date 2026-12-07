package com.sudhansh6.lumo

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/**
 * Live activity while Lumo reads a source (R10, D8): short stage lines from the web reader ("Opening news.ycombinator.com",
 * "Found 30 rows · scrolling for more", "Saved"). In memory in the app process only; never page content, never saved.
 */
internal object SourceActivity {
    data class Run(val lines: List<String> = emptyList(), val running: Boolean = true)
    private const val MAX_LINES = 8
    private val state = MutableStateFlow<Map<String, Run>>(emptyMap())
    val runs: StateFlow<Map<String, Run>> = state

    fun start(ids: Collection<String>) = state.update { runs -> runs + ids.associateWith { Run() } }
    fun step(id: String, line: String) = state.update { runs ->
        val run = runs[id] ?: Run()
        if (run.lines.lastOrNull() == line) runs else runs + (id to run.copy(lines = (run.lines + line).takeLast(MAX_LINES)))
    }
    fun end(ids: Collection<String>) = state.update { runs -> runs + ids.mapNotNull { id -> runs[id]?.let { id to it.copy(running = false) } } }
}
