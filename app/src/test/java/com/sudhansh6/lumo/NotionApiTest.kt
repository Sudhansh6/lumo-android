package com.sudhansh6.lumo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException

/** Rate limiting and backoff on a fake clock and transport: no network, no token. */
class NotionApiTest {
    private var now = 1_000_000L
    private val sleeps = mutableListOf<Long>()
    private val sleep: (Long) -> Unit = { sleeps += it; now += it }
    private fun limiter() = NotionRateLimiter(334, { now }, sleep)
    private val ok = NotionResponse(200, """{"object":"user","id":"u"}""")

    @Test fun requestsArePacedUnderThreePerSecond() {
        val sent = mutableListOf<Long>()
        val client = NotionClient({ _, _, _ -> sent += now; ok }, limiter(), sleep)
        repeat(10) { client.call("GET", "/v1/users/me") }
        assertEquals(10, sent.size)
        sent.zipWithNext().forEach { (a, b) -> assertTrue("${b - a} ms apart", b - a >= 334) }
        assertTrue("≤ 3 per second", (sent.last() - sent.first()) >= 9 * 334)
    }

    @Test fun tooManyRequestsWaitsForRetryAfter() {
        val sent = mutableListOf<Long>()
        val replies = ArrayDeque(listOf(NotionResponse(429, """{"code":"rate_limited","message":"slow down"}""", retryAfterSeconds = 2.0), ok))
        val client = NotionClient({ _, _, _ -> sent += now; replies.removeFirst() }, limiter(), sleep)
        client.call("GET", "/v1/users/me")
        assertEquals(2, sent.size)
        assertTrue("waited Retry-After", sent[1] - sent[0] >= 2000)
    }

    @Test fun serverErrorsBackOffExponentially() {
        val replies = ArrayDeque(listOf(NotionResponse(502, ""), NotionResponse(503, ""), NotionResponse(409, """{"code":"conflict_error","message":"retry"}"""), ok))
        val client = NotionClient({ _, _, _ -> replies.removeFirst() }, NotionRateLimiter(0, { now }, sleep), sleep)
        client.call("GET", "/v1/users/me")
        assertEquals(listOf(1000L, 2000L, 4000L), sleeps.filter { it >= 1000 })
    }

    @Test fun offlineFailsWithTheRealCauseAfterRetries() {
        val client = NotionClient({ _, _, _ -> throw IOException("Unable to resolve host api.notion.com") }, NotionRateLimiter(0, { now }, sleep), sleep)
        try { client.call("GET", "/v1/users/me"); fail() } catch (e: NotionException) {
            assertEquals(0, e.status)
            assertEquals("Network: Unable to resolve host api.notion.com", e.reason)
        }
        assertEquals(5, client.requests)
    }

    @Test fun clientErrorsFailAtOnceWithNotionsMessage() {
        var calls = 0
        val client = NotionClient({ _, _, _ -> calls++; NotionResponse(401, """{"object":"error","status":401,"code":"unauthorized","message":"API token is invalid."}""") }, limiter(), sleep)
        try { client.call("GET", "/v1/users/me"); fail() } catch (e: NotionException) {
            assertEquals(1, calls)
            assertEquals("unauthorized", e.code)
            assertTrue(e.reason, e.reason.contains("Paste a new internal integration token"))
        }
        val shared = NotionException(404, "object_not_found", "Could not find block with ID: x.")
        assertTrue(shared.reason, shared.reason.contains("Share it with the integration"))
    }

    @Test fun appendUsesPositionAndFallsBackToAfter() {
        val bodies = mutableListOf<String>()
        val replies = ArrayDeque(listOf(
            NotionResponse(400, """{"code":"validation_error","message":"body.position should be not present"}"""),
            NotionResponse(200, """{"results":[{"id":"n1"}]}"""),
        ))
        val client = NotionClient({ _, _, body -> bodies += body.orEmpty(); replies.removeFirst() }, NotionRateLimiter(0, { now }, sleep), sleep)
        val made = client.append("parent", listOf(kotlinx.serialization.json.buildJsonObject { }), NotionPosition.After("prev"))
        assertEquals(listOf("n1"), made.map { it.str("id") })
        assertTrue(bodies[0], bodies[0].contains("\"position\"") && bodies[0].contains("after_block"))
        assertTrue(bodies[1], bodies[1].contains("\"after\":\"prev\"") && !bodies[1].contains("position"))
    }
}
