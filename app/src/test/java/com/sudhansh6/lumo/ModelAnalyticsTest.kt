package com.sudhansh6.lumo

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ModelAnalyticsTest {
    @get:Rule val tmp = TemporaryFolder()
    private val tag = UsageTag(UsageFeature.HOME, UsageOrigin.PROACTIVE)
    private fun obj(text: String) = Json.parseToJsonElement(text).jsonObject

    @Test fun startsAreLiveAndTerminalIsIdempotentWithMonotonicLatency() {
        var wall = 9000L; var nano = 0L
        val b = CallBook({ wall }, { nano })
        val id = b.begin(UsageProvider.OPENAI, "gpt-4o", tag)
        assertEquals(CallOutcome.RUNNING, b.state.value.calls.single().outcome)
        assertEquals(0, CallSummary(b.state.value.calls).count)
        wall = 0; nano = 2_000_000
        b.end(id, CallOutcome.STOPPED, AiUsage(0)); b.end(id, CallOutcome.OK, AiUsage(200))
        val c = b.state.value.calls.single()
        assertEquals(CallOutcome.STOPPED, c.outcome); assertEquals(2L, c.ms); assertEquals(0, c.usage.promptTokens)
        assertNull(c.usage.outputTokens); assertEquals(tag, c.tag)
    }

    @Test fun ratesRequireKnownOutcomesAndExcludeStopsAndRecoveredStarts() {
        val book = CallBook()
        val orphan = ModelCall(1, 0, UsageProvider.OPENROUTER, "gpt-4o", tag)
        book.restore(listOf(orphan))
        book.end(book.begin(UsageProvider.OPENAI, "gpt-4o", tag), CallOutcome.STOPPED)
        book.begin(UsageProvider.OPENAI, "gpt-4o", tag)
        assertNull(CallSummary(book.state.value.calls).failureRate)
        listOf(CallOutcome.OK, CallOutcome.OK, CallOutcome.ERROR).forEach {
            book.end(book.begin(UsageProvider.OPENAI, "gpt-4o", tag), it)
        }
        val summary = CallSummary(book.state.value.calls)
        assertEquals(5, summary.count)
        assertEquals(3, summary.knownOutcomes)
        assertEquals(2, summary.completed)
        assertEquals(1, summary.failures)
        assertEquals(1, summary.stopped)
        assertEquals(1, summary.interrupted)
        assertEquals(1.0 / 3, checkNotNull(summary.failureRate), 0.001)
    }

    @Test fun partialReportsHavePerFieldCoverageAndNeverAddReasoningTwice() {
        val b = CallBook()
        val counts = listOf(AiUsage.openAi(obj("""{"input_tokens":4,"output_tokens":9,"total_tokens":13,"output_tokens_details":{"reasoning_tokens":7}}""")),
            AiUsage.compatibility(obj("""{"prompt_tokens":0,"completion_tokens":-1}""")), AiUsage())
        counts.forEach { b.end(b.begin(UsageProvider.OPENAI, "gpt-4o", tag), CallOutcome.OK, it) }
        val total = CallSummary(b.state.value.calls)
        assertEquals(ReportedCount(4L, 2), total.count(AiUsage::promptTokens)); assertEquals(ReportedCount(9L, 1), total.count(AiUsage::outputTokens))
        assertEquals(ReportedCount(7L, 1), total.count(AiUsage::thoughtTokens)); assertEquals(ReportedCount(13L, 1), total.count(AiUsage::totalTokens))
        assertEquals(ReportedCount(null, 0), CallSummary(emptyList()).count(AiUsage::promptTokens))
    }

    @Test fun privateBoundedJournalRecoversUnfinishedWithoutInventingTimesAndMergesEarlyStarts() {
        val f = File(tmp.root, "usage.json"); val j = ModelJournal(f); val b = CallBook()
        repeat(CallBook.LIMIT + 4) { b.end(b.begin(UsageProvider.GEMINI, "gemini-3.8-flash", tag), CallOutcome.OK) }
        b.begin(UsageProvider.OPENAI, "sk-secret-private", tag)
        j.save(b.state.value.calls)
        assertEquals(CallBook.LIMIT, j.read().size); assertFalse(f.readText().contains("secret-private"))
        val next = CallBook(); val early = next.begin(UsageProvider.OPENAI, "gpt-4o", tag)
        next.restore(j.read()); next.restore(j.read())
        val orphan = next.state.value.calls.single { it.outcome == CallOutcome.INTERRUPTED }
        assertEquals(CallBook.UNKNOWN_MODEL, orphan.model); assertNull(orphan.ms); assertEquals(AiUsage(), orphan.usage)
        assertEquals(early, next.state.value.calls.single { it.outcome == CallOutcome.RUNNING }.id)
        assertEquals(CallBook.LIMIT + 1, next.state.value.calls.size)
        next.end(early, CallOutcome.OK); assertEquals(CallBook.LIMIT, next.state.value.calls.size)
    }

    @Test fun provenanceSurvivesDispatcherAndIsNeverInWireBodies() = runBlocking {
        assertEquals(UsageOrigin.UNKNOWN, homeUsageTag(GeminiPriority.USER).origin)
        assertEquals(UsageOrigin.BACKGROUND, homeUsageTag(GeminiPriority.NIGHTLY).origin)
        val explicit = withContext(UsageOrigin.USER) { withContext(kotlinx.coroutines.Dispatchers.IO) { homeUsageTag(GeminiPriority.SIGNIFICANT) } }
        assertEquals(UsageOrigin.USER, explicit.origin)
        val req = AiRequest("gpt-4o", "instructions", emptyList(), tag = explicit)
        assertEquals(GeminiStream.body(req.copy(tag = tag)), GeminiStream.body(req))
        assertEquals(OpenAiStream.body(req.copy(tag = tag)), OpenAiStream.body(req))
    }

    @Test fun statusAndRestoredAnalyticsCannotRetainProviderEchoes() {
        val content = "[Test] prompt and response content"
        GeminiStatus.record(GeminiStatus.Result(false, GeminiFailure.BAD_REQUEST, 400, content, 0L, chain = "$content 400"))
        val safe = checkNotNull(GeminiStatus.last.value)
        assertFalse(GeminiStatus.Result::class.java.declaredFields.any { it.name in setOf("line", "detail", "prompt", "response") })
        assertNull(safe.chain)
        assertEquals(CallBook.UNKNOWN_MODEL, safe.model)
        assertFalse(safe.line.contains(content))
        val book = CallBook()
        book.restore(listOf(ModelCall(1, 0, UsageProvider.OPENROUTER, content, tag)))
        assertEquals(CallBook.UNKNOWN_MODEL, book.state.value.calls.single().model)
        assertEquals("meta/muse-ember", CallBook.safeModel("meta/muse-ember"))
        assertEquals("openai/gpt-6.2-sol", CallBook.safeModel("openai/gpt-6.2-sol"))
    }

    @Test fun geminiVoiceIgnoresUnownedFramesAndSnapshotsArentSummed() {
        val b = CallBook(); val t = GeminiVoiceReceipt(b)
        t.frame("gemini-live", false, obj("""{"promptTokenCount":100}""")); assertTrue(b.state.value.calls.isEmpty())
        t.frame("gemini-live", true, obj("""{"promptTokenCount":4,"responseTokenCount":2}"""))
        t.frame("gemini-live", true, obj("""{"responseTokenCount":3}""")); t.end(CallOutcome.OK)
        t.frame("gemini-live", false, obj("""{"responseTokenCount":100}""")); t.end(CallOutcome.ERROR, true)
        t.frame("gemini-live", true, null)
        assertEquals(AiUsage(4, 3), b.state.value.calls.single().usage)
        assertEquals(CallOutcome.OK, b.state.value.calls.single().outcome)
    }
}
