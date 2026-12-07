package com.sudhansh6.lumo

import android.content.Context
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.net.URLEncoder
import java.time.LocalDate

/**
 * A skill's `tool.json`: an Ask tool that reads one site with the skill's `read.json` (a read-only recipe) and shows
 * the result in the skill's card. The engine checks the typed inputs and the output; the skill says what is valid.
 * See assets/skills/README.md for every field.
 */
@Serializable
internal data class SkillTool(
    val id: String = "",
    val description: String,
    val params: Map<String, EntityType>,
    /** Params that must differ (a trip's two airports). */
    val distinct: List<String> = emptyList(),
    val read: Read,
    val rows: Rows,
    val cacheMinutes: Int = 0,
    val open: Link? = null,
    val found: String,
    val empty: String,
    val invalid: String,
    /** OpenUI lines after `$<param> = "<value>"` for each param; editing a value reruns this tool on the phone. */
    val card: List<String> = emptyList(),
) {
    @Serializable data class Read(val label: String, val schema: String, val output: String)
    /** The output's list of rows: each kept row's [fields] are strings matching these patterns in full; at most [max]. */
    @Serializable data class Rows(val key: String, val max: Int = 8, val fields: Map<String, String>)
    @Serializable data class Link(val label: String, val url: String)

    /** The recipe's inputs: the params, then each airport param's `_city` and `_name`, which help a page match it. */
    val inputs: List<String> get() = params.keys.toList() + listOf("city", "name").flatMap { part ->
        params.filterValues { it == EntityType.AIRPORT }.keys.map { "${it}_$part" }
    }
    val purpose: RecipePurpose get() = RecipePurpose(id, read.label, inputs, read.schema, read.output)
    val asTool: Tool get() = Tool(id, description, params, distinct)
}

internal object SkillTools {
    private val json = Json { ignoreUnknownKeys = true }
    @Volatile private var cache: List<SkillTool>? = null
    private val reader = Mutex()
    private data class Cached(val result: JsonObject, val at: Long)
    private val results = mutableMapOf<String, Cached>()

    private fun read(context: Context?): List<SkillTool> = SkillFiles.read(context, "tool.json").mapNotNull { (id, text) ->
        runCatching { json.decodeFromString(SkillTool.serializer(), text).copy(id = id) }.getOrNull()
    }

    fun load(context: Context) { if (cache == null) runCatching { read(context) }.getOrNull()?.takeIf { it.isNotEmpty() }?.let { cache = it } }

    /** Every skill tool. LumoApplication loads them in every process; JVM unit tests read the bundled copies. */
    fun all(): List<SkillTool> = cache ?: read(null).also { if (it.isNotEmpty()) cache = it }
    fun get(id: String): SkillTool? = all().firstOrNull { it.id == id }

    /** The tool's card for these values, or null when it has none. */
    fun card(tool: SkillTool, args: Map<String, String>): String? = tool.card.takeIf { it.isNotEmpty() }?.let { lines ->
        (tool.params.keys.map { "\$$it = ${JsonPrimitive(args.getValue(it))}" } + lines).joinToString("\n")
    }

    fun url(tool: SkillTool, args: Map<String, String>): String? = tool.open?.url?.let { template ->
        args.entries.fold(template) { url, (key, value) -> url.replace("{$key}", URLEncoder.encode(value, "UTF-8").replace("+", "%20")) }
    }

    /** Only output that echoes every requested value may carry rows, and only rows whose fields all match. */
    fun result(tool: SkillTool, output: JsonObject?, args: Map<String, String>, at: Long): JsonObject {
        val bound = output != null && tool.params.keys.all { output[it] == JsonPrimitive(args.getValue(it)) }
        val patterns = tool.rows.fields.mapValues { Regex(it.value) }
        val rows = if (bound) (output?.get(tool.rows.key) as? JsonArray).orEmpty().filterIsInstance<JsonObject>().filter { row ->
            patterns.all { (field, pattern) -> (row[field] as? JsonPrimitive)?.takeIf { it.isString }?.content?.let(pattern::matches) == true }
        }.take(tool.rows.max) else emptyList()
        return buildJsonObject {
            put("tool", tool.id); args.forEach { (key, value) -> put(key, value) }
            put(tool.rows.key, JsonArray(rows)); put("fetchedAt", at); put("expiresAt", at + tool.cacheMinutes * 60_000L)
            url(tool, args)?.let { put("url", it) }; tool.open?.let { put("actionLabel", it.label) }
            put("message", if (rows.isEmpty()) tool.empty else tool.found)
        }
    }

    /** Typed checks for the values a page will be asked about; null when one is invalid. Adds airport words. */
    private fun inputs(context: Context, tool: SkillTool, args: Map<String, String>): Map<String, String>? {
        if (tool.distinct.map { args[it] }.distinct().size != tool.distinct.size) return null
        val airports by lazy { PhoneEntities.airports(context).associateBy { it.code } }
        val extra = mutableMapOf<String, String>()
        tool.params.forEach { (param, type) ->
            val value = args.getValue(param)
            when (type) {
                EntityType.AIRPORT -> airports[value]?.let { extra["${param}_city"] = it.city; extra["${param}_name"] = it.name } ?: return null
                EntityType.DATE -> runCatching { LocalDate.parse(value) }.getOrNull()?.takeUnless { it.isBefore(LocalDate.now()) } ?: return null
                else -> if (value.isBlank()) return null
            }
        }
        return args + extra
    }

    suspend fun run(context: Context, tool: SkillTool, args: Map<String, String>): JsonObject = reader.withLock {
        val inputs = inputs(context, tool, args) ?: return@withLock Tools.failure(tool.invalid)
        val now = System.currentTimeMillis()
        val key = tool.id + ":" + tool.params.keys.joinToString(":") { args.getValue(it) }
        results.entries.removeAll { now - it.value.at !in 0 until tool.cacheMinutes * 60_000L }
        results[key]?.let { return@withLock it.result }
        val recipe = SkillFiles.read(context, "read.json").firstOrNull { it.first == tool.id }?.let { Recipes.decode(it.second) }
            ?: return@withLock result(tool, null, args, now)
        val output = when (val run = RecipeWebClient.run(context, recipe, inputs)) {
            is RecipeRun.Ok -> run.output as? JsonObject
            is RecipeRun.Failed -> { LumoLog.record(LogEvent.ASK_FAILED, state = run.kind); null } // the kind only, never page text
        }
        val at = System.currentTimeMillis()
        val result = result(tool, output, args, at)
        val empty = (result[tool.rows.key] as JsonArray).isEmpty()
        // A read may say which of its checks stopped it (`gate`) and how many rows it saw (`rows`); numbers only.
        if (empty && output != null) LumoLog.record(LogEvent.ASK_FAILED, code = (output["gate"] as? JsonPrimitive)?.content?.toIntOrNull(), count = (output["rows"] as? JsonPrimitive)?.content?.toIntOrNull())
        // Do not turn a transient failure into a long failure cache.
        if (!empty && tool.cacheMinutes > 0) {
            if (results.size >= 32) results.entries.minByOrNull { it.value.at }?.let { results.remove(it.key) }
            results[key] = Cached(result, at)
        }
        result
    }
}
