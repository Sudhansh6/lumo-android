package com.sudhansh6.lumo

import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Lumo Control's pure model (docs/design/CONTROL_CENTER.md): the state sentence, context-ranked
 * modes and at most two suggestions. Plain values in, plain values out,
 * so every rule here is unit tested; ControlCenterState gathers the facts and performs the actions.
 */
internal data class ControlFacts(
    val nowMillis: Long,
    val zone: ZoneId = ZoneId.systemDefault(),
    val use24h: Boolean = false,
    val dnd: Boolean = false,
    val silent: Boolean = false,
    val wifi: Boolean = false,
    val mobile: Boolean = false,
    val airplane: Boolean = false,
    val bluetooth: Boolean = false,
    /** The connected Bluetooth audio device's name, when one is connected. */
    val bluetoothDevice: String? = null,
    val battery: Int = 0,
    val charging: Boolean = false,
    val fullAtMillis: Long? = null,
    /** When the active mode ends; the quiet phrase reads "Quiet until …". */
    val quietUntilMillis: Long? = null,
    /** The calendar event happening now, and the next one starting within two hours. */
    val event: ControlEvent? = null,
    val nextEvent: ControlEvent? = null,
    val nextAlarmMillis: Long? = null,
    val activeMode: ControlMode? = null
) {
    val now: ZonedDateTime get() = Instant.ofEpochMilli(nowMillis).atZone(zone)
    fun time(millis: Long): String =
        Instant.ofEpochMilli(millis).atZone(zone).format(DateTimeFormatter.ofPattern(if (use24h) "HH:mm" else "h:mm", Locale.getDefault()))
}

internal data class ControlEvent(val title: String, val beginMillis: Long, val endMillis: Long)

/** What tapping a phrase does. Wi-Fi, airplane and battery open a system panel on Android 10. */
internal enum class PhraseAction { QUIET, NETWORK, BLUETOOTH, BATTERY, AIRPLANE }

/** The glyph in front of a phrase; LumoControl maps each to a Rounded icon. */
internal enum class PhraseIcon { AIRPLANE, DND, SILENT, RINGER, WIFI, MOBILE, OFFLINE, HEADPHONES, BLUETOOTH, BLUETOOTH_OFF, CHARGING, BATTERY, BATTERY_LOW }

/**
 * One touchable phrase of the state sentence: a glyph and a short label ("Silent", "Wi-Fi", "Buds",
 * "100 %"), no connective filler. [on] false renders it dimmer in plain words ("Bluetooth off").
 * [panel] marks a phrase whose tap leaves Lumo for Android's panel (a trailing external glyph).
 */
internal data class Phrase(val label: String, val action: PhraseAction, val icon: PhraseIcon, val on: Boolean = true, val panel: Boolean = false)

internal object ControlSentence {
    fun phrases(f: ControlFacts): List<Phrase> = buildList {
        if (f.airplane) add(Phrase("Airplane", PhraseAction.AIRPLANE, PhraseIcon.AIRPLANE, panel = true))
        add(
            when {
                f.dnd -> Phrase(f.quietUntilMillis?.let { "Quiet until ${f.time(it)}" } ?: "Quiet", PhraseAction.QUIET, PhraseIcon.DND)
                f.silent -> Phrase("Silent", PhraseAction.QUIET, PhraseIcon.SILENT)
                else -> Phrase("Ringer", PhraseAction.QUIET, PhraseIcon.RINGER)
            }
        )
        // The network's name (SSID) needs location permission on API 29, which Lumo doesn't take.
        when {
            f.wifi -> add(Phrase("Wi\u2011Fi", PhraseAction.NETWORK, PhraseIcon.WIFI, panel = true))
            f.mobile -> add(Phrase("Mobile data", PhraseAction.NETWORK, PhraseIcon.MOBILE, panel = true))
            !f.airplane -> add(Phrase("Offline", PhraseAction.NETWORK, PhraseIcon.OFFLINE, on = false, panel = true))
        }
        add(
            when {
                f.bluetoothDevice != null -> Phrase(f.bluetoothDevice, PhraseAction.BLUETOOTH, PhraseIcon.HEADPHONES)
                f.bluetooth -> Phrase("Bluetooth", PhraseAction.BLUETOOTH, PhraseIcon.BLUETOOTH)
                else -> Phrase("Bluetooth off", PhraseAction.BLUETOOTH, PhraseIcon.BLUETOOTH_OFF, on = false)
            }
        )
        val low = !f.charging && f.battery <= 15
        add(
            Phrase(
                if (f.charging && f.battery < 100 && f.fullAtMillis != null) "Full at ${f.time(f.fullAtMillis)}" else "${f.battery} %",
                PhraseAction.BATTERY,
                when { f.charging -> PhraseIcon.CHARGING; low -> PhraseIcon.BATTERY_LOW; else -> PhraseIcon.BATTERY },
                on = !low,
                panel = true
            )
        )
    }
}

internal enum class ControlMode(val title: String) { FOCUS("Focus"), SLEEP("Sleep"), OUT("Out"), DRIVE("Drive") }

internal object ControlModes {
    private const val HOUR = 3_600_000L

    private fun night(f: ControlFacts): Boolean = f.now.hour >= 22 || f.now.hour < 5

    /** Context-ranked: Focus leads during a calendar event, Sleep after 22:00; the rest keep a stable order. */
    fun rank(f: ControlFacts): List<ControlMode> {
        val base = if (night(f)) listOf(ControlMode.SLEEP, ControlMode.FOCUS, ControlMode.DRIVE, ControlMode.OUT)
        else listOf(ControlMode.FOCUS, ControlMode.OUT, ControlMode.DRIVE, ControlMode.SLEEP)
        val lead = when {
            f.event != null -> ControlMode.FOCUS
            night(f) -> ControlMode.SLEEP
            else -> return base
        }
        return listOf(lead) + (base - lead)
    }

    /** Why the first card leads; an inference, so the card carries P10's "Likely" mark. Null when nothing was inferred. */
    fun reason(f: ControlFacts): String? = when {
        f.event != null -> "During ${f.event.title}"
        night(f) -> "It's late"
        else -> null
    }

    /** When a mode switched on now would end on its own: Focus with the event (else in an hour), Sleep at the next alarm (else 07:00). */
    fun until(mode: ControlMode, f: ControlFacts): Long? = when (mode) {
        ControlMode.FOCUS -> f.event?.endMillis ?: (f.nowMillis + HOUR)
        ControlMode.SLEEP -> f.nextAlarmMillis?.takeIf { it - f.nowMillis in 1..(14 * HOUR) } ?: run {
            val seven = f.now.withHour(7).withMinute(0).withSecond(0).withNano(0)
            (if (seven.isAfter(f.now)) seven else seven.plusDays(1)).toInstant().toEpochMilli()
        }
        ControlMode.OUT, ControlMode.DRIVE -> null
    }

    /** One line saying exactly what the mode changes. */
    fun line(mode: ControlMode, f: ControlFacts): String = when (mode) {
        ControlMode.FOCUS -> "Priority only, until ${f.time(until(mode, f)!!)}"
        ControlMode.SLEEP -> "Do Not Disturb \u00b7 " + (f.nextAlarmMillis?.let { "alarm ${f.time(it)}" } ?: "no alarm set")
        ControlMode.OUT -> "Ringer on, Do Not Disturb off"
        ControlMode.DRIVE -> "Bluetooth on, ringer on, Maps"
    }
}

/** A one-tap offer. [reason] is shown beside it; it is an inference, so it carries P10's mark and source. */
/**
 * A Lumo Control suggestion is device state only (docs/SPEC.md): "Silence until …". Ride and
 * app cues are flows and belong to Home, so Moments are not a source here.
 */
internal sealed interface ControlSuggestion {
    val id: String
    val label: String
    val reason: String

    data class SilenceUntil(override val id: String, override val label: String, override val reason: String, val untilMillis: Long) : ControlSuggestion
}

/** What a suggestion does, to what: two offers with the same action and target are one offer. */
internal val ControlSuggestion.actionKey: String
    get() = when (this) {
        is ControlSuggestion.SilenceUntil -> "silence:$untilMillis"
    }

internal object ControlSuggestions {
    private const val HOUR = 3_600_000L
    const val MAX = 2

    fun pick(f: ControlFacts, dismissed: Set<String> = emptySet()): List<ControlSuggestion> = buildList {
        if (!f.dnd && f.activeMode == null) {
            val event = f.event ?: f.nextEvent?.takeIf { it.beginMillis - f.nowMillis in 0..HOUR }
            if (event != null) add(ControlSuggestion.SilenceUntil("silence:${event.beginMillis}", "Silence until ${f.time(event.endMillis)}", "${event.title} \u00b7 from Calendar", event.endMillis))
        }
    }.filter { it.id !in dismissed }.distinctBy { it.actionKey }.take(MAX)
}

/** Where a configured tile kind lives in Lumo Control (docs/design/CONTROL_CENTER.md). */
internal enum class ControlSlot {
    /** The top state line (connectivity, quiet, battery): always there, in a fixed order. */
    SENTENCE,
    /** The Light and Sound fields: always there. */
    FIELD,
    /** The shortcuts row: ordered, removable and addable by the config. */
    SHORTCUT
}

/**
 * One table for what a tile kind does in Lumo Control and what Android 10 allows it, so typed edits
 * (Ask's preview) say what actually changes on screen and name the platform limit instead of
 * silently skipping a kind.
 */
internal object ControlPlacement {
    fun slot(kind: UiTileKind): ControlSlot = when (kind) {
        UiTileKind.CONNECTIVITY, UiTileKind.WIFI, UiTileKind.BLUETOOTH, UiTileKind.SILENT, UiTileKind.DND, UiTileKind.BATTERY -> ControlSlot.SENTENCE
        UiTileKind.BRIGHTNESS, UiTileKind.VOLUME -> ControlSlot.FIELD
        UiTileKind.HOTSPOT, UiTileKind.MOBILE_DATA, UiTileKind.AIRPLANE,
        UiTileKind.FLASHLIGHT, UiTileKind.ROTATION_LOCK, UiTileKind.TIMER, UiTileKind.CAMERA, UiTileKind.VOICE_NOTE,
        UiTileKind.VIDEO_NOTE, UiTileKind.APP_SHORTCUT, UiTileKind.WEB_SHORTCUT, UiTileKind.LUMO_ACTION -> ControlSlot.SHORTCUT
    }

    /** What Android 10 (no root) won't let Lumo do for this kind, in the user's words; null when nothing. */
    fun limit(kind: UiTileKind): String? = when (kind) {
        UiTileKind.CONNECTIVITY, UiTileKind.WIFI -> "Android 10 lets only the system switch Wi\u2011Fi, so tapping it opens Android's Wi\u2011Fi panel"
        UiTileKind.BATTERY -> "Battery is read-only; tapping it opens Android's battery screen"
        UiTileKind.HOTSPOT -> "Android 10 lets only the system switch Hotspot, so tapping it opens Android's tethering screen"
        UiTileKind.MOBILE_DATA -> "Android 10 lets only the system switch Mobile data, so tapping it opens Android's Internet panel"
        UiTileKind.AIRPLANE -> "Android 10 lets only the system switch Airplane mode, so tapping it opens Android's airplane settings"
        else -> null
    }

    /** Something people ask Lumo Control for that has no tile kind, the words for it, and why. */
    data class Unsupported(val name: String, val words: List<String>, val reason: String)

    /** Requests with no tile kind at all (Ask answers with the reason; the skill and context carry it too). */
    val unsupported: List<Unsupported> = listOf(
        Unsupported("NFC", listOf("nfc"), "Android 10 doesn't let apps switch NFC; it stays in Android's settings"),
        Unsupported("Location", listOf("location", "gps"), "Android 10 doesn't let apps switch location; it stays in Android's settings"),
        Unsupported("Screen recording", listOf("screen record"), "Android 10 can't start screen recording from another app without asking every time")
    )

    /** One effect of a config edit on Lumo Control; [effective] false = nothing on screen changes. */
    data class Effect(val title: String, val detail: String, val effective: Boolean)

    fun effects(old: List<UiTile>, new: List<UiTile>, label: (UiTile) -> String): List<Effect> = buildList {
        val oldShortcuts = old.filter { slot(it.kind) == ControlSlot.SHORTCUT }
        val newShortcuts = new.filter { slot(it.kind) == ControlSlot.SHORTCUT }
        val before = oldShortcuts.associateBy { it.id }
        val after = newShortcuts.associateBy { it.id }
        val kept = keptInOrder(oldShortcuts.map { it.id }.filter { it in after }, newShortcuts.map { it.id }.filter { it in before })
        newShortcuts.forEachIndexed { index, tile ->
            val was = before[tile.id]
            when {
                was == null -> add(Effect(label(tile), "Added to Lumo Control's shortcuts" + (limit(tile.kind)?.let { ". $it" } ?: ""), true))
                tile.id !in kept -> add(Effect(label(tile), if (index == 0) "Moved first in the shortcuts" else "Moved to shortcut ${index + 1}", true))
                was.copy(size = tile.size) != tile -> add(Effect(label(tile), "Updated", true))
                was.size != tile.size -> add(Effect(label(tile), "Shortcuts are all one size in Lumo Control", false))
            }
        }
        oldShortcuts.filter { it.id !in after }.forEach { add(Effect(label(it), "Removed from Lumo Control", true)) }

        // Sentence and field kinds are always shown in fixed places: say so, with the platform limit.
        val oldFixed = old.filter { slot(it.kind) != ControlSlot.SHORTCUT }.associateBy { it.id }
        val newFixed = new.filter { slot(it.kind) != ControlSlot.SHORTCUT }
        val oldFixedOrder = old.filter { slot(it.kind) != ControlSlot.SHORTCUT }.map { it.id }
        newFixed.forEachIndexed { index, tile ->
            val was = oldFixed[tile.id]
            if (was == null || was != tile || oldFixedOrder.indexOf(tile.id) != index) add(Effect(label(tile), fixedNote(tile.kind), false))
        }
        old.filter { slot(it.kind) != ControlSlot.SHORTCUT && it.id !in newFixed.map(UiTile::id) }
            .forEach { add(Effect(label(it), fixedNote(it.kind) + "; it can't be removed", false)) }
    }.distinctBy { it.title to it.detail }

    private fun fixedNote(kind: UiTileKind): String {
        val place = if (slot(kind) == ControlSlot.FIELD) "Always a field in Lumo Control" else "Always in Lumo Control's top line"
        return limit(kind)?.let { "$place. $it" } ?: place
    }

    /**
     * Ids that keep their relative order (longest common subsequence); the rest moved. On a tie the
     * item that moved forward is the moved one ("move Rotation first" reports Rotation, not Flashlight).
     */
    private fun <T> keptInOrder(a: List<T>, b: List<T>): Set<T> {
        val table = Array(a.size + 1) { IntArray(b.size + 1) }
        for (i in a.indices.reversed()) for (j in b.indices.reversed()) {
            table[i][j] = if (a[i] == b[j]) table[i + 1][j + 1] + 1 else maxOf(table[i + 1][j], table[i][j + 1])
        }
        val out = mutableSetOf<T>()
        var i = 0
        var j = 0
        while (i < a.size && j < b.size) when {
            a[i] == b[j] -> { out += a[i]; i++; j++ }
            table[i + 1][j] > table[i][j + 1] -> i++
            else -> j++
        }
        return out
    }
}
