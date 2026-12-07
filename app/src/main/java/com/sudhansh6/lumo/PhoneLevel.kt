package com.sudhansh6.lumo

import java.util.Locale
import kotlin.math.roundToInt

/** Only these two native fields are executable. Text, patches, intents and recipes are not commands. */
internal enum class PhoneLevel(val label: String, val minimumPercent: Int) {
    LIGHT("Screen brightness", 2), SOUND("Media volume", 0);
    companion object {
        const val HELP = "Choose an absolute screen brightness or media volume percentage from 0 to 100. Nothing changed."
    }
}
internal enum class LevelUnit { READ, EXACT, POINTS, RELATIVE_PERCENT }
internal data class LevelRequest(val kind: PhoneLevel, val unit: LevelUnit, val amount: Int = 0, val direction: Int = 0)
internal sealed interface LevelIntent {
    data class Command(val request: LevelRequest) : LevelIntent
    data object Clarify : LevelIntent
}

internal enum class LevelSettings(val button: String) { ACCESS("Review access"), DISPLAY("Display settings"), SOUND("Sound settings") }
internal data class NativeLevel(val raw: Int, val min: Int, val max: Int) {
    init { require(max > min && raw in min..max) }
    fun fraction(n: Int = raw) = (n - min).toDouble() / (max - min)
    fun percent(n: Int = raw) = (100 * fraction(n)).roundToInt()
    fun fromPercent(percent: Int) = min + ((max - min) * (percent / 100.0)).roundToInt()
}
internal sealed interface LevelStatus {
    data class Known(val value: NativeLevel, val writable: Boolean) : LevelStatus
    data class Blocked(val text: String, val settings: LevelSettings? = null) : LevelStatus
}
internal interface LevelHardware {
    fun read(kind: PhoneLevel): LevelStatus
    fun write(review: LevelReview): Boolean
    fun open(settings: LevelSettings): Boolean
}
internal data class LevelReview(val kind: PhoneLevel, val before: NativeLevel, val target: Int) {
    val valid get() = target in before.fromPercent(kind.minimumPercent)..before.max && target != before.raw
}
internal data class LevelReply(val text: String, val review: LevelReview? = null, val settings: LevelSettings? = null)

internal class PhoneLevelExecutor(private val hardware: LevelHardware) {
    fun status(kind: PhoneLevel): LevelStatus = try { hardware.read(kind) } catch (_: Exception) { unavailable(kind) }
    private fun unavailable(kind: PhoneLevel) = LevelStatus.Blocked("Couldn’t read ${kind.label.lowercase()}. Check Android Settings.",
        if (kind == PhoneLevel.LIGHT) LevelSettings.DISPLAY else LevelSettings.SOUND)
    private fun access() = LevelReply("Allow Lumo to modify system settings in Android, then ask again. Nothing changed.", settings = LevelSettings.ACCESS)
    private fun LevelStatus.Blocked.reply() = LevelReply(text, settings = settings)
    fun prepare(request: LevelRequest): LevelReply {
        val (kind, unit, amount) = request
        if (amount !in -100..100 || unit == LevelUnit.EXACT && amount < 0) return LevelReply(PhoneLevel.HELP)
        val state = status(kind)
        if (state is LevelStatus.Blocked) return state.reply()
        val (value, writable) = state as LevelStatus.Known
        val label = kind.label
        if (unit == LevelUnit.READ) return LevelReply("$label is set to ${value.percent()}%.")
        // Lumo's Light field has a 2% safety floor. Never round a downward request UP from below it.
        val floor = value.fromPercent(kind.minimumPercent)
        if (unit == LevelUnit.EXACT && amount < kind.minimumPercent) return LevelReply("Lumo’s lowest brightness setting is 2%. Nothing changed.")
        val raw = when (unit) {
            LevelUnit.EXACT -> value.fromPercent(amount)
            else -> {
                val scale = if (unit == LevelUnit.POINTS) value.max - value.min else value.raw - value.min
                value.raw + (scale * (amount / 100.0)).roundToInt()
            }
        }
        val target = if (unit != LevelUnit.EXACT && raw == value.raw) value.raw else
            raw.coerceIn(if (unit == LevelUnit.EXACT || amount > 0) floor else minOf(floor, value.raw), value.max)
        if (unit == LevelUnit.EXACT && (request.direction > 0 && target < value.raw || request.direction < 0 && target > value.raw))
            return LevelReply("$label is at ${value.percent()}%. That target is in the other direction. Nothing changed.")
        if (target == value.raw || value.percent(target) == value.percent()) return LevelReply("$label remains at ${value.percent()}%. Nothing changed.")
        if (!writable) return access()
        return LevelReply("Change ${label.lowercase()} from ${value.percent()}% to ${value.percent(target)}%?", LevelReview(kind, value, target))
    }

    /** No replay: callers consume the proposal before dispatch. Never trust a preview or a write return as the receipt. */
    fun apply(review: LevelReview): LevelReply {
        val (kind, before, target) = review
        val state = status(kind)
        if (state is LevelStatus.Blocked) return state.reply()
        val live = state as LevelStatus.Known
        if (!live.writable) return access()
        if (live.value != before || !review.valid)
            return LevelReply("The setting changed. Ask again to review its current value.")
        val wrote = try { hardware.write(review) } catch (_: Exception) { false }
        val after = status(kind)
        if (after !is LevelStatus.Known) return LevelReply("Couldn’t verify ${kind.label.lowercase()}. Check Android Settings.", settings = (after as? LevelStatus.Blocked)?.settings)
        val confirmed = wrote && after.value == before.copy(raw = target)
        return LevelReply(if (confirmed) "${kind.label} is set to ${after.value.percent()}%."
            else "Requested change not verified. ${kind.label} reads ${after.value.percent()}%.")
    }

    fun gesture(kind: PhoneLevel, fraction: Float): LevelReply {
        if (!fraction.isFinite() || fraction !in 0f..1f) return LevelReply(PhoneLevel.HELP)
        val n = (fraction * 100).roundToInt().coerceAtLeast(kind.minimumPercent)
        val plan = prepare(LevelRequest(kind, LevelUnit.EXACT, n))
        return plan.review?.let(::apply) ?: plan
    }

    fun open(settings: LevelSettings) = try { hardware.open(settings) } catch (_: Exception) { false }
}
