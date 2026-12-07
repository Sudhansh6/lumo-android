package com.sudhansh6.lumo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** SET-3: Settings' embedding copy matches what the app actually bundles and does. */
class EmbeddingFactsTest {
    private fun asset(name: String) = listOf(File("src/main/assets/$name"), File("app/src/main/assets/$name")).first { it.exists() }

    @Test
    fun numbersMatchTheBundledModel() {
        // The classifier head's header line is "<name>\t<dimensions>\t...": it is trained on the encoder's vectors.
        val dims = asset("notification-classifier.tsv").useLines { it.first() }.split('\t')[1].toInt()
        assertEquals(dims, EmbeddingFacts.DIMENSIONS)
        assertEquals(dims * 4, EmbeddingFacts.BYTES_PER_ITEM)
        val mb = asset("universal_sentence_encoder.tflite").length() / 1_000_000.0
        assertEquals(EmbeddingFacts.MODEL_MB.toDouble(), mb, 0.5)
    }

    @Test
    fun eachControlSaysWhatItEnablesAndCosts() {
        listOf(true, false).forEach { on ->
            val text = EmbeddingFacts.searchByMeaning(on)
            assertTrue(text.startsWith(if (on) "On:" else "Off:"))
            assertTrue("Cost:" in text && "free" in text && "${EmbeddingFacts.BYTES_PER_ITEM} bytes" in text)
        }
        assertTrue("cost nothing" in EmbeddingFacts.CLOUD)
        assertTrue("Nothing leaves the phone" in EmbeddingFacts.ALWAYS_ON)
    }
}
