package com.sudhansh6.lumo

import android.content.Context
import java.time.ZonedDateTime

/** Shared renderer values; Home's source/rank/section decisions belong only to skills. */
data class TimelineRow(val time: String, val title: String, val detail: String = "", val at: String? = null,
    val uri: String = "", val search: String = "", val cues: List<MomentAction.AppCue> = emptyList())
data class PageChip(val id: String, val emoji: String?, val title: String)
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
    val focusItems: List<FocusItem> = emptyList(), val focusStatus: String? = null) {
    val isEmpty get() = skills.isEmpty() && focuses.isEmpty() && pages.isEmpty()
}

internal object HomeFloor {
    fun build(context: Context, now: ZonedDateTime = ZonedDateTime.now(),
              onEvidence: ((List<CalendarContext>, List<LumoNotificationItem>) -> Unit)? = null,
              notificationRules: Map<String, UiNotificationMode> = emptyMap(), cachedRides: Boolean = false, collectionId: String? = null): LocalHome {
        val test = TestData.shown(context)
        val config = UiConfigStore.shared(context.filesDir).state.value.config
        val events = ContextStore.calendar(context, now.toInstant().minusSeconds(86400), now.toInstant().plusSeconds(14 * 86400), testData = test)
        val excluded = MindFiles.calendarExclusions(context.filesDir)
        val calendar = if (excluded == null) emptyList() else events.filter { MindLearning.digest(it.id.toString()) !in excluded }
        val notices = TestData.notifications(LumoNotificationListener.inboxFeed(context), test)
            .filter { (notificationRules[it.packageName] ?: UiNotificationMode.NORMAL) != UiNotificationMode.MUTE }
        onEvidence?.invoke(calendar, notices)
        val items = ContextBuilder.items(context, calendar, notices, now, test)
        val skills = UiConfigStore.all(context, config)
        val hits = SkillEngine.evaluate(items, skills, now.toInstant().toEpochMilli(), now.zone, MemoryStore.skillState(context).decisions)
        val focuses = if (test) emptyList() else FocusStore.list(context).map { focus ->
            val members = hits.filter { it.skill.into == focus.title || it.skill.into == focus.id }.flatMap { it.items }.distinctBy { it.id }
            // A tab's dot: something in this Focus is newer than the last time it was opened.
            val newest = members.maxOfOrNull { it.at } ?: 0L
            FocusCard(focus.id, focus.title, "project", if (members.isNotEmpty()) "${members.size} items from skills" else "Open collection",
                pinned = focus.pinned, dot = focus.id != collectionId && newest > FocusSeen.at(context, focus.id))
        }
        val focus = collectionId?.let { id -> FocusStore.list(context).firstOrNull { it.id == id } }
        val model = collectionId?.let { FocusRuntime.models.value[it] }
        val members = model?.items.orEmpty().flatMap { row ->
            listOfNotNull(row.id.removePrefix("active:").replaceFirst("calendar:", "event:"), row.citation?.item?.hit?.id)
        }.toSet()
        val apps = AppCues.phone(context)
        val projected = compose(items, skills, now, AttentionLog.read(context), focuses,
            if (test || collectionId != null) emptyList() else recentPages(context), MemoryStore.skillState(context).decisions,
            collectionId, focus?.title, members, apps::installed)
        val fares = if (test) null else RideCompare.inputs(context, cachedRides)
        val rides = projected.skills.mapNotNull { hit ->
            val destination = hit.skill.show.actions.firstOrNull { it.tool == "ride" }
                ?.let { CardActions.skillDestination(it, hit.item, config) }.orEmpty()
            if (destination.isBlank() || fares == null) null else RideCompare.compare(fares, apps::installed, destination, now)
                ?.let { CardActions.skillToken(hit) to it }
        }.toMap()
        val labels = projected.skills.map { it.item.app }.distinct().mapNotNull { pkg -> apps.label(pkg)?.takeIf(String::isNotBlank)?.let { pkg to it } }.toMap()
        return projected.copy(rides = rides, apps = labels, homeSet = config.homePlace.isNotBlank(), nextRideChange = (rides.values.mapNotNull { it.expiresAt } + listOfNotNull(projected.nextRideChange)).minOrNull(),
            // A chat started inside this Focus is one of its notes (it lives in the Journal, under Chats).
            focusItems = model?.items.orEmpty().filterNot { it.kind == FocusKind.TODO && it.done } +
                collectionId?.let { id -> AskArchive.inFocus(context, id).take(6).map { chat ->
                    FocusItem("chat:${chat.id}", FocusKind.NOTE, chat.title, source = "ask", target = "lumo-page:${chat.id}") } }.orEmpty(),
            focusStatus = collectionId?.let { model?.summary(now.toLocalDate()) ?: "Gathering what’s related…" })
    }

    /** Pure Home output. Collections do not consume visible section slots or duplicate calendar rows. */
    fun compose(items: List<Item>, skills: List<Skill>, now: ZonedDateTime,
                attention: Map<String, Attention> = emptyMap(), focuses: List<FocusCard> = emptyList(),
                pages: List<PageChip> = emptyList(), decisions: Map<String, Decision> = emptyMap(),
                collectionId: String? = null, collectionTitle: String? = null, memberIds: Set<String> = emptySet(),
                installed: (String) -> Boolean = { true }): LocalHome {
        val at = now.toInstant().toEpochMilli()
        val scoped = scopeItems(items, skills, now, decisions, collectionId, collectionTitle, memberIds)
        val hits = SkillEngine.evaluate(scoped, skills, at, now.zone, decisions).mapNotNull { hit ->
            val actions = hit.skill.show.actions.filter { it.tool != "open" || it.target.isBlank() || installed(it.target) }
            if (hit.skill.show.actions.isNotEmpty() && actions.isEmpty()) null
            else hit.copy(skill = hit.skill.copy(show = hit.skill.show.copy(actions = actions)))
        }
        val ranked = Ranker.rank(hits, attention, at, Int.MAX_VALUE)
        val needs = needsRows(ranked.filter { it.skill.show.section == "needs" })
        val rows = needs.take(4) + ranked.filter { it.skill.show.section == "now" }.take(1) +
            ranked.filter { it.skill.show.section in setOf("arriving", "todo", "coming", "updates") }.groupBy { it.skill.show.section }.values.flatMap { it.take(3) }
        val next = (items.asSequence().flatMap { sequenceOf(it.start ?: it.at, it.end) } + skills.asSequence().flatMap { skill ->
            sequence {
                skill.until?.let { yield(it) }
                skill.window?.routine?.let { RoutineTime.parse(it) }?.windows(now)?.forEach { yield(it.first); yield(it.last + 1) }
                // Only items this skill can show move its boundaries; device items are stamped "now" and would wake every build.
                for (item in items) if (skill.match.any { SkillEngine.matches(item, it, at) }) {
                    skill.window?.before?.let { yield((item.start ?: item.at) - it * 1000); yield((item.start ?: item.at) + (skill.window.after * 1000) + 1) }
                    yield((item.start ?: item.at) + skill.show.maxAge * 1000 + 1)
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

    fun recentPages(context: Context): List<PageChip> = spacePages(NoteStore.allPages(context))
        .filterNot { it.parent == null && it.space == it.id }.sortedByDescending { it.updatedAt }.take(4)
        .map { PageChip(it.id, null, pageTitle(it.title)) }
    fun pageTitle(text: String): String = text.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty().trim().trimStart('#', ' ').take(100)
}
