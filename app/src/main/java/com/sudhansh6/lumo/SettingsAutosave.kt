package com.sudhansh6.lumo

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Settings save themselves (no Save button). Switches and pickers save at once ([now]); typing saves
 * [DEBOUNCE_MS] after the last key ([soon]), and at once on IME Done, focus loss or leaving ([flush]), so
 * Back never loses a typed key. Each save applies the user's changes, in order, to what is stored now
 * ([load]), so another writer's fields (a connector, a migration) aren't overwritten by this screen's copy.
 * [store] is SettingsStore.write: encrypted. A failed save keeps the changes and retries on the next one.
 */
internal class SettingsSaver(
    private val scope: CoroutineScope,
    private val load: () -> AiSettings,
    private val store: (AiSettings) -> Unit,
    private val debounceMs: Long = DEBOUNCE_MS
) {
    private val pending = mutableListOf<(AiSettings) -> AiSettings>()
    private var timer: Job? = null

    /** Why the last save failed; null once one succeeds. */
    var failure by mutableStateOf<String?>(null)
        private set

    val hasPending: Boolean get() = pending.isNotEmpty()

    fun now(change: (AiSettings) -> AiSettings) {
        pending += change
        flush()
    }

    fun soon(change: (AiSettings) -> AiSettings) {
        pending += change
        timer?.cancel()
        timer = scope.launch {
            delay(debounceMs)
            timer = null
            flush()
        }
    }

    fun flush() {
        timer?.cancel()
        timer = null
        if (pending.isEmpty()) return
        val changes = pending.toList()
        pending.clear()
        runCatching { store(changes.fold(load()) { settings, change -> change(settings) }) }
            .onSuccess { failure = null }
            .onFailure {
                pending.addAll(0, changes)
                failure = "Couldn't save securely: ${it.message ?: it.javaClass.simpleName}. Lumo will retry on the next change."
            }
    }

    /** After "Clear AI settings": drop what hasn't been written. */
    fun discard() {
        timer?.cancel()
        timer = null
        pending.clear()
    }

    companion object {
        const val DEBOUNCE_MS = 600L
    }
}

/** What Settings' pages edit: the shown copy plus its save. [set] for switches and pickers, [type] per key, [commit] on Done or blur. */
internal class SettingsEditor(initial: AiSettings, private val saver: SettingsSaver) {
    var settings by mutableStateOf(initial)
        private set

    fun set(change: (AiSettings) -> AiSettings) {
        settings = change(settings)
        saver.now(change)
    }

    fun type(change: (AiSettings) -> AiSettings) {
        settings = change(settings)
        saver.soon(change)
    }

    fun commit() = saver.flush()

    /** After the store was cleared elsewhere (Clear AI settings). */
    fun reset(to: AiSettings) {
        saver.discard()
        settings = to
    }
}
