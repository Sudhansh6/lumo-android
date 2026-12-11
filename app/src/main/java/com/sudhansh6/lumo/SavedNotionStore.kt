package com.sudhansh6.lumo

import android.app.KeyguardManager
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.util.AtomicFile
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Private to this Android profile. Outside filesDir/notes, indexes, backups, bus payloads and workers. */
internal object SavedNotionStore {
    private val changes = MutableStateFlow(0L)
    val generation = changes.asStateFlow()
    // Preserve the exact on-disk key from older builds; it is not a title or default.
    private fun file(c: Context) = AtomicFile(File(c.noBackupFilesDir, "glean-work.snapshot"))
    internal fun digest(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    /** Called under NotionStore's lock on replacement and unlink, also when the user forgets a file. */
    fun forget(c: Context) = synchronized(NotionStore) {
        file(c).delete()
        changes.value++
    }

    fun forgetIfCurrent(c: Context, generation: Long) = synchronized(NotionStore) {
        if (generation == changes.value) forget(c)
        status(c)
    }

    private const val DOCUMENT = "document"
    private fun currentOwner(c: Context) = NotionStore.connectionStamp(c) ?: DOCUMENT

    private fun read(c: Context, owner: String): WorkPage? {
        val f = file(c)
        if (!f.baseFile.exists()) return null
        val record = requireNotNull(SettingsStore.decryptContextRecord(f.readFully().toString(Charsets.UTF_8)))
        val obj = requireNotNull(NotionClient.parse(record))
        if (obj.str("owner") != owner) { f.delete(); return null }
        val id = requireNotNull(obj.str("id"))
        require(if (owner == DOCUMENT) id.startsWith("file:") else SavedNotionPage.id(id) == id)
        return WorkPage(id, requireNotNull(obj.str("body")), obj.str("title"))
    }

    private fun save(c: Context, owner: String, page: WorkPage) {
        val encrypted = SettingsStore.encryptContextRecord(buildJsonObject {
            put("owner", owner); put("id", page.id); put("body", page.body); page.title?.let { put("title", it) }
        }.toString())
        val f = file(c)
        val stream = f.startWrite()
        try { stream.write(encrypted.toByteArray(Charsets.UTF_8)); f.finishWrite(stream) }
        catch (e: Exception) { f.failWrite(stream); throw e }
    }

    fun blocked(c: Context): WorkState? = when {
        c.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked != false -> WorkState.Locked
        TestData.shown(c) || ActionPolicy.decide(ActionPolicy.READ_CONTEXT) != ActionDisposition.AUTO -> WorkState.Disabled
        else -> null
    }

    /** No network, no sync-on-open. Reads only a cache belonging to the current connection. */
    fun status(c: Context): WorkState = synchronized(NotionStore) {
        blocked(c)?.let { return it }
        try {
            val owner = currentOwner(c)
            read(c, owner)?.let { WorkState.Saved(it) } ?: if (owner == DOCUMENT) WorkState.Disconnected else WorkState.NotLoaded
        } catch (_: Exception) { file(c).delete(); WorkState.Failed }
    }

    /** Neither a late response nor a stale picker/selection may repopulate a disconnected or replaced account. */
    private inline fun operation(c: Context, generation: Long, active: () -> Boolean = { true }, action: (String, WorkPage?) -> WorkState): WorkState {
        return try {
            val (owner, previous) = synchronized(NotionStore) {
                blocked(c)?.let { return it }
                if (!active() || generation != changes.value) return WorkState.AccessLost
                val owner = currentOwner(c)
                owner to read(c, owner)
            }
            val result = action(owner, previous)
            synchronized(NotionStore) {
                blocked(c)?.let { return it }
                if (!active() || generation != changes.value || owner != currentOwner(c)) return WorkState.AccessLost
                when (result) {
                    is WorkState.Saved -> if (!result.offline) return SavedNotionPage.commit(result.page, { save(c, owner, it) }, { read(c, owner) })
                    WorkState.Mismatch, WorkState.AccessLost, WorkState.Disconnected, WorkState.NotFound -> if (owner != DOCUMENT) file(c).delete()
                    else -> Unit // a transient failure never replaces a successful snapshot
                }
                result
            }
        } catch (_: Exception) { WorkState.Failed }
    }

    @Synchronized fun pull(c: Context, generation: Long, selected: String? = null, requestedTitle: String? = null, active: () -> Boolean = { true }): WorkState = operation(c, generation, active) { owner, previous ->
        if (owner == DOCUMENT) return@operation WorkState.Disconnected
        val transport = synchronized(NotionStore) {
            if (changes.value != generation || owner != currentOwner(c)) return@operation WorkState.AccessLost
            NotionStore.workToken(c)?.let(::OkHttpNotionTransport) ?: return@operation WorkState.AccessLost
        }
        val reader = NotionClient(NotionTransport { method, path, body ->
            // All decisions are rechecked before each HTTP exchange, including retries.
            check(active() && blocked(c) == null && synchronized(NotionStore) { changes.value == generation && currentOwner(c) == owner })
            transport.send(method, path, body)
        }, maxAttempts = 1)
        SavedNotionPull(reader).load(previous, selected, requestedTitle)
    }

    @Synchronized fun importDocument(c: Context, generation: Long, uri: Uri): WorkState = operation(c, generation) { owner, previous ->
        if (owner != DOCUMENT) return@operation WorkState.Failed
        // No external receiver, persisted URI permission, tree grant, web URL, or cloud provider.
        if (uri.scheme != "content" || uri.authority !in setOf("com.android.externalstorage.documents", "com.android.providers.downloads.documents") ||
            !DocumentsContract.isDocumentUri(c, uri) || DocumentsContract.isTreeUri(uri)) return@operation WorkState.Mismatch
        val name = c.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        } ?: return@operation WorkState.Mismatch
        SavedNotionPage.importFile(name, digest(uri.toString().toByteArray()), previous?.id, previous?.title) {
            requireNotNull(c.contentResolver.openInputStream(uri))
        }
    }
}
