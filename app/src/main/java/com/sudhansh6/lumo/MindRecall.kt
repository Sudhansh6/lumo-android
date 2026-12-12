package com.sudhansh6.lumo

/** Local relevance/explanation for directly requested Mind context. Candidate records come from
 * the current memory store, not a second copy or an old Search index. Nothing here invokes a model. */
internal object MindRecall {
    private val ask = Regex("^(?:what do you remember about|what have you learned about|recall my) (.+)$", RegexOption.IGNORE_CASE)
    private val filler = setOf("about", "what", "remember", "please", "could", "would", "from", "does", "that")
    private val word = Regex("[\\p{L}\\p{N}]+")
    fun query(text: String): String? {
        if (text.length !in 6..160 || text.any(Char::isISOControl)) return null
        return ask.matchEntire(text.trim().trimEnd('.', '?', '!'))?.groupValues?.get(1)?.trim()
            ?.takeIf { it.length in 2..100 && it.none { c -> c in "\"`/;@#=" } }
    }

    private fun words(text: String) = word.findAll(MindLearning.normalize(text))
        .map { it.value }.filterNot { it in filler || it.length < 2 }.toSet()

    fun matching(query: String, memories: List<MindMemory>, now: Long): List<MindMemory> {
        val terms = words(query)
        if (terms.isEmpty() || terms.size > 10) return emptyList()
        return memories.asSequence()
            .filter { it.updatedAtMillis <= now && (it.expiresAtMillis ?: Long.MAX_VALUE) > now }
            .mapNotNull { memory ->
                val title = words(memory.title)
                val body = words(memory.text)
                if (!terms.all { it in title || it in body }) return@mapNotNull null
                val exactTitle = terms == title
                val score = terms.count { it in title } * 2 + if (exactTitle) 10 else 0
                memory to score
            }.sortedWith(compareByDescending<Pair<MindMemory,Int>> { it.second }
                .thenByDescending { it.first.updatedAtMillis }).take(4).map { it.first }.toList()
    }

    fun summarize(matches: List<MindMemory>): String = if (matches.isEmpty()) "I don’t have a saved memory for that topic."
    else matches.joinToString("\n") { memory ->
        val prefix = if (memory.status == MindMemoryStatus.SUGGESTED) "Suggested memory: " else ""
        val body = memory.text.trim().take(320)
        val title = memory.title.trim().take(80)
        "$prefix$title: $body"
    }
}
