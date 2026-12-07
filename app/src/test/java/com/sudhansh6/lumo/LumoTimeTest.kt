package com.sudhansh6.lumo

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant
import java.time.ZoneId
import java.util.TimeZone

class LumoTimeTest {
    @Test fun formatterIncludesZoneAndInstantOffsetAndNowFollowsZoneChanges() {
        val winter = Instant.parse("2026-12-05T16:42:00Z")
        val qatar = ZoneId.of("Asia/Qatar")
        val london = ZoneId.of("Europe/London")
        assertEquals("Saturday 5 December 2026, 19:42 (Asia/Qatar, UTC+03:00)", LumoTime.format(winter.atZone(qatar)))
        assertEquals("Saturday 5 December 2026, 16:42 (Europe/London, UTC+00:00)", LumoTime.format(winter.atZone(london)))
        assertEquals("Sunday 5 July 2026, 17:42 (Europe/London, UTC+01:00)",
            LumoTime.format(Instant.parse("2026-07-05T16:42:00Z").atZone(london)))
        val original = TimeZone.getDefault()
        try {
            TimeZone.setDefault(TimeZone.getTimeZone(qatar))
            assertEquals(qatar, LumoTime.now().zone)
            assertEquals(qatar, Answers.timeIn("London")!!.comparedZone)
            TimeZone.setDefault(TimeZone.getTimeZone(london))
            assertEquals(london, LumoTime.now().zone)
            assertEquals(london, Answers.timeIn("Qatar")!!.comparedZone)
            assertEquals("Saturday 5 December 2026, 16:42 (Europe/London, UTC+00:00)", LumoTime.format(winter))
        } finally { TimeZone.setDefault(original) }
    }
}
