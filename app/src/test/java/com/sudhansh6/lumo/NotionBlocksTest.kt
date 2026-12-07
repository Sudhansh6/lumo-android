package com.sudhansh6.lumo

import com.sudhansh6.lumo.NotionFakes.node
import com.sudhansh6.lumo.NotionFakes.para
import com.sudhansh6.lumo.NotionFakes.text
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Notion block ↔ Lumo Markdown: every supported type survives Notion → Lumo → Notion → Lumo unchanged. Invented content. */
class NotionBlocksTest {
    private val plan = NotionFakes.id()
    private val titles = mapOf(NotionIds.hex(plan) to "[Test] Plan")
    private val ctx = NotionContext(
        title = { titles[NotionIds.hex(it)] },
        notionId = { lumo -> lumo.removePrefix("p-").takeIf { it.length == 32 } },
        media = { node -> "media/notion/${NotionIds.hex(node.id).take(8)}.png" },
    )

    private fun all() = listOf(
        node("paragraph", listOf(text("[Test] plain "), text("bold", bold = true), text(" and "), text("a link", link = "https://example.com"), text(" then "),
            NotionFakes.pageMention(plan, "[Test] Plan"), text(" on "), NotionFakes.dateMention("2026-11-17"))),
        node("paragraph", listOf(text("line one\nline two"))),
        para(""),
        node("heading_1", listOf(text("[Test] H1"))),
        node("heading_2", listOf(text("[Test] H2"))),
        node("heading_3", listOf(text("[Test] H3"))),
        node("to_do", listOf(text("[Test] done")), extra = mapOf("checked" to JsonPrimitive(true))),
        node("to_do", listOf(text("[Test] open")), extra = mapOf("checked" to JsonPrimitive(false))),
        node("bulleted_list_item", listOf(text("[Test] parent")), children = listOf(node("bulleted_list_item", listOf(text("[Test] child")), children = listOf(node("bulleted_list_item", listOf(text("[Test] grandchild"))))))),
        node("numbered_list_item", listOf(text("[Test] first"))),
        node("numbered_list_item", listOf(text("[Test] second"))),
        node("toggle", listOf(text("[Test] toggle")), children = listOf(para("[Test] inside"), node("to_do", listOf(text("[Test] task")), extra = mapOf("checked" to JsonPrimitive(false))))),
        node("quote", listOf(text("[Test] quoted"))),
        node("callout", listOf(text("[Test] called out")), extra = mapOf("icon" to buildJsonObject { put("type", "emoji"); put("emoji", "💡") })),
        node("code", listOf(text("val x = 1\nprintln(x)")), extra = mapOf("language" to JsonPrimitive("kotlin"))),
        node("divider"),
        node("link_to_page", extra = mapOf("type" to JsonPrimitive("page_id"), "page_id" to JsonPrimitive(plan))),
    )

    @Test fun everySupportedTypeRendersAsLumoMarkdown() {
        val md = NotionBlocks.render(all(), ctx).map { it.md }
        val planLink = "[[Test] Plan](lumo-page:${NotionIds.lumoPage(plan)})".replace("[[Test] Plan]", "[(Test) Plan]")
        assertEquals("[Test] plain **bold** and [a link](https://example.com) then $planLink on 2026-11-17", md[0])
        assertEquals("line one  \nline two", md[1])
        assertEquals("", md[2])
        assertEquals(listOf("# [Test] H1", "## [Test] H2", "### [Test] H3", "[x] [Test] done", "[] [Test] open"), md.subList(3, 8))
        assertEquals("- [Test] parent\n  - [Test] child\n    - [Test] grandchild", md[8])
        assertEquals(listOf("1. [Test] first", "2. [Test] second"), md.subList(9, 11))
        assertEquals("<details><summary>[Test] toggle</summary>\n[Test] inside\n[] [Test] task\n</details>", md[11])
        assertEquals(listOf("> [Test] quoted", "> 💡 [Test] called out", "```kotlin\nval x = 1\nprintln(x)\n```", "---", planLink), md.subList(12, 17))
    }

    @Test fun mappingRoundTripsThroughLumoAndBack() {
        val first = NotionBlocks.render(all(), ctx)
        val body = first.joinToString("\n") { it.md }
        // Lumo splits the body back into exactly one segment per Notion block.
        assertEquals(first.map { it.md }, NotionBlocks.segments(body))
        // Each segment builds one Notion block of the same type; rendered again it is the same Markdown.
        val rebuilt = first.map { item ->
            val blocks = NotionBlocks.blocks(item.md, ctx)
            assertEquals(item.md, 1, blocks.size)
            assertEquals(item.md, item.type, blocks.single().str("type"))
            NotionFakes.apiLike(blocks.single(), NotionFakes.id()) { titles[NotionIds.hex(it)] }
        }
        assertEquals(first.map { it.md }, NotionBlocks.render(rebuilt, ctx).map { it.md })
    }

    @Test fun pageMentionsAndNotionLinksUseTheRetainedLumoId() {
        val mapped = NotionContext(lumoId = { "p-retained" })
        val paragraph = node("paragraph", listOf(NotionFakes.pageMention(plan, "[Test] Mention"), text("[Test] Link", link = NotionIds.url(plan))))
        assertEquals("[(Test) Mention](lumo-page:p-retained)[(Test) Link](lumo-page:p-retained)", NotionBlocks.render(listOf(paragraph), mapped).single().md)
    }

    @Test fun removingAChildPagePreviewNeverDeletesItsNotionPage() {
        val preview = node("child_page", id = plan, extra = mapOf("title" to JsonPrimitive("[Test] Child")))
        val item = NotionBlocks.render(listOf(preview), ctx).single()
        assertTrue(item.readOnly)
        val base = listOf(NotionBase(item.id, NotionMerge.hash(item.md), item.type)) // Old imports did not mark it read-only.
        val merged = NotionMerge.merge(base, listOf(item), emptyList())
        assertTrue(merged.deletes.isEmpty())
        assertEquals(listOf(item.md), merged.mds)
        assertEquals(setOf(NotionIds.lumoPage(plan)), PageBodyDocument.parse(item.md).linkedIds)
    }

    @Test fun unsupportedBlocksAreReadOnlyAndNeverPushed() {
        val bookmark = node("bookmark", extra = mapOf("url" to JsonPrimitive("https://example.com/b")))
        val columns = node("column_list", children = listOf(node("column", children = listOf(para("[Test] left"))), node("column", children = listOf(para("[Test] right")))))
        val items = NotionBlocks.render(listOf(bookmark, columns), ctx)
        assertTrue(items.all { it.readOnly })
        assertEquals("[⧉ Notion bookmark](https://example.com/b)", items[0].md)
        assertEquals("<details><summary>⧉ Notion column list · edit in Notion</summary>\n[Test] left\n[Test] right\n</details>", items[1].md)
        items.forEach { assertFalse(it.md, NotionBlocks.pushable(it.md, ctx)) }
        assertEquals(items.map { it.md }, NotionBlocks.segments(items.joinToString("\n") { it.md }))
    }

    @Test fun mediaIsDownloadedAndStaysOnThePhone() {
        val image = node("image", extra = mapOf("caption" to NotionFakes.arr(text("[Test] cat")), "type" to JsonPrimitive("file")))
        val md = NotionBlocks.render(listOf(image), ctx).single().md
        assertTrue(md, Regex("""^!\[\(Test\) cat]\(media/notion/[0-9a-f]{8}\.png\)$""").matches(md))
        assertFalse(NotionBlocks.pushable(md, ctx))
        assertFalse(NotionBlocks.pushable("![voice](voice/2026-11-17-test.m4a)", ctx))
        // No local copy (the download failed): a read-only link, never a broken image.
        val noMedia = NotionContext(media = { null })
        assertTrue(NotionBlocks.render(listOf(image), noMedia).single().readOnly)
    }

    @Test fun richTextRoundTripsBoldLinksMentionsDatesAndBreaks() {
        val md = "[Test] **bold** [site](https://example.com) [Page](lumo-page:${NotionIds.lumoPage(plan)}) 2026-11-17 a  \nb"
        val rich = NotionText.toRich(md) { lumo -> lumo.removePrefix("p-") }
        val nodes = rich.map { it as kotlinx.serialization.json.JsonObject }
        // "[Test] ", bold, " ", link, " ", page, " ", date, " a\nb"
        assertEquals(listOf("text", "text", "text", "text", "text", "mention", "text", "mention", "text"), nodes.map { it.str("type") })
        assertTrue(nodes[1].obj("annotations")!!.bool("bold"))
        assertEquals("https://example.com", nodes[3].obj("text")!!.obj("link")!!.str("url"))
        assertEquals(NotionIds.dashed(plan), nodes[5].obj("mention")!!.obj("page")!!.str("id"))
        assertEquals("date", nodes[7].obj("mention")!!.str("type"))
        assertEquals(" a\nb", nodes.last().obj("text")!!.str("content"))
        // A page Notion doesn't have stays as its title; "$5 and $10" is money, not an equation.
        assertEquals("text", NotionText.toRich("[Local](lumo-page:p-local)") { null }.single().let { (it as kotlinx.serialization.json.JsonObject).str("type") })
        assertEquals(1, NotionText.toRich("costs \$5 and \$10") { null }.size)
    }

    @Test fun anEditUpdatesInPlaceAndATypeChangeReplaces() {
        val update = NotionBlocks.update("paragraph", "[Test] old", "[Test] new", ctx)!!
        assertEquals(setOf("paragraph"), update.keys)
        assertNull(NotionBlocks.update("paragraph", "[Test] old", "- [Test] now a bullet", ctx))
        assertNull(NotionBlocks.update("bulleted_list_item", "- a\n  - child", "- a2\n  - child", ctx))
        assertEquals(setOf("to_do"), NotionBlocks.update("to_do", "[] [Test] task", "[x] [Test] task", ctx)!!.keys)
    }

    @Test fun lumoOnlyFormsBecomeNotionBlocks() {
        assertEquals("to_do", NotionBlocks.blocks("- [ ] [Test] gfm task", ctx).single().str("type"))
        assertEquals("callout", NotionBlocks.blocks("> [!callout] [Test] note", ctx).single().str("type"))
        // A heading can't hold children in Notion: they follow it as siblings.
        assertEquals(listOf("heading_2", "paragraph"), NotionBlocks.blocks("## [Test] h\n  [Test] under", ctx).map { it.str("type") })
        // A page Notion doesn't have yet isn't linked (the page itself syncs first).
        assertTrue(NotionBlocks.blocks("[Draft](lumo-page:p-draft)", NotionContext()).isEmpty())
    }
}
