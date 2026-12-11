package com.sudhansh6.lumo

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
internal fun FocusedItem(heading: String, preview: AttributedPreview?, notice: String?, actions: @Composable () -> Unit) {
    Column(Modifier.fillMaxSize().statusBarsPadding().background(LumoPalette.Canvas)) {
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(LumoSpace.inset),
            verticalArrangement = Arrangement.spacedBy(LumoSpace.small)) {
            Text(heading, style = LumoType.title1, color = LumoPalette.Label)
            preview?.let { AttributedPreviewContent(it) }
            notice?.let { Text(it, style = LumoType.subhead, color = LumoPalette.Label2) }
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
    FocusedItem("Notification preview", preview, state.notice) {
        if (reply == null) FocusedItemActions(
            if (item != null && InboxReply.eligible(item)) FocusedItemAction("Reply", state::startReply) else null,
            source?.let {
                if (state.appFallback) FocusedItemAction("Open app: $it", state::openProviderApp)
                else FocusedItemAction(if (item?.isWebPreview == true) "Open $it" else "Open original notification", state::openProvider)
            },
            if (item != null && !item.ongoing && !NotificationTap.providerOnly(item)) FocusedItemAction("Dismiss notification", state::dismissItem) else null,
            state::finish, !state.confirmingReply)
        else ReplyEditor(reply, state)
    }
}

/** The same docked editor, draft and review whether Reply came from a row or its focused preview. */
@Composable
private fun ReplyEditor(reply: InboxReply, state: FocusedNotificationActivity) {
    val input = rememberDockedInputState()
    val focus = remember { FocusRequester() }
    LaunchedEffect(reply.item.key) { focus.requestFocus() }
    BackHandler(enabled = !input.focused) { state.cancelReply() }
    val review = { input.dismiss(); state.reviewReply(reply) }
    Column(Modifier.fillMaxWidth().padding(horizontal = LumoSpace.inset)) {
        Text("${reply.channel} · ${reply.recipient}", style = LumoType.subhead, color = LumoPalette.Label)
        if (reply.web) Text("Draft only. You send in WhatsApp.", style = LumoType.footnote, color = LumoPalette.Label2)
        if (reply.text.isEmpty()) reply.suggestion?.let { suggestion ->
            LumoComponents.PillButton("Use draft: $suggestion", LumoComponents.PillVariant.Secondary, { state.editReply(reply, suggestion) })
        }
    }
    DockedInput(reply.text, { state.editReply(reply, it) }, review, "Write a reply…", state = input,
        focusRequester = focus, imeAction = ImeAction.Next, maxLines = 3, trailing = {
            DockedInputButton(LumoIcons.close, "Cancel reply", fill = LumoPalette.GroupPressed, tint = LumoPalette.Label2) { input.dismiss(); state.cancelReply() }
            if (reply.text.isNotBlank()) LumoComponents.PillButton("Review", LumoComponents.PillVariant.Secondary, review)
        })
}
