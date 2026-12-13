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
        assertEquals(1.35, stats.score(now), .00001)
        assertEquals(4.0, stats.decayed(now + 14 * 86400000L).shows, .00001)
    }
    @Test fun impressionsAreNeutralButIntentionalActionsCanRaiseRank() {
        val ignored = (1..5).fold(Attention()) { stats, n -> stats.record("shown", now + n).record("ignored", now + n) }
        val call = hit("call-friends", 100)
        val mail = hit("mail", 90)
        assertEquals(Attention().score(now + 10), ignored.score(now + 10), .00001)
        assertEquals("call-friends", Ranker.rank(listOf(call, mail), mapOf(call.attentionKey to ignored), now + 10).first().skill.id)
        val baseline = Attention(at = now)
        val opened = baseline.record("opened", now)
        assertTrue(opened.score(now) > baseline.score(now))
        assertTrue(baseline.record("replied", now).score(now) > opened.score(now))
        assertEquals(baseline.score(now), opened.score(now, HomeSignalPolicy(openWeight = 0.0)), .00001)
    }
    @Test fun dismissHidesThatItem() {
        assertFalse(Attention(shows = 1.0, at = now).hidden)
        assertTrue(Attention(shows = 1.0, at = now).record("dismissed", now).hidden)
    }
    @Test fun repeatedDistinctDismissalsTeachRankingWithoutMutingFutureItems() {
        val seed = hit("messages").item.copy(from = "same sender", app = "test.a")
        val skill = hit("messages").skill
        val first = SkillHit(skill, listOf(seed.copy(id = "first")))
        val second = SkillHit(skill, listOf(seed.copy(id = "second")))
        val future = SkillHit(skill, listOf(seed.copy(id = "future")))
        val otherSource = future.copy(items = listOf(future.item.copy(app = "test.b")))
        val otherFocus = future.copy(items = listOf(future.item.copy(scope = "other")))
        val once = AttentionLog.withDismissals(emptyMap(), first, now)
        assertEquals(once, AttentionLog.withDismissals(once, first, now))
        assertEquals(Attention().score(now), once.getValue(future.attentionKey).score(now), 0.001)
        val twice = AttentionLog.withDismissals(once, second, now)
        assertTrue(twice.getValue(future.attentionKey).score(now) < Attention().score(now))
        assertTrue(twice.getValue(future.attentionKey).score(now) > 0)
        assertFalse(twice.getValue(future.attentionKey).hidden)
        assertNull(twice[otherSource.attentionKey])
        assertNull(twice[otherFocus.attentionKey])
        assertEquals(listOf(future), Ranker.rank(listOf(first.copy(items = first.items + future.items), second), twice, now))
        assertEquals(setOf(first.dismissalKey), AttentionLog.withDismissals(emptyMap(), first, now, learn = false).keys)
    }
    @Test fun legacyUnrelatedAppOpenHasNoLearningWeight() {
        val shown = Attention().record("shown", now)
        val opened = shown.appOpened("test.music", now + 1000)
        assertEquals(1.0, opened.appOpens.getValue("test.music"), .0001)
        assertEquals(opened, opened.appOpened("test.music", now + 2000))
        assertEquals(shown, shown.appOpened("test.music", now + 120001))
        assertEquals(shown.score(now + 1000), opened.score(now + 1000), .00001)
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
