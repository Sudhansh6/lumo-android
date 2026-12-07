package com.sudhansh6.lumo

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

@Serializable
data class LauncherHomePage(val layout: LauncherPageLayout = LauncherPageLayout.SECTIONS, val query: String = "home")

@Serializable
enum class LauncherPageLayout(val label: String) {
    @SerialName("sections") SECTIONS("Sections"), @SerialName("vertical_feed") VERTICAL_FEED("Full-screen vertical feed (retired; Home keeps its sections)")
}

@Serializable
enum class LauncherFeedSource(val label: String) {
    @SerialName("notifications") NOTIFICATIONS("Notifications"), @SerialName("calendar") CALENDAR("Calendar"), @SerialName("notes") NOTES("Notes")
}

@Serializable
data class LauncherFeedQuery(val sources: List<LauncherFeedSource>, val limit: Int = 12)

/** Logical project files over one transaction. Only known file IDs map to config, never filesystem paths. */
internal object LauncherProject {
    const val MAX_BYTES = 24_576
    const val SHELL = "shell.json"
    const val HOME = "pages/home.json"
    const val QUERIES = "queries.json"
    val defaults = mapOf("home" to LauncherFeedQuery(LauncherFeedSource.entries.toList()))
    val directions = setOf("swipeLeft", "swipeRight")
    val destinations = setOf(UiDestination.NONE, UiDestination.HOME, UiDestination.ASK, UiDestination.SEARCH,
        UiDestination.NOTES, UiDestination.ACTIVITY, UiDestination.APPS, UiDestination.SETTINGS, UiDestination.CONTROLS, UiDestination.NOTIFICATIONS)
    private val queryId = Regex("[a-z][a-z0-9_-]{0,23}")
    private val json = Json { prettyPrint = true }

    fun validate(config: UiConfig): UiConfig {
        require(config.gestures.swipeRight in destinations && config.gestures.swipeLeft in destinations) { "Unsupported Home swipe destination." }
        val queries = config.launcherQueries
        require(queries.size in 1..6 && queries.keys.all(queryId::matches) && "home" in queries) { "Keep a home query and at most six named queries." }
        require(config.homePage.query in queries) { "The Home page refers to a query that doesn't exist." }
        val checked = queries.mapValues { (_, query) ->
            require(query.sources.isNotEmpty() && query.sources.distinct() == query.sources && query.limit in 1..12) { "Choose unique sources and up to 12 cards." }
            query.copy(sources = query.sources.toList())
        }
        return config.copy(launcherQueries = checked)
    }

    fun homeChanged(old: UiConfig, new: UiConfig): Boolean = old.homePage != new.homePage ||
        new.homePage.layout == LauncherPageLayout.VERTICAL_FEED && old.launcherQueries[old.homePage.query] != new.launcherQueries[new.homePage.query]

    fun restore(config: UiConfig): UiConfig = config.copy(
        gestures = config.gestures.copy(swipeLeft = UiDestination.SEARCH, swipeRight = UiDestination.ASK),
        homePage = LauncherHomePage(), launcherQueries = defaults
    )

    fun export(config: UiConfig): String {
        val value = InterfacePatch.encode(config)
        val gestures = value["gestures"] as JsonObject
        return json.encodeToString(JsonObject.serializer(), buildJsonObject {
            put("files", buildJsonObject {
                put(SHELL, JsonObject(gestures.filterKeys(directions::contains)))
                put(HOME, value.getValue("homePage"))
                put(QUERIES, value.getValue("launcherQueries"))
            })
        })
    }

    /** Partial objects are allowed for shell/page. queries.json is replaced as a complete file. */
    fun patch(raw: String, mergeQueriesFrom: UiConfig? = null): JsonArray {
        require(raw.encodeToByteArray().size in 1..MAX_BYTES) { "Launcher project is too large or empty." }
        val root = Json.parseToJsonElement(raw) as? JsonObject ?: throw IllegalArgumentException("Expected a launcher project object.")
        require(root.keys == setOf("files")) { "Expected one files object." }
        val files = root["files"] as? JsonObject ?: throw IllegalArgumentException("Expected project files.")
        require(files.isNotEmpty() && files.keys.all { it in setOf(SHELL, HOME, QUERIES) }) { "Unknown launcher project file." }
        return JsonArray(files.flatMap { (file, value) ->
            require(value is JsonObject && value.isNotEmpty()) { "Project files must contain JSON objects." }
            when (file) {
                SHELL -> {
                    require(value.keys.all(directions::contains)) { "Only Home's horizontal swipes are editable here." }
                    value.map { (key, binding) -> replace("/gestures/$key", binding) }
                }
                HOME -> {
                    require(value.keys.all { it == "layout" || it == "query" }) { "Unknown Home page field." }
                    value.map { (key, binding) -> replace("/homePage/$key", binding) }
                }
                QUERIES -> {
                    val current = mergeQueriesFrom?.let { InterfacePatch.encode(it)["launcherQueries"] as JsonObject }
                    listOf(replace("/launcherQueries", if (current == null) value else JsonObject(current + value)))
                }
                else -> throw IllegalArgumentException("Unknown launcher project file.")
            }
        })
    }

    fun apply(config: UiConfig, raw: String): UiConfig = UiConfigValidator.normalize(InterfacePatch.apply(config, patch(raw)))

    fun reply(raw: String, config: UiConfig, mergeQueries: Boolean = false): AskProtocol.Reply? {
        val patch = try { patch(raw, config.takeIf { mergeQueries }).also { UiConfigValidator.normalize(InterfacePatch.apply(config, it)) } }
            catch (_: IllegalArgumentException) { return null }
        return AskProtocol.Reply("Review the launcher change before applying it.", null, buildJsonObject {
            put("patch", patch)
            put("summary", "Updated the launcher project.")
        })
    }

    private fun replace(path: String, value: kotlinx.serialization.json.JsonElement) = buildJsonObject {
        put("op", "replace"); put("path", path); put("value", value)
    }
}
