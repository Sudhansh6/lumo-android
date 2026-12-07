package com.sudhansh6.lumo

enum class InterfaceTilePresentation { ACTION, TOGGLE, SLIDER, GROUP, INDICATOR }

data class InterfaceTileDefinition(
    val kind: UiTileKind,
    val label: String,
    val presentation: InterfaceTilePresentation,
    /** The name under a shortcut circle, short enough for its slot; the editor and Ask use [label]. */
    val short: String = label
) {
    val parameter: UiTileParameter? get() = kind.parameter
}

/** What makes two shortcuts the same control: one per app, web page, Lumo place, timer length or kind. */
internal fun UiTile.shortcutKey(): String = when (kind) {
    UiTileKind.APP_SHORTCUT -> "app:$packageName"
    UiTileKind.WEB_SHORTCUT -> "web:$url"
    UiTileKind.LUMO_ACTION -> "lumo:$actionId"
    UiTileKind.TIMER -> "timer:$seconds"
    else -> kind.name
}

/**
 * Adds [tile] with a phone-made stable ID (neither the editor nor the model can collide with one), or
 * returns the list unchanged when the same control is already there: a user-built list never duplicates.
 */
internal fun List<UiTile>.addShortcut(tile: UiTile, at: Int? = null): List<UiTile> {
    if (any { it.shortcutKey() == tile.shortcutKey() }) return this
    val root = tile.kind.name.lowercase()
    val id = generateSequence(1) { it + 1 }.map { "$root-$it" }.first { candidate -> none { it.id == candidate } }
    val added = this + tile.copy(id = id)
    return if (at == null) added else added.moveShortcut(id, at)
}

/** Moves a shortcut to position [to] among the shortcuts; the fixed sentence/field entries keep their places. */
internal fun List<UiTile>.moveShortcut(id: String, to: Int): List<UiTile> {
    val slots = indices.filter { ControlPlacement.slot(this[it].kind) == ControlSlot.SHORTCUT }
    val order = slots.map { this[it] }.toMutableList()
    val from = order.indexOfFirst { it.id == id }
    if (from < 0) return this
    order.add(to.coerceIn(0, order.lastIndex), order.removeAt(from))
    return toMutableList().apply { slots.forEachIndexed { i, slot -> this[slot] = order[i] } }
}

/**
 * The controls the editor offers to add: every shortcut not already in [tiles]. Apps and web pages are
 * chosen in a picker, so they're not listed here; a timer is offered at its usual five minutes.
 */
internal fun addableShortcuts(tiles: List<UiTile>): List<UiTile> {
    val fixed = InterfaceTileCatalog.entries.filter { ControlPlacement.slot(it.kind) == ControlSlot.SHORTCUT && it.parameter == null }
        .map { UiTile(it.kind.name.lowercase(), it.kind) }
    val places = UiDestination.entries.filter { it != UiDestination.NONE }.map { UiTile("lumo", UiTileKind.LUMO_ACTION, actionId = it) }
    val present = tiles.map { it.shortcutKey() }.toSet()
    return (fixed + UiTile("timer", UiTileKind.TIMER, seconds = DEFAULT_TIMER_SECONDS) + places).filter { it.shortcutKey() !in present }
}

internal const val DEFAULT_TIMER_SECONDS = 300

object InterfaceTileCatalog {
    val entries: List<InterfaceTileDefinition> = UiTileKind.entries.map(::definition)

    operator fun get(kind: UiTileKind): InterfaceTileDefinition = entries[kind.ordinal]

    private fun definition(kind: UiTileKind): InterfaceTileDefinition {
        val (label, presentation) = when (kind) {
            UiTileKind.CONNECTIVITY -> "Connectivity" to InterfaceTilePresentation.GROUP
            UiTileKind.WIFI -> "Wi-Fi" to InterfaceTilePresentation.ACTION
            UiTileKind.HOTSPOT -> "Hotspot" to InterfaceTilePresentation.ACTION
            UiTileKind.MOBILE_DATA -> "Mobile data" to InterfaceTilePresentation.ACTION
            UiTileKind.AIRPLANE -> "Airplane mode" to InterfaceTilePresentation.ACTION
            UiTileKind.BLUETOOTH -> "Bluetooth" to InterfaceTilePresentation.ACTION
            UiTileKind.FLASHLIGHT -> "Flashlight" to InterfaceTilePresentation.TOGGLE
            UiTileKind.SILENT -> "Silent" to InterfaceTilePresentation.TOGGLE
            UiTileKind.DND -> "Do not disturb" to InterfaceTilePresentation.TOGGLE
            UiTileKind.ROTATION_LOCK -> "Rotation lock" to InterfaceTilePresentation.TOGGLE
            UiTileKind.BATTERY -> "Battery" to InterfaceTilePresentation.INDICATOR
            UiTileKind.BRIGHTNESS -> "Brightness" to InterfaceTilePresentation.SLIDER
            UiTileKind.VOLUME -> "Volume" to InterfaceTilePresentation.SLIDER
            UiTileKind.TIMER -> "Timer" to InterfaceTilePresentation.ACTION
            UiTileKind.CAMERA -> "Camera" to InterfaceTilePresentation.ACTION
            UiTileKind.VOICE_NOTE -> "Voice note" to InterfaceTilePresentation.ACTION
            UiTileKind.VIDEO_NOTE -> "Video note" to InterfaceTilePresentation.ACTION
            UiTileKind.APP_SHORTCUT -> "App shortcut" to InterfaceTilePresentation.ACTION
            UiTileKind.WEB_SHORTCUT -> "Web shortcut" to InterfaceTilePresentation.ACTION
            UiTileKind.LUMO_ACTION -> "Lumo shortcut" to InterfaceTilePresentation.ACTION
        }
        val short = when (kind) {
            UiTileKind.MOBILE_DATA -> "Data"
            UiTileKind.AIRPLANE -> "Airplane"
            UiTileKind.FLASHLIGHT -> "Torch"
            UiTileKind.ROTATION_LOCK -> "Rotate"
            UiTileKind.VOICE_NOTE -> "Voice"
            UiTileKind.VIDEO_NOTE -> "Video"
            else -> label
        }
        return InterfaceTileDefinition(kind, label, presentation, short)
    }
}
