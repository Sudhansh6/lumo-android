package com.sudhansh6.lumo

import android.content.Context
import java.io.File
import java.security.MessageDigest
import java.time.LocalDate
import java.util.Locale

/** Bounded local hints from manual Journal corrections, partitioned by detected speech language. */
internal object SpeechVocabulary {
    private const val MAX_NOTES = 64
    private const val MAX_HINT_BYTES = 192
    private val word = Regex("[\\p{L}][\\p{L}\\p{M}’'-]{2,31}")
    private val privatePattern = Regex("[\\p{N}@]|://")
    private val idPattern = Regex("[a-f0-9]{64}")

    fun learn(context: Context, date: LocalDate, path: String?, before: Journal, after: Journal) {
        if (path == null || !path.startsWith("voice/")) return
        val previous = leading(before, date, path) ?: return
        val next = leading(after, date, path).orEmpty()
        if (previous == next) return
        runCatching {
            val media = NoteStore.resolveMedia(context, JournalEmbed(NoteKind.VOICE, path)) ?: return
            val language = SpeechTranscript.metadataFor(media).takeIf { it.isFile && it.length() in 2..3 }
                ?.readText()?.takeIf { it in SpeechLanguages.codes } ?: return
            val original = File(media.parentFile, "${media.nameWithoutExtension}.txt")
                .takeIf { it.isFile && it.length() in 1..32_768 }?.readText()?.firstParagraph() ?: return
            Store(file(context)).update(key(path), language, replacements(original, next))
        }
    }

    fun forget(context: Context, path: String) {
        if (path.startsWith("voice/")) runCatching { Store(file(context)).update(key(path), null, emptyList()) }
    }

    fun prompts(context: Context): ByteArray = runCatching { Store(file(context)).prompts() }.getOrDefault(byteArrayOf())
    private fun file(context: Context) = File(context.noBackupFilesDir, "speech-vocabulary-by-language.tsv")
    private fun key(path: String) = MessageDigest.getInstance("SHA-256").digest(path.toByteArray())
        .joinToString("") { "%02x".format(it) }
    private fun String.firstParagraph() = lineSequence().takeWhile(String::isNotBlank).joinToString(" ").trim()
    private fun leading(journal: Journal, date: LocalDate, path: String): String? = journal.parts(date)
        .filterIsInstance<JournalPart.Text>().firstOrNull { it.afterEmbedPath == path }
        ?.text?.firstParagraph()?.takeIf(String::isNotBlank)

    /** Ignore append-only prose and full rewrites. */
    internal fun replacements(original: String, corrected: String): List<String> {
        if (original.isBlank() || corrected.isBlank() || privatePattern.containsMatchIn(corrected)) return emptyList()
        fun tokens(text: String) = word.findAll(text.take(4_000)).take(96).map { it.value }.toList()
        val before = tokens(original).map { it.lowercase(Locale.ROOT) }.toSet()
        val after = tokens(corrected).distinctBy { it.lowercase(Locale.ROOT) }
        val retained = after.count { it.lowercase(Locale.ROOT) in before }
        if (before.isEmpty() || retained == before.size || retained * 2 < before.size || after.size > before.size + 4) return emptyList()
        return after.filterNot { it.lowercase(Locale.ROOT) in before }.take(8)
    }

    internal class Store(private val file: File) {
        private data class Row(val language: String, val terms: List<String>)

        fun update(id: String, language: String?, terms: List<String>) = synchronized(SpeechVocabulary) {
            val rows = read()
            rows.remove(id)
            val safe = terms.filter(word::matches).distinctBy { it.lowercase(Locale.ROOT) }.take(8)
            if (language != null && language in SpeechLanguages.codes && idPattern.matches(id) && safe.isNotEmpty()) {
                rows[id] = Row(language, safe)
            }
            if (rows.isEmpty()) file.delete() else MemoryStore.writeAtomically(file, rows.entries.toList().takeLast(MAX_NOTES)
                .joinToString("\n") { (id, row) -> (listOf(id, row.language) + row.terms).joinToString("\t") })
            Unit
        }

        /** UTF-8 rows, one language and its bounded prompt per line. Native selects at decode time. */
        fun prompts(): ByteArray = synchronized(SpeechVocabulary) {
            read().values.toList().asReversed().groupBy(Row::language).mapNotNull { (language, rows) ->
                val terms = rows.flatMap(Row::terms)
                val counts = terms.groupingBy { it.lowercase(Locale.ROOT) }.eachCount()
                val ranked = terms.distinctBy { it.lowercase(Locale.ROOT) }.sortedByDescending { counts[it.lowercase(Locale.ROOT)] }
                val selected = mutableListOf<String>()
                var size = 1 // trailing period
                for (term in ranked) {
                    val added = term.toByteArray().size + if (selected.isEmpty()) 0 else 2
                    if (size + added <= MAX_HINT_BYTES) { selected += term; size += added }
                }
                selected.takeIf { it.isNotEmpty() }?.joinToString(", ", prefix = "$language\t", postfix = ".")
            }.joinToString("\n").toByteArray()
        }

        private fun read(): LinkedHashMap<String, Row> {
            val rows = linkedMapOf<String, Row>()
            if (file.isFile && file.length() in 1..96_000) file.forEachLine { line ->
                val cells = line.split('\t')
                if (cells.size in 3..10 && idPattern.matches(cells[0]) && cells[1] in SpeechLanguages.codes) {
                    rows[cells[0]] = Row(cells[1], cells.drop(2).filter(word::matches))
                }
            }
            return rows
        }
    }
}
