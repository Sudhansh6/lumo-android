package com.sudhansh6.lumo

import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class IsolatedBrowserLinkTest {
    private val page = "https://chat.example.test/"
    private val source = WebSource(WebSourceIds.forUrl(page), page, addedAt = 1000)

    @Test fun authorizationBindsOneGenerationAndHasAnIndependentDirectory() {
        val one = IsolatedBrowserLink(source.id, source.addedAt, page, UUID.randomUUID().toString())
        val two = one.copy(nonce = UUID.randomUUID().toString())
        assertTrue(one.matches(source))
        assertNotEquals(one.directory, two.directory)
        assertFalse(one.matches(source.copy(addedAt = 1001)))
        assertFalse(one.matches(source.copy(url = "https://other.example.test/")))
        assertFalse(one.copy(revoked = true).matches(source))
        assertFalse(one.copy(nonce = "../shared").valid())
    }

    @Test fun foregroundPolicyAllowsSameOriginOnlyAndNoThirdPartyPost() {
        val profile = WebSiteProfile("chat.example.test", url = page, userAgent = "desktop",
            publicBrowserCheckHosts = setOf("static.example.test"), isolatedLogin = true)
        assertEquals(profile, IsolatedBrowserLinks.profile(listOf(profile), source))
        assertNull(IsolatedBrowserLinks.profile(listOf(profile.copy(isolatedLogin = false)), source))
        fun allowed(address: String, main: Boolean, method: String = "GET") =
            IsolatedBrowserLinks.permits(profile, address, main, method)
        assertTrue(allowed(page + "login", true, "POST"))
        assertTrue(allowed("https://static.example.test/app.js", false))
        assertFalse(allowed("https://static.example.test/app.js", true))
        assertFalse(allowed("https://static.example.test/app.js", false, "POST"))
        assertFalse(allowed("https://chat.example.test:5235/x", true))
        assertFalse(allowed("https://person@chat.example.test/x", true))
        assertFalse(allowed("file:///system/x", false))
    }
}
