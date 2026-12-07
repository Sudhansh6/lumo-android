package com.sudhansh6.lumo

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.net.URL

class DecisionModelDownloadTest {
    @Test fun installsOnlyExactBytesWithMatchingDigest() {
        val sample = "abc".toByteArray()
        val sha = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
        val out = ByteArrayOutputStream()
        DecisionModelDownload.verifiedCopy(sample.inputStream(), out, 3, sha) {}
        assertArrayEquals(sample, out.toByteArray())
        for (size in listOf(2L, 4L)) {
            assertThrows(IllegalArgumentException::class.java) {
                DecisionModelDownload.verifiedCopy(sample.inputStream(), ByteArrayOutputStream(), size, sha) {}
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            DecisionModelDownload.verifiedCopy("abd".byteInputStream(), ByteArrayOutputStream(), 3, sha) {}
        }
    }

    @Test fun allowsOnlyHttpsToPinnedOriginOrHuggingFaceCdn() {
        assertTrue(DecisionModelDownload.trustedDownloadUrl(URL(DecisionModelDownload.URL_STRING)))
        assertTrue(DecisionModelDownload.trustedDownloadUrl(URL("https://cas-bridge.xethub.hf.co/asset")))
        for (url in listOf("http://huggingface.co/asset", "https://huggingface.co.evil.example/asset",
            "https://hf.co.evil.example/asset", "https://someone@huggingface.co/asset", "https://huggingface.co:8009/asset")) {
            assertFalse(DecisionModelDownload.trustedDownloadUrl(URL(url)))
        }
    }
}
