package com.sudhansh6.lumo

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.put

/** Ask's model understands the request; this file resolves only its fixed, typed proposal locally. */
internal class ControlEdits(private val apps: () -> List<App>) : AskPreview {
    data class App(val label: String, val packageName: String)

    @Serializable
    private data class Edit(
        val op: String,
        val kind: UiTileKind,
        val app: String? = null,
        @SerialName("package") val packageName: String? = null,
        val url: String? = null,
        val actionId: UiDestination? = null,
        val seconds: Int? = null,
        val position: String? = null,
        val anchor: UiTileKind? = null
    )

    override val tool = AiTool("preview_control_edit", "Propose one Control shortcut edit for review. Never runs a control or saves a change.",
        Json.parseToJsonElement("""{"type":"object","required":["op","kind"],"properties":{
          "op":{"type":"string","enum":["add","remove","move"]},
          "kind":{"type":"string","enum":[${UiTileKind.entries.joinToString { Json.encodeToString(UiTileKind.serializer(), it) }}]},
          "app":{"type":"string","description":"Exact installed app name supplied by the user; resolved only on the phone."},
          "package":{"type":"string"},"url":{"type":"string"},"seconds":{"type":"integer"},
          "actionId":{"type":"string","enum":[${UiDestination.entries.filter { it != UiDestination.NONE }.joinToString { Json.encodeToString(UiDestination.serializer(), it) }}]},
          "position":{"type":"string","enum":["first","last","before","after"]},
          "anchor":{"type":"string","description":"Tile kind for before/after; must identify one saved shortcut."}
        },"additionalProperties":false}""") as JsonObject)

    override val instructions = """
        For a user request to add, remove, reorder or change a Control shortcut, call preview_control_edit once; understand meaning, never match keywords. Do not call it for questions about controls or to switch hardware on/off. Use add/remove/move. Optional position is first/last/before/after, with anchor = a tile kind for before/after. App targets use the user's exact app name; never invent packages or URLs. A timer uses seconds. Lumo shortcuts use actionId. The phone resolves the current config locally; it is not sent to you. Multiple matching shortcuts require the in-panel editor. No proposal is applied until the user taps Apply. Hotspot, mobile_data and airplane are supported shortcuts opening Android's own screens, not direct switches. Connectivity, wifi, bluetooth, silent, dnd and battery are fixed in the state line; brightness and volume are fixed fields. Do not invent modes or unsupported tile kinds.
    """

    override fun reply(args: JsonObject, config: UiConfig): AskProtocol.Reply = try {
        val edit = Json.decodeFromJsonElement<Edit>(args)
        require(edit.op in setOf("add", "remove", "move") && (edit.position == null || edit.op != "remove"))
        val definition = InterfaceTileCatalog[edit.kind]
        if (ControlPlacement.slot(edit.kind) != ControlSlot.SHORTCUT) {
            AskProtocol.Reply("${definition.label} is already in Lumo Control's ${if (ControlPlacement.slot(edit.kind) == ControlSlot.FIELD) "fields" else "state line"}. Nothing changed." + (ControlPlacement.limit(edit.kind)?.let { " $it." } ?: ""), null)
        } else {
            val pkg = if (edit.kind == UiTileKind.APP_SHORTCUT) apps().filter {
                if (edit.app != null) it.label.equals(edit.app, ignoreCase = true) else it.packageName == edit.packageName
            }.distinctBy { it.packageName }.single().packageName else null
            val tiles = config.controlCenter
            val matches = tiles.filter { it.kind == edit.kind && (pkg == null || it.packageName == pkg) &&
                (edit.url == null || it.url == edit.url) && (edit.actionId == null || it.actionId == edit.actionId) &&
                (edit.seconds == null || it.seconds == edit.seconds) }
            val target = if (edit.op == "add") UiConfigValidator.normalizeTile(UiTile("control", edit.kind,
                packageName = pkg, url = edit.url, actionId = edit.actionId, seconds = edit.seconds)) else matches.single()
            var next = when (edit.op) {
                "add" -> { require(tiles.size < UiConfigValidator.MAX_TILES); tiles.addShortcut(target) }
                "remove" -> tiles.filterNot { it.id == target.id }
                else -> tiles
            }
            if (edit.op == "move" || edit.position != null) {
                // Adding a control that's already there (never duplicated) places the existing one.
                val moving = if (edit.op == "add") next.first { it.shortcutKey() == target.shortcutKey() } else target
                val rest = next.filterNot { it.id == moving.id }
                val shortcuts = rest.filter { ControlPlacement.slot(it.kind) == ControlSlot.SHORTCUT }
                val index = when (edit.position) {
                    "first" -> rest.indexOfFirst { ControlPlacement.slot(it.kind) == ControlSlot.SHORTCUT }.let { if (it < 0) rest.size else it }
                    "last" -> rest.size
                    "before", "after" -> rest.indexOf(shortcuts.single { it.kind == edit.anchor }) + if (edit.position == "after") 1 else 0
                    else -> error("Choose a position")
                }
                next = rest.toMutableList().apply { add(index, moving) }
            }
            val normalized = UiConfigValidator.normalize(config.copy(controlCenter = next))
            if (normalized == config) AskProtocol.Reply("The controls already match. Nothing changed.", null)
            else AskProtocol.Reply("Review this control change.", null, buildJsonObject {
                put("summary", "Updated ${definition.label} in controls")
                put("patch", buildJsonArray { add(buildJsonObject {
                    put("op", "replace"); put("path", "/controlCenter"); put("value", InterfacePatch.encode(normalized).getValue("controlCenter"))
                }) })
            })
        }
    } catch (_: IllegalArgumentException) { unsupported() }
      catch (_: NoSuchElementException) { unsupported() }
      catch (_: IllegalStateException) { unsupported() }

    private fun unsupported() = AskProtocol.Reply("Couldn't identify one supported control change. Use Edit in Controls. Nothing changed.", null)
}
