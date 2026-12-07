package com.sudhansh6.lumo

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.work.CoroutineWorker
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.InputStream
import java.util.zip.ZipInputStream

/**
 * "Share to Lumo" from any app (ACTION_SEND / ACTION_SEND_MULTIPLE, any type). The user chose Lumo in the share
 * sheet, so nothing is read without their action. This invisible activity only copies what was shared into
 * app-private staging and finishes; [ShareImportWorker] turns it into Notes pages (Space "Shared", or the zip's
 * own Spaces) and indexes them. Nothing leaves the device.
 */
class ShareActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val shared = intent
        if (shared.action != Intent.ACTION_SEND && shared.action != Intent.ACTION_SEND_MULTIPLE) { finish(); return }
        Toast.makeText(this, "Saving to Lumo Notes…", Toast.LENGTH_SHORT).show()
        Thread {
            val staged = runCatching { ShareInbox.stage(applicationContext, shared) }.getOrNull()
            if (staged != null) ShareImportWorker.enqueue(applicationContext, staged)
            runOnUiThread {
                if (staged == null) Toast.makeText(this, "Lumo could not read what was shared.", Toast.LENGTH_SHORT).show()
                finish()
            }
        }.start()
    }
}

@Serializable
internal data class ShareManifest(
    val subject: String = "",
    val text: String = "",
    val files: List<SharedFile> = emptyList(),
    /** [JournalImport.MODE_REMOVE] takes back an earlier journal import: only text identical to what is sent is removed. */
    val journalMode: String = "",
)

@Serializable
internal data class SharedFile(val stage: String, val name: String, val mime: String = "")

internal object ShareInbox {
    private const val MAX_STREAMS = 20
    private const val MAX_STREAM_BYTES = 1L shl 30
    val json = Json { ignoreUnknownKeys = true }

    fun root(context: Context) = File(context.noBackupFilesDir, "share-inbox")

    /** Copies the shared text and streams; returns the staging dir, or null when nothing usable was shared. */
    fun stage(context: Context, intent: Intent): File? {
        val dir = File(root(context), "${System.currentTimeMillis()}-${(1000..9999).random()}").apply { mkdirs() }
        val text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()?.trim()?.take(400_000).orEmpty()
        val subject = intent.getStringExtra(Intent.EXTRA_SUBJECT)?.trim()?.take(300).orEmpty()
        val files = streams(intent).take(MAX_STREAMS).mapIndexedNotNull { index, uri ->
            val stage = "f$index"
            val copied = runCatching {
                context.contentResolver.openInputStream(uri)?.use { input -> File(dir, stage).outputStream().use { copyCapped(input, it, MAX_STREAM_BYTES) } }
            }.getOrNull() ?: return@mapIndexedNotNull null
            if (copied < 0) { File(dir, stage).delete(); return@mapIndexedNotNull null }
            SharedFile(stage, safeName(displayName(context, uri) ?: "shared"), context.contentResolver.getType(uri).orEmpty())
        }
        if (text.isEmpty() && files.isEmpty()) { dir.deleteRecursively(); return null }
        val mode = intent.getStringExtra(JournalImport.EXTRA_MODE)?.takeIf { it == JournalImport.MODE_REMOVE }.orEmpty()
        File(dir, "manifest.json").writeText(json.encodeToString(ShareManifest.serializer(), ShareManifest(subject, text, files, mode)))
        return dir
    }

    @Suppress("DEPRECATION")
    private fun streams(intent: Intent): List<Uri> = when (intent.action) {
        Intent.ACTION_SEND_MULTIPLE -> intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM).orEmpty()
        else -> listOfNotNull(intent.getParcelableExtra(Intent.EXTRA_STREAM))
    }

    private fun displayName(context: Context, uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/')

    fun safeName(name: String): String = name.substringAfterLast('/').substringAfterLast('\\')
        .replace(Regex("[^\\p{L}\\p{N} ._()-]"), "_").trim().take(120).ifBlank { "shared" }

    /** Copies at most [limit] bytes; returns the byte count, or -1 when the stream is larger than [limit]. */
    fun copyCapped(input: InputStream, output: java.io.OutputStream, limit: Long): Long {
        val buffer = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            val read = input.read(buffer)
            if (read < 0) return total
            total += read
            if (total > limit) return -1
            output.write(buffer, 0, read)
        }
    }
}

/** Reads a zip (and zips nested inside it) into text files plus staged media. Entry names never become file paths. */
internal object ZipTree {
    data class Contents(val files: List<ImportFile>, val media: Map<String, File>)

    private const val MAX_ENTRIES = 20_000
    private const val MAX_TEXT_BYTES = 4L shl 20
    private const val MAX_MEDIA_BYTES = 200L shl 20
    private const val MAX_TOTAL_BYTES = 4L shl 30

    fun read(input: InputStream, stage: File): Contents {
        stage.mkdirs()
        val files = mutableListOf<ImportFile>()
        val media = linkedMapOf<String, File>()
        var entries = 0
        var total = 0L
        fun walk(zip: ZipInputStream, depth: Int) {
            while (true) {
                val entry = zip.nextEntry ?: return
                if (++entries > MAX_ENTRIES) return
                if (entry.isDirectory) continue
                val path = FolderImport.normalize(entry.name)
                val name = path.substringAfterLast('/')
                when {
                    name.endsWith(".zip", ignoreCase = true) && depth < 2 -> walk(ZipInputStream(zip), depth + 1)
                    FolderImport.isText(path) -> {
                        val bytes = java.io.ByteArrayOutputStream()
                        val size = ShareInbox.copyCapped(zip, bytes, MAX_TEXT_BYTES)
                        if (size >= 0) { total += size; files += ImportFile(path, bytes.toString(Charsets.UTF_8.name())) }
                    }
                    else -> {
                        val target = File(stage, "m${media.size}")
                        val size = target.outputStream().use { ShareInbox.copyCapped(zip, it, MAX_MEDIA_BYTES) }
                        if (size >= 0) { total += size; media[path] = target; files += ImportFile(path, null) } else target.delete()
                    }
                }
                if (total > MAX_TOTAL_BYTES) return
            }
        }
        walk(ZipInputStream(input), 0)
        return Contents(files, media)
    }
}

/** Builds Notes pages from one staged share. Pure apart from the media copy callback. */
internal object SharePages {
    const val SHARED_SPACE = "Shared"
    private val url = Regex("^https?://\\S+$")

    fun spaceId(title: String = SHARED_SPACE) = FolderImport.looseSpaceId(title)

    fun sharedSpace(now: Long) = NotePage(spaceId(), SHARED_SPACE, null, 0, spaceId(), "", now, "import", NotePageFormat.PRIVACY_LOCAL)

    /** One page for shared text or a link; identical shares map to the same page. Newest first in "Shared". */
    fun textPage(subject: String, text: String, now: Long): NotePage {
        val firstLine = text.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty().trim()
        val title = subject.ifBlank { firstLine.removePrefix("https://").removePrefix("http://") }.take(80).ifBlank { "Shared text" }
        val body = text.lines().joinToString("\n") { line -> if (url.matches(line.trim())) "[${line.trim()}](${line.trim()})" else line }
        return child("share:$subject\u0000$text", title, body, now)
    }

    fun filePage(name: String, storedPath: String, image: Boolean, now: Long): NotePage =
        child("file:$storedPath", name, (if (image) "![$name]($storedPath)" else "[$name]($storedPath)") + "\n", now)

    private fun child(key: String, title: String, body: String, now: Long) = NotePage(
        id = "p-" + NotePageFormat.sha32(key), title = title, parent = spaceId(), order = -(now / 1000).toInt(), space = spaceId(),
        body = body.trimEnd('\n') + "\n", updatedAt = now, source = "import", privacy = NotePageFormat.PRIVACY_LOCAL,
    )
}

class ShareImportWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val root = ShareInbox.root(applicationContext).canonicalFile
        val dir = inputData.getString(KEY_DIR)?.let { File(it).canonicalFile }?.takeIf { it.parentFile == root && it.isDirectory }
            ?: return@withContext Result.success()
        try {
            val manifest = ShareInbox.json.decodeFromString(ShareManifest.serializer(), File(dir, "manifest.json").readText())
            // Text already in Lumo's journal format (@YYYY-MM-DD days, e.g. an exported diary) merges into the journal by day.
            if (manifest.journalMode == JournalImport.MODE_REMOVE) {
                val removed = journalTexts(dir, manifest).sumOf { NoteStore.unmergeJournal(applicationContext, Journal.parse(it)) }
                OrchestratorStore.recordRun(applicationContext.filesDir, "share-${dir.name}-journal", "ShareToLumo", "complete", "Removed an import from $removed journal days")
                return@withContext Result.success()
            }
            val days = journalTexts(dir, manifest).sumOf { NoteStore.mergeJournal(applicationContext, Journal.parse(it)) }
            if (days > 0) {
                OrchestratorStore.recordRun(applicationContext.filesDir, "share-${dir.name}-journal", "ShareToLumo", "complete", "Added $days days to your journal")
            }
            val counts = NoteStore.importPages(applicationContext, pagesFor(dir, manifest))
            OrchestratorStore.recordRun(applicationContext.filesDir, "share-${dir.name}", "ShareToLumo", "complete",
                "Saved to Notes: ${counts.added} added, ${counts.updated} updated, ${counts.skipped} unchanged")
        } catch (_: Exception) {
            OrchestratorStore.recordRun(applicationContext.filesDir, "share-${dir.name}", "ShareToLumo", "failed", "Could not import the shared item")
        } finally {
            dir.deleteRecursively()
        }
        Result.success()
    }

    private fun journalTexts(dir: File, manifest: ShareManifest): List<String> =
        (listOf(manifest.text) + manifest.files.filter { FolderImport.isText(it.name) }.mapNotNull { file ->
            File(dir, file.stage).takeIf { it.parentFile == dir && it.isFile }?.readText()?.take(4_000_000)
        }).filter(JournalImport::isJournal)

    private fun pagesFor(dir: File, manifest: ShareManifest): List<NotePage> {
        val now = System.currentTimeMillis()
        val pages = mutableListOf<NotePage>()
        var shared = false
        if (manifest.text.isNotBlank() && !JournalImport.isJournal(manifest.text)) { pages += SharePages.textPage(manifest.subject, manifest.text, now); shared = true }
        val looseText = mutableListOf<ImportFile>()
        manifest.files.forEach { file ->
            val staged = File(dir, file.stage).takeIf { it.parentFile == dir && it.isFile } ?: return@forEach
            when {
                // A chat assistant's data export (conversations.json, alone or in its zip): one page per conversation.
                ChatExport.isExport(file.name) -> pages += staged.inputStream().buffered().use { ChatExport.pages(it, now) }
                file.name.endsWith(".zip", ignoreCase = true) || file.mime == "application/zip" -> {
                    val contents = staged.inputStream().buffered().use { ZipTree.read(it, File(dir, "${file.stage}-zip")) }
                    val export = contents.media.entries.firstOrNull { ChatExport.isExport(it.key) && !it.key.contains('/') }?.value
                    if (export != null) { pages += export.inputStream().buffered().use { ChatExport.pages(it, now) }; return@forEach }
                    val title = FolderImport.splitId(file.name.substringBeforeLast('.')).first.ifBlank { "Imported" }
                    pages += FolderImport.pages(ImportInput(contents.files, title) { path ->
                        contents.media[path]?.let { NotesMedia.store(applicationContext, it, path.substringAfterLast('/')) }
                    }, now)
                }
                FolderImport.isText(file.name) -> staged.readText().take(4_000_000).let { text ->
                    if (!JournalImport.isJournal(text)) looseText += ImportFile(file.name, text)
                }
                else -> NotesMedia.store(applicationContext, staged, file.name)?.let { stored ->
                    pages += SharePages.filePage(file.name, stored, file.mime.startsWith("image/"), now); shared = true
                }
            }
        }
        if (looseText.isNotEmpty()) pages += FolderImport.pages(ImportInput(looseText, SharePages.SHARED_SPACE) { null }, now)
        if (shared && pages.none { it.id == SharePages.spaceId() }) pages += SharePages.sharedSpace(now)
        return pages
    }

    companion object {
        private const val KEY_DIR = "dir"
        fun enqueue(context: Context, dir: File) {
            WorkManager.getInstance(context).enqueue(OneTimeWorkRequestBuilder<ShareImportWorker>().setInputData(workDataOf(KEY_DIR to dir.path)).build())
        }
    }
}

/** Journal-format text: only `@YYYY-MM-DD` day sections, nothing before the first day. Pure. */
internal object JournalImport {
    const val EXTRA_MODE = "com.sudhansh6.lumo.extra.JOURNAL_MODE"
    const val MODE_REMOVE = "remove"

    /**
     * Takes [incoming]'s days back out of [current]: removes only text identical to an incoming day's body, so it
     * can never delete anything the sender doesn't already have verbatim. A day left empty is dropped (today stays).
     */
    fun unmerge(current: Journal, incoming: Journal, today: java.time.LocalDate = java.time.LocalDate.now()): Pair<Journal, Int> {
        val sections = current.sections.toMutableList()
        var changed = 0
        incoming.sections.forEach { day ->
            val body = day.body.trim('\n')
            if (body.isBlank()) return@forEach
            val index = sections.indexOfLast { it.date == day.date }
            if (index < 0) return@forEach
            val existing = sections[index].body
            val remaining = when {
                existing.trim('\n') == body -> ""
                existing.contains("\n\n$body") -> existing.replaceFirst("\n\n$body", "")
                existing.contains("$body\n\n") -> existing.replaceFirst("$body\n\n", "")
                existing.contains(body) -> existing.replaceFirst(body, "")
                else -> return@forEach
            }
            changed++
            if (remaining.isBlank() && day.date != today) sections.removeAt(index)
            else sections[index] = sections[index].copy(body = if (remaining.isBlank()) "\n" else remaining.trimEnd('\n') + "\n")
        }
        return (if (changed == 0) current else current.copy(sections = sections)) to changed
    }

    fun isJournal(text: String): Boolean {
        if (text.isBlank()) return false
        val parsed = Journal.parse(text)
        return parsed.sections.isNotEmpty() && parsed.preamble.isBlank()
    }

    /**
     * Adds [incoming]'s days to [current]: a new day is inserted in date order; text already present in that day is
     * skipped, so importing the same export twice changes nothing. Returns the merged journal and the days changed.
     */
    fun merge(current: Journal, incoming: Journal): Pair<Journal, Int> {
        val sections = current.sections.toMutableList()
        var changed = 0
        incoming.sections.forEach { day ->
            val body = day.body.trim('\n')
            if (body.isBlank()) return@forEach
            val index = sections.indexOfLast { it.date == day.date }
            if (index >= 0) {
                val existing = sections[index]
                if (existing.body.contains(body)) return@forEach
                val base = existing.body.trimEnd('\n')
                sections[index] = existing.copy(headingHasNewline = true, body = (if (base.isBlank()) "" else "$base\n\n") + body + "\n")
            } else {
                sections += JournalSection(day.date, "$body\n", headingHasNewline = true)
            }
            changed++
        }
        if (changed == 0) return current to 0
        return current.copy(sections = sections.sortedBy { it.date }) to changed
    }
}

/** Imported and shared media live under filesDir/notes/media/import/<content hash>/<name> (deduplicated). */
internal object NotesMedia {
    private const val MAX_BYTES = 200L shl 20

    fun store(context: Context, source: File, name: String): String? = runCatching {
        if (source.length() > MAX_BYTES) return null
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        source.inputStream().use { input -> val buffer = ByteArray(64 * 1024); while (true) { val n = input.read(buffer); if (n < 0) break; digest.update(buffer, 0, n) } }
        val hash = digest.digest().take(12).joinToString("") { "%02x".format(it) }
        val relative = "media/import/$hash/${ShareInbox.safeName(name)}"
        val target = File(File(context.filesDir, "notes"), relative)
        if (!target.isFile) { target.parentFile?.mkdirs(); source.copyTo(target, overwrite = true) }
        relative
    }.getOrNull()
}
