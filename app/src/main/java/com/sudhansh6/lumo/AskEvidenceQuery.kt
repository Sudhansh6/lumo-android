package com.sudhansh6.lumo

import java.util.Locale

/** Lexical nomination may be loose, admission may not: one word of a multi-word name is not the entity. */
internal class AskEvidenceQuery(topic: String, focusPhrase: String? = null, aliases: List<String> = emptyList()) {
    private val tokens = word.findAll(topic.take(240)).map { it.value }.toList()
    private val years = tokens.filter(year::matches).distinct().map { whole(listOf(it)) }
    private val runs = buildList<List<String>> {
        var run = mutableListOf<String>()
        for (token in tokens + "") {
            if (token.length < 2 || token.lowercase(Locale.ROOT) in filler || year.matches(token)) {
                if (run.isNotEmpty()) add(run.toList())
                run = mutableListOf()
            } else run += token
        }
    }
    // Favor a named phrase over question framing. Other terms can nominate candidates, not independently admit them.
    private val entity = runs.maxByOrNull { group ->
        group.count { it.first().isUpperCase() } * 2 + group.size.coerceAtMost(5)
    }.orEmpty().take(6).map { it.lowercase(Locale.ROOT) }
    private val phrase = focusPhrase ?: entity.joinToString(" ")
    private val pattern = phrase.takeIf(String::isNotBlank)?.split(' ')?.let(::whole)
    // Focus supplies bounded whole names, never tokenized alternatives or free-form Includes prose.
    private val extra = aliases.take(4).filter(String::isNotBlank).associateWith { whole(it.split(' ')) }
    val queries = ((listOf(phrase) + entity + runs.flatten().map { it.lowercase(Locale.ROOT) })
        .filter(String::isNotBlank).distinct().take(5) + extra.keys).distinct()

    data class Match(val item: AskEvidenceItem, val score: Int, val references: Set<String>)

    fun match(source: String, hit: SearchHit, bridges: Map<String, String> = emptyMap()): Match? {
        val title = compact(hit.title.take(300))
        val body = compact(hit.body.take(20_000))
        val primaryTitle = pattern?.find(title)
        val primaryBody = pattern?.find(body)
        val primary = primaryTitle != null || primaryBody != null
        val inTitle = if (primary) primaryTitle else extra.values.firstNotNullOfOrNull { it.find(title) }
        val inBody = if (primary) primaryBody else extra.values.firstNotNullOfOrNull { it.find(body) }
        val namesEntity = inTitle != null || inBody != null
        // "Opal Mesa in 2028" must not silently admit a different year's itinerary just for its place name.
        val directlyDated = years.all { it.containsMatchIn("$title $body") }
        val direct = namesEntity && directlyDated
        if (namesEntity && !directlyDated) return null
        // A blind semantic neighbor, a common date, a sender, or the word 'trip' is not corroboration.
        val bridge = if (direct) null else bridges.entries.firstOrNull { (ref, from) ->
            from != source && whole(listOf(ref)).containsMatchIn("$title $body")
        } ?: return null
        val anchor = inBody?.range?.first ?: bridge?.let { whole(listOf(it.key)).find(body)?.range?.first }
        val start = ((anchor ?: 0) - 54).coerceAtLeast(0).let { n ->
            if (n == 0) 0 else body.lastIndexOf(' ', n).takeIf { it >= n - 24 }?.plus(1) ?: n
        }
        val excerpt = buildString {
            if (start > 0) append('…')
            append(body.drop(start).take(205).trim())
            if (start + 205 < body.length) append('…')
        }
        val heading = if (inTitle != null && inTitle.range.last >= 120) {
            "…" + title.drop((inTitle.range.first - 24).coerceAtLeast(0)).take(119)
        } else title.ifBlank { when (source) { "notes" -> "Note"; "email" -> "Email"; else -> "Chat preview" } }.take(120)
        val item = AskEvidenceItem(source, heading, excerpt, hit.copy(body = excerpt), bridge?.value)
        // Expand only from the reviewed passage, never from an unrelated section deeper in a note.
        // An alternative name may recover its own row, but never seed additional reference hops.
        val refs = if (!direct || !primary) emptySet() else reference.findAll("$heading $excerpt").map { it.groupValues[1].lowercase(Locale.ROOT) }
            .filter { ref -> ref.count(Char::isLetter) >= 2 && ref.count(Char::isDigit) >= 2 }.take(2).toSet()
        return Match(item, when { primaryTitle != null && primaryBody != null -> 95; primaryTitle != null -> 90; primary -> 80; direct -> 71; else -> 65 }, refs)
    }

    companion object {
        private val word = Regex("[\\p{L}\\p{N}]+")
        private val year = Regex("(?:19|20)\\d{2}")
        private val filler = ("a an the my me i we us our your you on with from in to is it at and or as of by about for " +
            "what whats when where who which how do does did are be before after there might would could should can will was were have has had " +
            "everything anything something all get give got gather find search look tell know show check read list summarize summarise summary " +
            "pull together make bring overview any please remember recall need details detail information related including across through into " +
            "next upcoming planned planning plan plans trip trips travel travels vacation holiday itinerary bookings booking reservation reservations " +
            "flight flights hotel tickets project notes note journal lumo emails email mail gmail whatsapp web chats chat messages message " +
            "synced linked saved local accounts phone sources source recent recently latest records down family").split(' ').toSet()
        private val reference = Regex("""(?i)\b(?:confirmation|reservation|booking|reference|ref|order|ticket)(?:\s+(?:number|code|no\.?|ref(?:erence)?))?[\s:#-]+([a-z0-9]{5,18})\b""")
        private val spaces = Regex("\\s+")
        private fun compact(text: String) = text.replace(spaces, " ").trim()
        private fun whole(words: List<String>) = Regex("(?<![\\p{L}\\p{N}])" + words.joinToString("[^\\p{L}\\p{N}]+") { Regex.escape(it) } +
            "(?![\\p{L}\\p{N}])", RegexOption.IGNORE_CASE)
    }
}
