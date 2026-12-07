package com.sudhansh6.lumo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.ZonedDateTime

/** Public OurAirports data plus invented [Test] lexicons; no contacts, device, or network reads. */
class EntitiesTest {
    private val now = ZonedDateTime.parse("2026-12-05T23:30:00+03:00[Asia/Qatar]")
    private val entities = Entities(airports)

    @Test fun bundledPublicAirportTableHasUniqueCodesAndUsableCoordinates() {
        assertEquals(airports.size, airports.map { it.code }.toSet().size)
        assertTrue(airports.all { it.code.matches(Regex("[A-Z]{3}")) })
        assertTrue(airports.all { it.lat in -90.0..90.0 && it.lng in -180.0..180.0 })
        assertEquals("San Francisco", airports.single { it.code == "SFO" }.city)
        assertEquals("New York", airports.single { it.code == "JFK" }.city)
        assertEquals("QA", airports.single { it.code == "DOH" }.country)
    }

    @Test fun airportsDateAndTimeHaveExactEndExclusiveUtf16Offsets() {
        // The supplementary-plane plane occupies two UTF-16 code units, not one.
        val text = "[Test] 🛫 SFO → JFK · 12 Dec 2026 · 7:05 pm"
        val expected = listOf(
            Entity(EntityType.AIRPORT, "SFO", "SFO", 10, 13),
            Entity(EntityType.AIRPORT, "JFK", "JFK", 16, 19),
            Entity(EntityType.DATE, "2026-12-12", "12 Dec 2026", 22, 33),
            Entity(EntityType.TIME, "19:05", "7:05 pm", 36, 43),
        )
        assertEquals(expected, entities.recognize(text, now))
        assertEquals(expected, entities.recognize(text, now))
        expected.forEach { assertEquals(it.label, text.substring(it.start, it.end)) }
    }

    @Test fun exactCodeBoundariesAndLongestAirportNameDoNotMakeIntentGuesses() {
        val text = "[Test] SFO; XSFO; SFO9; san francisco international airport"
        val actual = entities.recognize(text, now).filter { it.type == EntityType.AIRPORT }
        val name = airports.single { it.code == "SFO" }.name
        assertEquals(listOf(
            Entity(EntityType.AIRPORT, "SFO", "SFO", 7, 10),
            Entity(EntityType.AIRPORT, "SFO", name, 24, 59),
        ), actual)
    }

    @Test fun ambiguousCityPreservesEveryPublicAirportCandidateAtTheSameSpan() {
        val actual = entities.recognize("[Test] london", now).filter { it.type == EntityType.AIRPORT }
        val expectedCodes = airports.filter { it.city.equals("London", ignoreCase = true) }.map { it.code }.toSet()
        assertTrue(expectedCodes.containsAll(setOf("LHR", "LGW", "LCY")))
        assertTrue(expectedCodes.size > 1)
        assertEquals(expectedCodes, actual.map { it.value }.toSet())
        assertEquals(expectedCodes.size, actual.size)
        assertTrue(actual.all { it.start == 7 && it.end == 13 })
    }

    @Test fun datesUseTheSuppliedLocalDayAndRollOnlyYearlessPastDatesForward() {
        val text = "[Test] today; tomorrow; yesterday; 4 Dec; Dec 5; 2026-01-02; February 29, 2028"
        val actual = entities.recognize(text, now).filter { it.type == EntityType.DATE }
        assertEquals(listOf("2026-12-05", "2026-12-06", "2026-12-04", "2027-12-04", "2026-12-05", "2026-01-02", "2028-02-29"), actual.map { it.value })
        assertEquals(listOf("today", "tomorrow", "yesterday", "4 Dec", "Dec 5", "2026-01-02", "February 29, 2028"), actual.map { text.substring(it.start, it.end) })
        val yearEnd = ZonedDateTime.parse("2026-12-31T23:55:00-08:00[America/Los_Angeles]")
        assertEquals(listOf("2026-12-31", "2027-01-01"), entities.recognize("[Test] today tomorrow", yearEnd).filter { it.type == EntityType.DATE }.map { it.value })
    }

    @Test fun impossibleCalendarDatesAreNotNormalizedIntoValidDates() {
        listOf("2027-02-29", "31 Apr 2027", "February 30, 2028", "2026-13-01", "2026-12-32", "0 Dec 2026").forEach { raw ->
            assertTrue(raw, entities.recognize("[Test] $raw", now).none { it.type == EntityType.DATE })
        }
        assertEquals("2028-02-29", entities.recognize("[Test] 29 Feb 2028", now).single { it.type == EntityType.DATE }.value)
    }

    @Test fun structuralTimesHandleNoonMidnightAndRejectImpossibleHoursOrMinutes() {
        mapOf("12 am" to "00:00", "12 pm" to "12:00", "7pm" to "19:00", "07:05 AM" to "07:05", "23:59" to "23:59").forEach { (raw, value) ->
            assertEquals(Entity(EntityType.TIME, value, raw, 7, 7 + raw.length), entities.recognize("[Test] $raw", now).single { it.type == EntityType.TIME })
        }
        listOf("24:00", "25:30", "12:60", "13:05 pm", "0am").forEach { raw ->
            assertTrue(raw, entities.recognize("[Test] $raw", now).none { it.type == EntityType.TIME })
        }
    }

    @Test fun percentagesAndCountsDoNotStealDigitsFromDatesTimesOrDecimals() {
        val actual = entities.recognize("[Test] 40% 3 USD 123.45 2026-12-12 9:05 12.5 -4 +5 6x", now)
        assertEquals(listOf("40", "3"), actual.filter { it.type == EntityType.COUNT }.map { it.value })
    }

    @Test fun privateLexiconsUseOnlyExactInventedNamesWithTheirOriginalSpans() {
        val recognizer = Entities(emptyList(), listOf(
            Entities.Name(EntityType.PERSON, "test-contact", "[Test] Mira North", listOf("Mira North")),
            Entities.Name(EntityType.APP, "test.orbit.browser", "[Test] Orbit Browser", listOf("Orbit Browser")),
            Entities.Name(EntityType.PLACE, "test-place", "[Test] Cedar House", listOf("Cedar House")),
        ))
        val text = "[Test] Mira North; Orbit Browser; Cedar House; Mira Northern"
        assertEquals(listOf(
            Entity(EntityType.PERSON, "test-contact", "[Test] Mira North", 7, 17),
            Entity(EntityType.APP, "test.orbit.browser", "[Test] Orbit Browser", 19, 32),
            Entity(EntityType.PLACE, "test-place", "[Test] Cedar House", 34, 45),
        ), recognizer.recognize(text, now))
    }

    companion object {
        private val airports = Entities.airports(listOf(
            File("src/main/assets/entities/airports.tsv"),
            File("app/src/main/assets/entities/airports.tsv"),
        ).first(File::isFile).readText())
    }

    @Test fun everydayFlightPhrasingResolvesToMainAirportsAndTheComingWeekday() {
        val found = entities.recognize("flights sfo to vegas next friday", now)
        assertEquals(listOf("SFO"), found.filter { it.type == EntityType.AIRPORT && it.start == 8 }.map { it.value })
        assertEquals(listOf("LAS"), found.filter { it.type == EntityType.AIRPORT && it.start == 15 }.map { it.value })
        assertEquals(listOf(Entity(EntityType.DATE, "2026-12-11", "next friday", 21, 32)), found.filter { it.type == EntityType.DATE })
        assertTrue("LAS" in entities.recognize("[Test] Las Vegas", now).filter { it.type == EntityType.AIRPORT }.map { it.value })
        // Everyday words are never read as airport codes.
        assertTrue(entities.recognize("[Test] for the one", now).none { it.type == EntityType.AIRPORT })
    }
}
