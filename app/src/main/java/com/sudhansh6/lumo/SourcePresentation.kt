package com.sudhansh6.lumo

import android.content.Context
import java.util.Locale
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Presentation only. The source registry still determines the live capabilities and executes actions. */
@Serializable
data class SourcePresentation(
    val prioritize: List<SourceAction> = emptyList(),
    val hide: Set<SourceAction> = emptySet(),
) {
    fun validated(): SourcePresentation {
        require(prioritize.size == prioritize.distinct().size && prioritize.size <= SourceAction.entries.size)
        require(prioritize.none { it in hide } && SourceAction.UNLINK !in prioritize && SourceAction.UNLINK !in hide)
        return this
    }

    fun project(primary: SourceAction, secondary: List<SourceAction>,
                protected: Set<SourceAction> = emptySet()): Pair<SourceAction, List<SourceAction>> {
        val live = (listOf(primary) + secondary).distinct()
        val hidden = hide - protected - SourceAction.UNLINK
        val visible = (prioritize.filter { it in live && it !in hidden && it != SourceAction.UNLINK } + live)
            .distinct().filterNot { it in hidden }
        // Stay usable when a source transitions to a new state with just one recovery action.
        val first = if (primary in protected) primary else visible.firstOrNull { it != SourceAction.UNLINK } ?: primary
        return first to visible.filterNot { it == first }
    }

    companion object {
        internal const val LIMIT = 64
        internal fun validKey(key: String): Boolean = when {
            key.startsWith("web:") -> WebSourceIds.isSafe(key.substringAfter(':'))
            key.startsWith("email:") -> EmailIds.isSafe(key.substringAfter(':'))
            else -> key == "notion"
        }
    }
}

/** Resolves an existing source name on the phone. No account names, URLs, IDs, or state enter the model catalogue. */
internal class SourcePresentationPreview(
    private val userText: String,
    private val sources: () -> List<Source>,
) : AskPreview {
    data class Source(val key: String, val label: String, val aliases: Set<String>)

    private val actionIds = SourceAction.entries.filter { it != SourceAction.UNLINK }.map { it.name }.toSet()
    override val tool = AiTool(
        "preview_source_actions",
        "Preview the order and visibility of existing buttons on one connected source. Does not run actions.",
        Json.parseToJsonElement("""{
          "type":"object","additionalProperties":false,"properties":{
            "source":{"type":"string","description":"Exact source name typed by the user; omit when redacted."},
            "prioritize":{"type":"array","items":{"type":"string","enum":[${actionIds.joinToString(",") { "\"$it\"" }}]}},
            "hide":{"type":"array","items":{"type":"string","enum":[${actionIds.joinToString(",") { "\"$it\"" }}]}},
            "show":{"type":"array","items":{"type":"string","enum":[${actionIds.joinToString(",") { "\"$it\"" }}]}},
            "reset":{"type":"boolean"}
          }
        }""") as JsonObject,
    )
    override val instructions = """
        When asked to customize a connected source's buttons (e.g. put a button first, show or hide a button), use preview_source_actions.
        Supply the source name exactly as written by the user, or omit source if the name was redacted; the phone matches it locally. Do not guess an ID.
        Buttons: ${SourceAction.entries.filter { it != SourceAction.UNLINK }.joinToString(", ") { "${it.name}=${it.label}" }}.
        prioritize is the preferred button order (an empty list clears priority); hide and show add and remove hidden buttons. For restoring defaults, use reset=true by itself with the source.
        Example: for “Put Open website first and hide Sync now on Example News”, use source="Example News", prioritize=["OPEN_WEBSITE"], hide=["SYNC_NOW"].
        These preferences only affect buttons supported by that source in its current state. A primary recovery action and Unlink remain available. Never claim the proposal has been applied, or that it synced, signed in, or changed permissions.
    """.trimIndent()

    override fun reply(args: JsonObject, config: UiConfig): AskProtocol.Reply {
        val invalid = AskProtocol.Reply("I couldn’t validate those Sources buttons. Nothing changed.", null)
        return try {
            require(args.keys.all { it in setOf("source", "prioritize", "hide", "show", "reset") })
            fun primitive(key: String) = args.getValue(key) as? JsonPrimitive ?: error("type")
            val name = if ("source" !in args) null else primitive("source").let {
                require(it.isString && it.content.trim().isNotEmpty())
                it.content.trim()
            }
            val source = sources().asSequence().filter { SourcePresentation.validKey(it.key) }.filter { source ->
                source.aliases.any { alias -> (name == null || alias.equals(name, true)) && mentions(alias) }
            }.distinctBy { it.key }.take(2).toList().singleOrNull()
                ?: return AskProtocol.Reply("I couldn’t match one connected source. Use its exact name in Sources. Nothing changed.", null)
            fun actions(key: String): List<SourceAction>? = if (key !in args) null else
                (args.getValue(key) as? JsonArray ?: error("type")).map { value ->
                    val wire = value as? JsonPrimitive ?: error("type")
                    require(wire.isString && wire.content in actionIds)
                    SourceAction.valueOf(wire.content)
                }.also { require(it.size == it.distinct().size) }

            val before = config.sourcePresentation[source.key] ?: SourcePresentation()
            val after = if ("reset" in args) {
                require(!primitive("reset").isString && primitive("reset").content == "true" && args.keys.none { it in setOf("prioritize", "hide", "show") })
                SourcePresentation()
            } else {
                require(args.keys.any { it in setOf("prioritize", "hide", "show") })
                val explicitPriority = actions("prioritize")
                val show = actions("show").orEmpty()
                val hide = actions("hide").orEmpty()
                require(hide.none { it in show || it in explicitPriority.orEmpty() })
                SourcePresentation(
                    prioritize = (explicitPriority ?: before.prioritize).filterNot { it in hide },
                    hide = (before.hide + hide - show.toSet() - explicitPriority.orEmpty().toSet()),
                ).validated()
            }
            if (after == before) return AskProtocol.Reply("Those Sources buttons already match. Nothing changed.", null)

            val stored = config.sourcePresentation.toMutableMap()
            if (after == SourcePresentation()) stored.remove(source.key) else stored[source.key] = after
            val next = UiConfigValidator.normalize(config.copy(sourcePresentation = stored))
            val patch = buildJsonObject {
                val path = "/sourcePresentation/${source.key}"
                if (source.key !in stored) {
                    put("op", "remove"); put("path", path)
                } else {
                    put("op", if (source.key in config.sourcePresentation) "replace" else "add"); put("path", path)
                    put("value", (InterfacePatch.encode(next).getValue("sourcePresentation") as JsonObject).getValue(source.key))
                }
            }
            AskProtocol.Reply("Review the button layout for ${AskProtocol.clean(source.label, 100)}. This does not run any action.", null,
                buildJsonObject {
                    put("summary", "Updated the buttons shown in Sources")
                    put("patch", JsonArray(listOf(patch)))
                })
        } catch (_: IllegalArgumentException) { invalid }
          catch (_: IllegalStateException) { invalid }
          catch (_: NoSuchElementException) { invalid }
    }

    private fun mentions(alias: String): Boolean {
        val name = alias.trim().lowercase(Locale.ROOT)
        if (name.isBlank() || name.length > 2048) return false
        return Regex("(?<![\\p{L}\\p{N}_])" + Regex.escape(name) + "(?![\\p{L}\\p{N}_])")
            .containsMatchIn(userText.lowercase(Locale.ROOT))
    }

    companion object {
        fun sources(context: Context): List<Source> = buildList {
            WebSources.all(context).forEach {
                val origin = WebUrls.origin(it.url).orEmpty()
                val host = origin.substringAfter("://")
                val label = WebSites.forUrl(context, it.url).name.ifBlank { SourceRegistry.siteTitle(it.title).ifBlank { host } }
                add(Source("web:${it.id}", label, setOf(label, it.title, host, host.removePrefix("www."), origin, it.url)))
            }
            EmailAccounts.all(context).forEach {
                add(Source("email:${it.id}", it.email, setOf(it.email) + if (it.google) setOf("Gmail") else emptySet()))
            }
            if (NotionStore.linked(context) || NotionStore.workLinked(context)) add(Source("notion", "Notion", setOf("Notion")))
        }

        fun forPhone(context: Context, userText: String) = SourcePresentationPreview(userText) { sources(context) }
    }
}
