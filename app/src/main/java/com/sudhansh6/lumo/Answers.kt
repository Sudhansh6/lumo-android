package com.sudhansh6.lumo

import java.math.BigDecimal
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

/** Values, not display strings: the same inputs can be edited locally or passed to a Tool. */
internal sealed interface InstantAnswer {
    data class Calculation(val expression: String, val value: BigDecimal) : InstantAnswer
    data class Conversion(val amount: BigDecimal, val from: AnswerUnits.Unit, val to: AnswerUnits.Unit, val value: BigDecimal) : InstantAnswer
    data class CurrencyValue(val amount: BigDecimal, val from: String, val to: String, val value: BigDecimal?,
                             val rates: AnswerRateTable?, val at: Instant) : InstantAnswer
    data class Clock(val city: String, val zone: ZoneId, val comparedCity: String, val comparedZone: ZoneId, val at: Instant) : InstantAnswer
    data class Timer(val amount: BigDecimal, val unit: AnswerUnits.Unit, val seconds: Int) : InstantAnswer
}

/** Deterministic grammar for instant Answers. No I/O, model, persistence or search ownership here. */
internal object Answers {
    private const val NUMBER = "[+-]?(?:(?:[0-9]{1,3}(?:,[0-9]{3})+|[0-9]+)(?:\\.[0-9]+)?|\\.[0-9]+)"
    private val conversion = Regex("^($NUMBER)\\s*(.+?)\\s+(?:to|in|=|→)\\s+(.+)$", RegexOption.IGNORE_CASE)
    private val duration = Regex("^($NUMBER)\\s*([a-z]+)$", RegexOption.IGNORE_CASE)
    private val number = Regex("^$NUMBER$")
    private fun amount(value: String): BigDecimal? = value.takeIf { it.length <= 40 && number.matches(it) }?.replace(",", "")?.toBigDecimalOrNull()

    fun parse(query: String, rates: AnswerRateTable? = null, now: Instant = LumoTime.now().toInstant(), local: ZoneId = LumoTime.now().zone): InstantAnswer? {
        val q = query.trim()
        if (q.isEmpty() || q.length > 180) return null
        val text = q.lowercase(Locale.ROOT)
        conversion.matchEntire(text.removePrefix("convert "))?.let { match ->
            val (value, from, to) = match.destructured
            return fxConvert(value, from, to, rates, now) ?: convert(value, from, to)
        }
        if (text.startsWith("time in ")) return timeIn(q.substring(8), local.id, now)
        if (text.startsWith("time difference ")) {
            val pair = text.removePrefix("time difference ").removePrefix("between ")
                .split(" and ", " to ", " vs ", limit = 2)
            if (pair.size == 2) return timeIn(pair[1], pair[0], now)
            return null
        }
        val timer = text.removePrefix("set a timer for ").removePrefix("timer ").removeSuffix(" timer")
        duration.matchEntire(timer)?.let { match ->
            val (value, unit) = match.destructured
            return timer(value, unit)
        }
        val expression = q.removePrefix("=").trim()
        if (!q.startsWith("=") && expression.none { it in "+-−*×/÷%^()" }) return null
        return calc(expression)
    }

    fun calc(expression: String): InstantAnswer.Calculation? = AnswerCalculator.calculate(expression)?.let { InstantAnswer.Calculation(expression, it) }
    fun convert(value: String, from: String, to: String): InstantAnswer.Conversion? {
        val amount = amount(value) ?: return null
        val a = AnswerUnits.find(from) ?: return null
        val b = AnswerUnits.find(to) ?: return null
        return AnswerUnits.convert(amount, a, b)?.let { InstantAnswer.Conversion(amount, a, b, it) }
    }
    fun fxConvert(value: String, from: String, to: String, rates: AnswerRateTable? = null, now: Instant = LumoTime.now().toInstant()): InstantAnswer.CurrencyValue? {
        val amount = amount(value) ?: return null
        val a = AnswerCurrency.code(from) ?: return null
        val b = AnswerCurrency.code(to) ?: return null
        val result = if (a == b) amount else rates?.convert(amount, a, b)
        return InstantAnswer.CurrencyValue(amount, a, b, result, rates, now)
    }
    fun timeIn(city: String, comparedCity: String = LumoTime.now().zone.id, now: Instant = LumoTime.now().toInstant()): InstantAnswer.Clock? {
        val zone = AnswerTime.zone(city) ?: return null
        val compared = AnswerTime.zone(comparedCity) ?: return null
        return InstantAnswer.Clock(city.trim(), zone, comparedCity.trim(), compared, now)
    }
    fun timer(value: String, unit: String): InstantAnswer.Timer? {
        val amount = amount(value) ?: return null
        val from = AnswerUnits.find(if (unit == "m") "min" else unit) ?: return null
        if (from.dimension != "duration") return null
        val seconds = AnswerUnits.convert(amount, from, AnswerUnits.find("s")!!) ?: return null
        val duration = try { seconds.intValueExact() } catch (_: ArithmeticException) { return null }
        return if (duration > 0) InstantAnswer.Timer(amount, from, duration) else null
    }
}
