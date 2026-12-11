package com.sudhansh6.lumo

/**
 * An installed target, never an inferred deep link. A short, explicit open/launch request can
 * produce a tap-only cue without the intent model. Other phrasing falls through to the main
 * conversation; this resolver cannot start an activity or run a second requested operation.
 */
internal object ChatAppOpen {
    data class Match(val app: SearchHit, val qualified: Boolean) {
        fun cue(): MomentAction.AppCue = MomentAction.AppCue(
            "Open ${app.title}", app.body, prefill = MomentPrefill(""),
            reason = if (qualified) "Opens the app only, not a specific screen." else "Opens the installed app on tap.",
        )

        fun response(): AskTurn = AskTurn(0, AskRole.LUMO,
            if (qualified) "I can open ${app.title}, but I don’t have a verified shortcut to the screen you asked for."
            else "Open ${app.title}.", cue = cue(), localOnly = true)
    }

    private val explicit = Regex("""(?iu)(?:please\s+)?([a-z]{3,6})\s+([\p{L}\p{N}]+(?:[ ._-][\p{L}\p{N}]+){0,7})(?:\s+please)?[.!]?""")
    private val extraIntent = setOf("and", "or", "then", "if", "unless", "while", "when", "dont", "not", "without",
        "book", "reserve", "buy", "pay", "delete", "send", "call", "unlock", "share")
    private val internalWordBoundary = Regex("""(?<=\p{Ll})(?=\p{Lu})""")
    private const val maxInput = 100

    fun resolve(text: String, apps: List<SearchHit>): Match? {
        val raw = text.trim().takeIf { it.length in 1..maxInput } ?: return null
        val command = explicit.matchEntire(raw)?.groupValues ?: return null
        val verb = AppMatcher.fold(command[1])
        if (listOf("open", "launch").none { intended ->
                verb == intended || verb.length == intended.length - 1 && AppMatcher.withinOneEdit(verb, intended) ||
                    verb.length == intended.length && verb.indices.any { i ->
                        i < verb.lastIndex && intended == verb.take(i) + verb[i + 1] + verb[i] + verb.drop(i + 2)
                    }
            }) return null
        val target = command[2].replace(Regex("(?i) please$"), "")
        val query = AppMatcher.fold(target).split(' ')
        val available = apps.filter { it.source == "apps" && it.body.isNotBlank() && it.title.isNotBlank() }
        val full = pick(query, target, available)
        if (full.size == 1) return Match(full.single(), qualified = false)
        if (full.isNotEmpty() || query.any { it in extraIntent }) return null

        // Do not quietly discard a trailing screen/task name or describe it as a verified route.
        // An explicit open request can still offer a clearly labeled generic app fallback.
        for (suffixLength in 1..minOf(2, query.size - 1)) {
            val first = query.dropLast(suffixLength)
            val partial = pick(first, first.joinToString(" "), available, initialisms = false)
            if (partial.size == 1) return Match(partial.single(), qualified = true)
            if (partial.size > 1) return null
        }
        return null
    }

    private fun pick(query: List<String>, raw: String, apps: List<SearchHit>, initialisms: Boolean = true): List<SearchHit> {
        fun score(app: SearchHit): Int? {
            if (app.body.equals(raw, ignoreCase = true)) return 0
            val name = AppMatcher.fold(app.title).split(' ')
            if (name == query || name.joinToString("") == query.joinToString("")) return 0
            if (name.size == query.size) {
                val edits = name.zip(query).count { (a, b) -> a != b }
                if (edits == 1 && name.zip(query).all { (a, b) ->
                    a == b || minOf(a.length, b.length) >= 3 && maxOf(a.length, b.length) >= 4 && AppMatcher.withinOneEdit(a, b)
                }) return 1
                if (name.size > 1 && name.zip(query).all { (a, b) -> b.length >= 2 && a.startsWith(b) }) return 2
            }
            if (initialisms && query.size == 1 && query.single().length >= 2) {
                val displayWords = AppMatcher.fold(app.title.replace(internalWordBoundary, " ")).split(' ')
                if (listOf(name, displayWords).any { words ->
                        words.size > 1 && words.joinToString("") { it.take(1) } == query.single()
                    }) return 2
            }
            return null
        }
        val ranked = apps.mapNotNull { app -> score(app)?.let { app to it } }
        val best = ranked.minOfOrNull { it.second } ?: return emptyList()
        return ranked.filter { it.second == best }.map { it.first }.distinctBy { it.body }
    }
}
