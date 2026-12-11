package com.sudhansh6.lumo

import java.time.Instant
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeMessageEvidenceTest {
    private val now = 500_000_000L
    private val zone = Instant.ofEpochMilli(now).atZone(ZoneOffset.UTC)
    private val notice = LumoNotificationItem("thread", "com.test.chat", "Test Chat", "Test Crew",
        "Could you review tonight's release?", now, true, category = "msg", sender = "Test Rae",
        conversation = "Test Crew", sourceMessageAt = now - 100)
    private val skill = skillFixtures().single { it.id == "actionable-message" }

    private fun decision(item: Item, probability: Double, confidence: Double = .95) =
        Decision(SkillEngine.revision(item), mapOf(
            SkillEngine.questionKey(skill.ask.values.single()) to Answer(noul = probability, confidence = confidence)))

    @Test fun homeDefaultRequiresCurrentEvidenceOfImportanceButExplicitRulesCanOverrideIt() {
        val important = HomeNoticeEvidence.item(notice)
        val general = HomeNoticeEvidence.item(notice.copy(key = "other", text = "Good morning", conversation = null))
        assertTrue("group_message" in important.facts)
        assertFalse("group_message" in general.facts)
        val items = listOf(important, general)
        val skills = skillFixtures()
        assertTrue(HomeFloor.compose(items, skills, zone).skills.isEmpty())
        val decisions = mapOf(important.id to decision(important, .95), general.id to decision(general, .1))
        assertEquals(listOf(important.id), HomeFloor.compose(items, skills, zone, decisions = decisions).skills.map { it.item.id })
        val replacement = important.copy(text = "Old question withdrawn")
        assertTrue(HomeFloor.compose(listOf(replacement), skills, zone, decisions = decisions).skills.isEmpty())
        val preference = Skill("named-chat", "Show this conversation", listOf(SkillMatch(from = "Test Crew")),
            SkillShow("needs"))
        assertEquals(important.id, HomeFloor.compose(items, skills + preference, zone).skills.single().item.id)
        assertTrue(SkillEngine.evaluate(listOf(ContextBuilder.notification(notice)), skills, now)
            .any { it.skill.id == "reply" }) // Inbox behavior is unaffected.
    }

    @Test fun explicitReplySuppressesOnlyThatMessageAndNeverAnOpenOrImpression() {
        val key = HomeNoticeEvidence.replyKey(notice)
        val passive = Attention().record("shown", now).record("ignored", now).record("opened", now)
        assertTrue(HomeNoticeEvidence.pending(notice, mapOf(key to passive)))
        val receipt = mapOf(key to passive.record("replied", now))
        assertFalse(HomeNoticeEvidence.pending(notice, receipt))
        assertFalse(HomeNoticeEvidence.pending(notice.copy(postTime = now + 1, canReply = false), receipt))
        assertTrue(HomeNoticeEvidence.pending(notice.copy(text = "A new message"), receipt))
        assertTrue(HomeNoticeEvidence.pending(notice.copy(packageName = "com.test.other"), receipt))
        assertFalse(HomeNoticeEvidence.eligible(notice.copy(outgoingMessage = true), emptyMap(), InboxRules(), emptyMap()))
        assertFalse(HomeNoticeEvidence.eligible(notice, mapOf(notice.packageName to UiNotificationMode.DIGEST),
            InboxRules(), emptyMap()))
    }

    @Test fun offlineFallbackKeepsFreshDirectRepliesButDoesNotTreatGroupUnreadAsImportant() {
        val direct = HomeNoticeEvidence.item(notice.copy(key = "direct", conversation = null), canClassify = false)
        val group = HomeNoticeEvidence.item(notice, canClassify = false)
        assertEquals(listOf("direct"), HomeFloor.compose(listOf(direct, group), skillFixtures(), zone)
            .skills.map { it.item.id })
    }

    @Test fun automaticDecisionBudgetCapsABurstAndBacksOffOnProviderFailure() {
        val budget = HomeMessageDecisionBudget()
        repeat(6) { assertTrue(budget.take(now + it)) }
        assertFalse(budget.take(now + 6))
        val after = now + 16 * 60_000L
        assertTrue(budget.take(after))
        budget.backOff(after)
        assertFalse(budget.take(after + 60_000L))
        assertTrue(budget.take(after + 16 * 60_000L))
    }

    @Test fun aConversationNameDoesNotCarryAttentionAcrossProviders() {
        val first = HomeNoticeEvidence.item(notice)
        val second = HomeNoticeEvidence.item(notice.copy(packageName = "com.test.other"))
        assertFalse(SkillHit(skill, listOf(first)).attentionKey == SkillHit(skill, listOf(second)).attentionKey)
    }

    @Test fun aNativeRepostDoesNotRefreshTheOriginalMessage() {
        val old = HomeNoticeEvidence.item(notice.copy(sourceMessageAt = now - 60 * 3_600_000L))
        assertFalse(HomeSignalPolicy().visible(old, now))
    }
}
