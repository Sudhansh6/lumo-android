package com.sudhansh6.lumo

import android.webkit.WebViewClient
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WebLinkTest {
    @Test
    fun independentPublicReadersDoNotBlockEachOtherOrShareAWritingScope() = runBlocking {
        withTimeout(3_000) {
            val lane = WebSyncLane()
            val release = CompletableDeferred<Unit>()
            val first = launch(start = CoroutineStart.UNDISPATCHED) {
                lane.scoped("source-a", { true }) { isolated ->
                    assertTrue(isolated)
                    release.await()
                }
            }
            val again = launch(start = CoroutineStart.UNDISPATCHED) {
                lane.scoped("source-a", { false }) { isolated -> assertFalse(isolated) }
            }
            assertFalse(again.isCompleted)
            assertTrue(lane.scoped("source-b", { true }) { it })
            assertFalse(first.isCompleted)
            release.complete(Unit)
            again.join()
        }
    }

    @Test
    fun postSignInReadWaitsForTheOldReadAndStatusWrite() = runBlocking {
        withTimeout(2_000) {
            val lane = WebSyncLane()
            val oldReadCanFinish = CompletableDeferred<Unit>()
            val steps = mutableListOf<String>()
            val old = launch(start = CoroutineStart.UNDISPATCHED) {
                lane.run {
                    steps += "old read"
                    oldReadCanFinish.await()
                    steps += "old status restored"
                }
            }
            val fresh = launch(start = CoroutineStart.UNDISPATCHED) {
                lane.run { steps += "new read after sign-in" }
            }
            assertEquals(listOf("old read"), steps)
            oldReadCanFinish.complete(Unit)
            old.join()
            fresh.join()
            assertEquals(listOf("old read", "old status restored", "new read after sign-in"), steps)
        }
    }

    @Test
    fun busyReaderReportsSkippedOnlyForValidTargets() {
        val first = "w-" + "a".repeat(24)
        val second = "w-" + "b".repeat(24)
        assertEquals(listOf("$first\tSKIPPED\t\t", "$second\tSKIPPED\t\t"),
            skippedWebTargets(listOf(first, "[Test] invalid id", second)))
    }

    @Test
    fun foregroundLoadFailureDoesNotEchoBrowserDiagnostics() {
        assertEquals("The site’s secure connection failed.", WebFailure.signInLoad(WebViewClient.ERROR_FAILED_SSL_HANDSHAKE))
        assertEquals("The page couldn’t load.", WebFailure.signInLoad(-9000))
        assertEquals("The site refused access.", WebFailure.signInHttp(403))
        assertEquals("The site is having problems.", WebFailure.signInHttp(503))
    }
}
