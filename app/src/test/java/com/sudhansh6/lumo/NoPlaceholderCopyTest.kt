package com.sudhansh6.lumo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * docs/RULES.md "Real data": the shipped app never shows filler or invented records. Every screen shows
 * the user's real state or an honest empty state. These are the phrases the user called out on the phone
 * (U15, 19 Nov round 3) plus generic filler; input hints such as "Ask anything" are fine.
 */
class NoPlaceholderCopyTest {
    private val banned = listOf(
        "find anything", "your quiet co-pilot", "transcript will appear here", "lumo is listening",
        "coming soon", "lorem ipsum", "placeholder text", "demo data", "sample data", "mock data",
        "dummy", "not implemented", "john doe", "jane doe", "acme"
    )

    @Test fun shippedSourcesAndAssetsCarryNoFillerCopy() {
        val roots = listOf(File("src/main/java"), File("src/main/assets"), File("src/main/res"))
        val files = roots.filter { it.isDirectory }.flatMap { root ->
            root.walkTopDown().onEnter { it.name != "vendor" }.filter { it.isFile && it.extension in setOf("kt", "json", "html", "md", "xml", "js") }.toList()
        }
        assertTrue("main sources not found", files.isNotEmpty())
        val hits = files.flatMap { file ->
            file.readLines().mapIndexedNotNull { i, line ->
                // Only user-visible text: string literals in code, the whole line elsewhere.
                val text = if (file.extension == "kt") Regex("\"([^\"]*)\"").findAll(line).joinToString(" ") { it.groupValues[1] } else line
                banned.firstOrNull { text.lowercase().contains(it) }?.let { "${file.path}:${i + 1}: $it" }
            }
        }
        assertEquals("placeholder copy in the shipped app", emptyList<String>(), hits)
    }
}
