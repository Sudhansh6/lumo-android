package com.sudhansh6.lumo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class LumoControlModelTest {
    private val zone = ZoneId.of("Asia/Kolkata")
    private fun at(hour: Int, minute: Int = 0) = ZonedDateTime.of(2026, 11, 19, hour, minute, 0, 0, zone).toInstant().toEpochMilli()
    private fun facts(hour: Int, minute: Int = 0) = ControlFacts(nowMillis = at(hour, minute), zone = zone, use24h = true)
    private val familyCall = ControlEvent("[Test] call", at(10, 30), at(11, 30))

    @Test fun sentenceIsShortLabelsWithGlyphsAndNoFiller() {
        val phrases = ControlSentence.phrases(
            facts(10, 45).copy(dnd = true, quietUntilMillis = at(11, 30), wifi = true, bluetooth = true, bluetoothDevice = "Buds", battery = 80, charging = true, fullAtMillis = at(12, 5))
        )
        assertEquals(listOf("Quiet until 11:30", "Wi\u2011Fi", "Buds", "Full at 12:05"), phrases.map { it.label })
        assertEquals(listOf(PhraseIcon.DND, PhraseIcon.WIFI, PhraseIcon.HEADPHONES, PhraseIcon.CHARGING), phrases.map { it.icon })
        // Android 10 opens panels for Wi-Fi and battery: they carry the external glyph.
        assertEquals(listOf(false, true, false, true), phrases.map { it.panel })
        val silentCharged = ControlSentence.phrases(facts(10).copy(silent = true, wifi = true, bluetooth = true, battery = 100, charging = true))
        assertEquals(listOf("Silent", "Wi\u2011Fi", "Bluetooth", "100 %"), silentCharged.map { it.label })
        assertTrue(silentCharged.none { it.label.startsWith("on ") || it.label == "charged" })
    }

    @Test fun offStatesReadDimmerInPlainWords() {
        val phrases = ControlSentence.phrases(facts(9).copy(battery = 12))
        assertEquals(listOf("Ringer", "Offline", "Bluetooth off", "12 %"), phrases.map { it.label })
        assertEquals(listOf(true, false, false, false), phrases.map { it.on })
        assertEquals(PhraseIcon.BATTERY_LOW, phrases.last().icon)
        assertEquals("Airplane", ControlSentence.phrases(facts(9).copy(airplane = true)).first().label)
    }

    @Test fun focusLeadsDuringAnEventSleepAfterTenAndDaytimeIsNotInferred() {
        val during = facts(10, 45).copy(event = familyCall)
        assertEquals(ControlMode.FOCUS, ControlModes.rank(during).first())
        assertEquals("During [Test] call", ControlModes.reason(during))
        assertEquals("Priority only, until 11:30", ControlModes.line(ControlMode.FOCUS, during))

        val late = facts(22, 30).copy(nextAlarmMillis = at(23, 59) + 6 * 3_600_000L + 31 * 60_000L)
        assertEquals(ControlMode.SLEEP, ControlModes.rank(late).first())
        assertEquals("It's late", ControlModes.reason(late))
        assertTrue(ControlModes.line(ControlMode.SLEEP, late).endsWith("alarm 06:30"))

        val day = facts(14)
        assertEquals(listOf(ControlMode.FOCUS, ControlMode.OUT, ControlMode.DRIVE, ControlMode.SLEEP), ControlModes.rank(day))
        assertNull(ControlModes.reason(day))
        assertEquals(4, ControlModes.rank(during).toSet().size)
    }

    @Test fun modesEndOnTheirOwn() {
        assertEquals(at(11, 30), ControlModes.until(ControlMode.FOCUS, facts(10, 45).copy(event = familyCall)))
        assertEquals(at(15), ControlModes.until(ControlMode.FOCUS, facts(14)))
        // Sleep without an alarm ends at 07:00 the next morning.
        assertEquals(at(7) + 24 * 3_600_000L, ControlModes.until(ControlMode.SLEEP, facts(23)))
        assertNull(ControlModes.until(ControlMode.OUT, facts(14)))
    }

    @Test fun suggestionsAreDeviceStateOnlyWithAReasonAndDismissable() {
        val f = facts(10, 15).copy(nextEvent = familyCall)
        val picked = ControlSuggestions.pick(f)
        assertEquals(1, picked.size)
        assertEquals("Silence until 11:30", picked[0].label)
        assertEquals("[Test] call \u00b7 from Calendar", picked[0].reason)
        // Device state only (docs/SPEC.md): ride and app cues are Home's flows, so the only
        // offers are device actions; no Moment can reach Lumo Control.
        assertTrue(picked.all { it is ControlSuggestion.SilenceUntil })
        // Dismissed offers stay gone; already quiet, or no event within the hour, means no offer.
        assertTrue(ControlSuggestions.pick(f, dismissed = setOf(picked[0].id)).isEmpty())
        assertTrue(ControlSuggestions.pick(f.copy(dnd = true)).isEmpty())
        assertTrue(ControlSuggestions.pick(facts(8)).isEmpty())
        // The event happening now wins over the next one: one offer per action + target.
        assertEquals(listOf("silence:${familyCall.beginMillis}"), ControlSuggestions.pick(facts(10, 45).copy(event = familyCall, nextEvent = familyCall)).map { it.id })
    }

    @Test fun placementSaysWhatAnEditDoesOnScreen() {
        val label = { tile: UiTile -> tile.id }
        val torch = UiTile("torch", UiTileKind.FLASHLIGHT)
        val rotate = UiTile("rotate", UiTileKind.ROTATION_LOCK)
        val timer = UiTile("timer", UiTileKind.TIMER, seconds = 300)
        val wifi = UiTile("wifi", UiTileKind.WIFI)
        val old = listOf(wifi, torch, rotate)
        // Added, removed and re-parameterised shortcuts are real changes.
        assertEquals(listOf(ControlPlacement.Effect("timer", "Added to Lumo Control's shortcuts", true)), ControlPlacement.effects(old, old + timer, label))
        assertEquals(listOf(ControlPlacement.Effect("torch", "Removed from Lumo Control", true)), ControlPlacement.effects(old, listOf(wifi, rotate), label))
        assertEquals(listOf(ControlPlacement.Effect("timer", "Updated", true)), ControlPlacement.effects(old + timer, old + timer.copy(seconds = 600), label))
        // The moved item is the one reported, even on an LCS tie.
        assertEquals(listOf(ControlPlacement.Effect("rotate", "Moved first in the shortcuts", true)), ControlPlacement.effects(old, listOf(wifi, rotate, torch), label))
        // Sizes and the top line's tiles never change the screen; the limit is named.
        assertFalse(ControlPlacement.effects(old, listOf(wifi, torch.copy(size = UiTileSize.LARGE), rotate), label).single().effective)
        val removedWifi = ControlPlacement.effects(old, listOf(torch, rotate), label).single()
        assertFalse(removedWifi.effective)
        assertTrue(removedWifi.detail, removedWifi.detail.contains("opens Android's Wi") && removedWifi.detail.endsWith("can't be removed"))
        // Every kind has one home, and only shortcuts are configurable.
        UiTileKind.entries.forEach { ControlPlacement.slot(it) }
        assertEquals(ControlSlot.FIELD, ControlPlacement.slot(UiTileKind.BRIGHTNESS))
        listOf(UiTileKind.HOTSPOT, UiTileKind.MOBILE_DATA, UiTileKind.AIRPLANE).forEach {
            assertEquals(ControlSlot.SHORTCUT, ControlPlacement.slot(it))
            assertTrue(ControlPlacement.limit(it)!!.contains("Android"))
        }
        assertFalse(ControlPlacement.unsupported.any { it.name in listOf("Hotspot", "Mobile data", "Airplane mode") })
    }

    @Test fun utilitiesKeepOnlySavedShortcutsInConfigOrder() {
        val config = listOf(
            UiTile("connectivity", UiTileKind.CONNECTIVITY, UiTileSize.LARGE),
            UiTile("rotation", UiTileKind.ROTATION_LOCK),
            UiTile("flashlight", UiTileKind.FLASHLIGHT),
            UiTile("battery", UiTileKind.BATTERY)
        )
        val tiles = utilityTiles(config)
        assertEquals(listOf("Rotate", "Torch"), tiles.map { utilityLabel(it) })
        val withTimer = utilityTiles(config + UiTile("tea", UiTileKind.TIMER, seconds = 180))
        assertEquals(1, withTimer.count { it.kind == UiTileKind.TIMER })
        assertEquals("3 min", utilityLabel(withTimer.first { it.kind == UiTileKind.TIMER }))
        assertEquals(emptyList<UiTile>(), utilityTiles(emptyList()))
    }

    @Test fun aShortcutShowsOnceEvenUnderTwoIds() {
        val config = listOf(
            UiTile("rotation", UiTileKind.ROTATION_LOCK), UiTile("rotate-2", UiTileKind.ROTATION_LOCK), UiTile("rotation", UiTileKind.ROTATION_LOCK),
            UiTile("a", UiTileKind.APP_SHORTCUT, packageName = "com.spotify.music"), UiTile("b", UiTileKind.APP_SHORTCUT, packageName = "com.whatsapp")
        )
        assertEquals(listOf("rotation", "a", "b"), utilityTiles(config).map { it.id })
    }

    @Test fun shortcutLabelsAreShortEnoughForTheirSlot() {
        assertEquals("Data", utilityLabel(UiTile("d", UiTileKind.MOBILE_DATA)))
        assertEquals("Airplane", utilityLabel(UiTile("p", UiTileKind.AIRPLANE)))
    }
}
