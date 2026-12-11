package com.sudhansh6.lumo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The :connector_web reader: bounded surface, renderer-crash handling, session kept, scroll-and-read. */
class WebReaderTest {
    @Test
    fun detachedReaderClientCannotCallViewsNullableHandler() {
        // Guard the compiled callback: Kotlin's implicit WebView receiver previously bound
        // handler.removeCallbacks to View.getHandler(), null before a view is attached.
        val callbacks = listOf(
            Triple(ConnectorWebRunner::class.java, "ConnectorWebRunner\$ReaderClient.class", "getReaderHandler"),
            Triple(RecipeWebSession::class.java, "RecipeWebSession\$RecipeClient.class", "getRecipeHandler"),
        )
        callbacks.forEach { (owner, name, expected) ->
            val bytes = requireNotNull(owner.getResourceAsStream(name)).use { it.readBytes().toString(Charsets.ISO_8859_1) }
            assertTrue("$name calls the runner scheduler", expected in bytes)
            assertFalse("$name must not call WebView.getHandler()", "getHandler" in bytes)
        }
    }

    @Test
    fun readerSurfaceNeverExceedsTheScreen() {
        // 19 Nov crash: 1280×2400 CSS at density 3 → 3840×7200 px. Now the S9's own screen at most.
        assertEquals(1440 to 2960, ReaderViewport.size(1440, 2960, 3f, WebViewport(1280, 2400)))
        assertEquals(1440 to 2960, ReaderViewport.size(1440, 2960, 4f, null))
        assertEquals(720 to 1280, ReaderViewport.size(1440, 2960, 2f, WebViewport(360, 640)))
        assertEquals(1280 to 2960, ReaderViewport.size(1440, 2960, 0f, WebViewport(1280, 9000)))
        assertEquals(ReaderViewport.MAX_EDGE_PX to ReaderViewport.MAX_EDGE_PX, ReaderViewport.size(5000, 9000, 1f, null))
        for (w in listOf(0, 720, 1080, 1440, 2560, 6000)) for (h in listOf(0, 1280, 2960, 8000)) for (d in listOf(0f, 1f, 2.75f, 4f))
            for (css in listOf(null, WebViewport(1280, 800), WebViewport(1280, 2400), WebViewport(100_000, 100_000), WebViewport(-1, 5))) {
                val (pw, ph) = ReaderViewport.size(w, h, d, css)
                assertTrue("$w×$h@$d $css → $pw×$ph", pw in 1..maxOf(1, minOf(w, ReaderViewport.MAX_EDGE_PX)))
                assertTrue("$w×$h@$d $css → $pw×$ph", ph in 1..maxOf(1, minOf(h, ReaderViewport.MAX_EDGE_PX)))
            }
        // No shipped profile asks for more than a screen-sized surface.
        val profiles = WebSites.loaded()
        profiles.forEach { p -> p.viewport?.let { assertTrue(p.host, it.height <= 1000) } }
    }

    @Test
    fun android10AttachesGenericReadersAndOtherVersionsRespectSiteOptIn() {
        assertTrue(ReaderViewport.needsWindow(29, requested = false))
        assertTrue(ReaderViewport.needsWindow(29, requested = true))
        assertFalse(ReaderViewport.needsWindow(30, requested = false))
        assertTrue(ReaderViewport.needsWindow(30, requested = true))
    }

    @Test
    fun aRendererCrashRetriesOnceThenReports() {
        assertEquals(ReaderCrash.BACKOFF_MS, ReaderCrash.retryDelay(1))
        assertNull(ReaderCrash.retryDelay(2))
        assertNull(ReaderCrash.retryDelay(0))
        assertTrue(WebFailure.CRASHED.startsWith("The page reader crashed"))
    }


    @Test
    fun scrollAndReadCollectsNewRowsAndStops() {
        val rows = LinkedHashMap<String, WebRow>()
        assertEquals(2, ListScroll.merge(rows, listOf(WebRow("Ana", "", "", 0), WebRow("Ben", "", "", 1))))
        assertEquals(1, ListScroll.merge(rows, listOf(WebRow("Ben", "", "", 1), WebRow("Cy", "", "", 0), WebRow("", "", "", 0))))
        assertEquals(listOf("Ana", "Ben", "Cy"), rows.keys.toList())
        assertFalse(ListScroll.done(pass = 1, added = 0, more = true, total = 3, max = 100))
        assertTrue(ListScroll.done(pass = 2, added = 0, more = true, total = 3, max = 100))
        assertTrue(ListScroll.done(pass = 2, added = 4, more = false, total = 7, max = 100))
        assertTrue(ListScroll.done(pass = 3, added = 4, more = true, total = 100, max = 100))
        assertTrue(ListScroll.done(pass = ListScroll.MAX_PASSES, added = 4, more = true, total = 9, max = 100))
        assertTrue(WebPageResult.parse("""{"ready":true,"loggedOut":false,"title":"t","url":"https://example.com/","textLength":5,"rows":[],"more":true}""")!!.more)
        assertTrue(WebSites.hintsScript(WebSites.DEFAULT, "list", scroll = true).contains("\"scroll\":true"))
    }

    @Test
    fun sourcesShowsReaderCrashedWithItsTime() {
        val profiles = WebSites.loaded()
        val url = "https://web.whatsapp.com/"
        val src = WebSource("w-" + "b".repeat(24), url, lastSyncAt = 1_000, lastTriedAt = 5_000, items = 12,
            state = WebSourceState.FAILED, error = WebFailure.CRASHED, crashedAt = 5_000)
        val row = SourceRegistry.web(src, WebSites.match(profiles, url), 6_000)
        assertEquals(SourceStatus.ERROR, row.status)
        assertEquals("Reader crashed", row.statusLabel)
        assertEquals(SourceAction.SYNC_NOW, row.primary)
        assertEquals("12 chats · last sync T1000 · crashed T5000", SourceRegistry.facts(row) { "T$it" })
        // Linked / Not linked stay as before.
        assertEquals("Linked", SourceRegistry.web(src.copy(state = WebSourceState.SYNCED, error = "", crashedAt = 0), WebSites.match(profiles, url), 6_000).statusLabel)
        assertEquals("Waiting for login", SourceRegistry.web(src.copy(state = WebSourceState.NEEDS_SIGN_IN, error = ""), WebSites.match(profiles, url), 6_000).statusLabel)
    }
}
