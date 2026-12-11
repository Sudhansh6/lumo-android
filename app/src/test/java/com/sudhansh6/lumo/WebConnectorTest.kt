package com.sudhansh6.lumo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.time.Instant

/** Generic Web connector, JVM only. Every page here is invented; no real site is fetched or named. */
class WebConnectorTest {
    private val pageUrl = "https://garden-club.test/notes/autumn"

    @Test
    fun extractsTitleDateSectionsListsTablesAndContentLinks() {
        val page = WebReadable.extract(ARTICLE, pageUrl)
        assertEquals("Autumn planting notes", page.title)
        assertEquals(Instant.parse("2026-10-02T08:00:00Z").toEpochMilli(), page.published)
        assertEquals(listOf("Autumn planting notes", "Bulbs", "Schedule"), page.sections.map { it.heading })
        val bulbs = page.sections[1].text
        assertTrue(bulbs, bulbs.contains("• Tulips, 15 cm deep"))
        assertTrue(bulbs, bulbs.contains("• Crocus & snowdrops"))
        val schedule = page.sections[2].text
        assertTrue(schedule, schedule.contains("Week | Task"))
        assertTrue(schedule, schedule.contains("1 | Clear the beds"))
        // Content links resolve against the page; nav, footer, cookie banner and scripts are not content.
        assertEquals(listOf("https://garden-club.test/guides/bulbs", "https://seeds.test/catalog?season=autumn"), page.links.map { it.url })
        listOf("Members area", "Accept cookies", "Copyright", "trackVisit", "Related posts").forEach { chrome ->
            assertFalse(chrome, page.text.contains(chrome))
        }
    }

    @Test
    fun pageWrappedInAFormAndADateOnlyInTheArticleHeaderStillExtract() {
        val html = """
            <html><head><title>Ward newsletter</title></head><body><form id="aspnetForm" action="/x">
            <div class="masthead">Site name</div>
            <article><header><h1>Ward newsletter</h1><time datetime="2026-11-01">1 November</time></header>
            <div class="body"><p>The community hall reopens on Saturday after the roof repairs, with a small open day for families.</p>
            <p>Volunteers are needed for the winter coat drive, which collects coats, scarves, and gloves at the hall.</p></div></article>
            </form></body></html>
        """.trimIndent()
        val page = WebReadable.extract(html, "https://ward7.test/news")
        assertEquals("Ward newsletter", page.title)
        assertEquals(Instant.parse("2026-11-01T00:00:00Z").toEpochMilli(), page.published)
        assertTrue(page.text, page.text.contains("community hall reopens"))
        assertTrue(page.text, page.text.contains("winter coat drive"))
        assertFalse(page.text.contains("Site name"))
    }

    @Test
    fun itemsArePageSectionsAndLinksWithStableIdsAndDatesInText() {
        val page = WebReadable.extract(ARTICLE, pageUrl)
        val id = WebSourceIds.forUrl(pageUrl)
        val items = WebReadable.items(id, page, pageUrl)
        assertEquals("page", items.first().thread)
        assertTrue(items.first().preview.startsWith("2026-10-02 · "))
        assertEquals(1 + 2 + 2, items.size)
        assertTrue(items.all { it.source == id && it.ts == 0L })
        assertEquals("Autumn planting notes · Bulbs", items[1].from)
        // Same page again: same thread ids (so diffs and search rows are stable).
        assertEquals(items.map { it.thread }, WebReadable.items(id, WebReadable.extract(ARTICLE, pageUrl), pageUrl).map { it.thread })
    }

    @Test
    fun diffKeepsFirstSeenTimeAndReportsOnlyNewChangedAndRemoved() {
        fun item(thread: String, text: String) = WebContextItem("w-1", thread, "T $thread", text, 0L, 0, pageUrl)
        val first = WebDiff.apply(emptyList(), listOf(item("page", "a"), item("s:1", "b")), now = 100)
        assertEquals(2, first.added.size)
        assertTrue(first.items.all { it.ts == 100L })
        val second = WebDiff.apply(first.items, listOf(item("page", "a"), item("s:1", "b2"), item("s:2", "c")), now = 200)
        assertEquals(listOf("s:2"), second.added.map { it.thread })
        assertEquals(listOf("s:1"), second.changed.map { it.thread })
        assertEquals(emptyList<String>(), second.removed.map { it.thread })
        assertEquals(mapOf("page" to 100L, "s:1" to 200L, "s:2" to 200L), second.items.associate { it.thread to it.ts })
        val third = WebDiff.apply(second.items, listOf(item("page", "a")), now = 300)
        assertEquals(listOf("s:1", "s:2"), third.removed.map { it.thread })
        assertTrue(third.added.isEmpty() && third.changed.isEmpty())
    }

    @Test
    fun indexRowsUseSourceWebOpenTheUrlAndRemovedItemsAreDeleted() {
        val kept = WebContextItem("w-1", "page", "Autumn planting notes", "Bulbs and schedule", 5, 0, pageUrl)
        val gone = WebContextItem("w-1", "s:9", "Old", "Old section", 1, 0, pageUrl)
        val upserts = mutableListOf<SearchHit>()
        val deletes = mutableListOf<String>()
        WebSourceIndex.apply(WebDiff.Result(listOf(kept), listOf(kept), emptyList(), listOf(gone)), { hit, _ -> upserts += hit }, { deletes += it })
        val hit = upserts.single()
        assertEquals(WebSourceIndex.SOURCE, hit.source)
        assertEquals(pageUrl, hit.path)
        assertEquals("Autumn planting notes", hit.title)
        assertEquals(listOf(WebSourceIndex.id(gone)), deletes)
        assertTrue(hit.id.startsWith("web:w-1:"))
    }

    @Test
    fun removePurgesItemsIndexRowsAndListEntry() {
        val dir = Files.createTempDirectory("web").toFile()
        val codec = WebCodec({ it.reversed() }, { it.reversed() })
        val items = WebItemFiles(dir, codec)
        val sources = WebSourceFile(File(dir, "sources.jsonl"), codec)
        val a = WebSource(WebSourceIds.forUrl(pageUrl), pageUrl, addedAt = 1)
        val b = WebSource(WebSourceIds.forUrl("https://ward7.test/news"), "https://ward7.test/news", addedAt = 2)
        sources.save(listOf(a, b))
        val stored = listOf(WebContextItem(a.id, "page", "Garden", "Secret garden plan", 1, 0, pageUrl))
        items.write(a.id, stored)
        // Stored lines go through the codec (Keystore at runtime): no plaintext on disk.
        assertFalse(File(dir, "${a.id}.jsonl").readText().contains("Secret garden plan"))
        assertEquals(stored, items.read(a.id))
        val deleted = mutableListOf<String>()
        assertTrue(WebPurge.run(a.id, items, sources) { deleted += it })
        assertEquals(listOf(WebSourceIndex.id(stored.single())), deleted)
        assertFalse(File(dir, "${a.id}.jsonl").exists())
        assertEquals(listOf(b.id), sources.all().map { it.id })
        dir.deleteRecursively()
    }

    @Test
    fun urlsAreHttpsOnlyWithoutCredentialsOrFragments() {
        assertEquals("https://garden-club.test/notes?x=1", WebUrls.normalize("https://Garden-Club.test:443/notes?x=1#top"))
        assertEquals("https://garden-club.test/", WebUrls.normalize("garden-club.test"))
        assertNull(WebUrls.normalize("http://garden-club.test/"))
        assertNull(WebUrls.normalize("https://user:pass@garden-club.test/"))
        assertNull(WebUrls.normalize("javascript:alert(1)"))
        assertEquals("https://garden-club.test/notes", WebUrls.firstIn("Look at this (https://garden-club.test/notes)."))
        assertNull(WebUrls.firstIn("no link here"))
        assertEquals("https://garden-club.test", WebUrls.origin("https://garden-club.test/notes"))
        assertEquals(WebSourceIds.forUrl("https://garden-club.test/"), WebSourceIds.forUrl("https://garden-club.test/"))
        assertTrue(WebSourceIds.isSafe(WebSourceIds.forUrl("https://garden-club.test/")))
        assertFalse(WebSourceIds.isSafe("../whatsapp"))
        assertFalse(WebSourceIds.isSafe("whatsapp"))
    }

    @Test
    fun onlyPagesOnTheSourcesSiteAreStored() {
        assertTrue(WebUrls.sameSite("https://www.garden-club.test/notes", "https://garden-club.test/notes?ok"))
        assertTrue(WebUrls.sameSite("https://garden-club.test/", "https://members.garden-club.test/home"))
        assertTrue(WebUrls.sameSite("https://news.garden-club.test/", "https://events.garden-club.test/"))
        assertFalse(WebUrls.sameSite("https://garden-club.test/", "https://sso-provider.test/login"))
        assertFalse(WebUrls.sameSite("https://shop.co.test/", "https://other.co.test/"))
    }

    @Test
    fun scriptResultSignalsSignInAndReadiness() {
        val signIn = WebPageResult.parse("""{"ready":true,"loggedOut":true,"title":"Sign in","url":"https://club.test/login","textLength":40,"html":"<html></html>"}""")
        assertNotNull(signIn)
        assertTrue(signIn!!.loggedOut)
        val ready = WebPageResult.parse("""{"ready":true,"loggedOut":false,"title":"T","url":"$pageUrl","textLength":1234,"html":"<p>x</p>"}""")!!
        assertEquals(1234, ready.textLength)
        assertFalse(ready.loggedOut)
        assertNull(WebPageResult.parse("not json"))
    }

    @Test
    fun optionalSignInIsSeparateFromBlockedAndKeepsPublicPageHtml() {
        fun result(fields: String) = WebPageResult.parse(
            """{"ready":true,"title":"Fixture","url":"https://shop.test/","html":"<p>public</p>"$fields}"""
        )!!
        val optional = result(""","loggedOut":false,"signInAvailable":true""")
        assertTrue(optional.ready)
        assertFalse(optional.loggedOut)
        assertTrue(optional.signInAvailable)
        assertEquals("<p>public</p>", optional.html)
        assertFalse(result(""","loggedOut":true,"signInAvailable":true""").signInAvailable)
        assertFalse(result(""","signInAvailable":"true"""").signInAvailable)
        assertFalse(result("").signInAvailable)
    }

    @Test
    fun storedItemsAreBoundedAndDeduplicated() {
        val long = "word ".repeat(2_000)
        val items = (1..300).map { WebContextItem("w-1", "s:${it % 250}", "T", long, 0, 0, "http://insecure.test/") }
        val clean = WebContextWriter.normalize(items)
        assertEquals(WebContextWriter.MAX_ITEMS, clean.size)
        assertTrue(clean.all { it.preview.length <= WebReadable.ITEM_TEXT && it.url.isEmpty() })
    }

    private companion object {
        val ARTICLE = """
            <!doctype html><html><head>
            <title>Autumn planting notes | Garden Club</title>
            <meta property="og:title" content="Autumn planting notes">
            <meta property="article:published_time" content="2026-10-02T08:00:00Z">
            <script>function trackVisit(){}</script>
            </head><body>
            <nav class="top-nav"><a href="/members">Members area</a> <a href="/">Home</a></nav>
            <div class="cookie-banner">We use cookies. <button>Accept cookies</button></div>
            <main><article class="post-content">
              <h1>Autumn planting notes</h1>
              <p>October is the month to plan the spring garden, so the club collected what worked last year, what did not, and what to try.</p>
              <h2>Bulbs</h2>
              <p>Plant bulbs once the soil cools, and see the <a href="/guides/bulbs">bulb guide</a> for depths, spacing, and soil.</p>
              <ul><li>Tulips, 15 cm deep</li><li>Crocus &amp; snowdrops</li></ul>
              <h2>Schedule</h2>
              <table><tr><th>Week</th><th>Task</th></tr><tr><td>1</td><td>Clear the beds</td></tr><tr><td>2</td><td>Plant bulbs</td></tr></table>
              <p>Order seed early from the <a href="https://seeds.test/catalog?season=autumn#list">autumn catalog</a>, because popular varieties sell out.</p>
            </article>
            <aside class="related"><h3>Related posts</h3><a href="/other">Other</a></aside></main>
            <footer>Copyright Garden Club</footer>
            </body></html>
        """.trimIndent()
    }
}
