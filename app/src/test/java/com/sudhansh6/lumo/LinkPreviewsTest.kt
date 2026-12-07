package com.sudhansh6.lumo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LinkPreviewsTest {
    @Test fun readsOpenGraphFirst() {
        val html = """
            <html><head>
            <meta charset="utf-8"><title>Fallback title</title>
            <meta property="og:title" content="Dune &amp; Desert">
            <meta property='og:description' content='A &quot;classic&quot; &#8212; reviewed'>
            <meta property="og:site_name" content="Books Weekly">
            <meta property="og:image" content="/img/dune.jpg">
            <link rel="apple-touch-icon" href="/touch.png"><link rel="icon" href="/fav.ico">
            </head><body><meta property="og:title" content="ignored body tag"></body></html>
        """.trimIndent()
        val p = LinkPreviews.parseHead(html, "https://books.example.com/reviews/dune")
        assertTrue(p.ok)
        assertEquals("Dune & Desert", p.title)
        assertEquals("A \"classic\" \u2014 reviewed", p.description)
        assertEquals("Books Weekly", p.siteName)
        assertEquals("https://books.example.com/img/dune.jpg", p.imageUrl)
        assertEquals("https://books.example.com/touch.png", p.iconUrl)
    }

    @Test fun fallsBackToTwitterAndHtmlTags() {
        val html = "<head><title> Plain   page </title><meta name=\"twitter:description\" content=\"tw desc\"><meta name=twitter:image content=https://cdn.x/y.png></head>"
        val p = LinkPreviews.parseHead(html, "https://www.site.org/a")
        assertEquals("Plain page", p.title)
        assertEquals("tw desc", p.description)
        assertEquals("https://cdn.x/y.png", p.imageUrl)
        assertEquals("site.org", p.siteName)
        assertEquals("https://www.site.org/favicon.ico", p.iconUrl)
    }

    @Test fun emptyHeadIsAFailureThatStillNamesTheDomain() {
        val p = LinkPreviews.parseHead("<head></head>", "https://www.example.com/x")
        assertFalse(p.ok)
        assertEquals("example.com", p.siteName)
        assertEquals("example.com", LinkPreviews.domain("https://www.example.com/x?y=1"))
    }

    @Test fun ignoresNonHttpImages() {
        assertNull(LinkPreviews.parseHead("<head><title>t</title><meta property=\"og:image\" content=\"javascript:alert(1)\"></head>", "https://a.b/").imageUrl)
    }

    @Test fun bareUrlsAreWholeLinesOnly() {
        val text = "Read this\nhttps://example.com/a?b=1\n  https://example.com/a?b=1  \nsee https://inline.com too\n[t](https://linked.com)\nhttp://plain.org"
        assertEquals(listOf("https://example.com/a?b=1", "http://plain.org"), LinkPreviews.bareUrls(text))
    }

    @Test fun bareUrlLinesAndPageLinksRenderAsLinks() {
        val bare = JournalParser.render("https://example.com/x").styles.single { it.style == JournalStyle.LINK }
        assertEquals("https://example.com/x", bare.url)
        val page = JournalParser.render("go [Plan](lumo-page:p-abc)")
        val link = page.styles.single { it.style == JournalStyle.LINK }
        assertTrue(page.text.substring(link.start, link.end).startsWith("\uD83D\uDCC4"))
        assertTrue(page.text.contains("Plan"))
        assertFalse(page.text.contains("lumo-page"))
    }
}
