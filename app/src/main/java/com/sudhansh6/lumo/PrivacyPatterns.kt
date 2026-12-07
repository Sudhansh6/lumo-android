package com.sudhansh6.lumo

import java.text.Normalizer

/** Deterministic detection and reversible masking have one owner. Null means discard the whole item. */
internal object PrivacyPatterns {
    private val secret = Regex(
        """(?ix) -----BEGIN\s+(?:\w+\s+)*PRIVATE\s+KEY----- |
            \b(?:bearer\s+[\w.+/=\-]{8,}|AIza[0-9A-Za-z_\-]{35}|sk-(?:[\w-]{16,})|gh[pousr]_[A-Za-z0-9]{20,}|AKIA[A-Z0-9]{16}|eyJ[\w-]{8,}\.[\w-]{8,}\.[\w-]{8,})\b |
            \b(?:password|passphrase|passwd|api[\s_-]?key|access[\s_-]?token|refresh[\s_-]?token|session[\s_-]?cookie|client[\s_-]?secret)
            \s*(?:[:=]|\bis\b)\s*["']?[^\s"',;]{3,}"""
    )
    private val otp = Regex(
        """(?ix)(?:\b(?:otp|2fa|mfa|verification\s+code|security\s+code|one[-\x20]time(?:\s+(?:code|password|passcode))?)\b[^\n\d]{0,40}\b\d{4,8}\b|\b\d{4,8}\b[^\n\d]{0,32}\b(?:is\s+your|use\s+as\s+your)\s+(?:otp|verification\s+code|security\s+code|2fa\s+code))"""
    )
    private val card = Regex("(?<!\\d)\\d(?:[ -]?\\d){12,18}(?![ -]?\\d)")
    private val iban = Regex("(?i)\\b[A-Z]{2}\\d{2}(?: ?[A-Z0-9]){11,30}\\b")
    private val ssn = Regex("\\b\\d{3}-\\d{2}-\\d{4}\\b")
    private val identifiers = Regex(
        """(?ix)\b(?:account(?:\s+(?:number|no\.?|ending))?|a/c|routing\s+(?:number|no\.?)|ssn|social\s+security(?:\s+number)?|aadhaar|passport(?:\s+(?:number|no\.?))?|national\s+id|tax\s+id|driver'?s?\s+licen[cs]e)\s*(?:[:=\#]|\bis\b)?\s*([A-Z]{0,3}\d(?:[\x20-]?\d){3,19}[A-Z]?)\b"""
    )
    private val money = Regex("""(?i)(?:[$€£₹]|\b(?:USD|EUR|GBP|INR|QAR|AED)\s*)\s*\d[\d,.]*\d|(?:[$€£₹])\s*\d|\b\d[\d,.]*\s*(?:USD|EUR|GBP|INR|QAR|AED)\b""")
    private val accountContext = Regex("(?i)\\b(?:account|a/c|balance|debit(?:ed)?|credit(?:ed)?|bank|statement|card\\s+ending|wallet|salary|deposit(?:ed)?)\\b")
    private val phone = Regex("""(?<![\p{L}\d])(?:\+?\d|\(\d)(?:[ .()\-]*\d){7,14}\)?(?![ .()\-]*\d|[\p{L}])""")
    private val decimalAmount = Regex("""\d+\.\d{1,2}""")
    private val date = Regex("""\b(?:\d{4}[-/.]\d{1,2}[-/.]\d{1,2}|\d{1,2}[-/.]\d{1,2}[-/.]\d{2,4})\b""")
    private val time = Regex("""\b\d{1,2}:\d{2}(?::\d{2})?\b""")
    private val email = Regex("""(?i)(?<![\w.+-])[A-Z0-9.!#$%&'*+/=?^_`{|}~-]+@[A-Z0-9](?:[A-Z0-9.-]*[A-Z0-9])?\.[A-Z]{2,}(?![\w.-])""")
    private val codes = Regex("""(?i:\b(?:confirmation|booking|reservation|pnr|reference|order|ticket)(?:[ -]+(?:id|code|number|no\.?|reference))?)[ \t]*(?:[:#=]|(?i:is))?[ \t]*([A-Za-z0-9][A-Za-z0-9-]{3,31})\b""")
    private val standaloneCode = Regex("""\b(?=[A-Z0-9]{6}\b)(?=[A-Z0-9]*[A-Z])(?=[A-Z0-9]*\d)[A-Z0-9]{6}\b""")

    /** The form every pattern runs on: NFKC with invisible format characters (zero-width spaces, joiners) removed. */
    fun normalize(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFKC).filterNot { it.category == CharCategory.FORMAT }

    fun find(text: String, names: Collection<String> = emptyList(), extraNames: Collection<String> = emptyList()): List<PrivacySpan>? {
        val normalized = normalize(text)
        if (secret.containsMatchIn(normalized) || otp.containsMatchIn(normalized)) return null
        val excludedNumbers = (date.findAll(normalized) + time.findAll(normalized) + money.findAll(normalized)).map { it.range }.toList()
        val spans = buildList {
            fun add(range: IntRange, type: String) { add(PrivacySpan(range.first, range.last + 1, type)) }
            card.findAll(normalized).filter { luhn(it.value) }.forEach { add(it.range, "card") }
            iban.findAll(normalized).forEach { match ->
                val value = match.value
                val end = (value.length downTo 15).firstOrNull { at ->
                    (at == value.length || value[at].isWhitespace()) && validIban(value.take(at).filterNot(Char::isWhitespace).uppercase(java.util.Locale.ROOT))
                }
                if (end != null) add(match.range.first until match.range.first + end, "iban")
            }
            ssn.findAll(normalized).forEach { add(it.range, "ssn") }
            identifiers.findAll(normalized).forEach { add(requireNotNull(it.groups[1]).range, "account") }
            if (accountContext.containsMatchIn(normalized)) money.findAll(normalized).forEach { add(it.range, "account") }
            email.findAll(normalized).forEach { add(it.range, "email") }
            phone.findAll(normalized).filter { match -> !decimalAmount.matches(match.value) && excludedNumbers.none { overlaps(it, match.range) } }.forEach { add(it.range, "phone") }
            codes.findAll(normalized).mapNotNull { it.groups[1] }.filter { value -> value.value.any(Char::isDigit) || value.value == value.value.uppercase(java.util.Locale.ROOT) }
                .forEach { add(it.range, "code") }
            standaloneCode.findAll(normalized).forEach { add(it.range, "code") }
            namesRegex(names)?.findAll(normalized)?.forEach { add(it.range, "name") }
            // A request's few extra names (e.g. senders) stay out of the cached contact pattern.
            extraNames.filter { it.isNotBlank() && it !in names }.distinct().forEach { name ->
                Regex("(?<![\\p{L}\\p{N}])${Regex.escape(name.trim())}(?![\\p{L}\\p{N}])", RegexOption.IGNORE_CASE)
                    .findAll(normalized).forEach { add(it.range, "name") }
            }
        }
        if (spans.isNotEmpty() && normalized != text) return null // Never mask incorrect offsets.
        val merged = mutableListOf<PrivacySpan>()
        for (span in spans.sortedWith(compareBy<PrivacySpan> { it.start }.thenByDescending { it.endExclusive }
            .thenBy { listOf("card", "iban", "ssn", "account", "email", "code", "phone", "name").indexOf(it.type) })) {
            val last = merged.lastOrNull()
            if (last != null && last.endExclusive > span.start) merged[merged.lastIndex] = last.copy(endExclusive = maxOf(last.endExclusive, span.endExclusive))
            else merged += span
        }
        return merged
    }

    private fun overlaps(a: IntRange, b: IntRange) = a.first <= b.last && b.first <= a.last

    private var lastNames: Set<String>? = null
    private var lastNamesRegex: Regex? = null

    /**
     * Every name as one whole-word pattern, compiled once per distinct name set. Compiling one regex per contact per
     * text pinned a core at 100% during Home refreshes.
     */
    @Synchronized internal fun namesRegex(names: Collection<String>): Regex? {
        val set = names.mapNotNullTo(HashSet()) { it.trim().takeIf(String::isNotEmpty) }
        if (set.isEmpty()) return null
        if (set == lastNames) return lastNamesRegex
        val alternation = set.sortedByDescending { it.length }.joinToString("|") { Regex.escape(it) }
        return Regex("(?<![\\p{L}\\p{N}])(?:$alternation)(?![\\p{L}\\p{N}])", RegexOption.IGNORE_CASE)
            .also { lastNames = set; lastNamesRegex = it }
    }

    /** One instance per request, including every item in an assembled prompt. Never persisted or shared globally. */
    class Redaction(names: Collection<String> = emptyList()) {
        private val names = names.toSet()
        private val extraNames = mutableSetOf<String>()
        private val originals = linkedMapOf<Pair<String, String>, String>()
        private val restore = linkedMapOf<String, String>()
        private val placeholders = Regex("""\[(?:card|iban|ssn|account|phone|email|code|name)\d*]""")

        @Synchronized fun find(text: String, senderName: String? = null): List<PrivacySpan>? {
            senderName?.let(extraNames::add)
            val minted = placeholders.findAll(text).filter { it.value in restore }.map { it.range }.toList()
            return PrivacyPatterns.find(text, names, extraNames)?.filterNot { span ->
                minted.any { span.start >= it.first && span.endExclusive <= it.last + 1 }
            }
        }

        @Synchronized fun redact(text: String, spans: List<PrivacySpan>): String = buildString {
            var at = 0
            for (span in spans) {
                append(text, at, span.start)
                val original = text.substring(span.start, span.endExclusive)
                val token = originals.getOrPut(span.type to original) {
                    val number = originals.keys.count { it.first == span.type } + 1
                    "[${span.type}${if (span.type == "name" || number > 1) number else ""}]".also { restore[it] = original }
                }
                append(token)
                at = span.endExclusive
            }
            append(text, at, text.length)
        }

        @Synchronized fun restore(answer: String, jsonEscaped: Boolean = false): String = placeholders.replace(answer) {
            val original = restore[it.value] ?: return@replace it.value
            if (jsonEscaped) kotlinx.serialization.json.JsonPrimitive(original).toString().drop(1).dropLast(1) else original
        }
        @Synchronized fun restore(element: kotlinx.serialization.json.JsonElement): kotlinx.serialization.json.JsonElement = when (element) {
            is kotlinx.serialization.json.JsonObject -> kotlinx.serialization.json.JsonObject(element.mapValues { restore(it.value) })
            is kotlinx.serialization.json.JsonArray -> kotlinx.serialization.json.JsonArray(element.map(::restore))
            is kotlinx.serialization.json.JsonPrimitive -> if (element.isString) kotlinx.serialization.json.JsonPrimitive(restore(element.content)) else element
        }
        override fun toString() = "Redaction"
    }

    fun redact(text: String, spans: List<PrivacySpan>): String = Redaction().redact(text, spans)

    private fun luhn(text: String): Boolean {
        val digits = text.filter(Char::isDigit)
        return digits.toSet().size > 1 && digits.reversed().withIndex().sumOf { (index, char) ->
            val digit = char.digitToInt() * (1 + index % 2)
            if (digit > 9) digit - 9 else digit
        } % 10 == 0
    }

    private fun validIban(id: String): Boolean {
        if (id.length !in 15..34) return false
        var remainder = 0
        for (ch in id.drop(4) + id.take(4)) remainder = if (ch in 'A'..'Z') (remainder * 100 + (ch - 'A') + 10) % 97 else (remainder * 10 + ch.digitToInt()) % 97
        return remainder == 1
    }
}
