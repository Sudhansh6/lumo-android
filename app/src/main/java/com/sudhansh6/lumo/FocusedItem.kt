package com.sudhansh6.lumo

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.text.input.ImeAction
import java.text.DateFormat
import java.util.Date

/** One sourced object, not a transcript. The caller supplies already-authorized display fields and actions. */
internal data class AttributedPreview(val title: String, val attribution: String, val author: String?, val body: String)

@Composable
internal fun FocusedItem(
    heading: String, preview: AttributedPreview?, notice: String?,
    details: @Composable ColumnScope.() -> Unit = {},
    actions: @Composable () -> Unit,
) {
    Column(Modifier.fillMaxSize().background(LumoPalette.Canvas).statusBarsPadding()) {
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(LumoSpace.inset),
            verticalArrangement = Arrangement.spacedBy(LumoSpace.small)) {
            Text(heading, style = LumoType.title2, color = LumoPalette.Label)
            preview?.let { AttributedPreviewContent(it) }
            notice?.let { Text(it, style = LumoType.subhead, color = LumoPalette.Label2) }
            details()
        }
        actions()
    }
}

@Composable
internal fun AttributedPreviewContent(preview: AttributedPreview) {
    Text(preview.attribution, style = LumoType.footnote, color = LumoPalette.Label2)
    if (preview.title.isNotBlank()) Text(preview.title, style = LumoType.headline, color = LumoPalette.Label)
    preview.author?.let { Text("From · $it", style = LumoType.subhead, color = LumoPalette.Label2) }
    if (preview.body.isNotBlank()) Text(preview.body, style = LumoType.body, color = LumoPalette.Label)
}

internal data class FocusedItemAction(val label: String, val run: () -> Unit)

/** Presentation mirrors the supported actions, not guessed chat history or delivery. */
internal enum class FocusedMessageCopy(
    val heading: String, val draftAction: String, val openAction: String,
    val fieldLabel: String, val limitation: String?,
) {
    WEB(
        "Message preview", "Draft a reply", "Open WhatsApp Web", "Reply draft",
        "Only the latest captured message is shown. WhatsApp Web opens to your chat list.",
    ),
    NATIVE("Notification preview", "Reply", "Open original notification", "Reply text", null);

    companion object {
        fun forItem(item: LumoNotificationItem?) = if (item?.isWebPreview == true) WEB else NATIVE
    }
}

@Composable
internal fun FocusedItemActions(primary: FocusedItemAction?, secondary: FocusedItemAction?,
                               dismiss: FocusedItemAction?, close: () -> Unit, enabled: Boolean) {
    Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = LumoSpace.inset),
        verticalArrangement = Arrangement.spacedBy(LumoSpace.tight)) {
        primary?.let { LumoComponents.PillButton(it.label, LumoComponents.PillVariant.Primary, it.run, Modifier.fillMaxWidth(), enabled = enabled) }
        secondary?.let { LumoComponents.PillButton(it.label, LumoComponents.PillVariant.Secondary, it.run, Modifier.fillMaxWidth(), enabled = enabled) }
        dismiss?.let { LumoComponents.PillButton(it.label, LumoComponents.PillVariant.Quiet, it.run, Modifier.fillMaxWidth(), enabled = enabled) }
        LumoComponents.PillButton("Close", LumoComponents.PillVariant.Quiet, close, Modifier.fillMaxWidth())
    }
}

@Composable
internal fun FocusedNotificationScreen(state: FocusedNotificationActivity) {
    val item = state.item
    val reply = state.reply
    val copy = FocusedMessageCopy.forItem(item)
    val source = item?.let { if (it.isWebPreview) "WhatsApp Web" else it.app }
    val preview = remember(item) { item?.let {
        val posted = Date(it.postTime)
        val at = "${DateFormat.getDateInstance(DateFormat.MEDIUM).format(posted)} · ${android.text.format.DateFormat.getTimeFormat(state).format(posted)}"
        val attribution = "$source · $at"
        if (NotificationTap.providerOnly(it)) AttributedPreview("", attribution, null, "Open the source to review this notification.")
        else AttributedPreview(it.conversation ?: it.title, attribution,
            it.sender?.takeUnless { name -> it.conversation == null && name == it.title }, it.text)
    } }
    if (reply?.reviewing == true) {
        ReplyReview(reply, state, Modifier.background(LumoPalette.Canvas).statusBarsPadding()); return
    }
    FocusedItem(
        copy.heading, preview, state.notice,
        details = {
            state.recentThread?.let { thread ->
                Text("Earlier in this notification · Partial context", style = LumoType.footnote, color = LumoPalette.Label2)
                thread.preceding.forEach { turn ->
                    turn.author?.let { Text(it, style = LumoType.subhead, color = LumoPalette.Label2) }
                    Text(turn.body, style = LumoType.body, color = LumoPalette.Label)
                }
            }
            copy.limitation?.let { Text(it, style = LumoType.footnote, color = LumoPalette.Label2) }
            if (reply == null && item?.isWebPreview == true && !state.confirmingReply) {
                LumoComponents.PillButton("Refresh source", LumoComponents.PillVariant.Quiet, state::refreshWebSource)
            }
            if (reply?.web == true) Text("Draft here, then paste and send in WhatsApp Web.", style = LumoType.footnote, color = LumoPalette.Label2)
            if (reply != null && reply.text.isEmpty()) reply.suggestion?.let { suggestion ->
                LumoComponents.PillButton("Use draft: $suggestion", LumoComponents.PillVariant.Secondary, { state.editReply(reply, suggestion) })
            }
        },
    ) {
        if (reply == null) FocusedItemActions(
            if (item != null && InboxReply.eligible(item)) FocusedItemAction(copy.draftAction, state::startReply) else null,
            source?.let {
                if (state.appFallback) FocusedItemAction("Open app: $it", state::openProviderApp)
                else FocusedItemAction(copy.openAction, state::openProvider)
            },
            if (item != null && !item.ongoing && !NotificationTap.providerOnly(item)) FocusedItemAction("Dismiss notification", state::dismissItem) else null,
            state::finish, !state.confirmingReply)
        else ReplyEditor(reply, state, copy)
    }
}

/** The same docked editor, draft and review whether Reply came from a row or its focused preview. */
@Composable
private fun ReplyEditor(reply: InboxReply, state: FocusedNotificationActivity, copy: FocusedMessageCopy) {
    val input = rememberDockedInputState()
    val focus = remember { FocusRequester() }
    LaunchedEffect(reply.item.key) { focus.requestFocus() }
    BackHandler(enabled = !input.focused) { state.cancelReply() }
    val review = { if (reply.text.isNotBlank()) { input.dismiss(); state.reviewReply(reply) } }
    // The preview and its optional help scroll separately; this dock is the only editor-area child.
    DockedInput(reply.text, { state.editReply(reply, it) }, review,
        if (reply.web) "Write a draft…" else "Write a reply…", state = input, inputLabel = copy.fieldLabel,
        focusRequester = focus, imeAction = ImeAction.Next, maxLines = 2, trailing = {
            DockedInputButton(LumoIcons.close, "Cancel reply", fill = LumoPalette.GroupPressed, tint = LumoPalette.Label2) { input.dismiss(); state.cancelReply() }
            if (reply.text.isNotBlank()) LumoComponents.PillButton("Review", LumoComponents.PillVariant.Secondary, review)
        })
}
