package com.sudhansh6.lumo

import org.junit.Assert.*
import org.junit.Test
import java.math.BigDecimal
import java.time.Instant
import java.time.ZoneId

/** [Test] invented rates and instants only; no phone, network or model in the Answers contract. */
class AnswersTest {
    private val now = Instant.parse("2026-03-08T07:30:00Z")
    private val rates = AnswerCurrency.parse("""[
        {"base":"USD","quote":"QAR","rate":4,"date":"2026-03-07"},
        {"base":"USD","quote":"EUR","rate":0.8,"date":"2026-03-06"},
        {"base":"USD","quote":"INR","rate":80,"date":"2026-03-07"}
    ]""", now)
    private fun decimal(expected: String, actual: BigDecimal?) = assertEquals(0, expected.toBigDecimal().compareTo(actual!!))

    @Test fun calculatorUsesDecimalPrecedencePercentAndBoundedIntegerPowers() {
        decimal("0.3", Answers.calc("0.1 + 0.2")?.value)
        decimal("14", Answers.calc("2 + 3 × 4")?.value)
        decimal("20", Answers.calc("(2 + 3) × 4")?.value)
        decimal("512", Answers.calc("2^3^2")?.value)
        decimal("-4", Answers.calc("−2^2")?.value)
        decimal("4", Answers.calc("(-2)^2")?.value)
        decimal("0.125", Answers.calc("2^-3")?.value)
        decimal("20", Answers.calc("200 × 10%")?.value)
        decimal("2.5", Answers.calc("10 ÷ 4")?.value)
        decimal("42", (Answers.parse("=42") as InstantAnswer.Calculation).value)
        listOf("1/0", "2^101", "2^0.5", "2+", "(2+3", "sin(2)", "1e10", "1 2+3").forEach { assertNull(it, Answers.calc(it)) }
        assertNull(Answers.calc("1+".repeat(100)))
        assertTrue(Answers.calc("(((10^100)^100)^100)^100")!!.value.answerText().length < 80)
    }

    @Test fun conversionsKeepDimensionsAndRationalTemperatureMath() {
        decimal("2.54", (Answers.parse("1 in to cm") as InstantAnswer.Conversion).value)
        decimal("1000", (Answers.parse("1 kg in g") as InstantAnswer.Conversion).value)
        decimal("0", (Answers.parse("32 F to C") as InstantAnswer.Conversion).value)
        decimal("212", (Answers.parse("100 celsius to fahrenheit") as InstantAnswer.Conversion).value)
        decimal("273.15", Answers.convert("0", "C", "K")?.value)
        decimal("1024", Answers.convert("1", "MiB", "KiB")?.value)
        assertNull(Answers.parse("5 kg to km"))
        assertNull(Answers.parse("5 unknown to kg"))
        // Editing a typed amount/from/to calls the same pure capability, not a second search path.
        decimal("2000", Answers.convert("2", "km", "m")?.value)
    }

    @Test fun currencyCrossesCachedWholeTableAndPreservesSourceDates() {
        val qar = Answers.parse("100 QAR to USD", rates, now) as InstantAnswer.CurrencyValue
        decimal("25", qar.value)
        val eur = Answers.fxConvert("100", "QAR", "EUR", rates, now)!!
        decimal("20", eur.value)
        assertEquals("2026-03-06", rates.asOf(eur.from, eur.to).toString())
        assertFalse(rates.stale("QAR", "USD", now))
        assertTrue(rates.stale("QAR", "USD", now.plusSeconds(86_401)))
        assertTrue(rates.stale("QAR", "USD", now.plusSeconds(5 * 86_400)))
        decimal("20000", Answers.fxConvert("1,000", "QAR", "INR", rates, now)?.value)
        decimal("2", Answers.fxConvert("2", "USD", "USD", null, now)?.value)
        val missing = Answers.parse("10 QAR to USD", null, now) as InstantAnswer.CurrencyValue
        assertNull(missing.value)
        assertNull(Answers.fxConvert("10", "QAR", "ZZZ", rates, now))
        assertNull(Answers.fxConvert("1,23", "QAR", "USD", rates, now))
        assertNull(Answers.fxConvert("10", "QAR", "JPY", rates, now)?.value)
        assertEquals("2.50", AnswerCurrency.display("2.5".toBigDecimal(), "QAR"))
        assertEquals(rates, AnswerCurrency.readCache(AnswerCurrency.cache("""[
            {"base":"USD","quote":"QAR","rate":4,"date":"2026-03-07"},
            {"base":"USD","quote":"EUR","rate":0.8,"date":"2026-03-06"},
            {"base":"USD","quote":"INR","rate":80,"date":"2026-03-07"}
        ]""", now)))
        assertEquals("https://api.frankfurter.dev/v2/rates?base=USD", AnswerCurrency.URL)
    }

    @Test fun timeUsesIanaRulesAtTheInstantIncludingDstAndFractionalOffsets() {
        val before = Instant.parse("2026-03-08T06:30:00Z")
        val ny = ZoneId.of("America/New_York")
        val doha = ZoneId.of("Asia/Qatar")
        assertEquals(8 * 3600, AnswerTime.difference(ny, doha, before))
        assertEquals(7 * 3600, AnswerTime.difference(ny, doha, now))
        assertEquals("UTC-04:00", AnswerTime.offset(ny, now))
        assertEquals("2 h 30 min ahead", AnswerTime.differenceText(doha, ZoneId.of("Asia/Kolkata"), now))
        val answer = Answers.parse("time difference between New York and Qatar", now = now) as InstantAnswer.Clock
        assertEquals(doha, answer.zone)
        assertEquals(ny, answer.comparedZone)
        assertEquals(doha, (Answers.parse("time in Qatar", now = now) as InstantAnswer.Clock).zone)
        assertEquals(ZoneId.of("Asia/Kolkata"), Answers.timeIn("Kolkata", "UTC", now)?.zone)
        assertNull(Answers.timeIn("Delhi", "UTC", now))
        assertNull(Answers.timeIn("Bengaluru", "UTC", now))
        assertEquals(ZoneId.of("Europe/London"), Answers.timeIn("London", "UTC", now)?.zone)
        assertNull(Answers.timeIn("Not a city", "UTC", now))
        assertEquals(0, AnswerTime.difference(doha, doha, now))
    }

    @Test fun timerIsAnEditableDurationAndNeverStartsDuringParsing() {
        assertEquals(300, (Answers.parse("5 min") as InstantAnswer.Timer).seconds)
        assertEquals(90, Answers.timer("1.5", "min")?.seconds)
        assertEquals(300, (Answers.parse("timer 5m") as InstantAnswer.Timer).seconds)
        assertEquals(7200, (Answers.parse("set a timer for 2 hours") as InstantAnswer.Timer).seconds)
        listOf("0 min", "-5 min", "0.1 sec", "999999999 hours").forEach { assertNull(it, Answers.parse(it)) }
        assertNull(Answers.parse("5 kg"))
    }

    @Test fun regularSearchQueriesAreNotConsumed() {
        listOf("", "perfumes", "London", "Call [Test] Ada", "100 QAR", "5", "1.5", "Meeting in 5 min").forEach { assertNull(it, Answers.parse(it)) }
    }
}
