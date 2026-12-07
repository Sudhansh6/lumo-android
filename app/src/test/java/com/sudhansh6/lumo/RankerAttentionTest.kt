package com.sudhansh6.lumo

import org.junit.Assert.*
import org.junit.Test

class RankerAttentionTest {
    private val now = 1_800_000_000_000L
    private fun hit(id: String, priority: Int = 50, section: String = "needs", at: Long = now) = SkillHit(
        Skill(id, "[Test] $id", listOf(SkillMatch(source = "notification")), SkillShow(section, priority)),
        listOf(Item("[Test] $id", "notification", title = "[Test] $id", at = at)))

    @Test fun decayHasFourteenDayHalfLifeAndScoreIsSmoothed() {
        val stats = Attention(shows = 8.0, opens = 2.0, acts = 1.0, at = now)
        assertEquals(.4, stats.score(now), .00001)
        assertEquals(4.0, stats.decayed(now + 14 * 86400000L).shows, .00001)
    }
    @Test fun fiveUnopenedCallFriendsCuesSinkButOpenedKindsRiseImmediately() {
        val ignored = (1..5).fold(Attention()) { stats, n -> stats.record("shown", now + n).record("ignored", now + n) }
        val call = hit("call-friends", 100)
        val mail = hit("mail", 90)
        assertTrue(Ranker.rank(listOf(call), mapOf(call.attentionKey to ignored), now + 10).isEmpty())
        val before = Attention(shows = 3.0, at = now)
        assertTrue(before.record("opened", now).score(now) > before.score(now))
        assertTrue(before.record("replied", now).score(now) > before.score(now))
        assertTrue(before.record("dismissed", now).score(now) < before.score(now))
        assertEquals("mail", Ranker.rank(listOf(call, mail), mapOf(call.attentionKey to ignored), now + 10).single().skill.id)
    }
    @Test fun dismissHidesThatItem() {
        assertFalse(Attention(shows = 1.0, at = now).hidden)
        assertTrue(Attention(shows = 1.0, at = now).record("dismissed", now).hidden)
    }
    @Test fun appOpenedAfterIsLocalBoundedAndCountedOncePerShow() {
        val shown = Attention().record("shown", now)
        val opened = shown.appOpened("test.music", now + 1000)
        assertEquals(1.0, opened.appOpens.getValue("test.music"), .0001)
        assertEquals(opened, opened.appOpened("test.music", now + 2000))
        assertEquals(shown, shown.appOpened("test.music", now + 120001))
        assertTrue(opened.score(now + 1000) > shown.score(now + 1000))
    }
    @Test fun rankDeduplicatesAcrossSectionsAndAppliesSectionCaps() {
        val same = hit("urgent", 100)
        val duplicate = hit("later", 20, "updates").copy(items = same.items)
        val rows = Ranker.rank(listOf(same, duplicate) + (1..8).map { hit("item$it") }, emptyMap(), now, 4)
        assertEquals(4, rows.size)
        assertEquals(4, rows.map { it.item.id }.distinct().size)
        assertEquals("urgent", rows.first().skill.id)
    }
}
