package com.sudhansh6.lumo

import android.content.Context
import java.io.File

/**
 * Built-in skills are folders, `assets/skills/<id>/`; each file in a folder is one part of that skill (see
 * `assets/skills/README.md`). Without a Context (JVM unit tests) the bundled folders are read from the source tree.
 */
internal object SkillFiles {
    private val roots = listOf("src/main/assets/skills", "app/src/main/assets/skills")

    /** (folder id, text) for every skill folder that has a file called [name], in folder-name order. */
    fun read(context: Context?, name: String): List<Pair<String, String>> {
        if (context != null) return context.assets.list("skills").orEmpty().sorted().mapNotNull { id ->
            runCatching { context.assets.open("skills/$id/$name").bufferedReader().use { id to it.readText() } }.getOrNull()
        }
        val root = roots.map(::File).firstOrNull { it.isDirectory } ?: return emptyList()
        return root.listFiles().orEmpty().filter { it.isDirectory }.sortedBy { it.name }
            .mapNotNull { dir -> File(dir, name).takeIf { it.isFile }?.let { dir.name to it.readText() } }
    }
}
