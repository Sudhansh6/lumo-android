package com.sudhansh6.lumo

import android.content.Context
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentUris
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.CalendarContract
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Typed-card actions, one table for both renderers: the WebView bridge (Home's HTML cards) and Ask's native cards.
 * Every action is the user's own tap; nothing here runs on its own. App launches only from the allow-list; a ride is
 * confirmed in the ride app, never here.
 */
internal object CardActions {

    @Volatile private var hits: Map<String, SkillHit> = emptyMap()
    fun skillToken(hit: SkillHit) = WebHash.short(hit.key + SkillEngine.json.encodeToString(Skill.serializer(), hit.skill) +
        SkillEngine.json.encodeToString(kotlinx.serialization.builtins.ListSerializer(Item.serializer()), hit.items))
    fun activateSkills(rows: List<SkillHit>) { hits = rows.associateBy(::skillToken) }
    fun skillDestination(action: SkillAction, item: Item, config: UiConfig): String = when (action.to) {
        "home" -> config.homePlace
        "{place}" -> item.place.takeUnless { it.startsWith("http", true) }.orEmpty()
        "{origin}" -> item.origin
        else -> action.to
    }
    private fun notification(context: Context, item: Item): LumoNotificationItem? {
        val live = LumoNotificationListener.inboxFeed(context).firstOrNull {
            it.key == item.id && it.title == item.title && it.text == item.text && HomeNoticeEvidence.item(it).at == item.at
        } ?: return null
        val config = UiConfigStore.shared(context.filesDir).state.value.config
        val rules = InboxPreferences.read(context)
        if (!HomeNoticeEvidence.eligible(live, config.notificationRules, rules, AttentionLog.read(context))) return null
        return NotificationTap.selected(live, NotificationTap.revision(live), config, rules, System.currentTimeMillis())
    }

    /** Local identity/expiry/permission recheck on every physical tap, including cached HTML frames. */
    fun skill(context: Context, id: String, reference: String): Boolean {
        if (!id.startsWith("skill.")) return false
        if (context.phoneLocked()) return true
        val token = reference.substringBefore(':')
        val hit = hits[token] ?: return true
        val now = System.currentTimeMillis()
        if (hit.skill.until?.let { now >= it } == true || hit.item.source != "focus" && hit.item.end?.let { now >= it } == true || now - (SkillEngine.anchor(hit.item, hit.skill.window) ?: return true) > hit.skill.show.maxAge * 1000) return true
        if (hit.item.source == "focus" && (hit.item.scope != FocusRuntime.active.value ||
                !SkillEngine.isEligible(hit.item, hit.skill, now, java.time.ZoneId.systemDefault()))) return true
        val config = UiConfigStore.shared(context.filesDir).state.value.config
        if (!config.homeSignalPolicy.visible(hit.item, now) ||
            !SkillEngine.isEligible(hit.item, hit.skill, now, java.time.ZoneId.systemDefault())) return true
        val configured = UiConfigStore.all(context, config).firstOrNull { it.id == hit.skill.id } ?: return true
        if (!configured.enabled || !configured.show.actions.containsAll(hit.skill.show.actions) ||
            configured.copy(show = configured.show.copy(actions = hit.skill.show.actions)) != hit.skill) return true
        val authoredRecord = hit.item.source == "web" && "authored_record" in hit.item.facts
        when (id) {
            "skill.shown" -> Unit // Passive viewport exposure is not a learning signal.
            // A grouped row stands for every post in it: Not now applies to each one.
            "skill.dismiss" -> { AttentionLog.record(context, hit.items.map { SkillHit(hit.skill, listOf(it)).attentionKey }.distinct(), "dismissed"); LumoBus.publish("view.updated", "source" to "attention") }
            // Ask about this: Ask opens with the row's subject in its field; nothing is sent until the user does.
            "skill.ask" -> {
                if (!authoredRecord && hit.item.source in setOf("notification", "web") && notification(context, hit.item) == null) return true
                LumoBus.publish("ask")
                LumoBus.publish("ask.follow", "text" to hit.skill.show.title.ifBlank { hit.item.title }.take(120))
            }
            "skill.action" -> {
                val index = reference.substringAfter(':', "").toIntOrNull() ?: return true
                val action = hit.skill.show.actions.getOrNull(index) ?: return true
                val item = hit.item
                val notice = if (!authoredRecord && item.source in setOf("notification", "web")) notification(context, item) ?: return true else null
                fun ask(text: String): Boolean { LumoBus.publish("ask", "text" to text.replace("{title}", item.title).replace("{place}", item.place)); return true }
                fun launch(): Boolean = LauncherCueActions.resolve(context, action)?.let {
                    context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true
                } ?: false
                val succeeded = runCatching {
                    when (action.tool) {
                        "open" -> when {
                            authoredRecord -> action.target.isBlank() && action.uri.isBlank() && AuthoredConnectors.open(context, item) {
                                AttentionLog.record(context, listOf(hit.attentionKey), "opened")
                            }
                            notice != null -> NotificationTap.open(context, notice)
                            item.source == "mail" -> EmailRecordTap.open(context, EmailRecordTap.target(item))
                            action.target.isNotBlank() -> launch()
                            item.source == "calendar" -> item.id.split(':').getOrNull(1)?.toLongOrNull()?.let { event ->
                                CalendarSources.allowsEvent(context, event, TestData.shown(context)) && CardActions.open(context,
                                    ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, event).toString())
                            } ?: false
                            item.source == "focus" -> openFocusedRecord(context, item)
                            item.source == "note" -> ask("Find this note: ${item.title}")
                            else -> false
                        }
                        "reply" -> if (notice != null && InboxReply.eligible(notice)) {
                            val text = action.text
                            (text.isBlank() || InboxReply.shareable(text)) && NotificationTap.open(context, notice.key, NotificationTap.revision(notice), edit = true, draft = text)
                        } else false
                        "directions" -> MomentActions.openDirections(context, skillDestination(action, item, config))
                        "ride" -> skillDestination(action, item, config).let { to ->
                            if (to.isBlank() && action.to == "home") { HomeEditor.open(HomeEdit.HomePlace(config.homePlace)); true }
                            else to.isNotBlank() && ask("Cab to $to")
                        }
                        "status" -> ask("Check the current status of ${item.title}")
                        "scan" -> launch()
                        "widget" -> OfficialWidgetCatalog.review(context, action.target)?.let { option ->
                            if (context.phoneLocked()) return@let false
                            context.startActivity(OfficialWidgetsActivity.review(context, option, FocusRuntime.active.value)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                            true
                        } ?: false
                        "copy" -> { context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Lumo", action.text.ifBlank { item.text })); true }
                        "call" -> action.target.isNotBlank() && CardActions.open(context, "tel:${action.target}")
                        "ask" -> ask(action.text.ifBlank { item.title })
                        "focus" -> FocusStore.list(context).firstOrNull { it.id == action.target || it.title == action.target }?.let { focus ->
                            FocusLink.provider?.let { it.open(context, focus.id); true } ?: false
                        } ?: false
                        else -> false
                    }
                }.getOrDefault(false)
                if (succeeded && !(authoredRecord && action.tool == "open")) AttentionLog.record(context, listOf(hit.attentionKey), if (action.tool in setOf("open", "reply")) "opened" else "acted")
            }
        }
        return true
    }


    private fun openFocusedRecord(context: Context, item: Item): Boolean {
        val id = item.scope ?: return false
        val rowId = FocusSkillEvidence.rowId(item) ?: return false
        if (FocusRuntime.active.value != id) return false
        CoroutineScope(Dispatchers.IO).launch {
            val row = FocusSearch.items(context, id).firstOrNull { it.id == rowId && !it.done } ?: return@launch
            if (FocusRuntime.active.value != id || !FocusRuntime.unlocked(context)) return@launch
            val uri = row.target.replaceFirst(Regex("^lumo-page:"), "lumo://page/")
            if (!open(context, uri)) context.startActivity(Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra("genui_search", row.title.take(240)))
        }
        return true
    }

    val ids = setOf("notification.open", "calendar.review", "cue.open", "routine.ask", "ask.follow", "ask.undo", "app.launch", "ride.book", "ride.signin", "ride.site")

    private val main by lazy { Handler(Looper.getMainLooper()) }

    /** A CTA's tap: its safe link, else its action. */
    fun run(context: Context, cta: CardCta) {
        when {
            cta.uri.isNotBlank() -> open(context, cta.uri)
            cta.action.isNotBlank() -> perform(context, cta.action, cta.id)
        }
    }

    fun open(context: Context, value: String): Boolean {
        if (NotesRoute.open(value)) return true // lumo://page/<id>: shown in Notes, never handed to another app
        if (!HomeSpecRules.isSafeUri(value)) return false
        return runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(value)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            .onFailure { LumoLog.record(LogEvent.GENUI_OPEN_FAILED, failure = it) }.isSuccess
    }

    /** False for an id this table doesn't own (the caller handles its own). Safe from any thread. */
    fun perform(context: Context, id: String, payloadId: String): Boolean {
        when (id) {
            "notification.open" -> NotificationTap.cardTarget(payloadId)?.let { (key, revision) -> NotificationTap.open(context, key, revision) }
            "calendar.review" -> payloadId.toLongOrNull()?.let { at ->
                val now = System.currentTimeMillis()
                if (at in (now - 86_400_000L)..(now + 86_400_000L)) {
                    val uri = CalendarContract.CONTENT_URI.buildUpon().appendPath("time").appendPath(at.toString()).build()
                    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                        .onFailure { LumoLog.record(LogEvent.GENUI_OPEN_FAILED, failure = it) }
                }
            }
            "cue.open" -> HomeCueTokens.get(payloadId)?.let { MomentActions.open(context, it) }
            // R8: a routine row asks Lumo to explain that routine; Ask can then turn it off or remove it.
            "routine.ask" -> UiConfigStore.shared(context.filesDir).state.value.config.skills.firstOrNull { it.id == payloadId }?.let { skill ->
                val apps = AppCues.phone(context)
                val origin = skill.origin.ifBlank { "Made by Lumo" }
                LumoBus.publish("ask", "text" to "Explain my routine \"${skill.label.take(80)}\" (id ${skill.id.take(60)}). $origin. " +
                    HomeRoutines.describe(skill) { apps.label(it) }.take(300) + " Should I keep it, turn it off, or remove it?")
            }
            // K, typed cards: a long-press asks about the item; Done's Undo; tap-only app launch from an allow-list.
            "ask.follow" -> LumoBus.publish("ask.follow", "text" to payloadId.take(120))
            "ask.undo" -> LumoBus.publish("ask.undo", "id" to payloadId.take(20))
            "app.launch" -> payloadId.takeIf { it in TypedCardRules.launchable }?.let { launch(context, it) }
            // FLOWS.md Flow 1: the user's tap on "Book on <App>" opens that app; the user confirms the ride there.
            "ride.book" -> payloadId.takeIf { it.length <= RideCompare.MAX_HANDOFF_ID }?.let { ride -> main.post { RideCompare.book(context, ride) } }
            // "Sign in to see fares": the service's site opens in Lumo's web connector for the user to sign in once.
            "ride.signin" -> payloadId.take(40).let { service -> main.post { RideCompare.signIn(context, service) } }
            "ride.site" -> payloadId.takeIf { it.length <= RideCompare.MAX_HANDOFF_ID }?.let { ride -> main.post { RideCompare.openWebsite(context, ride) } }
            else -> return false
        }
        return true
    }

    fun launch(context: Context, packageName: String) {
        val intent = context.packageManager.getLaunchIntentForPackage(packageName) ?: return
        runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }
}
