package com.sudhansh6.lumo

import org.junit.Assert.*
import org.junit.Test

class MindClientTest {
    private fun source(url: String, name: String) = WebSource(WebSourceIds.forUrl(url), url, name, addedAt = 3000)

    @Test fun reusableResolutionWorksForNamesDomainsAndVoiceWhitespace() {
        val sites = listOf(source("https://www.example.com/article", "A public fixture"),
            source("https://another.example/articles", "A second fixture"))
        for (utterance in listOf("refresh the A public fixture source", "Sync   example.com please", "Refresh website example.com?")) {
            val match = MindClient.resolve(MindClient.parse(utterance)!!, sites)
            assertEquals(MindClient.Resolution.EXACT, match.resolution)
            assertEquals(sites[0], match.source)
        }
        val status = MindClient.parse("Check refresh for A second fixture.")!!
        assertTrue(status.statusOnly)
        assertEquals(sites[1], MindClient.resolve(status, sites).source)
    }

    @Test fun neverGuessesWhichSourceOrAcceptsAMismatchedKey() {
        val a = source("https://example.com/a", "Twin label")
        val b = source("https://example.com/b", "Twin label")
        assertEquals(MindClient.Resolution.AMBIGUOUS, MindClient.resolve(MindClient.parse("sync Twin label")!!, listOf(a,b)).resolution)
        assertNull(MindClient.resolve(MindClient.parse("sync example.com")!!, listOf(a,b)).source)
        assertEquals(MindClient.Resolution.MISSING, MindClient.resolve(MindClient.parse("sync Twin label")!!, listOf(a.copy(id = b.id))).resolution)
    }

    @Test fun doesNotTreatLinksNegationsAndCompoundWorkAsAnExplicitLinkedSite() {
        assertFalse(MindClient.canHandle("Where is the gate?"))
        assertNull(MindClient.parse("refresh https://example.com/a"))
        assertNull(MindClient.parse("don't refresh example.com"))
        assertNull(MindClient.parse("refresh example.com\nand dismiss the notification"))
        assertFalse(MindClient.parse("refresh my memory about the meeting")!!.explicitWebsite)
        val source = source("https://example.com/a", "Example Domains")
        assertEquals(MindClient.Resolution.MISSING,
            MindClient.resolve(MindClient.parse("refresh example.com and send a message")!!, listOf(source)).resolution)
    }
}
