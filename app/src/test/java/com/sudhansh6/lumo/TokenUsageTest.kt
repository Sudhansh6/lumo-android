package com.sudhansh6.lumo

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

/** SET-1: the developer view's usage ledger. */
class TokenUsageTest {
    private val zone: ZoneId = ZoneOffset.UTC
    private val day = 86_400_000L
    private val t0 = LocalDate.of(2026, 11, 19).atStartOfDay(zone).toInstant().toEpochMilli() + 3_600_000L

    private fun call(at: Long, model: String = "gemini-flash", p: Int = 100, c: Int = 20, ok: Boolean = true) =
        UsageCall(at, model, "generate", p, c, 900, ok)

    @Test
    fun totalsByDayAndModel() {
        val ledger = listOf(
            call(t0), call(t0 + 60_000, p = 300, c = 40), call(t0, model = "gemini-pro", p = 1_000, c = 200),
            call(t0 - 3 * day), call(t0 - 10 * day), call(t0, ok = false, p = 0, c = 0)
        ).fold(UsageLedger()) { l, c -> l.add(c, zone) }
        val today = LocalDate.of(2026, 11, 19)

        assertEquals(UsageTotals(requests = 4, failures = 1, promptTokens = 1_400, completionTokens = 260), ledger.total(today, 1))
        assertEquals(5, ledger.total(today, 7).requests)
        assertEquals(6, ledger.total(today, 30).requests)
        // Busiest model first.
        assertEquals(listOf("gemini-pro", "gemini-flash"), ledger.byModel(today, 1).map { it.first })
        assertEquals(4, ledger.byModel(today, 7).first { it.first == "gemini-flash" }.second.requests)
    }

    @Test
    fun keepsThirtyDaysAndTheLastTwentyCalls() {
        val ledger = (0 until 40).fold(UsageLedger()) { l, i -> l.add(call(t0 - (39 - i) * day), zone) }
        assertEquals(UsageLedger.KEEP_DAYS, ledger.days.size)
        assertEquals(UsageLedger.RECENT, ledger.recent.size)
        assertEquals(t0, ledger.recent.first().atMillis) // newest first
    }

    @Test
    fun roundTripsAndHoldsNoText() {
        val ledger = UsageLedger().add(call(t0), zone)
        val json = Json.encodeToString(UsageLedger.serializer(), ledger)
        assertEquals(ledger, Json.decodeFromString(UsageLedger.serializer(), json))
        // Only counts, model names and operations: nothing a prompt said.
        assertEquals(setOf("days", "recent"), Json.parseToJsonElement(json).let { (it as kotlinx.serialization.json.JsonObject).keys })
    }

    @Test fun persistedUsageAcceptsMetadataNotContent() {
        TokenUsage.reset()
        TokenUsage.record("[Test] prompt text", "[Test] response text", promptTokens = 2, completionTokens = 1)
        val row = TokenUsage.ledger.value.recent.single()
        assertEquals(CallBook.UNKNOWN_MODEL, row.model)
        assertEquals("request", row.operation)
        assertEquals(2, row.promptTokens)
        TokenUsage.reset()
    }

    @Test
    fun text() {
        assertEquals("950", UsageText.tokens(950))
        assertEquals("8.4k", UsageText.tokens(8_400))
        assertEquals("1k", UsageText.tokens(1_000))
        assertEquals("120k", UsageText.tokens(120_400))
        assertEquals("1.2M", UsageText.tokens(1_234_567))
        assertEquals("No calls", UsageText.summary(UsageTotals()))
        assertEquals("2 calls · 1.4k in · 260 out · 1 failed", UsageText.summary(UsageTotals(2, 1, 1_400, 260)))
        assertEquals("100 in · 20 out · 900 ms", UsageText.call(call(t0)))
        assertEquals("failed · 900 ms", UsageText.call(call(t0, ok = false)))
        assertEquals("no token report · 1.5 s", UsageText.call(UsageCall(t0, "embed-model", "embed", latencyMs = 1_500)))
    }
}
