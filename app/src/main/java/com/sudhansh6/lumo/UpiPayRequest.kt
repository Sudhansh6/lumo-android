package com.sudhansh6.lumo

import java.net.URI
import java.net.URISyntaxException
import java.net.URLDecoder
import java.net.URLEncoder

/** One-time pay only. Never pass the QR string, an unknown field, or an unreviewed amount to a handler. */
internal class UpiPayRequest private constructor(private val fields: Map<String, String>) {
    val address: String get() = fields.getValue("pa")
    val name: String? get() = fields["pn"]
    val amount: String? get() = fields["am"]
    val currency: String? get() = fields["cu"]
    val note: String? get() = fields["tn"]

    fun handoffUri(): String = fields.entries.joinToString("&", prefix = "upi://pay?") { (key, value) ->
        "$key=${URLEncoder.encode(value, "UTF-8").replace("+", "%20")}"
    }

    companion object {
        private val vpa = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,127}@[A-Za-z][A-Za-z0-9]{1,63}")
        private val money = Regex("(?:0|[1-9][0-9]{0,7})(?:\\.[0-9]{1,2})?")
        private val plain = Regex("[\\p{L}\\p{M}\\p{Nd} .,'’-]{1,80}")
        private val merchantCode = Regex("[0-9]{4}")
        private val reference = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,63}")

        fun parse(raw: String): UpiPayRequest? {
            if (raw.length !in 1..2048 || raw.any { it.code !in 0x21..0x7e || it == '+' }) return null
            val uri = try { URI(raw) } catch (_: URISyntaxException) { return null }
            if (!uri.scheme.equals("upi", true) || !uri.rawAuthority.equals("pay", true) ||
                uri.rawPath != "" || uri.rawFragment != null) return null
            val query = uri.rawQuery ?: return null
            val fields = linkedMapOf<String, String>()
            for (pair in query.split('&')) {
                val split = pair.indexOf('=')
                if (split < 1) return null
                val key = pair.substring(0, split)
                val value = URLDecoder.decode(pair.substring(split + 1), "UTF-8") // URI checked each % escape.
                val valid = when (key) {
                    "pa" -> vpa.matches(value)
                    "pn", "tn" -> plain.matches(value) && value == value.trim() && value.any(Char::isLetterOrDigit)
                    "am" -> money.matches(value) && value.any { it in '1'..'9' }
                    "cu" -> value == "INR"
                    "mc" -> merchantCode.matches(value)
                    "tr", "tid" -> reference.matches(value)
                    else -> false // Includes mandates, signatures, URLs and alternate/minimum amounts.
                }
                if (!valid || fields.put(key, value) != null) return null
            }
            if ("pa" !in fields || ("am" in fields && "cu" !in fields)) return null
            return UpiPayRequest(fields)
        }
    }
}
