package com.sudhansh6.lumo

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class FocusControlsTest {
    private val kiln = Focus("kiln", "[Test] Pottery workshop", 1)
    private val glaze = Focus("glaze", "[Test] Pottery supplies", 2)
    private val loom = Focus("loom", "[Test] Weaving class", 3)

    @Test fun detailNameEditKeepsTheSameIdentityAndPin() {
        val edit = FocusDetailEdit(FocusField.NAME, kiln.title, " [Test] Clay workshop ")
        val changed = FocusRules.rename(listOf(kiln, glaze), kiln.id, edit.changedValue()!!)!!
        assertEquals(listOf(kiln.copy(title = "[Test] Clay workshop"), glaze), changed)
        assertNull(edit.copy(value = " ").changedValue())
        assertNull(edit.copy(value = kiln.title).changedValue())
    }

    @Test fun openingAndEditingIncludesKeepsTheSameFocusAndChangesRetrievalTerms() {
        val detailId = kiln.id
        val first = listOf(kiln, glaze).first { it.id == detailId }
        val terms = FocusSources.terms(first.title)
        val profile = FocusProfiles.local(first.title, terms)
        val edit = FocusDetailEdit(FocusField.INCLUDES, profile.editText(), "Clay tools, Kiln shelves")
        val updated = edit.applyTo(profile)!!
        val reloaded = FocusModel(first, profile = updated)
        assertTrue(updated.edited)
        assertEquals(detailId, reloaded.focus.id)
        assertTrue("kiln shelves" in updated.terms(terms).aliases)
        assertNull(edit.copy(value = edit.original).applyTo(profile))
        assertTrue(edit.copy(value = " ").applyTo(profile)!!.editText().isEmpty())
    }

    @Test fun freeFormDescriptionIsPreservedAndUsedForLocalRetrieval() {
        val profile = FocusProfiles.local(kiln.title, FocusSources.terms(kiln.title))
        val prose = "Collect the glaze recipes, firing schedules, and photos of samples.\nInclude anything from the open studio sessions."
        val edited = FocusDetailEdit(FocusField.INCLUDES, profile.editText(), prose).applyTo(profile)!!
        assertEquals(prose, edited.editText())
        assertTrue(prose in edited.retrievalQuery(kiln.title))
        assertEquals(listOf("glaze recipes", "firing schedules", "photos of samples", "open studio sessions"),
            edited.sharedAliases(FocusSources.terms(kiln.title)))
        assertFalse(edited.requestsPhotos()) // Photos of samples does not request every photo on the same date.
        assertEquals(prose, FocusProfiles.current("[Test] Clay workshop", profile,
            FocusFeedback(profileTitle = kiln.title, profile = edited)).editText())
    }

    @Test fun renameRebasesGeneratedMetadataButPreservesExplicitIncludes() {
        val prior = FocusProfiles.local(kiln.title, FocusSources.terms(kiln.title))
        val manual = FocusDetailEdit(FocusField.INCLUDES, prior.editText(), "Kiln shelves").applyTo(prior)!!
        val newTitle = "[Test] Clay workshop 2026-11-30"
        val local = FocusProfiles.local(newTitle, FocusSources.terms(newTitle))
        val regenerated = FocusProfiles.current(newTitle, local, FocusFeedback(profileTitle = kiln.title, profile = manual))
        assertEquals(listOf("Kiln shelves"), regenerated.entities)
        assertEquals("2026-11-30", regenerated.start)
        assertTrue(regenerated.edited)
        assertEquals(local, FocusProfiles.current(newTitle, local, FocusFeedback(profileTitle = kiln.title, profile = prior)))
    }

    @Test fun oneSheetLeadsWithTheScopeControlAndPinKeepsIdentity() {
        val settings = listOf(FocusOption.NAME, FocusOption.INCLUDES)
        assertEquals(listOf(FocusOption.ENTER) + settings + listOf(FocusOption.UNPIN, FocusOption.DELETE), FocusOption.rows(kiln, active = false))
        assertEquals(listOf(FocusOption.EXIT) + settings + listOf(FocusOption.UNPIN, FocusOption.DELETE), FocusOption.rows(kiln, active = true))
        val unpinned = FocusRules.togglePin(listOf(kiln), kiln.id)!!.single()
        assertFalse(unpinned.pinned)
        assertEquals(listOf(FocusOption.ENTER) + settings + listOf(FocusOption.PIN, FocusOption.DELETE), FocusOption.rows(unpinned, active = false))
        assertEquals(kiln, FocusRules.togglePin(listOf(unpinned), kiln.id)!!.single())
    }

    @Test fun detailMergeKeepsTheOpenIdAndBothProfiles() {
        val first = FocusProfiles.local(kiln.title, FocusSources.terms(kiln.title)).copy(entities = listOf("Clay apron"))
        val second = FocusProfiles.local(glaze.title, FocusSources.terms(glaze.title)).copy(entities = listOf("Glaze brush"))
        val merged = FocusProfiles.merge(FocusFeedback(), FocusFeedback(), FocusModel(kiln, profile = first), FocusModel(glaze, profile = second))
        assertEquals(kiln.title, merged.profileTitle)
        assertEquals(listOf("Clay apron", "Glaze brush"), merged.profile?.entities)
    }

    @Test fun sheetDeleteIsImmediateAndUndoRestoresTheExactPin() {
        val store = LocalStore(listOf(glaze, kiln, loom))
        assertTrue(FocusOption.DELETE in FocusOption.rows(kiln, active = true))
        val removal = store.delete(kiln)!!
        assertEquals(kiln.id, removal.focus.id)
        assertEquals(listOf(glaze, loom), store.focuses)
        assertFalse(store.undo("wrong-token"))
        assertTrue(store.undo(removal.token))
        assertEquals(listOf(glaze, kiln, loom), store.focuses)
    }

    @Test fun typedTripProposalsKeepTwoOverlappingScopesSeparateAndInertUntilConfirmed() = runBlocking {
        val first = FocusTripScope.validate("Pine Valley", "2030-06-02", "2030-06-06")!!
        val second = FocusTripScope.validate("Cedar Valley", "2030-06-04", "2030-06-08")!!
        assertNull(FocusTripScope.validate("Cedar Valley", "2030-06-08", "2030-06-04"))
        assertNull(FocusTripScope.validate("https://not-a-place.test/", "2030-06-04", "2030-06-08"))
        val store = object : AskFocus.Store by LocalStore(emptyList()) {
            var focuses = emptyList<Focus>()
            override fun addTrip(title: String, trip: FocusTripScope): Boolean {
                val next = FocusRules.add(focuses, title, 0, tripScope = trip) ?: return false
                focuses = next
                return true
            }
        }
        fun request(raw: String) = kotlinx.serialization.json.Json.parseToJsonElement(raw) as kotlinx.serialization.json.JsonObject
        val payload = request("""{"id":"focus","args":{"verb":"add_trip","first":"Pine weekend","destination":"Pine Valley","start":"2030-06-02","end":"2030-06-06"}}""")
        val unsafe = request("""{"id":"focus","args":{"verb":"add_trip","first":"Pine weekend","destination":"Pine Valley","start":"2030-06-02","end":"2030-06-06","grant":"calendar"}}""")
        assertNull(IntentAgent.reply(unsafe, UiConfig()).request)
        val typed = IntentAgent.action(requireNotNull(IntentAgent.reply(payload, UiConfig()).request)) as AskLocalActionRegistry.FocusEdit
        val proposed = AskFocus.plan(typed.command, store.focuses)
        val reviewed = AskFocus.apply(proposed, store) as AskFocus.Step.ConfirmTrip
        assertEquals("Pine weekend", reviewed.title)
        assertEquals(first, reviewed.scope)
        assertTrue(store.focuses.isEmpty())
        AskFocus.confirmTrip(reviewed, store)
        val later = AskFocus.plan(AskFocus.Command(AskFocus.Verb.ADD_TRIP, "Cedar weekend", trip = second), store.focuses) as AskFocus.Step.ConfirmTrip
        AskFocus.confirmTrip(later, store)
        assertEquals(listOf(first, second), store.focuses.map { it.tripScope })
        val pine = store.focuses.first()
        val titleTerms = FocusSources.terms(pine.title)
        val profile = FocusProfiles.local(pine, titleTerms)
        assertEquals(FocusProfileKind.TRIP, profile.kind)
        assertEquals(first.dates(), profile.dates())
        val related = FocusItem("correct", FocusKind.STAY, pine.title, day = java.time.LocalDate.parse("2030-06-05"))
        val laterBooking = related.copy(id = "wrong-date", day = java.time.LocalDate.parse("2030-06-07"))
        val unknown = related.copy(id = "unknown-date", day = null)
        val model = FocusSources.project(pine, titleTerms, FocusFeedback(profile = profile), first.dates(),
            listOf(related, laterBooking, unknown), java.time.ZoneOffset.UTC)
        assertEquals(listOf("correct"), model.items.map { it.id })
        assertEquals(listOf("unknown-date"), model.maybe.map { it.id })
    }

    @Test fun askAddsAFocusLocally() = runBlocking {
        val store = LocalStore(emptyList())
        val step = command(AskFocus.Command(AskFocus.Verb.ADD, loom.title), store)
        assertTrue(step is AskFocus.Step.Message)
        assertEquals(listOf(loom.title), store.focuses.map { it.title })
        assertTrue(store.focuses.single().pinned)
    }

    @Test fun askRenamesAnUnambiguousFuzzyTitle() = runBlocking {
        val store = LocalStore(listOf(kiln, glaze))
        command(AskFocus.Command(AskFocus.Verb.RENAME, "potery workshop", "[Test] Clay workshop"), store)
        assertEquals(kiln.copy(title = "[Test] Clay workshop"), store.focuses.first())
        assertEquals(glaze, store.focuses.last())
    }

    @Test fun askDeleteAndRemoveBothRequireConfirmationAndOfferUndo() = runBlocking {
        for (verb in listOf("delete", "remove")) {
            val store = LocalStore(listOf(kiln, glaze))
            val confirmation = command(AskFocus.Command(AskFocus.Verb.DELETE, "pottery workshop"), store) as AskFocus.Step.ConfirmDelete
            assertEquals(listOf(kiln, glaze), store.focuses)
            val undone = AskFocus.confirm(confirmation, store) as AskFocus.Step.Undo
            assertEquals(listOf(glaze), store.focuses)
            assertTrue((AskFocus.undo(undone, store) as AskFocus.Step.Message).text.startsWith("Restored"))
            assertEquals(listOf(kiln, glaze), store.focuses)
        }
    }

    @Test fun askAmbiguityDoesNotDeleteAndDoesNotRetargetAStaleConfirmation() = runBlocking {
        val store = LocalStore(listOf(kiln, glaze))
        val choice = command(AskFocus.Command(AskFocus.Verb.DELETE, "pottery"), store) as AskFocus.Step.Choose
        assertEquals(listOf(kiln, glaze), choice.candidates)
        assertEquals(listOf(kiln, glaze), store.focuses)
        val confirmation = AskFocus.choose(choice, store.focuses, kiln.id) as AskFocus.Step.ConfirmDelete
        assertEquals(kiln, confirmation.focus)
        store.rename(kiln, "[Test] Different workshop")
        assertTrue(AskFocus.confirm(confirmation, store) is AskFocus.Step.Message)
        assertEquals(2, store.focuses.size)
    }

    @Test fun askMergeKeepsTheFirstFocusAndResolvesTheSecondWithoutGuessing() = runBlocking {
        val store = LocalStore(listOf(loom, glaze, kiln))
        val choice = command(AskFocus.Command(AskFocus.Verb.MERGE, "weaving class", "pottery"), store) as AskFocus.Step.Choose
        assertEquals(loom, choice.first)
        assertEquals(listOf(glaze, kiln), choice.candidates)
        AskFocus.apply(AskFocus.choose(choice, store.focuses, glaze.id), store)
        assertEquals(loom to glaze, store.merged)
        assertEquals(listOf(loom, kiln), store.focuses)
    }



    @Test fun fuzzyMatchingDoesNotChangeAnExplicitDate() = runBlocking {
        val dated = kiln.copy(title = "[Test] Pottery workshop 2026-11-29")
        val store = LocalStore(listOf(dated))
        assertTrue(command(AskFocus.Command(AskFocus.Verb.DELETE, "potery workshop 2026-11-28"), store) is AskFocus.Step.Message)
        assertEquals(dated, (command(AskFocus.Command(AskFocus.Verb.DELETE, "potery workshop 2026-11-29"), store) as AskFocus.Step.ConfirmDelete).focus)
        assertEquals(listOf(dated), store.focuses)
    }

    private suspend fun command(intent: AskFocus.Command, store: LocalStore) =
        AskFocus.apply(AskFocus.plan(intent, store.focuses), store)

    private class LocalStore(var focuses: List<Focus>) : AskFocus.Store {
        private var pending: FocusRemoval? = null
        var merged: Pair<Focus, Focus>? = null
            private set
        override fun add(title: String) = change(FocusRules.add(focuses, title, 4, "added"))
        override fun rename(focus: Focus, title: String) = focus in focuses && change(FocusRules.rename(focuses, focus.id, title))
        override suspend fun merge(keep: Focus, other: Focus): Boolean {
            if (keep !in focuses || other !in focuses || keep == other) return false
            merged = keep to other
            return change(FocusRules.delete(focuses, other.id))
        }
        override fun delete(focus: Focus): FocusRemoval? {
            val position = focuses.indexOf(focus)
            if (position < 0 || !change(FocusRules.delete(focuses, focus.id))) return null
            return FocusRemoval(focus, position, "undo:${focus.id}", 500).also { pending = it }
        }
        override fun undo(token: String): Boolean {
            val removal = pending ?: return false
            return change(FocusRules.restore(focuses, removal, token, 499)).also { if (it) pending = null }
        }
        private fun change(next: List<Focus>?): Boolean {
            focuses = next ?: return false
            return true
        }
    }
}
