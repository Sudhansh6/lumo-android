package com.sudhansh6.lumo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Legacy content scrub. Invented rows only. */
class LegacyScrubTest {
    @Test
    fun notificationRowsKeepOnlyMetadata() {
        val old = """{"pkg":"com.example.chat","app":"Chat","title":"[Test] Sam","text":"Your code is 123456","bigText":null,"subText":"x","category":"msg","postTime":5,"key":"k1"}"""
        val scrubbed = LegacyScrubRules.notificationRow(old)!!
        assertFalse(scrubbed, scrubbed.contains("Sam") || scrubbed.contains("123456") || scrubbed.contains("\"x\""))
        assertTrue(scrubbed, scrubbed.contains("\"title\":null") && scrubbed.contains("\"key\":\"k1\"") && scrubbed.contains("\"postTime\":5"))
        val current = """{"pkg":"p","title":null,"text":null,"bigText":null,"subText":null,"key":"k2"}"""
        assertEquals(current, LegacyScrubRules.notificationRow(current))
        assertNull(LegacyScrubRules.notificationRow("not json with a secret"))
        assertNull(LegacyScrubRules.notificationRow(""))
    }

    @Test
    fun eventPayloadsKeepOnlyAllowlistedKeys() {
        val keys = setOf("id", "key", "pkg", "kind")
        val old = """{"type":"notification.posted","at":9,"payload":{"pkg":"com.example.chat","title":"[Test] Sam","text":"see you at 9"}}"""
        assertEquals("""{"type":"notification.posted","at":9,"payload":{"pkg":"com.example.chat"}}""", LegacyScrubRules.eventRow(old, keys))
        val clean = """{"type":"note.saved","at":1,"payload":{"id":"n1"}}"""
        assertEquals(clean, LegacyScrubRules.eventRow(clean, keys))
        assertEquals("""{"type":"x","at":1}""", LegacyScrubRules.eventRow("""{"type":"x","at":1}""", keys))
        assertNull(LegacyScrubRules.eventRow("{broken", keys))
    }
}
