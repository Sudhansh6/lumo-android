package com.sudhansh6.lumo

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Ask's data handoff. The provider owner supplies the same one-function decide capability. */
internal object IntentRuntime {
    fun decide(context: Context): IntentDecide = { state, questions ->
        withContext(Dispatchers.IO + UsageOrigin.USER) {
            if (!FocusRuntime.unlocked(context)) return@withContext null
            val provider = AiRouter.decisions(SettingsStore.read(context)) ?: return@withContext null
            val approved = SemanticPrivacyGuard.forRequest(context).inspect(state, sources = setOf(CloudSource.ASK)).cloudAllow() ?: return@withContext null
            provider.decide(approved, questions, setOf(CloudSource.ASK))
        }
    }

    suspend fun directAppCue(context: Context, text: String): AskTurn? = withContext(Dispatchers.IO) {
        if (!FocusRuntime.unlocked(context) || TestData.shown(context)) return@withContext null
        ChatAppOpen.resolve(text, SearchRepository.installedApps(context))?.response()
            ?.takeIf { FocusRuntime.unlocked(context) }
    }

    suspend fun route(context: Context, text: String, decide: IntentDecide): IntentRoute = withContext(Dispatchers.IO) {
        if (context.phoneLocked()) return@withContext IntentRoute.Agent
        try { IntentRouting(decide).route(text, PhoneEntities.read(context).recognize(text)) }
        catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (failure: Exception) { LumoLog.record(LogEvent.ASK_FAILED, failure = failure); IntentRoute.Agent }
    }

    /** Values selected by decide remain phone-owned. Only native Preview/Apply executors can mutate. */
    fun action(route: IntentRoute.Run): AskLocalActionRegistry.Call? = when (route.tool.id) {
        "call" -> AskLocalActionRegistry.Phone(AskPhoneIntent.Name(route.entities.getValue("person").label))
        "ride" -> AskLocalActionRegistry.PlanTrip(AskTrip(route.args.getValue("to")))
        "brightness", "volume" -> route.args.getValue("percent").toIntOrNull()?.takeIf { it in 0..100 }?.let {
            AskLocalActionRegistry.Level(LevelIntent.Command(LevelRequest(if (route.tool.id == "brightness") PhoneLevel.LIGHT else PhoneLevel.SOUND, LevelUnit.EXACT, it)))
        }
        else -> null
    }

    suspend fun search(context: Context, request: JsonObject, focus: Focus? = null): AskTurn? {
        if ((request["id"] as? JsonPrimitive)?.content != "search" || !FocusRuntime.unlocked(context)) return null
        val args = request["args"] as? JsonObject ?: return null
        val query = (args["query"] as? JsonPrimitive)?.content?.trim()?.takeIf { it.isNotBlank() } ?: return null
        val sources = (args["sources"] as? JsonPrimitive)?.content?.split(',')?.map { it.trim() }?.toSet()
        if (sources != null && !setOf("notes", "calendar", "contacts", "apps", "files", "email", "web").containsAll(sources)) return null
        val allowed = focus?.let { FocusSearch.items(context, it.id, expected = it) }
        val ids = allowed?.let(FocusSearch::indexIds)
        val hits = SearchTool.search(context, query, sources, 8, onlyIds = ids)
        val reply = AskProtocol.localSearchReply(query, hits)
        // R27: inside a Focus the answer comes from what the Focus holds, not only from keyword hits.
        val inFocus = focus?.let { scope -> allowed?.takeIf { it.isNotEmpty() }?.let { focusItems(scope.title, it) } }
        return AskTurn(0, AskRole.LUMO, listOfNotNull(reply.text, inFocus).joinToString("\n\n"), card = reply.card, localOnly = true)
    }

    private val whenFormat = java.time.format.DateTimeFormatter.ofPattern("EEE MMM d, h:mm a")

    /** Everything in the Focus, one line each: kind, title, when, a short detail. Same items the search may return. */
    internal fun focusItems(title: String, items: List<FocusItem>, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): String = buildString {
        append("Everything in the ").append(title).append(" Focus:")
        fun at(ms: Long) = java.time.Instant.ofEpochMilli(ms).atZone(zone).format(whenFormat)
        items.filter { it.kind != FocusKind.PHOTO }.take(20).forEach { item ->
            append("\n- ").append(item.kind.label).append(": ").append(item.title.take(120))
            item.start?.let { append(" · ").append(at(it)); item.end?.takeIf { e -> e > it }?.let { e -> append(" – ").append(at(e)) } }
            item.day?.takeIf { item.start == null }?.let { append(" · ").append(it) }
            item.text.lineSequence().map(String::trim).firstOrNull { it.isNotEmpty() && it != item.title }?.let { append(" · ").append(it.take(160)) }
        }
    }

    suspend fun read(context: Context, route: IntentRoute.Run): AskTurn? = SkillTools.get(route.tool.id)?.let { tool ->
        SkillTools.card(tool, route.args)?.let { AskTurn(0, AskRole.LUMO, "", ui = it, localOnly = true) }
    } ?: when (route.tool.id) {
        "directions" -> {
            val cue = MomentAction.Intent("Directions", MomentIntentKind.DIRECTIONS, MomentPrefill(route.args.getValue("to")))
            AskTurn(0, AskRole.LUMO, "Directions to ${route.args.getValue("to")}.", cue = cue, localOnly = true)
        }
        "open_app" -> {
            val pkg = route.args.getValue("app")
            AskTurn(0, AskRole.LUMO, "Open ${route.entities.getValue("app").label}.", cue = MomentAction.AppCue(
                "Open ${route.entities.getValue("app").label}", pkg, prefill = MomentPrefill(""), reason = "Opens the installed app on tap."), localOnly = true)
        }
        // Any other read tool shows its own text: a new tool needs a catalogue entry, not a branch here.
        else -> Tools.run(context, route.tool.id, route.args).let { out ->
            val text = (out["text"] as? kotlinx.serialization.json.JsonPrimitive)?.content
                ?: (out["error"] as? kotlinx.serialization.json.JsonPrimitive)?.content ?: return@let null
            AskTurn(0, AskRole.LUMO, text, localOnly = true)
        }
    }
}
