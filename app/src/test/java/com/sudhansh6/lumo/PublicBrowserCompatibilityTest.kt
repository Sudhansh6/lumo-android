package com.sudhansh6.lumo

import org.junit.Assert.*
import org.junit.Test

class PublicBrowserCompatibilityTest {
    private val source = WebSiteProfile("chat.example.test", "Example Chat", "https://chat.example.test/",
        publicBrowserCheckHosts = setOf("static.example.test"))

    @Test fun commandResolvesExactlyOneBundledProfileAndNeverAnArbitraryUrl() {
        assertEquals(PublicBrowserCompatibility.Request("Example Chat", false),
            PublicBrowserCompatibility.target("check browser compatibility for Example Chat"))
        assertEquals(PublicBrowserCompatibility.Request("Example Chat", true),
            PublicBrowserCompatibility.target("check desktop browser compatibility for Example Chat"))
        assertEquals(source, PublicBrowserCompatibility.profile(listOf(source), "Example Chat"))
        assertNull(PublicBrowserCompatibility.profile(listOf(source), "https://chat.example.test/"))
        assertNull(PublicBrowserCompatibility.profile(listOf(source, source), "Example Chat"))
        assertNull(PublicBrowserCompatibility.profile(listOf(source.copy(url = "https://chat.example.test/?token=secret")), "Example Chat"))
        assertNull(PublicBrowserCompatibility.profile(listOf(source.copy(publicBrowserCheckHosts = setOf("127.0.0.1"))), "Example Chat"))
    }

    @Test fun onlyExactPublicDocumentAndHttpsStaticResourcesAreRequested() {
        fun allowed(url: String, main: Boolean = false, method: String = "GET") =
            PublicBrowserCompatibility.allowed(source, url, main, method)
        assertTrue(allowed(source.url, true))
        assertTrue(allowed("https://static.example.test/framework.js"))
        assertFalse(allowed("https://static.example.test/framework.js", true))
        assertFalse(allowed("https://chat.example.test/account", true))
        assertFalse(allowed(source.url, true, "POST"))
        assertFalse(allowed("https://chat.example.test.evil.test/"))
        assertFalse(allowed("https://static.example.test@other.test/"))
        assertFalse(allowed("http://static.example.test/framework.js"))
        assertFalse(allowed("file:///data/file"))
    }
}
