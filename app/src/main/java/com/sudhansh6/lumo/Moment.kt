package com.sudhansh6.lumo

import android.content.Context
import android.util.AtomicFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.flow.onSubscription
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.text.Normalizer
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

@Serializable enum class MomentKind { PLAN, UPDATE }
@Serializable enum class MomentHorizon { NOW, TODAY, SOON, LONG }
@Serializable enum class MomentInlineCommand { SHOW_EVIDENCE }
@Serializable enum class MomentIntentKind { DIRECTIONS }
@Serializable data class MomentPrefill(val destination: String)

@Serializable
sealed interface MomentAction {
    val label: String

    @Serializable @SerialName("inline")
    data class Inline(override val label: String, val command: MomentInlineCommand, val evidenceId: String) : MomentAction

    @Serializable @SerialName("intent")
    data class Intent(override val label: String, val kind: MomentIntentKind, val prefill: MomentPrefill) : MomentAction

    @Serializable @SerialName("appCue")
    data class AppCue(override val label: String, val packageName: String, val deepLink: String? = null, val prefill: MomentPrefill, val reason: String) : MomentAction
}

@Serializable
data class Moment(
    val id: String,
    val kind: MomentKind,
    val horizon: MomentHorizon,
    val title: String,
    val startsAtMillis: Long,
    val leaveByMillis: Long? = null,
    val expiresAtMillis: Long,
    val evidenceIds: List<String>,
    val suggestedActions: List<MomentAction>
)

object MomentStore {
    private val lock = Any()
    private val json = Json { ignoreUnknownKeys = true }
    private const val MAX_MOMENTS = 40

    private fun file(context: Context) = AtomicFile(File(context.filesDir, "context/moments.json"))
    private fun read(context: Context): List<Moment> = runCatching {
        val data = file(context).readFully()
        if (data.size > 256 * 1024) emptyList() else json.decodeFromString<List<Moment>>(data.decodeToString())
    }.getOrDefault(emptyList())

    fun active(context: Context): List<Moment> = visible(context, Instant.now())

    private fun visible(context: Context, now: Instant): List<Moment> {
        // Hide pre-cascade plans inferred solely from notification keywords.
        val stored = synchronized(lock) { active(read(context), now) }.filter { moment ->
            moment.kind != MomentKind.PLAN || moment.evidenceIds.any { !it.startsWith("notification:") }
        }
        val rules = runCatching { InboxPreferences.read(context) }.getOrDefault(InboxRules())
        return stored + NotificationMoments.project(LumoNotificationListener.understoodNativeItems(),
            now, ZoneId.systemDefault(), rules, AppCues.phone(context))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    fun observe(context: Context): Flow<List<Moment>> = LumoBus.events
        .onSubscription { emit(LumoEvent("moments.changed")) }
        .filter { it.type in setOf("moments.changed", "notification.understanding.changed", "notification.posted",
            "notification.removed", "notification.feed.changed", NativeNoticeIngress.DISPLAY_CHANGED, "notification.prefs.changed") }
        .transformLatest {
            while (true) {
                val now = Instant.now()
                val moments = visible(context, now)
                emit(moments)
                val next = moments.map { nextTransition(it, now, ZoneId.systemDefault()) }.minOrNull() ?: break
                delay((next - now.toEpochMilli()).coerceAtLeast(1))
            }
        }.flowOn(Dispatchers.IO)

    internal fun replace(context: Context, update: MomentUpdate) {
        val changed = synchronized(lock) {
            val previous = read(context)
            val next = merge(previous, update, Instant.now())
            if (next == previous) return@synchronized false
            val target = file(context)
            target.baseFile.parentFile?.mkdirs()
            val out = target.startWrite()
            try {
                out.write(json.encodeToString(next).encodeToByteArray())
                target.finishWrite(out)
                true
            } catch (failure: Exception) {
                target.failWrite(out)
                throw failure
            }
        }
        if (changed) LumoBus.publish("moments.changed")
    }

    internal fun merge(previous: List<Moment>, update: MomentUpdate, now: Instant): List<Moment> {
        val untouched = previous.mapNotNull { moment ->
            val evidence = moment.evidenceIds.filterNot { it in update.replaceIds || update.replacePrefix?.let(it::startsWith) == true }
            moment.copy(evidenceIds = evidence).takeIf { evidence.isNotEmpty() }
        }
        return active(untouched + update.moments, now).take(MAX_MOMENTS)
    }

    // Apply at the source on writes AND reads so older duplicated rows cannot reach Home/Control.
    internal fun active(moments: List<Moment>, now: Instant, zone: ZoneId = ZoneId.systemDefault()): List<Moment> =
        coalesce(moments.filter { it.expiresAtMillis > now.toEpochMilli() })
            .map { it.copy(horizon = momentHorizon(it.startsAtMillis, now, zone)) }
            .sortedWith(compareBy<Moment> { it.horizon }.thenBy { it.leaveByMillis ?: it.startsAtMillis }.thenBy { it.id })

    private fun coalesce(moments: List<Moment>): List<Moment> {
        // Same-id updates still win; preserve older independent evidence for source forgetting.
        val uniqueIds = moments.groupBy(Moment::id).values.map { sameId ->
            sameId.last().copy(evidenceIds = evidence(sameId.flatMap(Moment::evidenceIds)))
        }
        val collected = mutableListOf<Moment>()
        for (candidate in uniqueIds) {
            val match = collected.indexOfFirst { existing -> samePlan(existing, candidate) }
            if (match == -1) {
                collected += candidate
                continue
            }
            val existing = collected[match]
            // Calendar wording/timing is explicit. Keep the existing public id for dismissals/actions.
            val authoritative = if (candidate.calendarEvidence().isNotEmpty() && existing.calendarEvidence().isEmpty()) candidate else existing
            val other = if (authoritative === candidate) existing else candidate
            collected[match] = authoritative.copy(id = existing.id,
                evidenceIds = evidence(existing.evidenceIds + candidate.evidenceIds),
                suggestedActions = (authoritative.suggestedActions + other.suggestedActions).distinctBy(::actionKey))
        }
        return collected
    }

    private fun samePlan(left: Moment, right: Moment): Boolean {
        if (left.kind != MomentKind.PLAN || right.kind != left.kind ||
            Math.floorDiv(left.startsAtMillis, 60_000L) != Math.floorDiv(right.startsAtMillis, 60_000L)) return false
        val leftCalendar = left.calendarEvidence()
        val rightCalendar = right.calendarEvidence()
        if (leftCalendar.any { it in rightCalendar }) return true
        if (leftCalendar.isNotEmpty() && rightCalendar.isNotEmpty() && placeKey(left.title) != placeKey(right.title)) return false
        val destination = left.destinationKey()
        return destination.isNotEmpty() && destination == right.destinationKey()
    }

    private fun evidence(ids: List<String>): List<String> {
        val unique = ids.distinct()
        val calendar = unique.filter { it.startsWith("calendar:") }.take(12)
        val kept = calendar.toSet() + unique.filterNot { it.startsWith("calendar:") }.take(12 - calendar.size)
        return unique.filter { it in kept }
    }
    private fun Moment.calendarEvidence() = evidenceIds.filter { it.startsWith("calendar:") }
    private fun Moment.destinationKey(): String = suggestedActions.firstNotNullOfOrNull { action ->
        when (action) {
            is MomentAction.AppCue -> placeKey(action.prefill.destination)
            is MomentAction.Intent -> placeKey(action.prefill.destination)
            is MomentAction.Inline -> null
        }?.takeIf(String::isNotEmpty)
    }.orEmpty()

    // Within a coalesced event, keep the authoritative prefill for each app/intent.
    private fun actionKey(action: MomentAction): String = when (action) {
        is MomentAction.AppCue -> "app:${action.packageName}"
        is MomentAction.Intent -> "intent:${action.kind}"
        is MomentAction.Inline -> "inline:${action.command}:${action.evidenceId}"
    }

    private val marks = Regex("\\p{M}+")
    private val separators = Regex("[^\\p{L}\\p{N}]+")
    private fun placeKey(value: String): String = Normalizer.normalize(value.lowercase(Locale.ROOT), Normalizer.Form.NFD)
        .replace(marks, "").replace(separators, " ").trim()

    private fun nextTransition(moment: Moment, now: Instant, zone: ZoneId): Long {
        val start = Instant.ofEpochMilli(moment.startsAtMillis).atZone(zone)
        val at = now.toEpochMilli()
        return listOf(moment.expiresAtMillis, moment.startsAtMillis - 3_600_000L,
            start.toLocalDate().atStartOfDay(zone).toInstant().toEpochMilli(),
            start.toLocalDate().minusDays(7).atStartOfDay(zone).toInstant().toEpochMilli())
            .filter { it > at }.minOrNull() ?: moment.expiresAtMillis
    }
}

internal data class MomentUpdate(val moments: List<Moment>, val replaceIds: Set<String> = emptySet(), val replacePrefix: String? = null)

internal fun momentHorizon(startMillis: Long, now: Instant, zone: ZoneId): MomentHorizon {
    val start = Instant.ofEpochMilli(startMillis).atZone(zone).toLocalDate()
    val today = now.atZone(zone).toLocalDate()
    return when {
        startMillis - now.toEpochMilli() <= 3_600_000L -> MomentHorizon.NOW
        start == today -> MomentHorizon.TODAY
        !start.isAfter(today.plusDays(7)) -> MomentHorizon.SOON
        else -> MomentHorizon.LONG
    }
}
