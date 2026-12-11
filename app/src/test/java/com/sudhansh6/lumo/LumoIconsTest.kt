package com.sudhansh6.lumo

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LumoIconsTest {
    @Test
    fun catalogCoversEveryRequestedGlyphOnce() {
        val icons = LumoIcons.all
        val names = icons.map { it.name }.toSet()
        assertEquals(51, icons.size)
        assertEquals(icons.size, names.size)
        assertTrue(names.containsAll(setOf(
            "Wi-Fi off", "Wi-Fi 0", "Wi-Fi 1", "Wi-Fi 2", "Wi-Fi 3", "Bluetooth on", "Bluetooth off", "Bluetooth connected",
            "Battery 0%", "Battery 25%", "Battery 50%", "Battery 75%", "Battery 100%", "Battery charging",
            "Ringer", "Vibrate", "Silent", "Do not disturb", "Focus", "Sleep", "Out", "Drive", "Torch", "Rotate", "Timer", "Camera",
            "Settings", "Apps", "Brightness", "Volume", "Search", "Agent", "Orb", "Mic", "Note", "Journal", "Page", "Space", "Calendar",
            "Ride", "Flight", "Package", "Food", "Payment", "Link", "File", "Image", "Check", "Chevron", "Close", "More"
        )))
    }

    @Test
    fun everyIconUsesTheSharedGridAndStrokeSpec() {
        assertEquals(24, LumoIcons.GridSizeDp)
        assertEquals(1.75f, LumoIcons.StrokeWidthDp, 0f)
        LumoIcons.all.forEach { icon ->
            assertEquals(icon.name, 24.dp, icon.image.defaultWidth)
            assertEquals(icon.name, 24.dp, icon.image.defaultHeight)
            assertEquals(icon.name, 24f, icon.image.viewportWidth, 0f)
            assertEquals(icon.name, 24f, icon.image.viewportHeight, 0f)
        }
    }
}
