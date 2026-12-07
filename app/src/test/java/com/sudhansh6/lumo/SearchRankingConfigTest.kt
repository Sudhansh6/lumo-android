package com.sudhansh6.lumo

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** R13: Search's ranking weights live in UiConfig, so Lumo can edit them from Ask like any other interface setting. */
class SearchRankingConfigTest {
    private fun patch(raw: String) = Json.parseToJsonElement(raw) as JsonArray

    @Test fun askCanChangeOneWeightThroughTheInterfacePatch() {
        val edited = UiConfigValidator.normalize(InterfacePatch.apply(UiConfig(),
            patch("""[{"op":"replace","path":"/searchRanking/halfLifeDays/email","value":30.0}]""")))
        assertEquals(30.0, edited.searchRanking.halfLifeDays["email"]!!, 0.0)
        assertEquals(UiSearchRanking().openBoost, edited.searchRanking.openBoost, 0.0)
    }

    @Test fun outOfRangeWeightsAreClamped() {
        val wild = UiConfig(searchRanking = UiSearchRanking(openBoost = 5.0, meaningShare = -1.0, halfLifeDays = mapOf("sms" to 0.0)))
        val r = UiConfigValidator.normalize(wild).searchRanking
        assertEquals(1.0, r.openBoost, 0.0)
        assertEquals(0.0, r.meaningShare, 0.0)
        assertEquals(0.5, r.halfLifeDays["sms"]!!, 0.0)
    }

    @Test fun aLargerOpenBoostRanksAnOpenedResultHigher() {
        val now = 1_800_000_000_000L
        val hit = SearchHit("note:1", "Note", "matching", "notes", lexicalScore = 0.5f)
        val opened = listOf(SearchFeedbackEvent(hit.id, hit.source, SearchFeedbackAction.OPENED, now))
        val low = SearchRanking.score(hit, opened, emptyMap(), now, UiSearchRanking(openBoost = 0.05))
        val high = SearchRanking.score(hit, opened, emptyMap(), now, UiSearchRanking(openBoost = 0.5))
        assertTrue(high > low)
    }
}
