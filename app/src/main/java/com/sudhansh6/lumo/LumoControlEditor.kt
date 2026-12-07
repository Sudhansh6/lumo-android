package com.sudhansh6.lumo

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateIntOffsetAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.add
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.round
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Lumo Control's one editor, like Android's Quick Settings editor: the user's controls in order (hold and
 * drag to reorder; drag out or tap to remove), then "Hold and drag to add" with only what isn't there yet
 * (at most one shortcut per app), and Reset. Same shade and change line; every edit saves through the
 * shade's one config writer, so each one has Undo.
 */
@Composable
internal fun LumoControlEditor(
    tiles: List<UiTile>,
    input: DockedInputState,
    onChange: ((List<UiTile>) -> List<UiTile>, String) -> Unit,
    onClose: () -> Unit,
    footer: @Composable () -> Unit,
    modifier: Modifier = Modifier
) {
    var picking by remember { mutableStateOf<UiTileKind?>(null) } // APP_SHORTCUT or WEB_SHORTCUT
    var url by remember { mutableStateOf("") }
    var appQuery by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    val shortcuts = remember(tiles) { utilityTiles(tiles) }
    val addable = remember(tiles) { addableShortcuts(tiles) + Pickers }
    val apps = remember(shortcuts) { appGlyphs(context, shortcuts) }
    fun label(tile: UiTile) = utilityLabel(tile, tile.appPackage()?.let { apps[it]?.label })

    fun add(tile: UiTile, at: Int? = null) {
        if (tiles.size >= UiConfigValidator.MAX_TILES) { error = "Remove a control before adding another."; return }
        val valid = try { UiConfigValidator.normalizeTile(tile) } catch (_: IllegalArgumentException) {
            error = if (tile.kind == UiTileKind.WEB_SHORTCUT) "Use an HTTPS address without a query or fragment." else "Couldn't add that control."
            return
        }
        onChange({ it.addShortcut(valid, at) }, "Added ${label(valid)}")
        input.dismiss()
        picking = null
        error = null
        url = ""
        appQuery = ""
    }
    val back = { input.dismiss(); error = null; picking = null; appQuery = "" }

    Column(modifier.padding(top = LocalStatusInset.current)) {
        PageBar(onBack = { input.dismiss(); onClose() }, Modifier.padding(end = LumoSpace.compact),
            title = if (picking == UiTileKind.APP_SHORTCUT) "Add an app" else "Edit controls") {
            ArrangeAction("Reset") { onChange({ UiConfig().controlCenter }, "Reset controls") }
        }
        // The app list and web address are one step in: Back returns to the board, not out of the editor.
        BackHandler(enabled = picking != null, onBack = back)
        if (picking == UiTileKind.APP_SHORTCUT) {
            AppPicker(shortcuts.mapNotNull { it.appPackage() }.toSet(), appQuery, Modifier.weight(1f)) { pkg ->
                add(UiTile("app", UiTileKind.APP_SHORTCUT, packageName = pkg))
            }
        } else {
            TileBoard(shortcuts, addable, apps, ::label, Modifier.weight(1f),
                onAdd = { tile, at -> if (tile in Pickers) { picking = tile.kind; error = null } else add(tile, at) },
                onRemove = { tile -> onChange({ list -> list.filterNot { it.id == tile.id } }, "Removed ${label(tile)}") },
                onMove = { tile, to -> onChange({ it.moveShortcut(tile.id, to) }, "Moved ${label(tile)}") })
        }
        error?.let { Text(it, Modifier.padding(horizontal = LumoSpace.inset), style = LumoType.footnote, color = LumoPalette.Danger) }
        footer()
        if (picking == UiTileKind.APP_SHORTCUT) {
            DockedInput(value = appQuery, onValueChange = { appQuery = it }, onSubmit = { input.dismiss() }, state = input, placeholder = "Find an app")
        } else if (picking == UiTileKind.WEB_SHORTCUT) {
            val submit = { add(UiTile("web", UiTileKind.WEB_SHORTCUT, url = url.trim())) }
            DockedInput(
                value = url, onValueChange = { url = it }, onSubmit = submit, state = input, placeholder = "https://example.com",
                trailing = { LumoComponents.PillButton("Add", LumoComponents.PillVariant.Quiet, onClick = submit) }
            )
        } else {
            // The same resting margin the docked input keeps when it's down.
            Spacer(Modifier.windowInsetsBottomHeight(BottomEdge.add(WindowInsets(bottom = LumoSpace.compact))))
        }
    }
}

/** "App" and "Website" open a picker instead of adding directly; they're always offered. */
private val Pickers = listOf(UiTile("app", UiTileKind.APP_SHORTCUT), UiTile("web", UiTileKind.WEB_SHORTCUT))

private const val Columns = 4

/** The tile being dragged: where it came from and the finger, in board coordinates. */
private class TileDrag(val tile: UiTile, val fromAdded: Boolean, val grab: Offset, start: Offset) {
    var pointer by mutableStateOf(start)
}

/**
 * Both grids are laid out arithmetically (fixed cells, [Columns] wide), so a drag needs no per-tile
 * measurement: the finger's cell in the top grid is the drop slot. Outside it, a dragged control is removed.
 */
@Composable
private fun TileBoard(
    shortcuts: List<UiTile>,
    addable: List<UiTile>,
    apps: Map<String, AppGlyph>,
    label: (UiTile) -> String,
    modifier: Modifier,
    onAdd: (UiTile, Int?) -> Unit,
    onRemove: (UiTile) -> Unit,
    onMove: (UiTile, Int) -> Unit
) {
    var drag by remember { mutableStateOf<TileDrag?>(null) }
    var board by remember { mutableStateOf(Offset.Zero) }
    var addedGrid by remember { mutableStateOf(Offset.Zero) }
    var addableGrid by remember { mutableStateOf(Offset.Zero) }
    val haptics = LocalHapticFeedback.current
    val density = LocalDensity.current
    BoxWithConstraints(modifier.fillMaxWidth().onGloballyPositioned { board = it.positionInRoot() }) {
        val cellWidth = (maxWidth - LumoSpace.inset * 2) / Columns
        val cell = with(density) { Offset(cellWidth.toPx(), CellHeight.toPx()) }
        fun origin(grid: Offset, index: Int) = grid - board + Offset(index % Columns * cell.x, index / Columns * cell.y)
        // The slot under the finger among the user's controls (the dragged one left out), or null outside them.
        fun slotAt(pointer: Offset, count: Int): Int? {
            val local = pointer - (addedGrid - board)
            val rows = count / Columns + 1
            if (local.x !in 0f..cell.x * Columns || local.y !in -cell.y / 2..rows * cell.y + cell.y / 2) return null
            val slot = (local.y / cell.y).toInt().coerceIn(0, rows - 1) * Columns + (local.x / cell.x).toInt().coerceIn(0, Columns - 1)
            return slot.coerceAtMost(count)
        }
        val current = drag
        val rest = if (current?.fromAdded == true) shortcuts.filterNot { it.id == current.tile.id } else shortcuts
        val hover = current?.let { slotAt(it.pointer, rest.size) }
        // While dragging, the grid previews the result: the dragged tile's gap moves with the finger. A
        // control dragged out keeps a gap at the end, so its cell (and its gesture) stays composed.
        val preview = when {
            current == null -> rest
            hover != null -> rest.toMutableList().apply { add(hover, current.tile) }
            current.fromAdded -> rest + current.tile
            else -> rest
        }
        // Keyed on the lists, not on the cell's place, so a cell moving in the preview keeps its drag.
        fun Modifier.draggable(tile: UiTile, fromAdded: Boolean) = pointerInput(tile, fromAdded, shortcuts, addable, cell) {
            detectDragGesturesAfterLongPress(
                onDragStart = { at ->
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    val start = if (fromAdded) origin(addedGrid, shortcuts.indexOfFirst { it.id == tile.id }) else origin(addableGrid, addable.indexOf(tile))
                    drag = TileDrag(tile, fromAdded, at, start + at)
                },
                onDrag = { change, amount -> change.consume(); drag?.let { it.pointer += amount } },
                onDragEnd = {
                    val done = drag ?: return@detectDragGesturesAfterLongPress
                    drag = null
                    val slot = slotAt(done.pointer, if (fromAdded) shortcuts.size - 1 else shortcuts.size)
                    when {
                        !fromAdded -> if (slot != null) onAdd(tile, slot)
                        slot == null -> onRemove(tile)
                        slot != shortcuts.indexOfFirst { it.id == tile.id } -> onMove(tile, slot)
                    }
                },
                onDragCancel = { drag = null }
            )
        }

        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(LumoSpace.compact)) {
            Text("Hold and drag to reorder. Tap or drag out to remove.", Modifier.padding(horizontal = LumoSpace.inset), style = LumoType.footnote, color = LumoPalette.Label2)
            TileGrid(preview, cell, onPlaced = { addedGrid = it }, empty = "Drag controls here") { tile ->
                TileCell(tile, apps, label(tile), cellWidth, hidden = tile == current?.tile,
                    Modifier.draggable(tile, fromAdded = true), onClickLabel = "Remove") { onRemove(tile) }
            }
            Text("Hold and drag to add", Modifier.padding(start = LumoSpace.inset, end = LumoSpace.inset, top = LumoSpace.section),
                style = LumoType.footnote, color = LumoPalette.Label2)
            TileGrid(addable, cell, onPlaced = { addableGrid = it }, empty = null) { tile ->
                TileCell(tile, apps, label(tile), cellWidth, hidden = current?.fromAdded == false && current.tile == tile,
                    if (tile in Pickers) Modifier else Modifier.draggable(tile, fromAdded = false), onClickLabel = "Add") { onAdd(tile, null) }
            }
        }
        // The dragged tile follows the finger above both grids.
        current?.let {
            Box(Modifier.offset { (it.pointer - it.grab).round() }) {
                TileCell(it.tile, apps, label(it.tile), cellWidth, hidden = false, Modifier, onClickLabel = null) {}
            }
        }
    }
}

/** Cells placed by index in one parent and keyed by control, so a reorder slides a cell instead of rebuilding it. */
@Composable
private fun TileGrid(tiles: List<UiTile>, cell: Offset, onPlaced: (Offset) -> Unit, empty: String?, content: @Composable (UiTile) -> Unit) {
    val rows = ((tiles.size + Columns - 1) / Columns).coerceAtLeast(1)
    Box(Modifier.fillMaxWidth().padding(horizontal = LumoSpace.inset).height(CellHeight * rows).onGloballyPositioned { onPlaced(it.positionInRoot()) }) {
        if (tiles.isEmpty() && empty != null) Text(empty, Modifier.align(Alignment.Center), style = LumoType.subhead, color = LumoPalette.Label3)
        tiles.forEachIndexed { index, tile ->
            key(tile.shortcutKey()) {
                val place by animateIntOffsetAsState(Offset(index % Columns * cell.x, index / Columns * cell.y).round(), label = "cell")
                Box(Modifier.offset { place }) { content(tile) }
            }
        }
    }
}

@Composable
private fun TileCell(tile: UiTile, apps: Map<String, AppGlyph>, label: String, cellWidth: Dp, hidden: Boolean, drag: Modifier, onClickLabel: String?, onClick: () -> Unit) {
    Column(
        Modifier.size(cellWidth, CellHeight).alpha(if (hidden) 0f else 1f).then(drag)
            .clickable(enabled = onClickLabel != null, onClickLabel = onClickLabel?.let { "$it $label" }, onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        UtilityGlyph(tile, tile.appPackage()?.let { apps[it] }, label)
    }
}

/** A cell: the 48 dp glyph, its caption, and room between rows. */
private val CellHeight = UtilityCircle + LumoSpace.section

/** Apps not in controls yet, one row per app. */
@Composable
private fun AppPicker(added: Set<String>, query: String, modifier: Modifier, onPick: (String) -> Unit) {
    val context = LocalContext.current
    var choices by remember { mutableStateOf<List<Pair<String, String>>?>(null) }
    val appVersion by SearchRepository.appChanges.collectAsState()
    LaunchedEffect(added, query, appVersion) {
        choices = appChoices(context, query).mapNotNull { hit -> SearchRepository.appComponent(hit)?.packageName?.let { it to hit.title } }
            .filter { it.first !in added }.distinctBy { it.first }
    }
    LazyColumn(modifier, contentPadding = PaddingValues(horizontal = LumoSpace.inset), verticalArrangement = Arrangement.spacedBy(LumoSpace.tight)) {
        val list = choices
        when {
            list == null -> item { Text("Loading apps\u2026", style = LumoType.subhead, color = LumoPalette.Label2) }
            list.isEmpty() -> item { Text(if (query.isBlank()) "Every app is already in controls." else "No matching apps.", style = LumoType.subhead, color = LumoPalette.Label2) }
            else -> items(list, key = { it.first }) { (pkg, title) -> LumoComponents.ListRow(title, onClick = { onPick(pkg) }) }
        }
    }
}

/** The one seam for the app list behind "App" (Intent swaps in `SearchRepository.appChoices(context, query)`). */
private suspend fun appChoices(context: Context, query: String) = withContext(Dispatchers.IO) { SearchRepository.appChoices(context, query) }
