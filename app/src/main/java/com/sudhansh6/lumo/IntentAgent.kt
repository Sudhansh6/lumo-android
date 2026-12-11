package com.sudhansh6.lumo

import android.content.Context
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** Open-ended requests use the same main agent and native executors; never a second intent grammar. */
internal object IntentAgent : AskPreview {
    override val tool = AiTool("phone_tool", "Read phone sources or prepare a native action for review. No call, write, booking or setting is applied by this tool.",
        Json.parseToJsonElement("""{"type":"object","required":["id","args"],"properties":{"id":{"type":"string","enum":["search","note","focus","import_work",${Tools.catalogue.joinToString { "\"${it.id}\"" }}]},"args":{"type":"object","description":"Named string values, per the catalogue in the system instructions."}},"additionalProperties":false}""") as JsonObject)
    override val instructions = """
        When a question needs the phone's data, use phone_tool to read it, then answer from the result. Never infer that a preview was applied.
        ${Tools.catalogue.joinToString("\n") { "${it.id}: ${it.description} Params: ${it.params.map { p -> "${p.key}=${p.value.wire}" }.joinToString()}." }}
        Supply airport IATA codes, ISO dates, app package or exact installed label, exact saved contact name, place name, and integer percentages. A city's main passenger airport is not a guess (Las Vegas is LAS, Portland from California is PDX); ask only when several major airports fit equally, or an input is missing. Resolve weekdays like "next friday" to the coming date yourself.
        ride: if the person hasn’t said where they’re going, pass to="" to ask for the destination. A vehicle type is not a place.
        search: args {query, sources?}, sources comma-separated from notes,calendar,contacts,apps,files,email,web. Results come back to you as the tool result (privacy-checked); answer from them, and call phone_tool again if you need more.
        note: args {destination:today|named|new, name?, body}. This only prepares the native Notes preview. It never saves. Do not copy personal phone results you have not actually read.
        focus: args {verb:add|rename|delete|merge, first, second?}. Uses the existing native review.
        For an explicit trip Focus request use {verb:add_trip, first:<distinct working name>, destination, start:<YYYY-MM-DD>, end:<YYYY-MM-DD>}. Only use destination and dates the user explicitly supplied or confirmed. If missing, ask instead of guessing. This only prepares native review.
        import_work: args {}. Only when explicitly requested, use the existing exact-page Notion importer for its read-only local copy. Never takes credentials or destinations.
        Skill/config changes use the provided preview tools; do not model them as an immediate phone action.
    """.trimIndent()

    override fun reply(args: JsonObject, config: UiConfig): AskProtocol.Reply {
        val id = (args["id"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        val values = args["args"] as? JsonObject
        if (id == "focus" && (values?.get("verb") as? JsonPrimitive)?.content?.equals("add_trip", true) == true && action(args) == null)
            return AskProtocol.Reply("I need a focus name, a destination, and both dates to prepare that trip. Nothing changed.", null)
        return if (id in Tools.catalogue.map { it.id } + listOf("search", "note", "focus", "import_work") && values != null && values.values.all { it is JsonPrimitive && it.isString })
            AskProtocol.Reply("", null, request = args)
        else AskProtocol.Reply("I couldn't prepare that phone request. Nothing changed.", null)
    }

    fun action(request: JsonObject): AskLocalActionRegistry.Call? {
        val id = request["id"]?.let { (it as? JsonPrimitive)?.contentOrNull } ?: return null
        val args = request["args"] as? JsonObject ?: return null
        fun value(key: String) = (args[key] as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
        return when (id) {
            "ride" -> if (args.keys == setOf("to") && (args["to"] as? JsonPrimitive)?.isString == true &&
                AskTravel.missingRideDestination(value("to")))
                AskLocalActionRegistry.PlanTrip(AskTrip("")) else null
            "note" -> {
                val dest = when (value("destination")) {
                    "today" -> AskNoteIntent.Destination.Today
                    "named" -> AskNoteIntent.Destination.Named(value("name"))
                    "new" -> AskNoteIntent.Destination.Fresh(value("name"))
                    else -> return null
                }
                AskLocalActionRegistry.Notes(AskNoteIntent(dest, value("body")))
            }
            "focus" -> {
                val verb = AskFocus.Verb.entries.firstOrNull { it.name.equals(value("verb"), true) } ?: return null
                val trip = if (verb == AskFocus.Verb.ADD_TRIP) {
                    if (args.keys != setOf("verb", "first", "destination", "start", "end")) return null
                    FocusTripScope.validate(value("destination"), value("start"), value("end")) ?: return null
                } else null
                AskLocalActionRegistry.FocusEdit(AskFocus.Command(verb, value("first"), value("second"), trip))
            }
            "import_work" -> AskLocalActionRegistry.ImportWork
            else -> null
        }
    }

    suspend fun route(context: Context, request: JsonObject): IntentRoute.Run? {
        val id = (request["id"] as? JsonPrimitive)?.content ?: return null
        val tool = Tools.catalogue.firstOrNull { it.id == id } ?: return null
        val raw = request["args"] as? JsonObject ?: return null
        if (raw.keys != tool.params.keys) return null
        val recognizer = PhoneEntities.read(context)
        val chosen = tool.params.mapValues { (param, type) ->
            val value = (raw[param] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
            val candidates = recognizer.recognize(value).filter { it.type == type && (it.value == value || it.label.equals(value, true)) }.distinctBy { it.value }
            // Airports/dates and private identities must resolve to one on-phone candidate, not an agent-made identity.
            if (candidates.size == 1) candidates.single()
            else if (type == EntityType.PLACE && value.isNotBlank()) Entity(type, value, value, 0, value.length)
            else if (type == EntityType.APP) {
                val app = SearchRepository.appChoices(context, value).singleOrNull { it.body == value || it.title.equals(value, true) } ?: return null
                Entity(type, app.body, app.title, 0, value.length)
            } else return null
        }
        if (tool.distinct.map { chosen[it]?.value }.distinct().size != tool.distinct.size) return null
        return IntentRoute.Run(tool, chosen.mapValues { it.value.value }, chosen)
    }
}
