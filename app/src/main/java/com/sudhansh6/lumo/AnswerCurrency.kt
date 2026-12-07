package com.sudhansh6.lumo

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Currency
import java.util.Locale

internal data class AnswerRate(val value: BigDecimal, val date: LocalDate)
internal data class AnswerRateTable(val rates: Map<String, AnswerRate>, val fetchedAt: Instant) {
    fun convert(amount: BigDecimal, from: String, to: String): BigDecimal? {
        if (from == to) return amount
        fun rate(code: String) = if (code == "USD") BigDecimal.ONE else rates[code]?.value
        val a = rate(from) ?: return null
        val b = rate(to) ?: return null
        return amount.multiply(b, MathContext.DECIMAL128).divide(a, MathContext.DECIMAL128)
    }
    fun asOf(from: String, to: String): LocalDate? = listOfNotNull(rates[from]?.date, rates[to]?.date).minOrNull()
    fun stale(from: String, to: String, now: Instant): Boolean =
        fetchedAt.plusSeconds(86_400) <= now || asOf(from, to)?.isBefore(now.atOffset(ZoneOffset.UTC).toLocalDate().minusDays(3)) == true
}

/** Fixed-base whole tables only. No user amount, target currency or query belongs in a network request. */
internal object AnswerCurrency {
    const val URL = "https://api.frankfurter.dev/v2/rates?base=USD"
    const val SOURCE = "Frankfurter · frankfurter.dev"
    private val codes = Currency.getAvailableCurrencies().mapTo(hashSetOf()) { it.currencyCode }
    fun code(value: String): String? {
        val code = when (value.trim()) { "$" -> "USD"; "€" -> "EUR"; "£" -> "GBP"; "₹" -> "INR"; else -> value.trim().uppercase(Locale.ROOT) }
        return code.takeIf { it in codes }
    }
    fun display(value: BigDecimal, code: String): String = value.setScale(
        Currency.getInstance(code).defaultFractionDigits.coerceAtLeast(0), RoundingMode.HALF_EVEN).toPlainString()

    fun parse(body: String, fetchedAt: Instant): AnswerRateTable {
        val rows = Json.parseToJsonElement(body) as JsonArray
        val rates = rows.mapNotNull { row ->
            val r = row.jsonObject
            fun str(key: String) = r.getValue(key).jsonPrimitive.content
            require(str("base") == "USD")
            val code = str("quote")
            if (code !in codes) null else {
                val value = str("rate").toBigDecimal()
                require(value.signum() > 0)
                code to AnswerRate(value, LocalDate.parse(str("date")))
            }
        }.toMap()
        require("QAR" in rates)
        return AnswerRateTable(rates, fetchedAt)
    }
    fun cache(body: String, fetchedAt: Instant): String = buildJsonObject {
        put("fetchedAt", fetchedAt.toString()); put("rates", Json.parseToJsonElement(body))
    }.toString()
    fun readCache(body: String): AnswerRateTable {
        val cache = Json.parseToJsonElement(body).jsonObject
        return parse(cache.getValue("rates").toString(), Instant.parse(cache.getValue("fetchedAt").jsonPrimitive.content))
    }
}
