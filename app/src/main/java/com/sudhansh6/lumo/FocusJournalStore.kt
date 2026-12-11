package com.sudhansh6.lumo

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.time.LocalDate

/** A Focus uses the same Journal document/editor, but its writing stays local to its immutable ID. */
internal object FocusJournalStore {
    private fun file(root: File, focusId: String): File {
        require(focusId.isNotBlank())
        val key = MessageDigest.getInstance("SHA-256").digest(focusId.toByteArray()).joinToString("") { "%02x".format(it) }
        return File(File(root, "focus-journals"), "$key.md")
    }

    @Synchronized
    fun read(root: File, focusId: String, today: LocalDate): Journal =
        file(root, focusId).let { if (it.exists()) Journal.parse(it.readText()) else Journal() }.ensureToday(today)

    @Synchronized
    fun save(root: File, focusId: String, date: LocalDate, after: String?, text: String): Journal =
        edit(root, focusId, date) { current ->
            current.replaceTextRun(date, after, text).takeIf { it.structure() == current.structure() } ?: current
        }

    @Synchronized
    fun promote(root: File, focusId: String, date: LocalDate, today: LocalDate): Journal =
        edit(root, focusId, today) { current ->
            current.promoteDates(date, today).takeIf {
                it.structure().flatMap { row -> row.second }.sorted() == current.structure().flatMap { row -> row.second }.sorted()
            } ?: current
        }

    private fun edit(root: File, focusId: String, today: LocalDate, change: (Journal) -> Journal): Journal {
        val current = read(root, focusId, today)
        val next = change(current)
        if (next == current) return next
        val dest = file(root, focusId)
        check(dest.parentFile!!.isDirectory || dest.parentFile!!.mkdirs())
        val tmp = File.createTempFile("journal-", ".tmp", dest.parentFile)
        try {
            tmp.writeText(next.serialize())
            Files.move(tmp.toPath(), dest.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            tmp.delete()
        }
        return next
    }
}
