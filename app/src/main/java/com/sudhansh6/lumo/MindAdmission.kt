package com.sudhansh6.lumo

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * One bounded queue for short Pi ledger transactions. Browser reads and model exchanges never
 * hold it. Android's durable workers own pending effects; only waiting transactions live here.
 */
internal class MindAdmission {
    enum class Lane { INTERACTIVE, ROUTINE }

    private val monitor = Any()
    private val interactive = ArrayDeque<CompletableDeferred<Unit>>()
    private val routine = ArrayDeque<CompletableDeferred<Unit>>()
    private var active: CompletableDeferred<Unit>? = null
    private var burst = 0

    suspend fun <T> run(lane: Lane, transaction: suspend () -> T): T? {
        val ready = CompletableDeferred<Unit>()
        val first = synchronized(monitor) {
            val queue = if (lane == Lane.INTERACTIVE) interactive else routine
            if (queue.size >= if (lane == Lane.INTERACTIVE) 8 else 16) return null
            queue.addLast(ready)
            promote()
        }
        first?.complete(Unit)
        return try {
            ready.await()
            currentCoroutineContext().ensureActive()
            transaction()
        } finally {
            val next = synchronized(monitor) {
                if (active === ready) active = null
                else {
                    interactive.remove(ready)
                    routine.remove(ready)
                }
                promote()
            }
            next?.complete(Unit)
        }
    }

    /** Called under the monitor; at most three interactive turns pass a waiting routine turn. */
    private fun promote(): CompletableDeferred<Unit>? {
        if (active != null) return null
        val next = when {
            interactive.isNotEmpty() && (routine.isEmpty() || burst < 3) ->
                interactive.removeFirst().also { burst = if (routine.isEmpty()) 0 else burst + 1 }
            routine.isNotEmpty() -> routine.removeFirst().also { burst = 0 }
            else -> null
        }
        active = next
        return next
    }
}
