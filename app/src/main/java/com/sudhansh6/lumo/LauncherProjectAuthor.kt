package com.sudhansh6.lumo

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** An Ask model tool whose single call becomes a reviewed, inert interface proposal. */
internal interface AskPreview {
    val tool: AiTool
    val instructions: String
    fun reply(args: JsonObject, config: UiConfig): AskProtocol.Reply
}

/** One Ask turn's preview call. Parse only after Done; incomplete, malformed and multi-call responses never get an Apply button. */
internal class AskPreviewTurn(val previews: List<AskPreview>) {
    private var call: Pair<AskPreview, JsonObject>? = null
    /** The model's call ID and turn replay, so a read result can go back to it as a tool result. */
    var callId = ""; private set
    var replay: kotlinx.serialization.json.JsonArray? = null; private set
    private var done = false
    private var failed = false
    val called get() = call != null

    fun accept(delta: AiDelta) {
        when (delta) {
            is AiDelta.ToolCall -> previews.firstOrNull { it.tool.name == delta.name }?.let {
                if (call != null || done) failed = true
                call = it to delta.arguments
                callId = delta.callId
            }
            is AiDelta.Done -> { done = true; replay = delta.replay }
            is AiDelta.Error -> failed = true
            else -> Unit
        }
    }

    fun reply(config: UiConfig): AskProtocol.Reply? {
        val (preview, args) = call ?: return null
        return if (done && !failed) preview.reply(args, config) else LauncherProjectAuthor.unsupported()
    }
}

/** Converts the Ask model's launcher project to a reviewed, inert proposal. */
internal object LauncherProjectAuthor : AskPreview {
    fun isFileEdit(text: String): Boolean {
        val start = text.trimStart()
        return start.startsWith('{') && start.drop(1).trimStart().startsWith("\"files\"")
    }

    override val tool = AiTool("preview_launcher_edit",
        "Propose a Lumo layout or gesture change when the latest user asks for one. This only creates a preview, never applies or runs it. Call at most once.",
        buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("project") {
                    put("type", "string")
                    put("description", "Strict JSON launcher project, as documented in the system message.")
                }
                putJsonObject("skills") { put("type", "string"); put("description", "Strict SkillAgent JSON for a skill change. Use instead of project.") }
            }

        })

    override fun reply(args: JsonObject, config: UiConfig): AskProtocol.Reply {
        val skillJson = (args["skills"] as? JsonPrimitive)?.takeIf { it.isString && args.keys == setOf("skills") }?.content
            ?.takeIf { it.length <= LauncherProject.MAX_BYTES }
            skillJson?.let { source ->
                val output = source.let(BrainResponseParser::parse) ?: return unsupported()
                if (output.memories.isNotEmpty() || output.collections.isNotEmpty() || output.context.isNotEmpty() || output.skills.isEmpty()) return unsupported()
                // The model never sees the user's skill ids, so a removal may name the routine instead; it removes every routine with that name.
                fun key(s: String) = s.lowercase().filter(Char::isLetterOrDigit)
                val edits = output.skills.flatMap { e ->
                    if (e.op != "remove" || config.skills.any { it.id == e.id }) listOf(e)
                    else config.skills.filter { key(it.label) == key(e.id) }.map { SkillEdit("remove", it.id) }.ifEmpty { listOf(e) }
                }
                val next = UiConfigStore.applyEdits(config.skills, edits, UiConfigStore.builtins(), UiConfigStore.origin("Made in Ask"))
                val byId = config.skills.associateBy { it.id }
                val summary = edits.mapNotNull { e ->
                    val name = (e.skill?.label ?: byId[e.id]?.label ?: return@mapNotNull null).let { "“$it”" }
                    when { e.op == "remove" -> "Removed $name"; byId[e.id] == null -> "Added $name"; else -> "Changed $name" }
                }.distinct().joinToString("; ").ifBlank { "Updated routines" } + "."
                return AskProtocol.Reply("Here’s the change. Nothing happens until you tap Apply.", null, buildJsonObject {
                    put("patch", kotlinx.serialization.json.buildJsonArray { add(buildJsonObject { put("op", "replace"); put("path", "/skills"); put("value", SkillEngine.json.encodeToJsonElement(kotlinx.serialization.builtins.ListSerializer(Skill.serializer()), next)) }) })
                    put("summary", summary)
                })
            }
        val project = (args["project"] as? JsonPrimitive)?.takeIf { it.isString && args.keys == setOf("project") }?.content
            ?.takeIf { it.length <= LauncherProject.MAX_BYTES } ?: return unsupported()
        val patch = runCatching { LauncherProject.patch(project, config) }.getOrNull() ?: return unsupported()
        runCatching { UiConfigValidator.normalize(InterfacePatch.apply(config, patch)) }.getOrNull() ?: return unsupported()
        return LauncherProject.reply(project, config, mergeQueries = true) ?: unsupported()
    }

    fun offline() = AskProtocol.Reply("I can’t prepare that layout change offline. Nothing changed. Edit shortcuts in Controls, or import a page in Settings → Launcher project.", null)
    fun unsupported() = AskProtocol.Reply("I couldn’t prepare that launcher change. Nothing changed.", null)

    /** Schema and bundled examples only. Never send the user's project, current page data, or grants. */
    override val instructions: String by lazy {
        """
        If the latest user asks to change Lumo's layout or gestures, use preview_launcher_edit; understand the meaning, not exact keywords. Don't call it for retrieving content, editing a Focus's data, or explaining a layout. When unclear, ask a short question rather than guess. Never claim anything was applied. The tool takes a project string containing strict JSON {"files":{...}}, with only the files and fields the user wants changed.
        shell.json: Home's left/right swipes are retired (Home is one page; Search and Ask open in place from its bar). Never propose shell.json.
        pages/home.json: layout is always sections. The full-screen vertical feed is retired; never propose it. To show something at a time of day, that is a launcher rule (a routine), not a layout.
        queries.json: named queries to add or edit, each with sources (an ordered nonempty subset of notifications, calendar, notes) and integer limit 1–12. No arbitrary code or permissions.
        A Focus is Home scoped to that focus; it has no page of its own to lay out.
        """.trimIndent() + "\nFor the latest explicit skill request call preview_launcher_edit with skills instead of project; memories, collections and context must be empty in this preview. Never claim it was applied.\n" +
            "The JSON format below is only for the skills argument of preview_launcher_edit. Always answer the person in plain sentences, never in JSON. To remove a skill, use one edit {\"op\":\"remove\",\"id\":<its id, or its exact name if you don't know the id>} per skill.\n" + BrainResponseParser.instructions
    }
}
