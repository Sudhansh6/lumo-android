package com.sudhansh6.lumo

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Lumo recipes on "[Test]" recorded fixtures only: an invented site, invented responses, never real user data. */
class RecipeTest {
    private val site = "https://m.ridetest.example"
    private val purpose = Recipes.RIDE_QUOTES
    private val trip = mapOf("pickup_lat" to "10.0", "pickup_lng" to "20.0", "drop_lat" to "10.05", "drop_lng" to "20.05", "drop_name" to "[Test] Riverside Hall")

    /** A recorded [Test] fare response, shaped like a ride site's own JSON. */
    private val recordedResponse = """{"data":{"products":[
        {"displayName":"Go","fare":{"text":"₹312","value":312,"currency":"INR"},"eta":{"minutes":4}},
        {"displayName":"Auto","fare":{"text":"₹140–155","value":140,"currency":"INR"},"eta":{"minutes":3}}]}}"""

    private val extract = """var d = JSON.parse(responses.fares.body).data.products;
        return {quotes: d.map(function (p) { return {product: p.displayName, price: p.fare.text, amount: p.fare.value, currency: p.fare.currency, etaMin: p.eta.minutes}; })};"""

    private fun recipe(
        steps: List<RecipeStep> = listOf(RecipeStep.Fetch("POST", "/go/graphql", mapOf("content-type" to "application/json", "x-csrf-token" to "x"),
            """{"operationName":"Products","query":"query Products(${'$'}p: LatLng!) { products(pickup: ${'$'}p) { displayName } }","variables":{"p":{"lat":{{pickup_lat}},"lng":{{pickup_lng}}},"d":{"lat":{{drop_lat}},"lng":{{drop_lng}},"name":"{{drop_name}}"}}}""", "fares")),
        extract: String = this.extract, site: String = this.site,
    ) = Recipe(site, purpose.id, purpose.inputs, steps, extract, purpose.output, version = 1, status = RecipeStatus.READY)

    private val recordedOutput: JsonElement = Json.parseToJsonElement(
        """{"quotes":[{"product":"Go","price":"₹312","amount":312,"currency":"INR","etaMin":4},{"product":"Auto","price":"₹140–155","amount":140,"currency":"INR","etaMin":3}]}"""
    )

    // ---- Codec and templates ------------------------------------------------------------------

    @Test fun recipesRoundTripAndModelAnswersParse() {
        val r = recipe().copy(lastVerified = 5, lastRun = 6, lastMs = 2_800, lastError = "x", retryAfter = 7)
        assertEquals(r, Recipes.decode(Recipes.encode(r)))
        val fenced = "```json\n{\"steps\":[{\"type\":\"load\",\"url\":\"/go\"},{\"type\":\"wait\",\"selector\":\"div.row\"}],\"extract\":\"return {quotes:[]};\"}\n```"
        val parsed = Recipes.fromModel(fenced, site, purpose, version = 3)!!
        assertEquals(listOf(RecipeStep.Load("/go"), RecipeStep.Wait("div.row")), parsed.steps)
        assertEquals(3, parsed.version)
        assertEquals("ride.quotes@m.ridetest.example", parsed.id)
        assertNull(Recipes.fromModel("{\"steps\":[{\"type\":\"click\",\"selector\":\"#book\"}],\"extract\":\"\"}", site, purpose, 1))
        assertNull(Recipes.fromModel("not json", site, purpose, 1))
    }

    @Test fun templatesEscapeForTheirPlace() {
        assertEquals("/p?to=%5BTest%5D+Riverside+Hall", Recipes.fill("/p?to={{drop_name}}", trip, url = true))
        assertEquals("""{"to":"a \"b\""}""", Recipes.fill("""{"to":"{{drop_name}}"}""", mapOf("drop_name" to "a \"b\""), url = false))
        assertTrue(runCatching { Recipes.fill("{{secret}}", trip, url = true) }.isFailure)
    }

    // ---- Origin restriction and the no-booking guard ------------------------------------------

    @Test fun aRecordedRecipePassesTheGuard() {
        assertEquals(emptyList<String>(), RecipeGuard.problems(recipe()))
        assertEquals(emptyList<String>(), RecipeGuard.problems(recipe(listOf(RecipeStep.Load("/go/product-selection?drop={{drop_lat}}"), RecipeStep.Wait("div.product-row")),
            "return {quotes: [].map.call(document.querySelectorAll('div.product-row'), function (r) { return {product: r.querySelector('.name').textContent, price: r.querySelector('.fare').textContent, amount: 1}; })};")))
    }

    @Test fun recipesStayOnTheirOrigin() {
        fun refused(r: Recipe) = RecipeGuard.problems(r).isNotEmpty()
        assertTrue(refused(recipe(listOf(RecipeStep.Fetch("GET", "https://evil.example/steal", saveAs = "x")))))
        assertTrue(refused(recipe(listOf(RecipeStep.Fetch("GET", "//evil.example/x", saveAs = "x")))))
        assertTrue(refused(recipe(listOf(RecipeStep.Load("https://other.ridetest.example/")))))
        assertTrue(refused(recipe(site = "http://m.ridetest.example")))
        assertTrue(refused(recipe(site = "https://m.ridetest.example/path")))
        assertTrue(refused(recipe(site = "https://chatgpt.com")))
        assertNull(Recipes.resolve(site, "javascript:alert(1)"))
        assertEquals("$site/go?x=1", Recipes.resolve(site, "/go?x=1"))
        // At run time, inside the WebView.
        assertTrue(RecipeGuard.allowsRequest(site, "GET", "https://cdn.other.example/app.js"))
        assertFalse(RecipeGuard.allowsRequest(site, "POST", "https://collector.other.example/upload"))
        assertTrue(RecipeGuard.allowsRequest(site, "POST", "$site/go/graphql"))
    }

    @Test fun noRecipeEverBooksPaysOrActs() {
        fun refused(r: Recipe) = RecipeGuard.problems(r).isNotEmpty()
        val graphql = "/go/graphql"
        assertTrue(refused(recipe(listOf(RecipeStep.Fetch("POST", graphql, body = """{"query":"mutation RequestRide { requestRide { id } }"}""", saveAs = "x")))))
        assertTrue(refused(recipe(listOf(RecipeStep.Fetch("POST", "/api/requestTrip", saveAs = "x")))))
        assertTrue(refused(recipe(listOf(RecipeStep.Fetch("POST", "/checkout", saveAs = "x")))))
        assertTrue(refused(recipe(listOf(RecipeStep.Fetch("POST", "/api/payment/methods", saveAs = "x")))))
        assertTrue(refused(recipe(listOf(RecipeStep.Fetch("POST", "/book", saveAs = "x")))))
        assertTrue(refused(recipe(listOf(RecipeStep.Fetch("DELETE", "/api/trip", saveAs = "x")))))
        assertTrue(refused(recipe(listOf(RecipeStep.Fetch("GET", "/x", mapOf("Cookie" to "a=b"), saveAs = "x")))))
        assertTrue(refused(recipe(listOf(RecipeStep.Fetch("GET", "/x", mapOf("Authorization" to "Bearer t"), saveAs = "x")))))
        assertTrue(refused(recipe(listOf(RecipeStep.Fetch("GET", "/x", saveAs = "x"), RecipeStep.Load("/y")))))
        listOf("document.querySelector('#request').click();", "fetch('/x');", "location.href = '/pay';", "document.cookie", "window.open('/x')",
            "localStorage.setItem('a','b')", "new XMLHttpRequest()", "form.submit()", "eval('1')", "window.__lumoRecipe = 1").forEach { script ->
            assertTrue(script, refused(recipe(extract = "$script return {quotes: []};")))
        }
        assertFalse(RecipeGuard.allowsRequest(site, "POST", "$site/api/requestRide"))
        assertFalse(RecipeGuard.allowsRequest(site, "GET", "$site/checkout"))
    }

    // ---- Schema validation --------------------------------------------------------------------

    @Test fun outputMustMatchTheSchema() {
        val quotes = RecipeSchemas.rideQuotes(recordedOutput).getOrThrow().quotes
        assertEquals(listOf("Auto" to 3, "Go" to 4), quotes.map { it.product to it.etaMin })
        assertNull(RecipeSchemas.problem(purpose.id, recordedOutput))
        fun bad(text: String) = RecipeSchemas.problem(purpose.id, Json.parseToJsonElement(text))
        assertNotNull(bad("""{"quotes":[]}"""))
        assertNotNull(bad("""{"fares":[]}"""))
        assertNotNull(bad("""{"quotes":[{"product":"Go","amount":312}]}"""))
        assertNotNull(bad("""{"quotes":[{"product":"Go","price":"Free","amount":312}]}"""))
        assertNotNull(bad("""{"quotes":[{"product":"Go","price":"₹312","amount":"312"}]}"""))
        assertNotNull(bad("""{"quotes":[{"product":"Go","price":"₹312","amount":312,"etaMin":999}]}"""))
        assertNotNull(RecipeSchemas.problem(purpose.id, null))
    }

    // ---- What the model may see ---------------------------------------------------------------

    @Test fun theSkeletonKeepsStructureAndDropsEveryUserValue() {
        val capture = """{"calls":[
            {"method":"POST","url":"$site/go/graphql?client=web&session=AbCdEf0123456789XYZ","status":200,
             "request":"{\"operationName\":\"Products\",\"query\":\"query Products(${'$'}p: LatLng!) { products(pickup: ${'$'}p, note: \\\"[Test] Asha\\\") { displayName } }\",\"variables\":{\"p\":{\"lat\":10.0001,\"lng\":20.0002},\"label\":\"[Test] 12 River Rd\"}}",
             "response":"{\"data\":{\"rider\":{\"name\":\"[Test] Asha\",\"email\":\"asha@test.example\",\"home\":\"[Test] 12 River Rd\"},\"products\":[{\"displayName\":\"Go\",\"fare\":{\"text\":\"₹312\",\"value\":312},\"eta\":\"4 min\"}]}}"},
            {"method":"GET","url":"$site/api/riders/9876543/places/abcdef12-3456-7890-abcd-ef1234567890","status":200,"response":"{\"saved\":[\"[Test] Office\"]}"},
            {"method":"GET","url":"https://other.example/track","status":200,"response":"{}"}],
          "dom":[{"chain":["div.product-list > div.row > span.fare"],"token":"₹312","row":[{"path":"div.row span.name","text":"Go"},{"path":"div.row span.who","text":"[Test] Asha"}]}]}"""
        val skeleton = RecipeSkeleton.build(site, capture)
        listOf("Asha", "River", "asha@", "Office", "10.0001", "20.0002", "9876543", "abcdef12", "AbCdEf0123456789XYZ", "other.example").forEach {
            assertFalse("$it leaked into $skeleton", skeleton.contains(it))
        }
        listOf("/go/graphql?client=<v>&session=<v>", "\"operationName\":\"Products\"", "query Products", "displayName", "\"₹312\"", "\"4 min\"",
            "/api/riders/:id/places/:id", "div.product-list > div.row > span.fare", "\"<s:2>\"").forEach {
            assertTrue("$it missing from $skeleton", skeleton.contains(it))
        }
        assertTrue(RecipeSkeleton.structureOnly(skeleton))
        assertEquals(emptyList<PrivacySpan>(), PrivacyPatterns.find(skeleton))
        // Anything that is not structure is refused before it could be sent.
        assertFalse(RecipeSkeleton.structureOnly("""{"calls":[{"method":"GET","path":"/x","response":{"name":"[Test] Asha"}}],"dom":[]}"""))
        assertFalse(RecipeSkeleton.structureOnly("""{"calls":[{"method":"GET","path":"/x","request":{"query":"mutation Book { book }"}}],"dom":[]}"""))
        assertFalse(RecipeSkeleton.structureOnly("not json"))
    }

    // ---- Stale → repair, no model call once it works ------------------------------------------

    private class Memory : RecipeBook {
        val recipes = linkedMapOf<String, Recipe>()
        val history = mutableListOf<RecipeStatus>()
        override fun all() = recipes.values.toList()
        override fun save(recipe: Recipe) { recipes[recipe.id] = recipe; history += recipe.status }
        override fun delete(id: String) { recipes.remove(id) }
    }

    private fun answer(r: Recipe) = """{"steps":${kotlinx.serialization.json.JsonArray(r.steps.map(Recipes::step))},"extract":${kotlinx.serialization.json.JsonPrimitive(r.extract)}}"""

    @Test fun aNewRecipeIsWrittenOnceThenRunsWithNoModelCall() = runBlocking {
        val book = Memory()
        var modelCalls = 0
        var runs = 0
        val engine = RecipeEngine(book, { _, inputs -> runs++; assertEquals(trip, inputs); RecipeRun.Ok(recordedOutput, 2_800) },
            { _, _, previous, _, _ -> modelCalls++; assertNull(previous); RecipeDraft(answer(recipe())) }, now = { 1_000L })
        val first = engine.run(site, purpose, trip) as RecipeOutcome.Ok
        assertEquals(RecipeStatus.READY, first.recipe.status)
        assertEquals(1_000L, first.recipe.lastVerified)
        assertEquals(listOf(RecipeStatus.FIXING, RecipeStatus.READY), book.history)
        repeat(3) { assertTrue(engine.run(site, purpose, trip) is RecipeOutcome.Ok) }
        assertEquals(1, modelCalls)
        assertEquals(4, runs)
        assertEquals(2_800L, book.all().single().lastMs)
    }

    @Test fun aBrokenRecipeGoesStaleAndIsRepairedInTheBackground() = runBlocking {
        val book = Memory().apply { save(recipe()) }
        book.history.clear()
        var errorSeen: String? = null
        val fixed = recipe(extract = extract.replace("p.fare.text", "p.fare.text.trim()"))
        val engine = RecipeEngine(book, { r, _ ->
            if (r.extract == extract) RecipeRun.Ok(Json.parseToJsonElement("""{"quotes":[{"product":"Go"}]}"""), 900) else RecipeRun.Ok(recordedOutput, 1_200)
        }, { _, _, previous, error, _ -> assertEquals(1, previous?.version); errorSeen = error; RecipeDraft(answer(fixed)) }, now = { 5L })
        val outcome = engine.run(site, purpose, trip) as RecipeOutcome.Ok
        assertEquals(listOf(RecipeStatus.STALE, RecipeStatus.FIXING, RecipeStatus.READY), book.history)
        assertTrue(errorSeen!!, errorSeen!!.startsWith("Output didn't match"))
        assertEquals(2, outcome.recipe.version)
        assertEquals(fixed.extract, book.all().single().extract)
        // HTTP errors break it the same way.
        val http = RecipeEngine(book, { _, _ -> RecipeRun.Failed(RecipeRun.Kind.BROKEN, "HTTP 500 from /go/graphql") }, { _, _, _, _, _ -> RecipeDraft(null, "no model") }, now = { 9L })
        val out = http.run(site, purpose, trip) as RecipeOutcome.Unavailable
        assertEquals("no model", out.reason)
        assertEquals(RecipeStatus.FAILED, book.all().single().status)
        assertEquals("no model", book.all().single().lastError)
    }

    @Test fun aRewriteThatBreaksTheRulesIsNeverSavedAndWaitsBeforeTryingAgain() = runBlocking {
        val book = Memory()
        var modelCalls = 0
        var clock = 0L
        val booking = recipe(listOf(RecipeStep.Fetch("POST", "/go/graphql", body = """{"query":"mutation { requestRide }"}""", saveAs = "fares")))
        val engine = RecipeEngine(book, { _, _ -> error("a refused recipe must never run") }, { _, _, _, _, _ -> modelCalls++; RecipeDraft(answer(booking)) }, now = { clock })
        val out = engine.run(site, purpose, trip) as RecipeOutcome.Unavailable
        assertEquals(RecipeEngine.ATTEMPTS, modelCalls)
        assertTrue(out.reason, out.reason.contains("Refused by Lumo's rules"))
        val saved = book.all().single()
        assertEquals(RecipeStatus.FAILED, saved.status)
        assertTrue(saved.steps.isEmpty())
        clock = RecipeEngine.RETRY_MS - 1
        assertTrue(engine.run(site, purpose, trip) is RecipeOutcome.Unavailable)
        assertEquals("no new model call inside the wait", RecipeEngine.ATTEMPTS, modelCalls)
    }

    @Test fun signedOutAndBusyDoNotBreakTheRecipe() = runBlocking {
        val book = Memory().apply { save(recipe()) }
        val signedOut = RecipeEngine(book, { _, _ -> RecipeRun.Failed(RecipeRun.Kind.SIGNED_OUT, "ridetest asked to sign in again.") }, { _, _, _, _, _ -> error("no model call") })
        assertEquals(RecipeOutcome.SignedOut, signedOut.run(site, purpose, trip))
        assertEquals(RecipeStatus.READY, book.all().single().status)
        val busy = RecipeEngine(book, { _, _ -> RecipeRun.Failed(RecipeRun.Kind.BUSY, "busy") }, { _, _, _, _, _ -> error("no model call") })
        assertTrue(busy.run(site, purpose, trip) is RecipeOutcome.Unavailable)
        assertEquals(RecipeStatus.READY, book.all().single().status)
    }

    // ---- What the ride card and Sources show --------------------------------------------------

    @Test fun rideRowsAndSourcesSayWhatTheRecipeIsDoing() {
        assertEquals(RideFare.Fixing, RideQuotes.waiting(null))
        assertEquals(RideFare.Fixing, RideQuotes.waiting(recipe().copy(status = RecipeStatus.STALE)))
        assertEquals(RideFare.Pending, RideQuotes.waiting(recipe()))
        assertEquals(RideFare.Unavailable, RideQuotes.waiting(recipe().copy(status = RecipeStatus.FAILED)))
        val live = RideQuotes.fareOf(RecipeOutcome.Ok(recordedOutput, 2_800, recipe()), 7L) as RideFare.Live
        assertEquals(listOf("₹140–155", "₹312"), live.quotes.map { it.price })
        assertEquals(RideFare.Unavailable, RideQuotes.fareOf(RecipeOutcome.Ok(recordedOutput, 1L, recipe(steps = listOf(RecipeStep.Load("/prices")))), 7L))
        assertEquals(RideFare.Fixing, RideQuotes.fareOf(RecipeOutcome.Unavailable("x", fixing = true), 7L))
        assertEquals(RideFare.SignedOut, RideQuotes.fareOf(RecipeOutcome.SignedOut, 7L))
        assertEquals("[Test] Riverside Hall", RideQuotes.inputs(LatLng(10.0, 20.0), RidePlace("[Test] Riverside Hall", LatLng(10.05, 20.05)))["drop_name"])

        assertEquals("ridetest", RecipeLabels.site(recipe(), "ridetest"))
        assertEquals("m.ridetest.example", RecipeLabels.site(recipe(), ""))
        assertEquals("Ready (v1) · last run 2 min ago in 2.8 s", RecipeLabels.status(recipe().copy(lastRun = 0L, lastMs = 2_800).copy(lastRun = 1L), 120_001L))
        assertEquals("Stale: HTTP 500 from /go/graphql", RecipeLabels.status(recipe().copy(status = RecipeStatus.STALE, lastError = "HTTP 500 from /go/graphql"), 0))
        assertEquals("Writing the recipe…", RecipeLabels.status(recipe().copy(status = RecipeStatus.FIXING, version = 0), 0))
        assertTrue(RecipeLabels.status(recipe().copy(status = RecipeStatus.FAILED, lastError = "Allow it"), 0).startsWith("Not working: Allow it"))
    }
}
