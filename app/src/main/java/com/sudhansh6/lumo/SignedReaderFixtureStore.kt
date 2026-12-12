package com.sudhansh6.lumo

import android.util.AtomicFile
import java.io.File

/** Synthetic-only persistence. Never registers a source or writes to the normal reader catalog. */
internal class SignedReaderFixtureStore(root: File, scope: SourceProfileScope, private val page: String) {
    private val file = AtomicFile(File(root, "synthetic-reader-${scope.profileName}"))
    private val binding = "${scope.id}:${scope.generation}:$page"
    init { require(scope.origin == SourceProfileScope.fixtureOrigin && scope.permits(page)) }

    enum class State { REVIEW, APPLIED }
    data class Entry(val state: State, val recipe: AuthoredConnector)

    fun read(): Entry? = try {
        val lines = file.openRead().use {
            val bytes = ByteArray(2_500)
            val count = it.read(bytes)
            require(count in 1 until bytes.size && it.read() == -1)
            String(bytes, 0, count, Charsets.UTF_8)
        }.split('\n')
        if (lines.size != 3 || lines[0] != binding) null
        else {
            val state = State.valueOf(lines[1])
            AuthoredConnectors.decode(lines[2])?.takeIf(::allowed)?.let { Entry(state, it) }
        }
    } catch (_: Exception) { null }

    fun write(entry: Entry) {
        require(allowed(entry.recipe))
        val stream = file.startWrite()
        try {
            stream.write("$binding\n${entry.state.name}\n${AuthoredConnectors.encode(entry.recipe)}".toByteArray(Charsets.UTF_8))
            file.finishWrite(stream)
        } catch (e: Exception) {
            file.failWrite(stream)
            throw e
        }
        check(read() == entry)
    }

    fun absent(): Boolean = !file.baseFile.exists() && !File(file.baseFile.path + ".bak").exists() &&
        !File(file.baseFile.path + ".new").exists()

    fun remove() {
        file.delete()
        check(absent())
    }

    private fun allowed(recipe: AuthoredConnector) = recipe.fallback == null && recipe.publicLinkedAt == 0L &&
        runCatching { recipe.validated() }.isSuccess
}
