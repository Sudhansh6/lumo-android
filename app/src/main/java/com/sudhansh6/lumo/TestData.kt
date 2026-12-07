package com.sudhansh6.lumo

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * docs/RULES.md "Real data": invented test data lives in the "Lumo Test" calendar and in `com.android.shell`
 * notifications titled "[Test] …". Lumo never shows it unless the debug "Show test data" switch is on, and while
 * it is on Home shows test data only (no real notifications, events, plans or notes), so a device screenshot never
 * holds real data. Home's sources apply this (HomeFloor.build); B·2's index applies the same rule.
 */
object TestData {
    const val SHELL_PACKAGE = "com.android.shell"
    const val CALENDAR = "Lumo Test"
    const val TEST_PREFIX = "[Test]"
    private const val PREFS = "lumo_debug"
    private const val KEY = "show_test_data"

    fun isTest(item: LumoNotificationItem) = item.packageName == SHELL_PACKAGE || item.debugTest
    fun isTest(event: CalendarContext) = event.calendar.equals(CALENDAR, ignoreCase = true)

    @Synchronized fun shown(context: Context): Boolean = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY, false)

    @Synchronized fun setShown(context: Context, on: Boolean) {
        launcherCueGate.invalidate()
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY, on).apply()
        LumoBus.publish("view.updated", "source" to "test-data")
    }

    /** Off: everything but test data. On: test data only. */
    fun notifications(items: List<LumoNotificationItem>, shown: Boolean) = items.filter { isTest(it) == shown }
    fun events(items: List<CalendarContext>, shown: Boolean) = items.filter { isTest(it) == shown }

    /** Drops the lines device tests typed ("[Test] …"); every other line, embed and block stays byte-identical. */
    fun withoutTestLines(journal: Journal): Journal = journal.copy(sections = journal.sections.map { section ->
        section.copy(body = section.body.split('\n').filterNot { it.trimStart().startsWith(TEST_PREFIX) }.joinToString("\n"))
    })

    /** On: only Moments whose every piece of evidence is a test notification or test event (C's ids). */
    fun moments(items: List<Moment>, shown: Boolean, notifications: List<LumoNotificationItem>, events: List<CalendarContext>): List<Moment> {
        if (!shown) return items
        val ids = notifications.map { "notification:${it.key}" }.toSet() + events.map { "calendar:${it.id}" }
        return items.filter { m -> m.evidenceIds.isNotEmpty() && m.evidenceIds.all { it in ids } }
    }
}

/**
 * The debug "Show test data" switch for device tests:
 * `adb shell am broadcast -a com.sudhansh6.lumo.SHOW_TEST_DATA --ez on true -n com.sudhansh6.lumo/.TestDataReceiver`.
 * The manifest guards it with android.permission.DUMP, which only the shell (and the system) hold.
 */
class TestDataReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION) return
        val on = intent.getBooleanExtra("on", false)
        TestData.setShown(context.applicationContext, on)
        // Off also clears the fixture's own notifications: `am force-stop com.android.shell` leaves them posted (QA Q33).
        // Only the shell's "[Test]" posts; nothing a real app posted is touched.
        if (on) return
        LumoNotificationListener.feedItems()
            .filter { it.packageName == SHELL && it.title.startsWith(TestData.TEST_PREFIX) }
            .forEach { LumoNotificationListener.dismiss(it.key) }
        // And the "[Test] …" lines docs/e2e.sh typed into Notes (file IO, so off the main thread).
        val app = context.applicationContext
        val pending = goAsync()
        Thread { try { runCatching { NoteStore.removeTestLines(app) } } finally { pending.finish() } }.start()
    }

    companion object {
        const val ACTION = "com.sudhansh6.lumo.SHOW_TEST_DATA"
        private const val SHELL = "com.android.shell"
    }
}
