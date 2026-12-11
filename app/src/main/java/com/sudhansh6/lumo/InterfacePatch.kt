package com.sudhansh6.lumo

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** A bounded JSON Patch subset. A patch is evaluated on a copy, never on live shell state. */
internal object InterfacePatch {
    private val json = Json { encodeDefaults = true }
    private val sections = setOf("controlCenter", "homeSections", "notificationRules", "gestures", "accent", "statusRow",
        "pinnedShortcuts", "skills", "homePlace", "focusAutoCollect", "notificationDetailMode", "homePage", "launcherQueries", "searchRanking", "homeSignalPolicy", "authoredConnectors", "messageReaders", "sourcePresentation", "nativeNoticeWorkflows")
    private val itemFields = mapOf(
        "controlCenter" to setOf("id", "kind", "size", "package", "url", "actionId", "seconds"),
        "homeSections" to setOf("id", "visible"),
        "skills" to setOf("id", "label", "match", "when", "show", "group", "into", "until", "run", "enabled", "ask"),
        "pinnedShortcuts" to setOf("id", "package", "url", "actionId", "label")
    )
    private val gestureFields = setOf("swipeLeft", "swipeRight", "swipeUp", "sideKeySingle", "sideKeyDouble")
    private val indexToken = Regex("0|[1-9][0-9]{0,4}")
    private val invalidEscape = Regex("~(?![01])")

    fun encode(config: UiConfig): JsonObject = json.encodeToJsonElement(UiConfig.serializer(), config) as JsonObject

    fun apply(config: UiConfig, patch: JsonArray): UiConfig {
        require(patch.size in 1..32) { "Use 1–32 patch operations." }
        checkBudget(patch)
        val result = patch.foldIndexed<JsonElement, JsonElement>(encode(config)) { index, document, operation ->
            try {
                applyOperation(document, operation as? JsonObject ?: throw IllegalArgumentException("Expected an object."))
            } catch (invalid: IllegalArgumentException) {
                throw IllegalArgumentException("Operation ${index + 1}: ${invalid.message}")
            }
        }
        val candidate = try {
            json.decodeFromJsonElement(UiConfig.serializer(), result)
        } catch (_: SerializationException) {
            throw IllegalArgumentException("Invalid value or object field. Use get_interface and the documented UiConfig types and enum values.")
        }
        require(sameJsonTypes(result, encode(candidate))) {
            "Invalid value type. Use JSON numbers and booleans without quotes and quote enum values."
        }
        return candidate // UiConfigStore validates and normalizes at the atomic commit boundary.
    }

    private fun applyOperation(root: JsonElement, operation: JsonObject): JsonElement {
        val verb = operation.string("op")
        val expected = when (verb) {
            "add", "replace", "test" -> setOf("op", "path", "value")
            "remove" -> setOf("op", "path")
            "move" -> setOf("op", "path", "from")
            else -> throw IllegalArgumentException("Supported ops: add, remove, replace, move, test.")
        }
        require(operation.keys == expected) { "The operation must contain exactly ${expected.joinToString()}." }
        val path = readPath(operation.string("path"))
        val value = operation["value"]
        return when (verb) {
            "add" -> edit(root, path, Edit.ADD, value)
            "replace" -> edit(root, path, Edit.REPLACE, value)
            "remove" -> remove(root, path)
            "test" -> root.also { require(read(root, path) == value) { "Test failed; read the current configuration and retry." } }
            else -> {
                val from = readPath(operation.string("from"))
                require(from.size >= 2) { "Cannot move a top-level UiConfig field." }
                val moved = read(root, from)
                if (from == path) root else edit(remove(root, from), path, Edit.ADD, moved)
            }
        }
    }

    private fun readPath(pointer: String): List<String> {
        require(pointer.startsWith('/') && pointer.length <= 256) { "Use a JSON Pointer such as /controlCenter/0/size." }
        val tokens = pointer.drop(1).split('/').map { token ->
            require(!invalidEscape.containsMatchIn(token)) { "JSON Pointer escapes must be ~0 or ~1." }
            token.replace("~1", "/").replace("~0", "~")
        }
        val field = tokens.first()
        require(field in sections) { "Unknown path. Top-level fields: ${sections.joinToString()}." }
        if (tokens.size == 1) return tokens
        val member = tokens[1]
        val index = member == "-" || indexToken.matches(member)
        val valid = when (field) {
            "controlCenter", "homeSections", "pinnedShortcuts", "skills" -> index &&
                (tokens.size == 2 || tokens.size == 3 && member != "-" && tokens[2] in itemFields.getValue(field))
            "statusRow" -> tokens.size == 2 && index
            "notificationRules" -> tokens.size == 2 && member.isNotBlank() && '/' !in member && '~' !in member
            "gestures" -> tokens.size == 2 && member in gestureFields
            "homePage" -> tokens.size == 2 && member in setOf("layout", "query")
            "nativeNoticeWorkflows" -> tokens.size == 2 && NativeNoticeWorkflow.validPackage(member)
            "sourcePresentation" -> tokens.size == 2 && SourcePresentation.validKey(member)
            "searchRanking" -> tokens.size == 2 && member in setOf("openBoost", "agentBoost", "ignorePenalty", "meaningShare", "halfLifeDays") ||
                tokens.size == 3 && member == "halfLifeDays" && Regex("[a-z_]{1,24}").matches(tokens[2])
            else -> false
        }
        require(valid) { "Unknown path under /$field. Use the fields and array indexes from get_interface." }
        return tokens
    }

    private fun read(node: JsonElement, path: List<String>): JsonElement {
        val key = path.first()
        val child = when (node) {
            is JsonObject -> node[key] ?: missing()
            is JsonArray -> node[arrayIndex(node, key, append = false)]
            else -> missing()
        }
        return if (path.size == 1) child else read(child, path.drop(1))
    }

    private fun remove(root: JsonElement, path: List<String>): JsonElement {
        require(path.size > 1) { "Do not remove a top-level field; replace it with an allowed value." }
        return edit(root, path, Edit.REMOVE, null)
    }

    private fun edit(node: JsonElement, path: List<String>, change: Edit, value: JsonElement?): JsonElement {
        val key = path.first()
        val leaf = path.size == 1
        return when (node) {
            is JsonObject -> JsonObject(node.toMutableMap().apply {
                if (!leaf) put(key, edit(get(key) ?: missing(), path.drop(1), change, value))
                else {
                    if (change != Edit.ADD && !containsKey(key)) missing()
                    if (change == Edit.REMOVE) remove(key) else put(key, requireNotNull(value))
                }
            })
            is JsonArray -> JsonArray(node.toMutableList().apply {
                val at = arrayIndex(node, key, append = leaf && change == Edit.ADD)
                if (!leaf) set(at, edit(get(at), path.drop(1), change, value))
                else when (change) {
                    Edit.ADD -> add(at, requireNotNull(value))
                    Edit.REPLACE -> set(at, requireNotNull(value))
                    Edit.REMOVE -> removeAt(at)
                }
            })
            else -> missing()
        }
    }

    private fun arrayIndex(array: JsonArray, key: String, append: Boolean): Int {
        if (append && key == "-") return array.size
        val at = key.toIntOrNull() ?: missing()
        require(at >= 0 && (at < array.size || append && at == array.size)) {
            "Array index is out of range. Read the current interface; use - only to append."
        }
        return at
    }

    private fun checkBudget(patch: JsonArray) {
        var remaining = 32_768
        fun visit(value: JsonElement, depth: Int) {
            // A valid skill can contain two levels of negative match clauses plus their fields.
            require(depth <= 11 && --remaining >= 0) { "Patch is too large or deeply nested." }
            when (value) {
                is JsonObject -> value.forEach { (key, child) -> remaining -= key.length; visit(child, depth + 1) }
                is JsonArray -> value.forEach { child -> visit(child, depth + 1) }
                is JsonPrimitive -> remaining -= value.content.length
            }
            require(remaining >= 0) { "Patch is too large or deeply nested." }
        }
        visit(patch, 0)
    }

    // kotlinx.serialization may coerce some quoted scalars. Check supplied types against their canonical representation.
    private fun sameJsonTypes(value: JsonElement, canonical: JsonElement): Boolean = when (value) {
        is JsonObject -> canonical is JsonObject && value.all { (key, child) -> canonical[key]?.let { sameJsonTypes(child, it) } == true }
        is JsonArray -> canonical is JsonArray && value.size == canonical.size && value.indices.all { sameJsonTypes(value[it], canonical[it]) }
        JsonNull -> canonical == JsonNull
        is JsonPrimitive -> canonical is JsonPrimitive && canonical != JsonNull && value.isString == canonical.isString
    }

    private fun missing(): Nothing = throw IllegalArgumentException("Path does not exist. Read the current interface and check indexes and fields.")
    private enum class Edit { ADD, REMOVE, REPLACE }
}

internal fun JsonObject.string(key: String): String = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content
    ?: throw IllegalArgumentException("$key must be a string.")
