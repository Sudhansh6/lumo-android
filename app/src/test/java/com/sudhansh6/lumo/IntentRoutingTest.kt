package com.sudhansh6.lumo

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URI
import java.net.URLDecoder
import java.time.LocalDate

/** Recorded synthetic decisions only. No provider, web-session, device, or paid API calls. */
class IntentRoutingTest {
    private val text = "[Test] flights from SFO to JFK on 12 Dec 2026"
    private val candidates = listOf(
        Entity(EntityType.AIRPORT, "SFO", "SFO", 20, 23),
        Entity(EntityType.AIRPORT, "JFK", "JFK", 27, 30),
        Entity(EntityType.DATE, "2026-12-12", "12 Dec 2026", 34, 45),
    )

    // Round 3 wire shape: questions is an object, every question is choice, and params
    // choose eN IDs, not generated values. Instruction/description prose is not pinned.
    private val recordedRequest = json("""{
      "model":"typesafe/jev-1.14",
      "provider":{"zdr":true,"data_collection":"deny"},
      "state":"[Test] flights from [e0:airport:SFO] to [e1:airport:JFK] on [e2:date:2026-12-12]",
      "questions":{
        "tool":{"type":"choice","instructions":"[Test] Choose a tool or agent.","criteria":{
          "flights":"Read flights","ride":"Preview ride","directions":"Preview directions",
          "open_app":"Preview opening an app","call":"Preview call","brightness":"Preview brightness",
          "volume":"Preview volume","phone_status":"Read phone status","agent":"Reason or abstain"}},
        "flights_from":{"type":"choice","instructions":"[Test] Choose origin.","criteria":{"e0":"Airport","e1":"Airport","agent":"Missing or ambiguous"}},
        "flights_to":{"type":"choice","instructions":"[Test] Choose destination.","criteria":{"e0":"Airport","e1":"Airport","agent":"Missing or ambiguous"}},
        "flights_date":{"type":"choice","instructions":"[Test] Choose departure date.","criteria":{"e2":"Date","agent":"Missing or ambiguous"}},
        "ride_to":{"type":"choice","instructions":"[Test] Choose place.","criteria":{"agent":"Missing or ambiguous"}},
        "directions_to":{"type":"choice","instructions":"[Test] Choose place.","criteria":{"agent":"Missing or ambiguous"}},
        "open_app_app":{"type":"choice","instructions":"[Test] Choose app.","criteria":{"agent":"Missing or ambiguous"}},
        "call_person":{"type":"choice","instructions":"[Test] Choose person.","criteria":{"agent":"Missing or ambiguous"}},
        "brightness_percent":{"type":"choice","instructions":"[Test] Choose count.","criteria":{"agent":"Missing or ambiguous"}},
        "volume_percent":{"type":"choice","instructions":"[Test] Choose count.","criteria":{"agent":"Missing or ambiguous"}}
      }
    }""")

    // Privacy.decide returns the complete OpenRouter response, not the inner answers.
    private val recordedAnswer = json("""{
      "answers":{
        "tool":{"choice":"flights","probabilities":{"flights":0.96,"agent":0.04},"confidence":0.96},
        "flights_from":{"choice":"e0","probabilities":{"e0":0.96,"e1":0.02,"agent":0.02},"confidence":0.96},
        "flights_to":{"choice":"e1","probabilities":{"e0":0.02,"e1":0.95,"agent":0.03},"confidence":0.95},
        "flights_date":{"choice":"e2","probabilities":{"e2":0.99,"agent":0.01},"confidence":0.99}
      },
      "usage":{"input_tokens":424,"output_tokens":0,"cost":0.0}
    }""")
    private val answers get() = recordedAnswer.getValue("answers").jsonObject

    @Test fun recordedRequestHasOneToolChoiceAndTypedEntityChoicesForEveryParam() {
        val actual = IntentRouting.questions(candidates)
        val expected = recordedRequest.getValue("questions").jsonObject
        assertEquals(expected.keys, actual.keys)
        expected.forEach { (name, value) ->
            val question = actual.getValue(name).jsonObject
            assertEquals("choice", question.getValue("type").jsonPrimitive.content)
            assertTrue(question.getValue("instructions").jsonPrimitive.content.isNotBlank())
            assertEquals(name, value.jsonObject.getValue("criteria").jsonObject.keys, question.getValue("criteria").jsonObject.keys)
        }
        assertEquals(recordedRequest.getValue("state").jsonPrimitive.content, IntentRouting.state(text, candidates))
        assertEquals(setOf("e0", "e1", "agent"), actual.getValue("flights_from").jsonObject.getValue("criteria").jsonObject.keys)
        assertEquals(setOf("e2", "agent"), actual.getValue("flights_date").jsonObject.getValue("criteria").jsonObject.keys)
    }

    @Test fun fullRecordedResponseMapsOnlySelectedCandidateValuesToTheTool() {
        assertFlightRun(IntentRouting.answer(recordedAnswer, candidates))
    }

    @Test fun bothConfidenceAndSelectedProbabilityMustMeetTheInclusiveThreshold() {
        val atThreshold = JsonObject(recordedAnswer + ("answers" to JsonObject(answers.mapValues { (_, value) ->
            val answer = value.jsonObject
            JsonObject(answer + mapOf(
                "confidence" to JsonPrimitive(0.8),
                "probabilities" to JsonObject(mapOf(answer.getValue("choice").jsonPrimitive.content to JsonPrimitive(0.8), "agent" to JsonPrimitive(0.2))),
            ))
        })))
        assertFlightRun(IntentRouting.answer(atThreshold, candidates))
        val invalid = listOf(JsonPrimitive(0.799), JsonPrimitive(-0.1), JsonPrimitive(1.01), JsonPrimitive("NaN"), JsonPrimitive("Infinity"), JsonNull)
        answers.keys.forEach { name ->
            invalid.forEach { bad ->
                val lowConfidence = changeAnswer(name) { JsonObject(it + ("confidence" to bad)) }
                assertEquals("$name confidence $bad", IntentRoute.Agent, IntentRouting.answer(lowConfidence, candidates))
                val lowProbability = changeAnswer(name) {
                    JsonObject(it + ("probabilities" to JsonObject(mapOf(it.getValue("choice").jsonPrimitive.content to bad))))
                }
                assertEquals("$name probability $bad", IntentRoute.Agent, IntentRouting.answer(lowProbability, candidates))
            }
        }
    }

    @Test fun missingOrMalformedAnswersAbstainIncludingTheOldBareAnswersShape() {
        listOf(JsonObject(emptyMap()), answers, json("""{"answers":null}"""), json("""{"answers":[]}""")).forEach {
            assertEquals(IntentRoute.Agent, IntentRouting.answer(it, candidates))
        }
        answers.keys.forEach { name ->
            val missing = JsonObject(recordedAnswer + ("answers" to JsonObject(answers - name)))
            assertEquals(name, IntentRoute.Agent, IntentRouting.answer(missing, candidates))
            listOf("choice", "probabilities", "confidence").forEach { field ->
                assertEquals("$name missing $field", IntentRoute.Agent, IntentRouting.answer(changeAnswer(name) { JsonObject(it - field) }, candidates))
            }
            assertEquals(IntentRoute.Agent, IntentRouting.answer(changeAnswer(name) { JsonObject(it + ("probabilities" to JsonObject(emptyMap()))) }, candidates))
        }
    }

    @Test fun unknownToolHallucinatedCandidateAndWrongEntityTypeGoToAgent() {
        listOf(
            "tool" to "invented_tool", "tool" to "agent",
            "flights_from" to "e99", "flights_from" to "SFO", "flights_from" to "e01",
            "flights_from" to "1", "flights_from" to "e-1", "flights_from" to "e2",
            "flights_date" to "e0", "flights_to" to "agent",
        ).forEach { (name, choice) ->
            assertEquals("$name=$choice", IntentRoute.Agent, IntentRouting.answer(select(name, choice), candidates))
        }
        // Both airports exist, but the same origin cannot fill both ends of a trip.
        assertEquals(IntentRoute.Agent, IntentRouting.answer(select("flights_to", "e0"), candidates))
        assertEquals(IntentRoute.Agent, IntentRouting.answer(recordedAnswer, emptyList()))
        val ambiguousName = candidates + candidates.first().copy(value = "SIN")
        assertEquals(IntentRoute.Agent, IntentRouting.answer(recordedAnswer, ambiguousName))
    }

    @Test fun routingMakesOneBatchedDecideCallAndUnavailableDecisionAbstains() = runBlocking {
        var calls = 0
        val routing = IntentRouting { state, questions ->
            calls++
            assertEquals(recordedRequest.getValue("state").jsonPrimitive.content, state)
            assertEquals(IntentRouting.questions(candidates), questions)
            recordedAnswer
        }
        assertFlightRun(routing.route(text, candidates))
        assertEquals(1, calls)
        var offlineCalls = 0
        val offline = IntentRouting { _, _ -> offlineCalls++; null }
        assertEquals(IntentRoute.Agent, offline.route(text, candidates))
        assertEquals(1, offlineCalls)
    }

    @Test fun decisionQuestionsNeverDuplicatePrivateNamesOrValues() {
        val privateText = "[Test] Mira North; Orbit Browser; Cedar House"
        val privateCandidates = listOf(
            Entity(EntityType.PERSON, "test-contact", "[Test] Mira North", 7, 17),
            Entity(EntityType.APP, "test.orbit.browser", "[Test] Orbit Browser", 19, 32),
            Entity(EntityType.PLACE, "test-place", "[Test] Cedar House", 34, 45),
        )
        val questions = IntentRouting.questions(privateCandidates)
        val state = IntentRouting.state(privateText, privateCandidates)
        assertEquals("[Test] [e0:person]; [e1:app]; [e2:place]", state)
        privateCandidates.forEach { entity ->
            listOf(entity.value, entity.label.removePrefix("[Test] ")).forEach { privateValue ->
                assertFalse(privateValue, questions.toString().contains(privateValue))
                assertFalse(privateValue, state.contains(privateValue))
            }
        }
        assertEquals(setOf("e0", "agent"), questions.getValue("call_person").jsonObject.getValue("criteria").jsonObject.keys)
        assertEquals(setOf("e1", "agent"), questions.getValue("open_app_app").jsonObject.getValue("criteria").jsonObject.keys)
        assertEquals(setOf("e2", "agent"), questions.getValue("ride_to").jsonObject.getValue("criteria").jsonObject.keys)
    }

    @Test fun mainAgentUsesTypedNativeRequestsWithoutApplyingThem() {
        assertEquals(AskLocalActionRegistry.ImportWork, IntentAgent.action(json("""{"id":"import_work","args":{}}""")))
        val note = IntentAgent.action(json("""{"id":"note","args":{"destination":"today","body":"[Test] Remember the trail"}}""")) as AskLocalActionRegistry.Notes
        assertEquals(AskNoteIntent.Destination.Today, note.request.destination)
        assertEquals("[Test] Remember the trail", note.request.body)
        assertEquals(null, IntentAgent.action(json("""{"id":"note","args":{"destination":"invented","body":"[Test]"}}""")))
    }

    @Test fun openEndedRideRequestReachesLocalDestinationClarification() {
        listOf("", "cab", "taxi", "ride").forEach { input ->
            val request = json("""{"id":"ride","args":{"to":"$input"}}""")
            assertEquals(AskLocalActionRegistry.PlanTrip(AskTrip("")), IntentAgent.action(request))
        }
        assertEquals(null, IntentAgent.action(json("""{"id":"ride","args":{"to":"Cab House Gallery"}}""")))
        assertEquals(null, IntentAgent.action(json("""{"id":"ride","args":{"to":42}}""")))
    }

    private val date = LocalDate.of(2026, 12, 12)
    private val fetchedAt = 1_000L
    private val flights = requireNotNull(SkillTools.get("flights"))
    private val route = mapOf("from" to "SFO", "to" to "JFK", "date" to "2026-12-12")
    private val recordedFlights = json("""{
      "from":"SFO","to":"JFK","date":"2026-12-12",
      "flights":[{"summary":"[Test] Example Air · nonstop · 5h 20m","price":"USD 123.45"}]
    }""")

    @Test fun bundledFlightRecipeDecodesAndPassesTheReadOnlyGuard() {
        val file = java.io.File("src/main/assets/skills/flights/read.json").takeIf { it.isFile }
            ?: java.io.File("app/src/main/assets/skills/flights/read.json")
        val recipe = requireNotNull(Recipes.decode(file.readText()))
        assertEquals(flights.purpose.id, recipe.purpose)
        assertEquals(flights.purpose.inputs, recipe.inputs)
        assertEquals(RecipeStatus.READY, recipe.status)
        assertEquals(emptyList<String>(), RecipeGuard.problems(recipe))
    }

    @Test fun flightsKeepVerbatimRouteBoundPricesAndExposeTheTwoHourCacheWindow() {
        val result = SkillTools.result(flights, recordedFlights, route, fetchedAt)
        assertEquals(recordedFlights.getValue("flights"), result.getValue("flights"))
        assertEquals("SFO", result.getValue("from").jsonPrimitive.content)
        assertEquals("JFK", result.getValue("to").jsonPrimitive.content)
        assertEquals(date.toString(), result.getValue("date").jsonPrimitive.content)
        assertEquals(fetchedAt, result.getValue("fetchedAt").jsonPrimitive.long)
        assertEquals(120, flights.cacheMinutes)
        assertEquals(fetchedAt + 7_200_000L, result.getValue("expiresAt").jsonPrimitive.long)
        assertEquals("Open in Google Flights", result.getValue("actionLabel").jsonPrimitive.content)
        assertEquals(SkillTools.url(flights, route), result.getValue("url").jsonPrimitive.content)
    }

    @Test fun unavailableOrUnverifiedFlightsNeverInventPricesAndAlwaysKeepTheHandoff() {
        val unverified = listOf(null, JsonObject(emptyMap()),
            JsonObject(recordedFlights + ("from" to JsonPrimitive("DOH"))),
            JsonObject(recordedFlights + ("to" to JsonPrimitive("DOH"))),
            JsonObject(recordedFlights + ("date" to JsonPrimitive("2026-12-13"))),
            JsonObject(recordedFlights - "date"),
            JsonObject(recordedFlights + ("flights" to JsonNull)),
            JsonObject(recordedFlights + ("flights" to JsonArray(emptyList()))),
        )
        unverified.forEach { output ->
            val result = SkillTools.result(flights, output, route, fetchedAt)
            assertEquals(output.toString(), JsonArray(emptyList()), result.getValue("flights"))
            assertEquals("Prices unavailable. Check Google Flights.", result.getValue("message").jsonPrimitive.content)
            assertEquals(SkillTools.url(flights, route), result.getValue("url").jsonPrimitive.content)
            assertEquals("Open in Google Flights", result.getValue("actionLabel").jsonPrimitive.content)
            assertTrue((result["flights"] as JsonArray).isEmpty())
        }
    }

    @Test fun flightsRejectMalformedPricesAndNonTextItinerariesRatherThanCoercingThem() {
        val malformedRows = JsonArray(listOf(
            json("""{"summary":"[Test] itinerary","price":"about USD 100"}"""),
            json("""{"summary":"[Test] itinerary","price":"USD 100-200"}"""),
            json("""{"summary":"[Test] itinerary","price":123}"""),
            json("""{"summary":"[Test] itinerary"}"""),
            json("""{"summary":"","price":"USD 123"}"""),
            json("""{"summary":123,"price":"USD 123"}"""),
            json("""{"summary":true,"price":"USD 123"}"""),
            JsonObject(mapOf("summary" to JsonPrimitive("[Test] " + "x".repeat(801)), "price" to JsonPrimitive("USD 123"))),
        ))
        val result = SkillTools.result(flights, JsonObject(recordedFlights + ("flights" to malformedRows)), route, fetchedAt)
        assertEquals(JsonArray(emptyList()), result.getValue("flights"))
    }

    @Test fun flightsUrlIsAnEncodedReadOnlyQueryForExactlyTheRequestedRouteAndDate() {
        val uri = URI(SkillTools.url(flights, route))
        assertEquals("https", uri.scheme)
        assertEquals("www.google.com", uri.host)
        assertEquals("/travel/flights", uri.path)
        val query = uri.rawQuery.split('&').associate { part ->
            val (key, value) = part.split('=', limit = 2)
            key to URLDecoder.decode(value, "UTF-8")
        }
        assertEquals(mapOf("hl" to "en", "q" to "One way flights from SFO to JFK on 2026-12-12"), query)
    }

    private fun assertFlightRun(route: IntentRoute) {
        assertTrue("Expected a flights tool, got $route", route is IntentRoute.Run)
        route as IntentRoute.Run
        assertEquals("flights", route.tool.id)
        assertEquals(mapOf("from" to "SFO", "to" to "JFK", "date" to "2026-12-12"), route.args)
        assertEquals(mapOf("from" to candidates[0], "to" to candidates[1], "date" to candidates[2]), route.entities)
    }

    private fun changeAnswer(name: String, change: (JsonObject) -> JsonObject): JsonObject =
        JsonObject(recordedAnswer + ("answers" to JsonObject(answers + (name to change(answers.getValue(name).jsonObject)))))

    private fun select(name: String, choice: String): JsonObject = changeAnswer(name) {
        JsonObject(it + mapOf("choice" to JsonPrimitive(choice), "probabilities" to JsonObject(mapOf(choice to JsonPrimitive(0.95)))))
    }

    private fun json(body: String): JsonObject = Json.parseToJsonElement(body).jsonObject
}
