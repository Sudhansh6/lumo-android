package com.sudhansh6.lumo

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneOffset
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch

class GeminiFailoverTest {
    private val reports = CopyOnWriteArrayList<GeminiStatus.Result>()
    private val sleeps = CopyOnWriteArrayList<Long>()
    private fun <T> call(models: List<String>, background: Boolean = false, request: (String) -> T): T =
        GeminiFailover.call(models, background, report = { reports += it }, now = { 1_000L }, sleep = { sleeps += it }, log = { }, request = request)

    @Test fun overloadedModelFailsOverAtOnceInTheSameRequest() {
        val tried = mutableListOf<String>()
        val answer = call(listOf("gemini-test-pro", "gemini-test-flash")) { model ->
            tried += model
            if (model == "gemini-test-pro") throw ProviderHttpException(503, retryAfterMillis = 30_000L) else "[Test] ok"
        }
        assertEquals("[Test] ok", answer)
        assertEquals(listOf("gemini-test-pro", "gemini-test-flash"), tried)
        assertTrue(sleeps.isEmpty()) // a user request never waits
        assertEquals("Gemini: overloaded (503)", reports.first().line)
        assertTrue(reports.last().ok)
    }

    @Test fun noClientCapEveryRequestGoesOut() {
        // A thousand calls in a row: nothing local blocks any of them.
        repeat(1000) { assertEquals("[Test] $it", call(listOf("gemini-test-flash")) { _ -> "[Test] $it" }) }
    }

    @Test fun anEarlierFailureNeverBlocksTheNextUserRequest() {
        assertThrows(GeminiCallFailed::class.java) { call(listOf("gemini-test-flash")) { throw ProviderHttpException(429, 3_600_000L, dailyQuota = true) } }
        assertEquals("[Test] again", call(listOf("gemini-test-flash")) { "[Test] again" })
    }

    @Test fun badKeyStopsWithoutTryingOtherModels() {
        val tried = mutableListOf<String>()
        val failed = assertThrows(GeminiCallFailed::class.java) {
            call(listOf("gemini-a", "gemini-b")) { model -> tried += model; throw ProviderHttpException(401, null) }
        }
        assertEquals(listOf("gemini-a"), tried)
        assertEquals(GeminiFailure.KEY_INVALID, failed.failure)
        assertEquals("Gemini: key invalid (401)", failed.line)
    }

    @Test fun backgroundWaitsOutTheServersShortRetryOnceUserNever() {
        var calls = 0
        val answer = call(listOf("gemini-a"), background = true) { calls++; if (calls == 1) throw ProviderHttpException(429, 20_000L) else "[Test] later" }
        assertEquals("[Test] later", answer)
        assertEquals(listOf(20_000L), sleeps)
        sleeps.clear()
        assertThrows(GeminiCallFailed::class.java) { call(listOf("gemini-a"), background = true) { throw ProviderHttpException(429, 3_600_000L) } }
        assertTrue(sleeps.isEmpty()) // longer than two minutes: show it, don't sleep on it
        assertThrows(GeminiCallFailed::class.java) { call(listOf("gemini-a")) { throw ProviderHttpException(429, 5_000L) } }
        assertTrue(sleeps.isEmpty())
    }

    @Test fun a429sDetailsAreTheTruthRetryDelayDailyAndTier() {
        val body = """{"error":{"code":429,"message":"[Test] quota","details":[
            {"@type":"type.googleapis.com/google.rpc.QuotaFailure","violations":[{"quotaMetric":"generativelanguage.googleapis.com/generate_content_free_tier_requests","quotaId":"GenerateRequestsPerDayPerProjectPerModel-FreeTier"}]},
            {"@type":"type.googleapis.com/google.rpc.RetryInfo","retryDelay":"37s"}]}}"""
        val error = GeminiClient.httpError(429, null, body)
        assertEquals(37_000L, error.retryAfterMillis)
        assertTrue(error.dailyQuota)
        assertEquals(true, error.freeTier)
        assertEquals(GeminiFailure.DAILY_QUOTA, GeminiFailover.classify(error))
        val paid = GeminiClient.httpError(429, "12", """{"error":{"details":[{"violations":[{"quotaId":"GenerateRequestsPerMinutePerProjectPerModel"}]}]}}""")
        assertEquals(12_000L, paid.retryAfterMillis) // Retry-After header wins
        assertEquals(false, paid.freeTier)
        assertEquals(GeminiFailure.RATE_LIMITED, GeminiFailover.classify(paid))
        assertNull(GeminiClient.httpError(503, null, "[Test] busy").freeTier)
    }

    @Test fun fallbacksComeFromWhatTheKeyCanUse() {
        val available = listOf("gemini-4-hydrogen", "gemini-3.8-flash", "gemini-3.8-flash-lite", "gemini-3.8-flash-image", "gemini-3.5-flash", "gemini-embedding-2", "gemini-3.8-flash-live")
        assertEquals(listOf("gemini-4-hydrogen", "gemini-3.8-flash", "gemini-3.8-flash-lite"), GeminiModelPlan.candidates("gemini-4-hydrogen", available))
        assertEquals(listOf("gemini-3.8-flash", "gemini-3.8-flash-lite", "gemini-3.5-flash"), GeminiModelPlan.homeCandidates("gemini-4-hydrogen", available))
        // Not fetched yet: the configured model alone (plus the built-in Hydrogen fallbacks).
        assertEquals(listOf("mock-chat"), GeminiModelPlan.candidates("mock-chat", emptyList()))
    }

    @Test fun settingsStatusLineShowsResultTimeAndCodeOnly() {
        val utc = ZoneOffset.UTC
        val at = 1_763_560_920_000L // 2025-11-19 14:02 UTC
        assertEquals("Working · 14:02 · HTTP 200", HomeRefresh.statusLine(GeminiStatus.Result.ok("gemini-test-flash", at), at, utc))
        val limited = GeminiStatus.Result(false, GeminiFailure.RATE_LIMITED, 429, "gemini-test-flash", at, at + 180_000L)
        assertEquals("Rate-limited until 14:05 · HTTP 429", HomeRefresh.statusLine(limited, at, utc))
        val key = GeminiStatus.Result(false, GeminiFailure.KEY_INVALID, 401, "gemini-test-flash", at)
        assertEquals("Key invalid · 14:02 · HTTP 401", HomeRefresh.statusLine(key, at, utc))
        assertEquals("No requests yet", HomeRefresh.statusLine(null))
    }

    @Test fun backgroundQueueRunsHigherPriorityFirst() = runBlocking {
        val queue = GeminiRequestQueue(CoroutineScope(Dispatchers.IO))
        val order = CopyOnWriteArrayList<String>()
        val gate = CountDownLatch(1)
        val first = async(Dispatchers.IO) { queue.submit("a", GeminiPriority.NIGHTLY) { gate.await(); order += "running" } }
        delay(100)
        val nightly = async(Dispatchers.IO) { queue.submit("b", GeminiPriority.NIGHTLY) { order += "nightly" } }
        delay(50)
        val significant = async(Dispatchers.IO) { queue.submit("c", GeminiPriority.SIGNIFICANT) { order += "significant" } }
        delay(50)
        gate.countDown()
        first.await(); nightly.await(); significant.await()
        assertEquals(listOf("running", "significant", "nightly"), order)
    }

    @Test fun aStaleListWithoutFlashModelsStillFallsBack() {
        val stale = listOf("gemini-4-hydrogen", "gemini-embedding-2")
        assertEquals(listOf("gemini-4-hydrogen", "gemini-3.8-flash", "gemini-3.5-flash"), GeminiModelPlan.candidates("gemini-4-hydrogen", stale))
        assertEquals(listOf("gemini-3.8-flash", "gemini-3.5-flash"), GeminiModelPlan.homeCandidates("gemini-4-hydrogen", stale))
        assertEquals(listOf("gemini-3.8-flash", "gemini-3.5-flash"), GeminiModelPlan.candidates("gemini-3.8-flash", emptyList()))
    }

    @Test fun everyAttemptGetsACloudLineAndTheChainIsKept() {
        val lines = mutableListOf<CloudLine>()
        var t = 0L
        val answer = GeminiFailover.call(listOf("gemini-a", "gemini-b"), background = false, report = { reports += it }, now = { 1L }, sleep = { },
            log = { lines += it }, clock = { t += 7; t }) { model -> if (model == "gemini-a") throw ProviderHttpException(503, null) else "[Test] ok" }
        assertEquals("[Test] ok", answer)
        assertEquals(listOf(Triple("gemini-a", 503, true), Triple("gemini-b", 200, false)), lines.map { Triple(it.model, it.status, it.failed) })
        assertTrue(lines.all { it.latencyMs == 7L && it.provider == AiProviderKind.GEMINI })
        assertEquals("gemini-a 503 → gemini-b 200", reports.last().chain)
    }

    @Test fun accessDenied403IsNotABadKeyAndStopsWithoutASecondModel() {
        val body = """{"error":{"code":403,"message":"[Test] Permission denied.","status":"PERMISSION_DENIED",
            "details":[{"@type":"type.googleapis.com/google.rpc.ErrorInfo","reason":"ACCESS_DENIED"}]}}"""
        val tried = mutableListOf<String>()
        val failed = assertThrows(GeminiCallFailed::class.java) {
            call(listOf("gemini-a", "gemini-b")) { model -> tried += model; throw GeminiClient.httpError(403, null, body) }
        }
        assertEquals(listOf("gemini-a"), tried) // hard 403: no second model, no wait
        assertTrue(sleeps.isEmpty())
        assertEquals(GeminiFailure.ACCESS_DENIED, failed.failure)
        assertEquals("Gemini: access denied (403). Check this key's project and Gemini API access in Google AI Studio" +
            " — PERMISSION_DENIED · ACCESS_DENIED: [Test] Permission denied.", failed.line)
        assertEquals("Access denied · 00:00 · HTTP 403", HomeRefresh.statusLine(reports.last().copy(atMillis = 0L), 0L, java.time.ZoneOffset.UTC))
        // Ask's direct mapping says the same thing.
        assertEquals("Gemini: access denied (403). Check this key's project and Gemini API access in Google AI Studio.",
            AiErrors.http(AiProviderKind.GEMINI, 403).message)
    }

    @Test fun onlyAnExplicitSignalMeansTheKeyIsInvalid() {
        val explicit = """{"error":{"code":400,"status":"INVALID_ARGUMENT","message":"[Test] API key not valid.","details":[{"reason":"API_KEY_INVALID"}]}}"""
        assertEquals(GeminiFailure.KEY_INVALID, GeminiFailover.classify(GeminiClient.httpError(400, null, explicit)))
        assertEquals(GeminiFailure.KEY_INVALID, GeminiFailover.classify(GeminiClient.httpError(403, null, explicit.replace("400", "403"))))
        assertEquals(GeminiFailure.KEY_INVALID, GeminiFailover.classify(ProviderHttpException(401, null)))
        assertEquals(GeminiFailure.ACCESS_DENIED, GeminiFailover.classify(ProviderHttpException(403, null)))
        assertEquals(AiErrorKind.AUTH, AiErrors.http(AiProviderKind.GEMINI, 400, error = ApiErrorBody.parse(explicit)).kind)
    }
}
