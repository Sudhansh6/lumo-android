package com.sudhansh6.lumo

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The sync engine end to end against an in-memory Notion and page store. Invented [Test] pages only. */
class NotionSyncTest {
    private var minute = 0
    private fun stamp() = "2026-11-19T10:%02d:00.000Z".format(++minute)

    /** In-memory Notion with pages: block writes bump their page's edit time, new pages list themselves in the parent. */
    inner class Remote : NotionRemote {
        val blocks = NotionFakes.Fake()
        val pages = LinkedHashMap<String, JsonObject>()
        var offline = false
        var searchIds: Set<String>? = null
        val reads = mutableListOf<String>()

        fun addPage(id: String, title: String, parent: String?, body: List<NotionNode> = emptyList()) {
            pages[id] = pageJson(id, title, parent, archived = false)
            blocks.seed(id, body)
        }

        fun pageJson(id: String, title: String, parent: String?, archived: Boolean) = buildJsonObject {
            put("object", "page"); put("id", id); put("last_edited_time", stamp()); put("archived", archived)
            putJsonObject("parent") { if (parent == null) { put("type", "workspace"); put("workspace", true) } else { put("type", "page_id"); put("page_id", parent) } }
            putJsonObject("properties") { putJsonObject("title") { put("type", "title"); putJsonArray("title") { add(NotionFakes.text(title)) } } }
        }

        private fun touch(parent: String) {
            val owner = pages.keys.firstOrNull { it == parent } ?: blocks.children.entries.firstOrNull { (_, list) -> list.any { it.id == parent } }?.key?.let { touchOwner(it) } ?: return
            pages[owner] = JsonObject(pages[owner]!! + ("last_edited_time" to JsonPrimitive(stamp())))
        }
        private fun touchOwner(id: String): String? = if (id in pages) id else blocks.children.entries.firstOrNull { (_, list) -> list.any { it.id == id } }?.key?.let(::touchOwner)
        private fun ownerOfBlock(id: String) = blocks.children.entries.firstOrNull { (_, list) -> list.any { it.id == id } }?.key

        private fun remoteId(id: String) = pages.keys.firstOrNull { NotionIds.hex(it) == NotionIds.hex(id) } ?: id
        private fun check() { if (offline) throw java.io.IOException("Unable to resolve host api.notion.com") }
        override fun changed(since: String?): List<JsonObject> { check(); return pages.values.filter { (searchIds == null || it.str("id") in searchIds!!) && (since == null || it.str("last_edited_time")!! >= since) }.sortedByDescending { it.str("last_edited_time") } }
        override fun page(id: String): JsonObject? { check(); return pages[remoteId(id)] }
        override fun blocks(pageId: String): List<NotionNode> { check(); reads += remoteId(pageId); return blocks.tree(remoteId(pageId)) }
        override fun createPage(parentId: String, title: String): String {
            check()
            val id = NotionFakes.id()
            addPage(id, title, remoteId(parentId))
            blocks.children.getOrPut(remoteId(parentId)) { mutableListOf() } += NotionFakes.node("child_page", id = id, extra = mapOf("title" to JsonPrimitive(title)))
            touch(parentId)
            return id
        }
        override fun rename(id: String, title: String) { check(); val key = remoteId(id); val parent = NotionSyncEngine.parentOf(pages[key]!!); pages[key] = pageJson(key, title, parent, false) }
        override fun media(node: NotionNode): String? = null
        override fun append(parent: String, blocks: List<JsonObject>, position: NotionPosition): List<String> { check(); return this.blocks.append(remoteId(parent), blocks, position).also { touch(remoteId(parent)) } }
        override fun update(id: String, payload: JsonObject) { check(); val owner = ownerOfBlock(id); blocks.update(id, payload); owner?.let(::touch) }
        override fun delete(id: String) { check(); val owner = ownerOfBlock(id); blocks.delete(id); owner?.let(::touch) }

        fun mds(pageId: String) = NotionBlocks.render(blocks.tree(pageId), NotionContext()).map { it.md }
    }

    class Store : LumoPages {
        val pages = LinkedHashMap<String, NotePage>()
        var saves = 0
        val editedIds = hashSetOf<String>()
        override fun edited(id: String) = id in editedIds || pages[id]?.source == null
        override fun repair(before: List<NotePage>, after: List<NotePage>): Boolean {
            if (pages != before.associateBy { it.id }) return false
            pages.clear(); pages.putAll(after.associateBy { it.id })
            return true
        }
        /** Simulates the editor saving between the engine's read and its write. */
        var editDuringSync: ((String) -> String?)? = null
        var beforeSave: ((String) -> Unit)? = null
        override fun all() = pages.values.toList()
        override fun save(page: NotePage, expected: NotePage?): Boolean {
            beforeSave?.also { beforeSave = null }?.invoke(page.id)
            editDuringSync?.invoke(page.id)?.let { pages[page.id] = pages[page.id]!!.copy(body = it); editDuringSync = null }
            if (pages[page.id] != expected) return false
            if (page != expected) { pages[page.id] = page; saves++ }
            return true
        }
        fun put(id: String, title: String, body: String, parent: String? = null, source: String? = "import") {
            pages[id] = NotePage(id, title, parent, 0, parent?.let { pages[it]?.space } ?: id, body, 0, source, NotePageFormat.PRIVACY_LOCAL)
        }
    }

    private val home = NotionFakes.id()
    private val homeLumo = NotionIds.lumoPage(home)

    private fun selected() = NotionSyncState(spaceRoots = setOf(home))

    @Test fun onlySelectedRootsAndTheirDescendantsAreImportedParentFirst() {
        val remote = Remote()
        val outside = NotionFakes.id()
        val child = NotionFakes.id()
        val other = NotionFakes.id()
        remote.addPage(outside, "[Test] Unselected parent", null)
        remote.addPage(home, "[Test] Picked space", outside)
        remote.addPage(child, "[Test] Leaf", home)
        remote.addPage(other, "[Test] Other page", outside)
        val store = Store()
        val legacy = NotionSyncState(pages = listOf(NotionPageState(outside, NotionIds.lumoPage(outside))))
        remote.offline = true
        assertEquals(legacy, engine(remote, store).run(legacy).first)
        remote.offline = false
        val (first, report) = engine(remote, store).run(legacy.withSpaceRoots(setOf(home)))
        assertTrue(report.finished)
        assertEquals(setOf(homeLumo, NotionIds.lumoPage(child)), store.pages.keys)
        assertNull(store.pages.getValue(homeLumo).parent)
        assertEquals(homeLumo, store.pages.getValue(NotionIds.lumoPage(child)).space)
        assertEquals(homeLumo, store.pages.getValue(NotionIds.lumoPage(child)).parent)
        assertFalse(remote.reads.any { it == outside || it == other })
        val before = store.pages.toMap()
        val changed = first.withSpaceRoots(setOf(other))
        assertNull(changed.cursor)
        assertTrue(engine(remote, store).run(changed).second.finished)
        assertEquals(before, store.pages.filterKeys { it in before })
        assertNull(store.pages.getValue(NotionIds.lumoPage(other)).parent)
    }

    private fun engine(remote: Remote, store: Store, open: Set<String> = emptySet()) = NotionSyncEngine(remote, store, now = { 0L }, skip = { open })

    @Test fun firstSyncAdoptsTheImportAndBringsWhatItMissed() {
        val remote = Remote()
        remote.addPage(home, "[Test] Home", null, listOf(NotionFakes.node("heading_2", listOf(NotionFakes.text("[Test] Plans"))), NotionFakes.para("[Test] uncached line"), NotionFakes.para("[Test] tea")))
        val store = Store()
        store.put(homeLumo, "[Test] Home", "## [Test] Plans\n[Test] tea\n")
        val (state, report) = engine(remote, store).run(selected())
        assertNull(report.error)
        assertEquals(0, report.written)
        assertEquals("## [Test] Plans\n[Test] uncached line\n[Test] tea\n", store.pages[homeLumo]!!.body)
        assertEquals(1, state.pages.size)
        assertTrue(state.cursor != null)
    }

    @Test fun aNewNotionPageComesDownUnderItsParent() {
        val remote = Remote()
        remote.addPage(home, "[Test] Home", null)
        val store = Store()
        engine(remote, store).run(selected()).first.let { first ->
            val child = NotionFakes.id()
            remote.addPage(child, "[Test] Child", home, listOf(NotionFakes.para("[Test] from the laptop")))
            engine(remote, store).run(first)
            val page = store.pages[NotionIds.lumoPage(child)]!!
            assertEquals(homeLumo, page.parent)
            assertEquals("notion", page.source)
            assertEquals(NotePageFormat.PRIVACY_LOCAL, page.privacy)
            assertEquals("[Test] from the laptop\n", page.body)
        }
    }

    @Test fun aPhoneEditGoesUpOnceAndThenSettles() {
        val remote = Remote()
        remote.addPage(home, "[Test] Home", null, listOf(NotionFakes.para("[Test] one"), NotionFakes.para("[Test] two")))
        val store = Store()
        store.put(homeLumo, "[Test] Home", "[Test] one\n[Test] two\n")
        var state = engine(remote, store).run(selected()).first
        store.pages[homeLumo] = store.pages[homeLumo]!!.copy(body = "[Test] one\n[Test] two, edited\n[] [Test] new task\n")
        val (next, report) = engine(remote, store).run(state)
        assertNull(report.error)
        assertEquals(listOf("[Test] one", "[Test] two, edited", "[] [Test] new task"), remote.mds(home))
        state = next
        val (_, quiet) = engine(remote, store).run(state)
        assertEquals(0, quiet.written)
        assertEquals(0, quiet.pending)
    }

    @Test fun aPhonePageGoesToNotionWithoutADuplicateLink() {
        val remote = Remote()
        remote.addPage(home, "[Test] Home", null, listOf(NotionFakes.para("[Test] intro")))
        val store = Store()
        store.put(homeLumo, "[Test] Home", "[Test] intro\n")
        var state = engine(remote, store).run(selected()).first
        // The phone adds a sub-page: a page file plus its link line in the parent.
        store.put("p-phone", "[Test] Phone page", "[Test] written on the phone\n", parent = homeLumo, source = null)
        store.pages[homeLumo] = store.pages[homeLumo]!!.copy(body = "[Test] intro\n[[Test] Phone page](lumo-page:p-phone)\n".replace("[[Test] Phone page]", "[(Test) Phone page]"))
        state = engine(remote, store).run(state).first
        state = engine(remote, store).run(state).first
        val created = state.pages.single { it.lumoId == "p-phone" }
        assertEquals(listOf("[Test] written on the phone"), remote.mds(created.notionId))
        val links = remote.blocks.tree(home).count { it.type == "child_page" || it.type == "link_to_page" }
        assertEquals(1, links)
        assertEquals(0, engine(remote, store).run(state).second.written)
    }

    @Test fun offlineKeepsEverythingAndSaysWhy() {
        val remote = Remote()
        remote.addPage(home, "[Test] Home", null, listOf(NotionFakes.para("[Test] one")))
        val store = Store()
        store.put(homeLumo, "[Test] Home", "[Test] one\n")
        val state = engine(remote, store).run(selected()).first
        store.pages[homeLumo] = store.pages[homeLumo]!!.copy(body = "[Test] one, offline edit\n")
        remote.offline = true
        val (failed, report) = engine(remote, store).run(state)
        assertEquals("Network: Unable to resolve host api.notion.com", report.error)
        assertEquals(state.cursor, failed.cursor)
        assertEquals("[Test] one, offline edit\n", store.pages[homeLumo]!!.body)
        remote.offline = false
        engine(remote, store).run(failed)
        assertEquals(listOf("[Test] one, offline edit"), remote.mds(home))
    }

    @Test fun theOpenPageWaitsUntilItCloses() {
        val remote = Remote()
        remote.addPage(home, "[Test] Home", null, listOf(NotionFakes.para("[Test] one")))
        val store = Store()
        store.put(homeLumo, "[Test] Home", "[Test] one\n")
        val (state, report) = engine(remote, store, open = setOf(homeLumo)).run(selected())
        assertEquals(1, report.pending)
        assertEquals(0, store.saves)
        assertEquals(1, engine(remote, store).run(state).second.pagesSynced)
    }

    @Test fun anArchivedNotionPageStaysOnThePhone() {
        val remote = Remote()
        remote.addPage(home, "[Test] Home", null, listOf(NotionFakes.para("[Test] keep me")))
        val store = Store()
        store.put(homeLumo, "[Test] Home", "[Test] keep me\n")
        val state = engine(remote, store).run(selected()).first
        remote.pages[home] = remote.pageJson(home, "[Test] Home", null, archived = true)
        val after = engine(remote, store).run(state).first
        assertTrue(after.pages.isEmpty())
        assertEquals("[Test] keep me\n", store.pages[homeLumo]!!.body)
    }

    @Test fun anEditorSaveDuringSyncIsNotOverwritten() {
        val remote = Remote()
        remote.addPage(home, "[Test] Home", null, listOf(NotionFakes.para("[Test] one")))
        val store = Store()
        store.put(homeLumo, "[Test] Home", "[Test] one\n")
        var state = engine(remote, store).run(selected()).first
        // Laptop edits; the phone's editor saves while the sync is merging.
        remote.blocks.update(remote.blocks.tree(home).single().id, buildJsonObject { put("paragraph", buildJsonObject { put("rich_text", NotionText.plainRich("[Test] one, laptop")) }) })
        remote.pages[home] = JsonObject(remote.pages[home]!! + ("last_edited_time" to JsonPrimitive(stamp())))
        store.editDuringSync = { "[Test] one\n[Test] typed meanwhile\n" }
        state = engine(remote, store).run(state).first
        assertEquals("[Test] one\n[Test] typed meanwhile\n", store.pages[homeLumo]!!.body)
        // The next run merges both: the laptop's edit and the phone's new line, nothing lost or doubled.
        engine(remote, store).run(state)
        assertEquals(listOf("[Test] one, laptop", "[Test] typed meanwhile"), remote.mds(home))
        assertEquals("[Test] one, laptop\n[Test] typed meanwhile\n", store.pages[homeLumo]!!.body)
    }

    private fun child(id: String, title: String) = NotionFakes.node("child_page", id = id, extra = mapOf("title" to JsonPrimitive(title)))

    @Test fun threeLevelsStayNestedEvenWhenSearchOmitsTheGrandchild() {
        val remote = Remote(); val store = Store()
        val child = NotionFakes.id(); val grandchild = NotionFakes.id()
        remote.addPage(home, "[Test] Root", null, listOf(child(child, "[Test] Child")))
        remote.addPage(child, "[Test] Child", home, listOf(child(grandchild, "[Test] Grandchild")))
        remote.addPage(grandchild, "[Test] Grandchild", child, listOf(NotionFakes.para("[Test] Deep writing")))
        remote.searchIds = setOf(home, child) // Shared child also appears independently in flat search.
        val (state, report) = engine(remote, store).run(selected().copy(spaceRoots = setOf(home, child)))
        assertTrue(report.toString(), report.finished)
        assertEquals(3, store.pages.size)
        assertEquals(setOf(NotionIds.hex(home)), state.spaceRoots)
        assertEquals(1, store.pages.values.count { it.parent == null })
        assertEquals(homeLumo, store.pages.getValue(NotionIds.lumoPage(child)).parent)
        assertEquals(NotionIds.lumoPage(child), store.pages.getValue(NotionIds.lumoPage(grandchild)).parent)
        assertTrue(store.pages.values.all { it.space == homeLumo })
        assertEquals(setOf(NotionIds.lumoPage(child)), PageBodyDocument.parse(store.pages.getValue(homeLumo).body).linkedIds)
        assertEquals(1, remote.reads.count { it == child })
        assertEquals(0, engine(remote, store).run(state).second.written)
    }

    @Test fun childPageInsideAToggleUsesItsOwningPageAsParent() {
        val remote = Remote(); val store = Store(); val nested = NotionFakes.id()
        val toggle = NotionFakes.node("toggle", listOf(NotionFakes.text("[Test] More")), children = listOf(child(nested, "[Test] Nested")))
        remote.addPage(home, "[Test] Root", null, listOf(toggle))
        remote.addPage(nested, "[Test] Nested", null)
        remote.pages[nested] = JsonObject(remote.pages.getValue(nested) + ("parent" to buildJsonObject { put("type", "block_id"); put("block_id", toggle.id) }))
        remote.searchIds = setOf(home)
        val (first, report) = engine(remote, store).run(selected())
        assertTrue(report.finished)
        assertEquals(homeLumo, store.pages.getValue(NotionIds.lumoPage(nested)).parent)
        // Only this block-parented child changes next time; its unchanged root is absent from search.
        remote.blocks.seed(nested, listOf(NotionFakes.para("[Test] Changed inside the toggle")))
        remote.pages[nested] = JsonObject(remote.pages.getValue(nested) + ("last_edited_time" to JsonPrimitive(stamp())))
        remote.searchIds = setOf(nested)
        assertTrue(engine(remote, store).run(first).second.finished)
        assertEquals("[Test] Changed inside the toggle\n", store.pages.getValue(NotionIds.lumoPage(nested)).body)
        assertEquals(homeLumo, store.pages.getValue(NotionIds.lumoPage(nested)).parent)
    }

    @Test fun nextSyncRepairsUnchangedFlattenedImportsAndPreservesPhoneEdits() {
        val remote = Remote(); val store = Store()
        val nested = NotionFakes.id(); val leaf = NotionFakes.id()
        val nestedLumo = NotionIds.lumoPage(nested); val leafLumo = NotionIds.lumoPage(leaf)
        val rootBlocks = listOf(child(nested, "[Test] Nested"))
        val nestedBlocks = listOf(NotionFakes.para("[Test] Original"), child(leaf, "[Test] Leaf"))
        remote.addPage(home, "[Test] Root", null, rootBlocks)
        remote.addPage(nested, "[Test] Nested", home, nestedBlocks)
        remote.addPage(leaf, "[Test] Leaf", nested)
        store.put(homeLumo, "[Test] Root", "")
        store.put(nestedLumo, "[Test] Phone title", "[Test] Phone writing\n")
        store.put(leafLumo, "[Test] Leaf", "")
        store.editedIds += nestedLumo
        val base = NotionBlocks.render(nestedBlocks, NotionContext()).map { NotionBase(it.id, NotionMerge.hash(it.md), it.type, it.readOnly) }
        val legacy = selected().copy(cursor = "2026-12-01T00:00:00Z", pages = listOf(
            NotionPageState(home, homeLumo, bodyHash = NotionMerge.hash("")),
            NotionPageState(nested, nestedLumo, titleHash = NotionMerge.hash("[Test] Nested"), bodyHash = NotionMerge.hash("[Test] Original\n"), base = base),
            NotionPageState(leaf, leafLumo, bodyHash = NotionMerge.hash("")),
        ))
        remote.searchIds = emptySet() // No changed search rows: migration must still traverse selected roots.
        val (state, report) = engine(remote, store).run(legacy)
        assertTrue(report.toString(), report.finished)
        assertEquals(1, state.hierarchyVersion)
        assertEquals(homeLumo, store.pages.getValue(nestedLumo).parent)
        assertEquals(nestedLumo, store.pages.getValue(leafLumo).parent)
        assertTrue(store.pages.values.all { it.space == homeLumo })
        assertEquals("[Test] Phone title", store.pages.getValue(nestedLumo).title)
        assertTrue(store.pages.getValue(nestedLumo).body.contains("[Test] Phone writing"))
        assertEquals("[Test] Phone title", NotionSyncEngine.title(remote.pages.getValue(nested)))
        assertEquals(0, engine(remote, store).run(state).second.written)
    }

    @Test fun duplicateNotionIdsMergeIntoTheEditedCopyAndRedirectChildrenAndLinks() {
        val remote = Remote(); val store = Store(); val nested = NotionFakes.id()
        val canonical = NotionIds.lumoPage(nested); val duplicate = "p-$nested"
        remote.addPage(home, "[Test] Root", null, listOf(child(nested, "[Test] Nested")))
        remote.addPage(nested, "[Test] Remote title", home)
        store.put(homeLumo, "[Test] Root", "[(Test) Nested](lumo-page:$canonical)\n")
        store.put(canonical, "[Test] Remote title", "[Test] Original writing\n[Test] Original writing\n")
        store.put(duplicate, "[Test] Edited title", "[Test] Edited writing\n")
        store.put("p-local", "[Test] Local child", "[(Test) Link](lumo-page:$canonical#section)\n[(Test) Link](lumo://page/$canonical?view=full)\n", parent = canonical, source = "local-note")
        store.editedIds += duplicate
        val (state, report) = engine(remote, store).run(selected().copy(pages = listOf(
            NotionPageState(nested, canonical), NotionPageState(NotionIds.hex(nested), duplicate),
        )))
        assertTrue(report.toString(), report.finished)
        assertFalse(store.pages.containsKey(canonical))
        val retained = store.pages.getValue(duplicate)
        assertEquals("[Test] Edited title", retained.title)
        assertTrue(retained.body.contains("[Test] Edited writing"))
        assertEquals(2, retained.body.lineSequence().count { it == "[Test] Original writing" })
        assertEquals(homeLumo, retained.parent)
        assertEquals(duplicate, store.pages.getValue("p-local").parent)
        assertEquals(homeLumo, store.pages.getValue("p-local").space)
        assertEquals("[(Test) Link](lumo-page:$duplicate#section)\n[(Test) Link](lumo://page/$duplicate?view=full)\n", store.pages.getValue("p-local").body)
        assertEquals(setOf(duplicate), PageBodyDocument.parse(store.pages.getValue(homeLumo).body).linkedIds)
        assertEquals(1, state.pages.count { NotionIds.hex(it.notionId) == NotionIds.hex(nested) })
        val before = store.pages.toMap()
        assertEquals(0, engine(remote, store).run(state).second.written)
        assertEquals(before, store.pages)
    }

    @Test fun concurrentRenamesKeepThePhoneTitleAndPreserveTheNotionTitle() {
        val remote = Remote(); val store = Store()
        remote.addPage(home, "[Test] Original title", null)
        val first = engine(remote, store).run(selected()).first
        store.pages[homeLumo] = store.pages.getValue(homeLumo).copy(title = "[Test] Phone title")
        remote.rename(home, "[Test] Notion title")
        val (state, report) = engine(remote, store).run(first)
        assertTrue(report.toString(), report.finished)
        assertEquals("[Test] Phone title", store.pages.getValue(homeLumo).title)
        assertEquals("[Test] Phone title", NotionSyncEngine.title(remote.pages.getValue(home)))
        assertTrue(store.pages.getValue(homeLumo).body.contains("[Test] Notion title"))
        val next = engine(remote, store).run(state).first
        assertEquals(0, engine(remote, store).run(next).second.written)
    }

    @Test fun aRenameSavedDuringSyncIsNotOverwrittenByABodyOnlyComparison() {
        val remote = Remote(); val store = Store()
        remote.addPage(home, "[Test] Original title", null, listOf(NotionFakes.para("[Test] Original")))
        val first = engine(remote, store).run(selected()).first
        store.beforeSave = { id -> store.pages[id] = store.pages.getValue(id).copy(title = "[Test] Typed meanwhile") }
        val (deferred, report) = engine(remote, store).run(first)
        assertEquals(1, report.pending)
        assertEquals("[Test] Typed meanwhile", store.pages.getValue(homeLumo).title)
        assertTrue(engine(remote, store).run(deferred).second.finished)
        assertEquals("[Test] Typed meanwhile", NotionSyncEngine.title(remote.pages.getValue(home)))
    }

    @Test fun reparentRepairWaitsForTheOpenPageToClose() {
        val remote = Remote(); val store = Store(); val nested = NotionFakes.id()
        remote.addPage(home, "[Test] Root", null, listOf(child(nested, "[Test] Child")))
        remote.addPage(nested, "[Test] Child", home)
        store.put(homeLumo, "[Test] Root", "")
        val id = NotionIds.lumoPage(nested)
        store.put(id, "[Test] Child", "[Test] Keep writing\n")
        val before = store.pages.toMap()
        val (deferred, report) = engine(remote, store, setOf(id)).run(selected())
        assertFalse(report.finished)
        assertEquals(before, store.pages)
        assertTrue(engine(remote, store).run(deferred).second.finished)
        assertEquals(homeLumo, store.pages.getValue(id).parent)
        assertTrue(store.pages.getValue(id).body.contains("[Test] Keep writing"))
    }

    @Test fun aPageMovedOutsideTheSelectedTreeCannotAuthorizeLaterPhoneWrites() {
        val remote = Remote(); val store = Store(); val nested = NotionFakes.id()
        remote.addPage(home, "[Test] Root", null, listOf(child(nested, "[Test] Child")))
        remote.addPage(nested, "[Test] Child", home, listOf(NotionFakes.para("[Test] Remote writing")))
        val first = engine(remote, store).run(selected()).first
        remote.pages[nested] = remote.pageJson(nested, "[Test] Child", null, false)
        remote.searchIds = setOf(nested)
        val outside = engine(remote, store).run(first).first
        assertNull(outside.pages.single { it.notionId == nested }.parentNotion)
        val id = NotionIds.lumoPage(nested)
        store.pages[id] = store.pages.getValue(id).copy(body = "[Test] Keep this phone edit local\n")
        store.put("p-new-local", "[Test] New local child", "[Test] Local writing\n", parent = id, source = null)
        remote.searchIds = emptySet(); remote.reads.clear()
        val report = engine(remote, store).run(outside).second
        assertEquals(0, report.written)
        assertTrue(remote.reads.isEmpty())
        assertEquals("[Test] Keep this phone edit local\n", store.pages.getValue(id).body)
        assertEquals(listOf("[Test] Remote writing"), remote.mds(nested))
        assertEquals(2, remote.pages.size)
    }

    @Test fun savedStateHoldsNoNoteText() {
        val remote = Remote()
        remote.addPage(home, "[Test] Home", null, listOf(NotionFakes.para("[Test] secret-ish words")))
        val store = Store()
        val state = engine(remote, store).run(selected()).first
        val saved = kotlinx.serialization.json.Json.encodeToString(NotionSyncState.serializer(), state)
        assertFalse(saved, saved.contains("secret-ish") || saved.contains("[Test]"))
    }

    @Test fun onlyTopmostSelectedPagesBecomeSpaces() {
        val parents = mapOf("root" to null, "child" to "root", "leaf" to "child", "other" to null)
        assertEquals(setOf("root", "other"), NotionSyncEngine.rootSelection(setOf("root", "child", "leaf", "other"), parents))
        assertEquals(setOf("leaf"), NotionSyncEngine.rootSelection(setOf("leaf"), parents))
    }
}
