package com.sudhansh6.lumo

import android.text.format.DateUtils
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Saved Notes conversations. Read one without replacing the working thread; continuing is explicit.
 * Hold to delete, with Undo until the row goes away or the page closes.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun AskHistory(session: AskSession, onClose: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current.applicationContext
    var chats by remember { mutableStateOf<List<NotePage>?>(null) }
    var deleting by remember { mutableStateOf<NotePage?>(null) }
    var gone by remember { mutableStateOf(emptySet<String>()) }
    var preview by remember { mutableStateOf<NotePage?>(null) }
    // A delete the user didn't undo completes even if the page closes first.
    fun commit(page: NotePage) {
        gone = gone + page.id
        CoroutineScope(Dispatchers.IO).launch { AskArchive.delete(context, page.id) }
    }
    LaunchedEffect(session.saving) { if (!session.saving) chats = withContext(Dispatchers.IO) { AskArchive.list(context) } }
    LaunchedEffect(deleting) {
        val page = deleting ?: return@LaunchedEffect
        delay(UNDO_MILLIS)
        commit(page)
        deleting = null
    }
    DisposableEffect(Unit) { onDispose { deleting?.let(::commit) } }

    val current = preview
    if (current != null) {
        androidx.compose.foundation.layout.Column(modifier.fillMaxWidth()) {
            PageBar(onBack = { preview = null }, title = "Past chats") {
                if (session.canContinueSaved) LumoComponents.PillButton("Continue chat", LumoComponents.PillVariant.Quiet, onClick = {
                    session.reopen(current)
                    onClose()
                })
            }
            SavedChatJournal(current, Modifier.weight(1f))
        }
        return
    }
    LumoPage("Past chats", onBack = onClose, modifier = modifier, scroll = false,
        subtitle = "Tap to read a saved conversation; hold to delete.",
        actions = { if (session.canSave) LumoComponents.PillButton("Save and clear", LumoComponents.PillVariant.Quiet, onClick = session::saveThenClear) }) {
        val shown = chats?.filterNot { it.id == deleting?.id || it.id in gone }
        // Index 0 is newest, directly above the shared composer; older chats stack upward.
        LazyColumn(Modifier.weight(1f).fillMaxWidth(),
            reverseLayout = true, verticalArrangement = Arrangement.Bottom,
            contentPadding = PaddingValues(bottom = LumoSpace.small)) {
            when {
                shown == null -> item { Text("Loading chats\u2026", style = LumoType.subhead, color = LumoPalette.Label2) }
                shown.isEmpty() -> item { Text("No saved chats. Use Save to Notes and clear to keep a copy.", style = LumoType.subhead, color = LumoPalette.Label2) }
                else -> items(shown, key = { it.id }) { page ->
                    val delete = {
                        deleting?.let(::commit)
                        deleting = page
                    }
                    LumoComponents.ListRow(
                        page.title,
                        Modifier.combinedClickable(onClickLabel = "Read saved chat", onLongClickLabel = "Delete chat",
                            onLongClick = delete, onClick = { preview = page })
                            .semantics { customActions = listOf(CustomAccessibilityAction("Delete chat") { delete(); true }) },
                        subtitle = DateUtils.getRelativeTimeSpanString(page.updatedAt).toString(),
                        divider = page != shown.first(), horizontalPadding = 0.dp
                    )
                }
            }
        }
        deleting?.let { page ->
            Row(Modifier.fillMaxWidth().padding(bottom = LumoSpace.compact), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(LumoSpace.small)) {
                Text("Deleted \u201c${page.title}\u201d", Modifier.weight(1f), style = LumoType.footnote, color = LumoPalette.Label2, maxLines = 1, overflow = TextOverflow.Ellipsis)
                LumoComponents.PillButton("Undo", LumoComponents.PillVariant.Quiet, onClick = { deleting = null })
            }
        }
    }
}

private const val UNDO_MILLIS = 5_000L
