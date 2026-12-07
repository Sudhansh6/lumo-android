package com.sudhansh6.lumo

import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** A bounded, private journal, independent of logcat and model analytics. All cooperating processes lock a
 * stable sibling (never the file being replaced) across the entire read/merge/rename. The JVM guard prevents
 * overlapping locks from different instances in the same process. An interrupted write leaves the old file. */
internal class DiagnosticJournal(private val file: File) {
    private val lockFile = File(file.parentFile, file.name + ".lock")
    private val temporary = File(file.parentFile, file.name + ".tmp")

    fun exchange(additions: List<DiagnosticRecord> = emptyList(), clock: () -> Long): List<DiagnosticRecord> = synchronized(localLock) {
        RandomAccessFile(lockFile, "rw").use { lock ->
            lock.channel.lock().use {
                // No unbounded reads, and don't interpret an IO/permission error as an empty history.
                val text = try {
                    file.inputStream().use { if (it.channel.size() <= MAX_BYTES) it.bufferedReader(Charsets.US_ASCII).readText() else null }
                } catch (e: FileNotFoundException) { if (Files.notExists(file.toPath())) "" else throw e }
                val old = text.orEmpty().lineSequence().filter { it.isNotEmpty() }.take(DiagnosticHistory.LIMIT).mapNotNull(DiagnosticRecord::decode).toList()
                // Sample wall time inside the lock; a competing writer may have committed while we waited.
                val rows = DiagnosticHistory.visible(additions + old, clock())
                val updated = rows.joinToString("") { it.encode() + "\n" }
                if (text != updated) {
                    FileOutputStream(temporary).use { it.write(updated.toByteArray(Charsets.US_ASCII)); it.fd.sync() }
                    Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                } else {
                    // Clear a bounded partial file left by a killed writer, even if no new records arrived.
                    Files.deleteIfExists(temporary.toPath())
                }
                rows
            }
        }
    }

    companion object {
        private val localLock = Any()
        private const val MAX_BYTES = 32 * 1024L
    }
}
