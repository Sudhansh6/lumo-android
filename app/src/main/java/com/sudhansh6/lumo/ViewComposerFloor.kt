package com.sudhansh6.lumo

import android.content.Context
import java.time.ZonedDateTime

/** Shared renderer values; Home's source/rank/section decisions belong only to skills. */
data class TimelineRow(val time: String, val title: String, val detail: String = "", val at: String? = null,
    val uri: String = "", val search: String = "", val cues: List<MomentAction.AppCue> = emptyList())
data class PageChip(val id: String, val emoji: String?, val title: String, val activeChat: Boolean = false)
data class FocusCard(val id: String, val title: String, val glyph: String, val line: String, val liveChip: String? = null,
    val includes: String? = null, val pinned: Boolean = true, val dot: Boolean = false)
internal data class OutingBattery(val percent: Int, val plugged: Boolean) {
    val needsCharge get() = !plugged && percent in 0..20
}

internal data class LocalHome(val skills: List<SkillHit> = emptyList(), val moreNeeds: Int = 0,
    val focuses: List<FocusCard> = emptyList(), val pages: List<PageChip> = emptyList(),
    val nextRideChange: Long? = null, val rides: Map<String, TypedCard.RideCompare> = emptyMap(), val homeSet: Boolean = false,
    val collectionId: String? = null, val collectionTitle: String? = null, val apps: Map<String, String> = emptyMap(),
    /** A scoped Home's own gathered items (bookings, plans, notes…) and, when there are none, why (FocusModel.summary). */
    val focusItems: List<FocusItem> = emptyList(), val focusStatus: String? = null, val focusCoverage: String? = null) {
    val isEmpty get() = skills.isEmpty() && focuses.isEmpty() && pages.isEmpty()
}

internal object HomeFloor {
    /** Sample device sources once; project the current and nearby tabs from the same local inputs. */
    fun snapshot(context: Context, now: ZonedDateTime,
                 onEvidence: ((List<CalendarContext>, List<LumoNotificationItem>) -> Unit)?,
                 notificationRules: Map<String, UiNotificationMode>, cachedRides: Boolean): (String?) -> LocalHome {
        val test = TestData.shown(context)
        val configSnapshot = UiConfigStore.shared(context.filesDir).state.value
        val config = configSnapshot.config
        val events = ContextStore.calendar(context, now.toInstant().minusSeconds(86400), now.toInstant().plusSeconds(14 * 86400), testData = test)
        val excluded = MindFiles.calendarExclusions(context.filesDir)
        val calendar = if (excluded == null) emptyList() else events.filter { MindLearning.digest(it.id.toString()) !in excluded }
        val attention = AttentionLog.read(context)
        val rules = InboxPreferences.read(context)
        val rawNotices = TestData.notifications(LumoNotificationListener.inboxFeed(context), test)
            .filter { HomeNoticeEvidence.eligible(it, notificationRules, rules, attention) }
        val noticeWorkflows = if (test) emptyMap() else
            NativeNoticeWorkflowDevice.results(context, config.nativeNoticeWorkflows, config, now.toInstant().toEpochMilli(), rules, attention,
                inspect = NativeNoticeWorkflowDevice.Inspect(WorkflowReceipts.Origin.HOME_EVALUATION, configSnapshot.revision))
        // Apply the opted-in workflow only to native messaging posts. Keep unrelated notifications and all Web previews unchanged.
        val notices = rawNotices.filter { notice ->
            val result = noticeWorkflows[notice.packageName]
            result == null || notice.isWebPreview || notice.sender == null ||
                result.eligible[notice.key] == NotificationTap.revision(notice)
        }
        val noticeBoost = notices.asSequence().mapNotNull { notice ->
            if (notice.isWebPreview) null else noticeWorkflows[notice.packageName]?.rankBoost?.get(notice.key)?.let { notice.key to it }
        }.toMap()
        onEvidence?.invoke(calendar, rawNotices)
        val consent = SettingsStore.cloudConsent(context)
        val messageDecisions = !test && consent.enabled &&
            AiRouter.decisions(SettingsStore.read(context))?.kind in consent.providers
        val items = ContextBuilder.items(context, calendar, notices, now, test) {
            messageDecisions && !config.homeSignalPolicy.localDecision(it) && (if (it.isWebPreview) CloudSource.WEB_MESSAGES else CloudSource.NOTIFICATIONS) in consent.sources
        }
        val currentTime = now.toInstant().toEpochMilli()
        val skills = UiConfigStore.all(context, config)
        val widgets = if (!test && skills.any { it.enabled && it.show.actions.any { action -> action.tool == "widget" } })
            OfficialWidgetCatalog.options(context) else emptyList()
        val localIds = items.asSequence().filter(config.homeSignalPolicy::localDecision).map(Item::id).toSet()
        val decisions = MemoryStore.skillState(context).decisions.filterKeys { it !in localIds }
        val hits = SkillEngine.evaluate(items.filter { config.homeSignalPolicy.visible(it, currentTime) }, skills, currentTime, now.zone, decisions)
        val collections = if (test) emptyList() else FocusStore.list(context)
        val focusUnlocked = FocusRuntime.unlocked(context)
        val models = if (focusUnlocked) FocusRuntime.models.value else emptyMap()
        val focusRefreshes = if (focusUnlocked) FocusRuntime.refreshStatus.value else emptyMap()
        val focuses = collections.map { focus ->
            val members = hits.filter { it.skill.into == focus.title || it.skill.into == focus.id }.flatMap { it.items }.distinctBy { it.id }
            // A tab's dot: something in this Focus is newer than the last time it was opened.
            val newest = members.maxOfOrNull { it.at } ?: 0L
            FocusCard(focus.id, focus.title, "project", if (members.isNotEmpty()) "${members.size} items from skills" else "Open collection",
                pinned = focus.pinned, dot = newest > FocusSeen.at(context, focus.id))
        }
        val apps = AppCues.phone(context)
        val fares = if (test) null else RideCompare.inputs(context, cachedRides)
        return { collectionId ->
            val focus = collections.firstOrNull { it.id == collectionId }
            val model = collectionId?.let(models::get)?.takeIf { it.focus == focus }
            val collectionStatus = focus?.let {
                val refresh = focusRefreshes[it.id]?.takeIf { current -> current.run.matches(it) }
                focusCollectionStatus(model, focusUnlocked, config.focusAutoCollect, refresh, now.toLocalDate())
            }

            val members = model?.items.orEmpty().flatMap { row ->
                listOfNotNull(row.id.removePrefix("active:").replaceFirst("calendar:", "event:"), row.citation?.item?.hit?.id)
            }.toSet()
            val projected = compose(items, skills, now, attention, focuses,
                if (test || collectionId != null) emptyList() else recentPages(context), decisions,
                collectionId, focus?.title, members, apps::installed, FocusSkillEvidence.items(model), config.homeSignalPolicy, noticeBoost, widgets)
            val rides = projected.skills.mapNotNull { hit ->
                val destination = hit.skill.show.actions.firstOrNull { it.tool == "ride" }
                    ?.let { CardActions.skillDestination(it, hit.item, config) }.orEmpty()
                if (destination.isBlank() || fares == null) null else RideCompare.compare(fares, apps::installed, destination, now)
                    ?.let { CardActions.skillToken(hit) to it }
            }.toMap()
            val labels = projected.skills.map { it.item.app }.distinct().mapNotNull { pkg -> apps.label(pkg)?.takeIf(String::isNotBlank)?.let { pkg to it } }.toMap()
            projected.copy(rides = rides, apps = labels, homeSet = config.homePlace.isNotBlank(), nextRideChange = (rides.values.mapNotNull { it.expiresAt } + listOfNotNull(projected.nextRideChange) + noticeWorkflows.values.mapNotNull { it.nextExpiry }).minOrNull(),
                // A chat started inside this Focus is one of its notes (it lives in the Journal, under Chats).
                focusItems = model?.items.orEmpty().filterNot { it.kind == FocusKind.TODO && it.done } +
                    collectionId?.takeIf { focusUnlocked }?.let { id -> AskArchive.inFocus(context, id).take(6).map { chat ->
                        FocusItem("chat:${chat.id}", FocusKind.NOTE, chat.title, source = "ask", target = "lumo-page:${chat.id}") } }.orEmpty(),
                focusStatus = collectionStatus?.title, focusCoverage = collectionStatus?.detail)
        }
    }

    /** Pure Home output. Collections do not consume visible section slots or duplicate calendar rows. */
    fun compose(items: List<Item>, skills: List<Skill>, now: ZonedDateTime,
                attention: Map<String, Attention> = emptyMap(), focuses: List<FocusCard> = emptyList(),
                pages: List<PageChip> = emptyList(), decisions: Map<String, Decision> = emptyMap(),
                collectionId: String? = null, collectionTitle: String? = null, memberIds: Set<String> = emptySet(),
                installed: (String) -> Boolean = { true }, focusEvidence: List<Item> = emptyList(), signalPolicy: HomeSignalPolicy = HomeSignalPolicy(),
                noticeBoost: Map<String, Double> = emptyMap(), widgets: List<WidgetOption> = emptyList()): LocalHome {
        val at = now.toInstant().toEpochMilli()
        val scoped = scopeItems(items.filter { signalPolicy.visible(it, at) }, skills, now, decisions, collectionId, collectionTitle, memberIds) +
            focusEvidence.filter { collectionId != null && it.source == "focus" && it.scope == collectionId }
        val hits = SkillEngine.evaluate(scoped, skills, at, now.zone, decisions).mapNotNull { hit ->
            val actions = hit.skill.show.actions.filter { action ->
                when (action.tool) {
                    "open" -> action.target.isBlank() || installed(action.target)
                    "widget" -> WidgetHostPolicy.review(widgets, action.target) != null
                    else -> true
                }
            }
            if (hit.skill.show.actions.isNotEmpty() && actions.isEmpty()) null
            else hit.copy(skill = hit.skill.copy(show = hit.skill.show.copy(actions = actions)))
        }
        val ranked = Ranker.rank(hits, attention, at, Int.MAX_VALUE, signalPolicy, noticeBoost)
        val needs = needsRows(ranked.filter { it.skill.show.section == "needs" })
        val rows = needs.take(4) + ranked.filter { it.skill.show.section == "now" }.take(1) +
            ranked.filter { it.skill.show.section in setOf("arriving", "todo", "coming", "updates") }.groupBy { it.skill.show.section }.values.flatMap { it.take(3) }
        val next = (items.asSequence().flatMap { sequenceOf(it.start ?: it.at, it.end, signalPolicy.cutoff(it)) } + skills.asSequence().flatMap { skill ->
            sequence {
                skill.until?.let { yield(it) }
                skill.window?.routine?.let { RoutineTime.parse(it) }?.windows(now)?.forEach { yield(it.first); yield(it.last + 1) }
                // Only items this skill can show move its boundaries; device items are stamped "now" and would wake every build.
                for (item in scoped) if (skill.match.any { SkillEngine.matches(item, it, at) }) {
                    if (skill.show.sameLocalDay) yield(SkillEngine.evidenceDayEnd(item, now.zone))
                    val anchor = SkillEngine.anchor(item, skill.window) ?: continue
                    skill.window?.before?.let { yield(anchor - it * 1000); yield(anchor + (skill.window.after * 1000) + 1) }
                    yield(anchor + skill.show.maxAge * 1000 + 1)
                }
            }
        }).filterNotNull().filter { it > at }.minOrNull()
        return LocalHome(skills = rows, moreNeeds = (needs.size - 4).coerceAtLeast(0), focuses = focuses, pages = pages, nextRideChange = next, collectionId = collectionId,
            collectionTitle = collectionTitle.takeIf { collectionId != null })
    }

    /**
     * Needs you holds only what waits on the user: never an ongoing/foreground item. One row per app (per sender for
     * people and mail); repeats with the same title collapse, and the best-ranked hit leads the group.
     */
    internal fun needsRows(ranked: List<SkillHit>): List<SkillHit> = ranked.filter { hit -> hit.items.none { "ongoing" in it.facts } }
        .groupBy { hit ->
            val item = hit.item
            when {
                item.source !in setOf("notification", "web", "mail") -> listOf(hit.key)
                "person" in item.facts || item.source == "mail" -> listOf(item.source, item.app, item.from.ifBlank { item.id })
                else -> listOf(item.source, item.app)
            }
        }.values.map { group ->
            val person = "person" in group.first().item.facts
            group.first().copy(items = group.flatMap { it.items }.distinctBy { listOf(it.title.trim().lowercase(), if (person) it.text else "") })
        }

    /** null means all. Search/Ask reuse this exact membership projection for a collection scope. */
    fun scopeItems(items: List<Item>, skills: List<Skill>, now: ZonedDateTime, decisions: Map<String, Decision>,
                   collectionId: String?, collectionTitle: String? = null, memberIds: Set<String> = emptySet()): List<Item> {
        if (collectionId == null) return items
        val assigned = SkillEngine.evaluate(items, skills, now.toInstant().toEpochMilli(), now.zone, decisions)
            .filter { it.skill.into == collectionId || collectionTitle != null && it.skill.into == collectionTitle }
            .flatMap { it.items }.mapTo(hashSetOf()) { it.id }
        return items.filter { it.id in memberIds || it.id in assigned }
    }

    internal fun scopeContext(context: Context, collectionId: String): String? {
        val focus = FocusStore.list(context).firstOrNull { it.id == collectionId } ?: return null
        return listOfNotNull(focus.title, FocusFiles.read(context.filesDir, focus).profile?.includesLine()).joinToString("\n")
    }

    /** Rooted Spaces only, projected from one read rather than reparsing Notes once per Space. */
    internal fun spacePages(pages: List<NotePage>): List<NotePage> {
        val spaces = pages.filter { it.parent == null && it.space == it.id }.mapTo(hashSetOf()) { it.id }
        return pages.filter { it.space in spaces }
    }

    fun recentPages(context: Context): List<PageChip> = buildList {
        if (AskThreadStore.available(context)) add(PageChip("", null, "Continue Agent chat", activeChat = true))
        spacePages(NoteStore.allPages(context)).asSequence()
            .filterNot { it.parent == null && it.space == it.id || it.source == "ask" }
            .sortedByDescending { it.updatedAt }.take(4)
            .mapTo(this) { PageChip(it.id, null, pageTitle(it.title)) }
    }
    fun pageTitle(text: String): String = text.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty().trim().trimStart('#', ' ').take(100)
}
