package com.sudhansh6.lumo

import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.text.format.DateFormat
import java.time.Instant
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

/** One saved routine as Home lists it: its label and, in plain words, when it shows. */
data class HomeRoutineRow(val label: String, val status: String, val now: Boolean = false, val id: String = "", val origin: String = "")

/** A source Home needs but can't read yet; [id] is a fixed bridge target ("calendar", "notifications"). */
data class HomeSetupRow(val id: String, val title: String, val detail: String)

/**
 * Home's always-on parts, built from local state only: what's blocking Home (setup), the apps the user opens around
 * this hour, and every saved routine with when it next appears. Nothing here is sent anywhere.
 */
data class HomeExtras(
    val setup: List<HomeSetupRow> = emptyList(),
    val appsNow: List<MomentAction.AppCue> = emptyList(),
    val routines: List<HomeRoutineRow> = emptyList(),
)

internal object HomeRoutines {
    private fun sourceWord(source: String) = when (source) {
        "notification" -> "notifications"; "mail" -> "email"; "calendar" -> "calendar events"; "web" -> "website updates"; else -> source
    }

    /** One plain sentence of what a routine reacts to and where it shows, so Ask can explain it (R8). */
    fun describe(skill: Skill, appLabel: (String) -> String? = { null }): String {
        // Match patterns are regexes; read them as words ("(?i)full|charged" → "full" or "charged").
        fun words(pattern: String) = pattern.replace(Regex("""\(\?[a-z]+\)|[\\^$()\[\]]"""), "").split('|')
            .map(String::trim).filter(String::isNotBlank).joinToString(" or ") { "\"$it\"" }
        val what = skill.match.joinToString(" or ") { m ->
            listOfNotNull(m.source?.let(::sourceWord) ?: "items", m.app?.let { "from ${appLabel(it) ?: it}" },
                m.from?.let { "from ${words(it)}" }, m.title?.let { "titled ${words(it)}" }, m.text?.let { "mentioning ${words(it)}" }).joinToString(" ")
        }.ifBlank { "matching items" }
        val time = skill.window?.routine?.let { " at $it" }.orEmpty()
        return "It shows in ${skill.show.section.ifBlank { "Home" }} on $what$time" + (if (!skill.enabled) "; it is off" else "") + "."
    }

    fun rows(config: UiConfig, now: ZonedDateTime, use24h: Boolean, locale: Locale = Locale.getDefault()): List<HomeRoutineRow> =
        config.skills.map { skill ->
            val time = skill.window?.routine?.let { RoutineTime.parse(it) }
            val active = time?.windows(now)?.any { now.toInstant().toEpochMilli() in it } == true
            HomeRoutineRow(skill.label, when {
                !skill.enabled -> "Off"
                time != null -> (if (active) "Now · " else "") + time.describe(use24h, locale)
                skill.run != null -> "Agent routine · "+ skill.run.schedule
                else -> "On matching " + skill.match.mapNotNull { it.source }.distinct().map(::sourceWord).joinToString(" or ").ifBlank { "items" }
            }, active, skill.id, if (UiConfigStore.builtins().any { it.id == skill.id }) "Built in" else skill.origin.ifBlank { "Made by Lumo" })
        }
}

internal object HomeAppsNow {
    private const val PREFS = "home_apps_hours"

    /** Counts launches by hour of day, next to Search's launch log; app-private, never sent. */
    fun record(context: Context, component: String, now: ZonedDateTime = ZonedDateTime.now()) = synchronized(this) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val hours = decode(prefs.getString(component, null))
        hours[now.hour]++
        prefs.edit().putString(component, hours.joinToString(",")).apply()
        LumoBus.publish("app.opened", "package" to component.substringBefore('/'))
    }

    private fun decode(text: String?): IntArray =
        text?.split(',')?.mapNotNull(String::toIntOrNull)?.takeIf { it.size == 24 }?.toIntArray() ?: IntArray(24)

    /**
     * Pure: launch-log components ranked for this hour. Recency × frequency (Search's score), lifted by the share of
     * launches within an hour of now, so the morning's apps lead in the morning. The reason is honest about which.
     */
    fun rank(stats: Map<String, LaunchStat>, hours: Map<String, IntArray>, hour: Int, now: Long, limit: Int): List<Pair<String, Boolean>> =
        stats.entries.map { (component, stat) ->
            val h = hours[component]
            val total = h?.sum() ?: 0
            val near = if (h == null || total == 0) 0.0 else (h[hour] + 0.5 * (h[(hour + 23) % 24] + h[(hour + 1) % 24])) / total
            Triple(component, SearchSuggestions.score(stat, now) * (1 + 3 * near), near >= 0.25 && total >= 3)
        }.sortedWith(compareByDescending<Triple<String, Double, Boolean>> { it.second }.thenBy { it.first })
            .take(limit).map { it.first to it.third }

    fun cues(context: Context, now: ZonedDateTime, limit: Int = 4): List<MomentAction.AppCue> {
        val stats = SearchSuggestions.launches(context).filterKeys { it.substringBefore('/') != context.packageName }
        if (stats.isEmpty()) return emptyList()
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val hours = stats.keys.associateWith { decode(prefs.getString(it, null)) }
        val apps = AppCues.phone(context)
        val ranked = rank(stats, hours, now.hour, now.toInstant().toEpochMilli(), limit * 2)
            .filter { (component, _) -> component.substringBefore('/').let(apps::installed) }.take(limit)
        val reason = if (ranked.any { it.second }) "Often opened around now" else "Opened recently"
        return ranked.mapNotNull { (component, _) ->
            val pkg = component.substringBefore('/')
            apps.label(pkg)?.takeIf(String::isNotBlank)?.let { MomentAction.AppCue(it, pkg, null, MomentPrefill(""), reason) }
        }
    }
}

internal object HomeSetup {
    /** Pure: one row per source a visible Home section needs and can't read. */
    fun rows(visible: Set<UiHomeSectionId>, calendarReady: Boolean, notificationsReady: Boolean): List<HomeSetupRow> = buildList {
        if (UiHomeSectionId.COMING_UP in visible && !calendarReady)
            add(HomeSetupRow("calendar", "Choose calendars for Home", "Coming up stays empty until Lumo can read a calendar"))
        if (UiHomeSectionId.NEEDS_YOU in visible && !notificationsReady)
            add(HomeSetupRow("notifications", "Allow notification access", "Needs you stays empty without it"))
    }

    fun calendarReady(context: Context) = ContextStore.canReadCalendar(context) &&
        CalendarSources.selected(context).isNotEmpty() && MindFiles.calendarExclusions(context.filesDir) != null

    fun notificationsReady(context: Context) = context.getSystemService(NotificationManager::class.java)
        ?.isNotificationListenerAccessGranted(ComponentName(context, LumoNotificationListener::class.java)) == true
}

internal fun homeExtras(context: Context, config: UiConfig, now: ZonedDateTime): HomeExtras {
    if (TestData.shown(context)) return HomeExtras(routines = HomeRoutines.rows(config, now, DateFormat.is24HourFormat(context)))
    val visible = config.homeSections.filter { it.visible }.mapTo(hashSetOf()) { it.id }
    return HomeExtras(
        setup = HomeSetup.rows(visible, HomeSetup.calendarReady(context), HomeSetup.notificationsReady(context)),
        appsNow = runCatching { HomeAppsNow.cues(context, now) }.getOrDefault(emptyList()),
        routines = HomeRoutines.rows(config, now, DateFormat.is24HourFormat(context)),
    )
}
