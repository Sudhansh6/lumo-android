package com.sudhansh6.lumo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The user (19 Nov): "Remove the demo data." Nothing shipped may carry invented places, people or facts that
 * could render as if they were the user's: every card comes from a real source or shows an honest empty state.
 * Home renders source-backed skill hits only; the agent emits config, not invented view records.
 */
class NoDemoDataTest {
    private val banned = Regex(
        "\\b(goa|bengaluru|bangalore|mumbai|delhi|hyderabad|chennai|pune|kolkata|koramangala|indiranagar|whitefield|" +
            "kempegowda|priya|rahul|ananya|arjun|john doe|jane doe|lorem|gate 12|seat 14c|" +
            // Airports and zones: a ride goes to the booking's own airport, placed by the geocoder; times use the phone's zone.
            "international airport|asia/kolkata|india standard time)\\b",
        RegexOption.IGNORE_CASE
    )
    /** Airport and zone codes, case-sensitive so ordinary words never match. */
    private val bannedCodes = Regex("\\b(BLR|BOM|DEL|GOI|GOX|HYD|MAA|CCU|PNQ|COK|IST)\\b")

    @Test fun shippedCodeAndPromptsCarryNoDemoPlacesPeopleOrFacts() {
        val code = File("src/main/java").walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
        val assets = File("src/main/assets").walkTopDown().filter { it.isFile && it.extension in setOf("md", "html", "js", "json", "css") }.toList()
        assertTrue("main sources not found", code.isNotEmpty())
        val hits = (code + assets).flatMap { file ->
            file.readLines().mapIndexedNotNull { i, raw ->
                val line = raw.trim()
                val comment = file.extension == "kt" && (line.startsWith("//") || line.startsWith("*") || line.startsWith("/*"))
                if (comment) return@mapIndexedNotNull null
                val code = line.substringBefore(" // ")
                (banned.find(code) ?: bannedCodes.find(code))?.let { "${file.path}:${i + 1}: ${it.value}" }
            }
        }
        assertEquals("demo data in the shipped app", emptyList<String>(), hits)
    }

    /** The user (19 Nov): "Is the Bangalore airport placeholder still present?" No bundled city fare or place model, ever. */
    @Test fun noBundledCityModels() {
        val assets = File("src/main/assets")
        assertTrue(assets.isDirectory)
        assertEquals(emptyList<String>(), listOf("fares", "places").flatMap { dir -> File(assets, dir).walkTopDown().filter { it.isFile }.map { it.path }.toList() })
        val tables = Regex("""(?:"[A-Z]{3}"\s*,\s*){4,}""")
        val code = File("src/main/java").walkTopDown().filter { it.isFile && it.extension == "kt" }
            .filter { file -> tables.containsMatchIn(file.readText()) }.map { it.name }.toList()
        assertEquals("built-in airport-code tables", emptyList<String>(), code)
    }

    @Test fun anEmptySourceSnapshotNeverBecomesInventedHomeContent() {
        val now = java.time.ZonedDateTime.parse("2026-12-05T12:00:00Z")
        val local = HomeFloor.compose(emptyList(), skillFixtures(), now)
        assertTrue(local.skills.isEmpty())
        assertTrue(HomeRenderer.render(now, local).contains("Nothing needs you"))
    }
}
