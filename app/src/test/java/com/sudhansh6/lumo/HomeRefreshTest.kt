package com.sudhansh6.lumo

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class HomeRefreshTest {
    @Test fun `notification burst does not cancel the first read and queues only one fresh read`() = runBlocking {
        withTimeout(5_000) {
            val events = Channel<Unit>(Channel.CONFLATED)
            val entered = CompletableDeferred<Unit>()
            val finish = CompletableDeferred<Unit>()
            val refreshed = CompletableDeferred<Unit>()
            var reads = 0
            val collector = launch {
                HomeRefresh.collectInvalidations(events) {
                    reads++
                    if (reads == 1) { entered.complete(Unit); finish.await() }
                    else refreshed.complete(Unit)
                }
            }
            entered.await()
            repeat(5) { events.trySend(Unit) }
            assertEquals(1, reads)
            finish.complete(Unit)
            refreshed.await()
            events.close()
            collector.join()
            assertEquals(2, reads)
        }
    }

    @Test fun `single page scan preserves rooted Spaces and excludes orphan pages`() {
        fun page(id: String, space: String = id, parent: String? = null) =
            NotePage(id, "[Test] Page", parent, 0, space, "[Test] Body", 1, null, "local")
        val root = page("p-test-root")
        val child = page("p-test-child", root.id, root.id)
        val other = page("p-test-other")
        val orphan = page("p-test-orphan", "p-test-missing", "p-test-missing")
        assertEquals(listOf(root, child, other), HomeFloor.spacePages(listOf(root, child, other, orphan)))
    }
}
