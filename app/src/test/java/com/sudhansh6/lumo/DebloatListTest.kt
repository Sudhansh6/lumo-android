package com.sudhansh6.lumo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** PLAT-2: the debloat list never touches the camera (PLAT-1) or anything Lumo or the shell runs on. */
class DebloatListTest {
    private val essential = setOf(
        "com.android.systemui", "com.sec.android.app.launcher", // Recents and the stock-shade path
        "com.samsung.android.honeyboard", "com.google.android.inputmethod.latin", // keyboards
        "com.google.android.gms", "com.google.android.gsf", "com.android.vending",
        "com.google.android.webview", "com.android.chrome", // GenUI's WebView provider on Android 10
        "com.samsung.android.bixby.agent", "com.samsung.android.bixby.wakeup", "com.samsung.android.bixby.service",
        "com.samsung.systemui.bixby2", // the side key Lumo listens to
        "com.android.phone", "com.samsung.android.dialer", "com.samsung.android.messaging", "com.android.settings",
        "com.google.android.tts", "com.samsung.SMT", // speech for Live
        "com.samsung.android.lool", "com.android.providers.calendar", "com.android.providers.contacts"
    )

    @Test fun neverDisablesTheCameraOrWhatLumoNeeds() {
        val script = File("../docs/debloat/debloat.sh")
        assertTrue("docs/debloat/debloat.sh not found", script.exists())
        val listed = Regex("""^\s*"([a-z0-9_.]+)\|""", RegexOption.MULTILINE).findAll(script.readText()).map { it.groupValues[1] }.toList()
        assertTrue(listed.size >= 10)
        assertEquals(emptySet<String>(), listed.toSet() intersect (essential + SamsungCamera.PROTECTED))
        assertEquals(listed.size, listed.toSet().size)
    }
}
