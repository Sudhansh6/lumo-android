package com.sudhansh6.lumo

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SignedReaderEvidenceTest {
    private val page = "https://example.org/inbox"
    private val scope = requireNotNull(SourceProfileScope.exact(WebSourceIds.forUrl(page), page, 8))
    private val grant = requireNotNull(SignedReaderEvidence.open(scope, page, 10_000))
    private val active = SignedReaderEvidence.Active(scope, scope.profileName, page, true)

    @Test fun exactPageProfileGenerationSignInAndTimeAreRequired() {
        assertTrue(grant.allows(active, 10_001))
        assertFalse(grant.allows(active.copy(signedIn = false), 10_001))
        assertFalse(grant.allows(active.copy(address = "https://example.org/account"), 10_001))
        assertFalse(grant.allows(active.copy(profile = "other"), 10_001))
        assertFalse(grant.allows(active.copy(scope = requireNotNull(SourceProfileScope.exact(scope.id, page, 9))), 10_001))
        assertFalse(grant.allows(active, 9_999))
        assertFalse(grant.allows(active, 10_000 + SignedReaderEvidence.MAX_AGE))
        assertNull(SignedReaderEvidence.open(scope, "https://other.example.org/inbox", 10_000))
    }

    @Test fun aClosedSessionCannotEvaluateTheBrowser() = runBlocking {
        val result = grant.discover("packaged-script", { active.copy(signedIn = false) }, { 10_001 }) {
            error("A closed session must not reach the browser evaluator.")
        }
        assertNull(result)
    }

    @Test fun typedRowsRejectDuplicateOrOutOfScopeLinks() {
        val valid = """{"version":1,"rows":[{"title":"First","href":"https://example.org/1"},{"title":"Second","href":"https://example.org/2"},{"title":"Third","href":"https://example.org/3"}]}"""
        assertTrue(ReaderBrowserRows.decode(valid, scope::permits) != null)
        assertNull(ReaderBrowserRows.decode(valid.replace("/3", "/2"), scope::permits))
        assertNull(ReaderBrowserRows.decode(valid.replace("example.org/3", "other.example.org/3"), scope::permits))
    }
}
