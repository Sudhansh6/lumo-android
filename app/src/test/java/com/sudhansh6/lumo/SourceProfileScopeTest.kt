package com.sudhansh6.lumo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SourceProfileScopeTest {
    private val origin = "https://profile.example.org"
    private val a = "$origin/a"
    private val b = "$origin/b"
    private fun scope(url: String, generation: Long) =
        requireNotNull(SourceProfileScope.exact(WebSourceIds.forUrl(url), url, generation))

    @Test fun sameOriginSourcesAndRelinkUseDifferentProfiles() {
        val original = scope(a, 100)
        assertEquals(original.profileName, scope(a, 100).profileName)
        assertNotEquals(original.profileName, scope(b, 100).profileName)
        assertNotEquals(original.profileName, scope(a, 101).profileName)
        assertFalse(original.profileName.contains("example"))
    }

    @Test fun rejectsAmbiguousAndOutOfScopeTargets() {
        val grant = scope(a, 100)
        assertTrue(grant.permits("$origin/item/1"))
        listOf("http://profile.example.org/a", "https://user@profile.example.org/a",
            "https://profile.example.org:8443/a", "https://www.profile.example.org/a",
            "https://profile.example.org/a#x", "https://chatgpt.com/a").forEach { assertFalse(it, grant.permits(it)) }
        assertNull(SourceProfileScope.exact(WebSourceIds.forUrl(a), b, 100))
        assertNull(SourceProfileScope.exact(WebSourceIds.forUrl(a), a, 0))
    }

    @Test fun syntheticRequestCannotChooseAnOriginOrExistingProfile() {
        val scopes = requireNotNull(SourceProfileScope.fixture("e3f52221-d391-4e24-a1f3-67d247f077b7"))
        assertEquals(3, scopes.map(SourceProfileScope::profileName).distinct().size)
        assertEquals(setOf(SourceProfileScope.fixtureOrigin), scopes.map(SourceProfileScope::origin).toSet())
        assertNull(SourceProfileScope.fixture("https://signed-in.example.org/"))
        assertNull(SourceProfileScope.fixture("00000000-0000-0000-0000-000000000000"))
    }
}
