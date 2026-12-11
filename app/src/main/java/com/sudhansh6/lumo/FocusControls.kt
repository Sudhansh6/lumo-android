package com.sudhansh6.lumo

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A Focus's one ⋯: the scope control first (enter it, or exit when Home already shows it), then its settings. */
internal enum class FocusOption(val label: String) {
    ENTER("Show on Home"), EXIT("Exit focus"), NAME("Edit name"), INCLUDES("What it includes"),
    PIN("Pin"), UNPIN("Unpin"), DELETE("Delete");

    companion object {
        fun rows(focus: Focus, active: Boolean) =
            listOf(if (active) EXIT else ENTER, NAME, INCLUDES, if (focus.pinned) UNPIN else PIN, DELETE)
    }
}

/** Web cards only request this native surface; they cannot perform its mutations. */
internal object FocusControls {
    private val selected = MutableStateFlow<String?>(null)
    val requests = selected.asStateFlow()

    fun open(context: Context, id: String) {
        if (FocusRuntime.unlocked(context) && FocusStore.list(context).any { it.id == id }) selected.value = id
    }
    fun close() { selected.value = null }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FocusOptionsSheet() {
    val id by FocusControls.requests.collectAsState()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val requestedId = id ?: return
    val focus = remember(requestedId) { FocusStore.list(context).firstOrNull { it.id == requestedId } } ?: return
    val active by FocusRuntime.active.collectAsState()
    val includes = remember(requestedId) { FocusRuntime.models.value[requestedId]?.profile?.editText().orEmpty() }
    var committing by remember(requestedId) { mutableStateOf(false) }
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    fun commit(block: suspend () -> Unit) {
        if (committing) return
        committing = true
        scope.launch {
            sheet.hide()
            FocusControls.close()
            if (FocusRuntime.unlocked(context)) block()
        }
    }
    ModalBottomSheet(onDismissRequest = FocusControls::close, sheetState = sheet,
        shape = RoundedCornerShape(topStart = LumoRadii.sheet, topEnd = LumoRadii.sheet),
        containerColor = LumoPalette.Elevated, scrimColor = LumoPalette.Scrim, tonalElevation = 0.dp, dragHandle = null) {
        LumoComponents.Sheet {
            Box(Modifier.fillMaxWidth().padding(bottom = LumoSpace.small), contentAlignment = Alignment.Center) {
                Box(Modifier.size(GrabberSize).clip(CircleShape).background(LumoPalette.Label3))
            }
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(LumoSpace.compact)) {
                Text(focus.title, style = LumoType.title2, color = LumoPalette.Label)
                LumoComponents.InsetGroup {
                    val rows = FocusOption.rows(focus, active == focus.id)
                    rows.forEachIndexed { index, action ->
                        LumoComponents.ListRow(action.label, divider = index < rows.lastIndex,
                            subtitle = when (action) {
                                FocusOption.ENTER -> "Home shows only what belongs to it"
                                FocusOption.INCLUDES -> includes.ifBlank { "Topics, people and places it gathers from" }
                                else -> null
                            },
                            titleColor = if (action == FocusOption.DELETE) LumoPalette.Danger else LumoPalette.Label,
                            onClick = {
                                when (action) {
                                    FocusOption.ENTER -> commit { FocusLink.provider?.open(context, focus.id) }
                                    FocusOption.EXIT -> commit { FocusRuntime.exit() }
                                    FocusOption.NAME -> commit { HomeEditor.open(HomeEdit.FocusDetail(focus, FocusField.NAME, focus.title)) }
                                    FocusOption.INCLUDES -> commit { HomeEditor.open(HomeEdit.FocusDetail(focus, FocusField.INCLUDES, includes)) }
                                    FocusOption.PIN, FocusOption.UNPIN -> commit { withContext(Dispatchers.IO) { FocusStore.setPinned(context, focus, action == FocusOption.PIN) } }
                                    FocusOption.DELETE -> commit {
                                        if (active == focus.id) FocusRuntime.exit()
                                        withContext(Dispatchers.IO) { FocusStore.deleteWithUndo(context, focus.id, expectedTitle = focus.title) }
                                    }
                                }
                            })
                    }
                }
            }
        }
    }
}

@Composable
internal fun AskFocusCard(turnId: Long, session: AskSession) {
    val inset = Modifier.padding(horizontal = LumoSpace.inset, vertical = LumoSpace.compact)
    when (val action = session.focusAction(turnId)) {
        is AskFocus.Step.Choose -> Column(inset, verticalArrangement = Arrangement.spacedBy(LumoSpace.compact)) {
            Text(if (action.first == null) "Which focus did you mean?" else "Which focus should merge into ${action.first.title}?",
                style = LumoType.body, color = LumoPalette.Label)
            LumoComponents.InsetGroup {
                action.candidates.forEachIndexed { index, focus ->
                    LumoComponents.ListRow(focus.title, divider = index < action.candidates.lastIndex,
                        enabled = !session.busy, onClick = { session.chooseFocus(turnId, focus.id) })
                }
            }
        }
        is AskFocus.Step.ConfirmTrip -> LumoComponents.InsetGroup(inset) {
            Text("Create “${action.title}”?\n${action.scope.destination} · ${action.scope.start} to ${action.scope.end}",
                Modifier.padding(LumoSpace.inset), style = LumoType.body, color = LumoPalette.Label)
            LumoComponents.ListRow("Create trip focus", divider = true, enabled = !session.busy,
                onClick = { session.confirmTripFocus(turnId) })
            LumoComponents.ListRow("Cancel", onClick = { session.cancelFocusAction(turnId) })
        }
        is AskFocus.Step.ConfirmDelete -> LumoComponents.InsetGroup(inset) {
            Text("Delete “${action.focus.title}”?", Modifier.padding(LumoSpace.inset), style = LumoType.body, color = LumoPalette.Label)
            LumoComponents.ListRow("Delete", titleColor = LumoPalette.Danger, divider = true, enabled = !session.busy,
                onClick = { session.confirmFocusDelete(turnId) })
            LumoComponents.ListRow("Cancel", onClick = { session.cancelFocusAction(turnId) })
        }
        is AskFocus.Step.Undo -> {
            val pending by FocusStore.undoRequests.collectAsState()
            LaunchedEffect(action.removal.token) {
                delay((action.removal.expiresAt - System.currentTimeMillis()).coerceAtLeast(0))
                FocusStore.pendingUndo(System.currentTimeMillis())
            }
            if (pending?.token == action.removal.token) {
                LumoComponents.PillButton("Undo", LumoComponents.PillVariant.Quiet, modifier = inset, enabled = !session.busy,
                    onClick = { session.undoFocusDelete(turnId) })
            }
        }
        else -> Unit
    }
}

@Composable
internal fun FocusUndoSnackbar(modifier: Modifier = Modifier, focusId: String? = null, message: String = "Focus deleted") {
    val removal by FocusStore.undoRequests.collectAsState()
    val pending = removal?.takeIf { focusId == null || it.focus.id == focusId } ?: return
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    LaunchedEffect(pending.token) {
        delay((pending.expiresAt - System.currentTimeMillis()).coerceAtLeast(0))
        FocusStore.pendingUndo(System.currentTimeMillis())
    }
    LumoComponents.InsetGroup(modifier.navigationBarsPadding().padding(LumoSpace.inset).semantics { liveRegion = LiveRegionMode.Polite }) {
        Row(Modifier.fillMaxWidth().padding(start = LumoSpace.inset, end = LumoSpace.compact), verticalAlignment = Alignment.CenterVertically) {
            Text(message, Modifier.weight(1f), style = LumoType.body, color = LumoPalette.Label)
            LumoComponents.PillButton("Undo", LumoComponents.PillVariant.Quiet, onClick = {
                scope.launch { withContext(Dispatchers.IO) { if (FocusRuntime.unlocked(context)) FocusStore.undoDelete(context, pending.token) } }
            })
        }
    }
}
