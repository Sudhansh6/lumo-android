package com.sudhansh6.lumo

import java.text.Normalizer
import java.util.Locale

/**
 * Instant app matching for Search: pure, in memory, run on every keystroke with no debounce or I/O, so apps show
 * before any other source. Tiers, best first: exact name, name prefix, word prefixes ("pl st" → Play Store),
 * initials ("gm" → Google Maps), substring, package words ("whatsapp" → com.whatsapp.w4b), one typo in a word of
 * 3+ letters ("ubr" → Uber), letters in order ("ytm" → YouTube Music). Cached everyday words use the same
 * prefix and typo matching, below label matches. Lumo's launch log breaks ties within a tier.
 */
object AppMatcher {
    /** One launchable app: its hit plus the words it is matched on, prepared once per app list. */
    class Entry(val hit: SearchHit, searchWords: List<String> = emptyList()) {
        internal val name = fold(hit.title)
        internal val words = name.split(' ').filter(String::isNotEmpty)
        internal val vocabulary = searchWords.flatMap { fold(it).split(' ') }.filter(String::isNotEmpty).distinct()
        internal val compact = words.joinToString("")
        internal val initials = words.joinToString("") { it.take(1) }
        internal val packageWords = hit.body.lowercase(Locale.ROOT).split('.', '_').filter { it.length >= 3 && it !in packageNoise }
    }

    fun entries(apps: List<SearchHit>): List<Entry> = apps.map(::Entry)

    /** Best first. [launches] is the launch log (component → stat); [phoneRequested] matches Lumo Phone by intent words. */
    fun rank(entries: List<Entry>, query: String, launches: Map<String, LaunchStat> = emptyMap(), now: Long = 0L,
             limit: Int = 8, phoneId: String? = null, phoneRequested: Boolean = false): List<SearchHit> {
        val q = fold(query)
        if (q.isEmpty()) return emptyList()
        val usage = launches.mapValues { SearchSuggestions.score(it.value, now) }
        val top = usage.values.maxOrNull()?.takeIf { it > 0 } ?: 1.0
        return entries.mapNotNull { e ->
            val base = if (phoneRequested && e.hit.id == phoneId) PHONE else score(e, q) ?: return@mapNotNull null
            val boost = (usage[e.hit.path.removePrefix("app:")] ?: 0.0) / top * LAUNCH_BOOST
            e.hit.copy(lexicalScore = (base + boost).toFloat().coerceAtMost(1f)) to base + boost
        }.sortedWith(compareByDescending<Pair<SearchHit, Double>> { it.second }.thenBy { it.first.title.lowercase(Locale.ROOT) })
            .take(limit).map { it.first }
    }

    /** The tier score for one app, or null when it does not match. */
    internal fun score(e: Entry, q: String): Double? {
        val qc = q.replace(" ", "")
        val qWords = q.split(' ').filter(String::isNotEmpty)
        return when {
            e.name == q || e.compact == qc -> 1.0
            e.name.startsWith(q) || e.compact.startsWith(qc) -> 0.95
            wordPrefixes(qWords, e.words) -> 0.9
            qc.length >= 2 && e.initials.length >= 2 && e.initials.startsWith(qc) -> 0.86
            e.name.contains(q) || e.compact.contains(qc) -> 0.8
            e.vocabulary.any { it == q } -> 0.79
            e.vocabulary.any { it.startsWith(q) } || wordPrefixes(qWords, e.words + e.vocabulary) -> 0.77
            e.packageWords.any { it.startsWith(qc) } -> 0.72
            // One typo in a whole word ("ubr") or in what has been typed so far ("spotf" for spotify).
            qc.length >= 3 && (e.words + e.vocabulary).any { w -> w.length >= 4 && (withinOneEdit(qc, w) || withinOneEdit(qc, w.take(qc.length))) } -> 0.66
            qc.length >= 3 -> subsequence(qc, e.compact)?.let { 0.4 + 0.2 * it }
            else -> null
        }
    }

    /** Every query word is a prefix of a different name word, in order ("goo ma" → Google Maps). */
    private fun wordPrefixes(q: List<String>, words: List<String>): Boolean {
        if (q.isEmpty()) return false
        var i = 0
        for (w in words) if (i < q.size && w.startsWith(q[i])) i++
        return i == q.size && (q.size > 1 || words.drop(1).any { it.startsWith(q[0]) })
    }

    /** The letters of [q] appear in order in [text]; the score is how tightly (1 = adjacent). */
    private fun subsequence(q: String, text: String): Double? {
        var from = 0
        var first = -1
        for (c in q) {
            val at = text.indexOf(c, from)
            if (at < 0) return null
            if (first < 0) first = at
            from = at + 1
        }
        val span = from - first
        // Only the first letter of a word or name may start a scattered match ("ytm" ok, "tub" in "youtube" via contains).
        if (first != 0) return null
        return q.length.toDouble() / span
    }

    /** Optimal string alignment distance ≤ 1: one insertion, deletion, substitution or adjacent swap. */
    internal fun withinOneEdit(a: String, b: String): Boolean {
        if (a == b) return true
        if (kotlin.math.abs(a.length - b.length) > 1) return false
        if (a.length == b.length) {
            val diff = a.indices.filter { a[it] != b[it] }
            return diff.size == 1 || (diff.size == 2 && diff[1] == diff[0] + 1 && a[diff[0]] == b[diff[1]] && a[diff[1]] == b[diff[0]])
        }
        val (short, long) = if (a.length < b.length) a to b else b to a
        var i = 0
        while (i < short.length && short[i] == long[i]) i++
        return short.substring(i) == long.substring(i + 1)
    }

    /** Lowercase, accents removed, punctuation to spaces: "Café-Bar+" → "cafe bar". */
    internal fun fold(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFD)
        .replace(Regex("\\p{Mn}+"), "").lowercase(Locale.ROOT)
        .replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

    private const val PHONE = 0.97
    private const val LAUNCH_BOOST = 0.04
    private val packageNoise = setOf("com", "org", "net", "android", "app", "apps", "mobile", "google", "samsung", "sec", "client", "main", "activity", "launcher")
}
