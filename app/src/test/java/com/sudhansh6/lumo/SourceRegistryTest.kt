package com.sudhansh6.lumo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Settings → Sources rows from the registries. Invented sources only. */
class SourceRegistryTest {
    @Test fun reviewedReaderActionIsLimitedToTheExactEligibleConnection() {
        val url = "https://example.org/"
        val verified = WebSource(WebSourceIds.forUrl(url), url, addedAt = 100, state = WebSourceState.SYNCED)
        val profile = WebSiteProfile(host = "")
        fun actions(row: WebSource, canReview: Boolean) =
            SourceRegistry.web(row, profile, 200L, reviewReader = canReview).secondary
        assertTrue(SourceAction.REVIEW_READER in actions(verified, true))
        assertFalse(SourceAction.REVIEW_READER in actions(verified, false))
        assertFalse(SourceAction.REVIEW_READER in actions(verified.copy(state = WebSourceState.NEEDS_SIGN_IN), true))
        assertFalse(SourceAction.REVIEW_READER in actions(verified.copy(signInAvailable = true), true))
        assertFalse(SourceAction.REVIEW_READER in actions(verified.beginRefresh(150L), true))
    }

    private val profiles = WebSites.loaded()
    private val now = 1_763_500_000_000L

    private fun web(url: String, state: WebSourceState, items: Int = 0, tried: Long = now - 1000, error: String = "") =
        WebSource("w-" + "a".repeat(24), url, addedAt = 1, lastSyncAt = if (state == WebSourceState.SYNCED) now - 60_000 else 0, lastTriedAt = tried, items = items, state = state, error = error)

    @Test
    fun everyRowComesFromARegistryAndHasOnePrimaryAction() {
        val rows = SourceRegistry.rows(profiles, emptyList(), emptyList(), emptyMap(), now)
        // Nothing linked: suggested sites, the two email ways, a website, the two imports. No legacy rows.
        assertEquals(listOf("site:web.whatsapp.com", "new:google", "new:imap", "new:web", "import:chatgpt-export", "import:files-export"), rows.map { it.key })
        assertTrue(rows.none { it.connected })
        assertEquals(SourceAction.LINK_QR, rows.first { it.title == "WhatsApp" }.primary)
        assertEquals(SourceAction.GOOGLE_ACCOUNT, rows.first { it.key == "new:google" }.primary)
        assertEquals(SourceAction.ADD_EMAIL, rows.first { it.key == "new:imap" }.primary)
        assertEquals(SourceAction.IMPORT, rows.first { it.key == "import:chatgpt-export" }.primary)
        assertEquals("Nothing linked yet.", SourceRegistry.headline(rows.filter { it.connected }))
    }

    @Test
    fun webStatesShowLiveStateRealCausesAndTheRightAction() {
        val whatsapp = "https://web.whatsapp.com/"
        val linked = SourceRegistry.rows(profiles, listOf(web(whatsapp, WebSourceState.SYNCED, 42)), emptyList(), emptyMap(), now)
        val row = linked.first()
        assertEquals(SourceStatus.LINKED, row.status)
        assertEquals("Linked", row.statusLabel)
        assertEquals(SourceAction.SYNC_NOW, row.primary)
        assertTrue(SourceAction.UNLINK in row.secondary)
        assertFalse(SourceAction.ISOLATED_SIGN_IN in row.secondary)
        assertFalse(SourceAction.CLEAR_ISOLATED in row.secondary)
        assertTrue(row.linkedDevice)
        assertTrue(SourceRegistry.facts(row) { "T" }.startsWith("42 chats · last sync T"))
        // The suggestion disappears once the site is added.
        assertFalse(linked.any { it.key == "site:web.whatsapp.com" })
        assertEquals("1 source linked.", SourceRegistry.headline(linked.filter { it.connected }))

        val notLinked = SourceRegistry.web(web(whatsapp, WebSourceState.NEEDS_SIGN_IN, 42), WebSites.match(profiles, whatsapp), now)
        assertEquals(SourceStatus.NOT_LINKED, notLinked.status)
        assertEquals(SourceAction.LINK_QR, notLinked.primary)
        assertTrue(notLinked.reason, notLinked.reason.contains("QR"))

        val failed = SourceRegistry.web(web(whatsapp, WebSourceState.FAILED, error = "No internet connection."), WebSites.match(profiles, whatsapp), now)
        assertEquals(SourceStatus.ERROR, failed.status)
        assertEquals("No internet connection.", failed.reason)
        assertEquals(SourceAction.SYNC_NOW, failed.primary)
        assertTrue(setOf(SourceAction.LINK_QR, SourceAction.UNLINK).all { it in failed.secondary })
        assertEquals("WhatsApp needs you.", SourceRegistry.headline(listOf(failed)))

        // A sync that died long ago is an error, not "Syncing…" forever.
        val stuck = SourceRegistry.web(web(whatsapp, WebSourceState.SYNCING, tried = now - SourceRegistry.STALE_SYNC_MS - 1), WebSites.match(profiles, whatsapp), now)
        assertEquals(SourceStatus.ERROR, stuck.status)
        val running = SourceRegistry.web(web(whatsapp, WebSourceState.SYNCING, tried = now - 5_000), WebSites.match(profiles, whatsapp), now)
        assertEquals(SourceStatus.SYNCING, running.status)

        // Any other page is followed, not "linked".
        val page = SourceRegistry.web(web("https://example.com/", WebSourceState.SYNCED, 3), WebSites.DEFAULT, now)
        assertEquals("Following", page.statusLabel)
        assertEquals("example.com", page.title)
        assertFalse(page.linkedDevice)
    }

    @Test
    fun testSignInDoesNotReplaceOrdinaryLoginAndOnlyExistingSessionsCanBeRemoved() {
        val url = "https://web.whatsapp.com/"
        val pending = web(url, WebSourceState.NEEDS_SIGN_IN)
        val profile = WebSites.match(profiles, url)
        val row = SourceRegistry.web(pending, profile, now, isolated = true)
        assertEquals(SourceAction.LINK_QR, row.primary)
        assertEquals(SourceAction.LINK_QR, row.signInPrompt)
        assertTrue(SourceAction.CLEAR_ISOLATED in row.secondary)
        assertFalse(SourceAction.ISOLATED_SIGN_IN in row.secondary)
        assertTrue(SourceAction.ISOLATED_SIGN_IN in SourceRegistry.web(pending, profile, now, testSignIn = true).secondary)
        assertFalse(SourceAction.ISOLATED_SIGN_IN in SourceRegistry.web(pending, profile.copy(isolatedLogin = false), now, testSignIn = true).secondary)
    }

    @Test
    fun waitingForNetworkIsNotASignInFailureOrAStaleRunningSync() {
        val url = "https://web.whatsapp.com/"
        val source = web(url, WebSourceState.WAITING_FOR_NETWORK, items = 4,
            tried = now - SourceRegistry.STALE_SYNC_MS - 1, error = WebFailure.WAITING_FOR_INTERNET).copy(lastSyncAt = now - 60_000)
        val row = SourceRegistry.web(source, WebSites.match(profiles, url), now)
        assertEquals(SourceStatus.WAITING, row.status)
        assertEquals("Waiting for internet", row.statusLabel)
        assertEquals(WebFailure.WAITING_FOR_INTERNET, row.reason)
        assertEquals(SourceAction.SYNC_NOW, row.primary)
        assertEquals(listOf(SourceAction.UNLINK), row.secondary)
        assertEquals(4, row.count)
        assertEquals(source.lastSyncAt, row.lastSync)
        assertEquals("Waiting for internet.", SourceRegistry.headline(listOf(row)))
        assertTrue(SourceRegistry.facts(row) { "[Test] time" }.contains("last sync [Test] time"))
        val due = source.copy(lastTriedAt = now - 20 * 60_000, lastSyncAt = now - 20 * 60_000)
        assertEquals(listOf(due), WebSchedule.pick(listOf(due), { WebSites.match(profiles, it.url) }, WebSchedule.ANY, true, now))
    }

    @Test
    fun onlyAValidatedCompleteDefaultNetworkCanStartOrResumeARead() {
        assertTrue(WebNetwork.State(internet = true, validated = true, captive = false, partial = false).ready)
        assertFalse(WebNetwork.State(internet = true, validated = true, captive = true, partial = false).ready)
        // Accepted partial connectivity can retain VALIDATED; that is not full internet access.
        assertFalse(WebNetwork.State(internet = true, validated = true, captive = false, partial = true).ready)
    }

    @Test
    fun transportFailuresWaitButSiteAndReaderErrorsDoNot() {
        val transportCodes = listOf(-1, -2, -6, -7, -8) // UNKNOWN, HOST_LOOKUP, CONNECT, IO, TIMEOUT
        for (code in transportCodes) {
            assertEquals(WebSourceState.WAITING_FOR_NETWORK, WebNetwork.failureState(code, ready = false))
            assertEquals(WebSourceState.FAILED, WebNetwork.failureState(code, ready = true))
        }
        // Certificate, authentication and unsupported-scheme failures must not be hidden as offline.
        for (code in listOf(-11, -4, -10)) {
            assertEquals(WebSourceState.FAILED, WebNetwork.failureState(code, ready = false))
        }
        for (error in listOf("ERR_CONNECTION_REFUSED", "ERR_CONNECTION_RESET", "ERR_CONNECTION_CLOSED")) {
            assertEquals("Couldn't connect to the site. Try again on another network.", WebFailure.load(-6, "net::$error"))
        }
        assertEquals("The page couldn’t load.", WebFailure.load(-9000, "[Test] unrecognized internal diagnostic"))
    }



    @Test
    fun unfamiliarWebsiteCanBeOpenedBeforeAndAfterASuccessfulPublicRead() {
        val url = "https://rides.example.test/"
        for (state in listOf(WebSourceState.NEW, WebSourceState.SYNCING, WebSourceState.SYNCED)) {
            val row = SourceRegistry.web(web(url, state), WebSites.match(profiles, url), now)
            assertEquals(SourceAction.SYNC_NOW, row.primary)
            assertEquals(listOf(SourceAction.OPEN_WEBSITE, SourceAction.UNLINK), row.secondary)
        }
        val login = SourceRegistry.web(web(url, WebSourceState.NEEDS_SIGN_IN), WebSites.match(profiles, url), now)
        assertEquals(SourceAction.SIGN_IN, login.primary)
        assertEquals(listOf(SourceAction.UNLINK), login.secondary)
    }

    @Test
    fun publicPageWithAnAccountAffordancePromptsWithoutPretendingTheReadFailed() {
        val source = web("https://store.example.test/", WebSourceState.SYNCED, 3).copy(signInAvailable = true)
        val row = SourceRegistry.web(source, WebSites.DEFAULT, now)
        assertEquals("Public page only", row.statusLabel)
        assertEquals(SourceStatus.LINKED, row.status)
        assertEquals(SourceAction.SIGN_IN, row.signInPrompt)
        assertTrue(SourceAction.SYNC_NOW in row.secondary)
        assertEquals(3, row.count)
        // A display preference cannot hide the login prompt or promote unlink.
        val view = SourceRegistry.present(row, SourcePresentation(
            prioritize = listOf(SourceAction.UNLINK, SourceAction.SYNC_NOW),
            hide = setOf(SourceAction.SIGN_IN, SourceAction.UNLINK)
        ))
        assertEquals(SourceAction.SIGN_IN, view.primary)
        assertEquals(SourceAction.SIGN_IN, view.signInPrompt)
        assertTrue(SourceAction.UNLINK in view.secondary)
        // The next read can replace the observation. An authentication block is a different state.
        assertEquals(null, SourceRegistry.web(source.copy(signInAvailable = false), WebSites.DEFAULT, now).signInPrompt)
        val blocked = SourceRegistry.web(source.copy(state = WebSourceState.NEEDS_SIGN_IN), WebSites.DEFAULT, now)
        assertEquals(SourceStatus.NOT_LINKED, blocked.status)
        assertEquals("Waiting for login", blocked.statusLabel)
    }

    @Test
    fun emailRowsAndImports() {
        val gmail = EmailAccount("e-1", "test@example.test", "gmail.googleapis.com", 443, folders = listOf(EmailFolder("INBOX", title = "Inbox")),
            state = EmailState.NEEDS_PASSWORD, messages = 7, provider = EmailAccount.GMAIL, error = "Google access expired. Allow it again.")
        val rows = SourceRegistry.rows(profiles, emptyList(), listOf(gmail), mapOf(SourceRegistry.IMPORT_CHAT to ImportStat(12, now)), now)
        val row = rows.first()
        assertEquals(SourceStatus.ERROR, row.status)
        assertEquals(SourceAction.ALLOW_GOOGLE, row.primary)
        assertEquals("Google access expired. Allow it again.", row.reason)
        assertTrue(row.detail.contains("Inbox"))
        // Re-authorizing an existing account and adding another account remain distinct.
        assertEquals(SourceAction.GOOGLE_ACCOUNT, rows.single { it.key == "new:google" }.primary)
        assertTrue(rows.any { it.key == "new:imap" })
        val chat = rows.first { it.key == "import:chatgpt-export" }
        assertTrue(chat.connected)
        assertEquals("Imported", chat.statusLabel)
        assertEquals(12, chat.count)
        assertFalse(rows.first { it.key == "import:files-export" }.connected)

        val imap = SourceRegistry.email(gmail.copy(provider = EmailAccount.IMAP, host = "imap.example.test", error = ""), now)
        assertEquals(SourceAction.NEW_PASSWORD, imap.primary)
        assertEquals("The server refused the app password.", imap.reason)
    }

    @Test
    fun failuresAreHumanSentences() {
        assertEquals("No internet connection.", WebFailure.load(-2, "net::ERR_INTERNET_DISCONNECTED"))
        assertTrue(WebFailure.load(-2, "net::ERR_NAME_NOT_RESOLVED").contains("couldn't be found"))
        assertEquals("The site refused access. Sign in again.", WebFailure.timeout(80_000, 403))
        assertEquals("The page didn't finish loading within 80 seconds.", WebFailure.timeout(80_000, 0))
        assertTrue(WebFailure.empty(true, 0).contains("nothing to read"))
        assertTrue(WebFailure.noResult("SecurityException", false).contains("SecurityException"))
        assertEquals("Can't find imap.example.test (no internet, or the server name is wrong).",
            EmailFailure.reason(javax.mail.MessagingException("x", java.net.UnknownHostException("imap.example.test")), "imap.example.test", 993))
        assertEquals("The server refused the app password: [AUTHENTICATIONFAILED] Invalid credentials",
            EmailFailure.reason(javax.mail.AuthenticationFailedException("[AUTHENTICATIONFAILED] Invalid credentials"), "h", 993))
        assertEquals("The mail server said: [ALERT] Please log in via your web browser",
            EmailFailure.reason(javax.mail.MessagingException("[ALERT] Please log in via your web browser"), "h", 993))
        assertTrue(GmailFailure.http(403, "accessNotConfigured").contains("Gmail API isn't turned on"))
        assertTrue(GmailFailure.needsConsent(403, "insufficientPermissions"))
        assertFalse(GmailFailure.needsConsent(403, "accessNotConfigured"))
        assertEquals("accessNotConfigured", GmailParse.errorReason("""{"error":{"code":403,"errors":[{"reason":"accessNotConfigured"}],"status":"PERMISSION_DENIED"}}"""))
    }
    @Test fun siteTitlesAreTheBrandNotTheTagline() {
        assertEquals("Amazon", SourceRegistry.siteTitle("Amazon.com. Spend less. Smile more."))
        assertEquals("Hacker News", SourceRegistry.siteTitle("Hacker News"))
        assertEquals("City Library", SourceRegistry.siteTitle("City Library | My account"))
        assertEquals("Example", SourceRegistry.siteTitle("Example - Home"))
        assertEquals("", SourceRegistry.siteTitle(""))
    }
}
