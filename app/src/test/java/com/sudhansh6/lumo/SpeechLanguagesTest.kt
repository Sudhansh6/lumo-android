package com.sudhansh6.lumo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class SpeechLanguagesTest {
    @Test fun `preferences are validated unique and bounded`() {
        assertEquals(listOf("hi", "te", "ta", "kn", "fr"),
            SpeechLanguages.normalize(listOf(" HI ", "te", "auto", "te", "ta", "kn", "fr", "en")))
    }

    @Test fun `native transcript decodes ordinary UTF8 without changing scripts or lines`() {
        val text = "आज meeting\nதமிழ் test 👋"
        assertEquals(SpeechTranscript(text, "hi"), SpeechLanguages.decoded("hi\n $text ".toByteArray()))
        assertNull(SpeechLanguages.decoded("hi\n   ".toByteArray()).language)
        assertNull(SpeechLanguages.decoded("invalid\nword".toByteArray()).language)
    }

    @Test fun `most decoded speech determines persisted language`() {
        val detection = SpeechLanguages.Detection()
        assertNull(detection.primary())
        detection.add("hi", 100)
        detection.add("fr", 150)
        detection.add("hi", 100)
        detection.add(null, 1000)
        assertEquals("hi", detection.primary())
    }

    @Test fun `voice note retains plain transcript and optional language metadata`() {
        val dir = Files.createTempDirectory("speech-language-test").toFile()
        try {
            val media = dir.resolve("note.m4a")
            val text = SpeechTranscript("காலை வணக்கம்", "ta").save(media)
            assertEquals("காலை வணக்கம்", text.readText())
            assertEquals("ta", SpeechTranscript.metadataFor(media).readText())
            SpeechTranscript("Bonjour", null).save(media)
            assertFalse(SpeechTranscript.metadataFor(media).exists())
        } finally { dir.deleteRecursively() }
    }

    @Test fun `lexicon isolates language hints and forgets only the removed note`() {
        val dir = Files.createTempDirectory("speech-vocabulary-test").toFile()
        try {
            val file = dir.resolve("vocabulary.tsv")
            val store = SpeechVocabulary.Store(file)
            store.update("a".repeat(64), "hi", listOf("वाराणसी", "abc1", "लाइन\nदूसरी"))
            store.update("b".repeat(64), "fr", listOf("Orléans"))
            assertEquals(mapOf("fr" to "Orléans.", "hi" to "वाराणसी."), store.prompts().decodeToString()
                .lineSequence().associate { it.substringBefore('\t') to it.substringAfter('\t') })
            store.update("a".repeat(64), null, emptyList())
            assertEquals("fr\tOrléans.", store.prompts().decodeToString())
            store.update("b".repeat(64), null, emptyList())
            assertTrue(store.prompts().isEmpty())
        } finally { dir.deleteRecursively() }
    }

    @Test fun `saved vocabulary ranks repeated terms and caps each language in whole UTF8 words`() {
        val dir = Files.createTempDirectory("speech-prompt-limit").toFile()
        try {
            val file = dir.resolve("vocabulary.tsv")
            val store = SpeechVocabulary.Store(file)
            store.update("a".repeat(64), "en", listOf("Meera", "Bengaluru"))
            store.update("b".repeat(64), "en", listOf("Lalbagh", "meera"))
            val words = "आ इ ई उ ऊ ऋ ए ऐ".split(' ').map { "संस्कृतशब्द$it" }
            store.update("c".repeat(64), "hi", words)
            val hints = SpeechVocabulary.Store(file).prompts().decodeToString().lineSequence()
                .associate { it.substringBefore('\t') to it.substringAfter('\t') }
            assertEquals("meera, Lalbagh, Bengaluru.", hints["en"])
            val prompt = checkNotNull(hints["hi"])
            assertTrue(prompt.toByteArray().size in 1..192)
            assertTrue(prompt.removeSuffix(".").split(", ").all { it in words })
        } finally { dir.deleteRecursively() }
    }

    @Test fun `vocabulary accepts targeted corrections but not append-only or sensitive text`() {
        assertEquals(listOf("वाराणसी"), SpeechVocabulary.replacements("कल बनारस जाना है", "कल वाराणसी जाना है"))
        assertTrue(SpeechVocabulary.replacements("कल बनारस जाना है", "कल बनारस जाना है और फिर लौटना है").isEmpty())
        assertTrue(SpeechVocabulary.replacements("कल बनारस जाना है", "कल वाराणसी जाना है abc@example.com").isEmpty())
    }
}
