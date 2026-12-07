package com.sudhansh6.lumo

/**
 * Which notifications Lumo pops up as a banner (SPEC NOTIF-2/3/4). Lumo replaces Android's heads-up
 * decision with its own triage: a banner only for what the Inbox puts in "Needs you" on Android's own
 * word (a contact or messaging post, a call, an app's reminder/alarm) or a cued one-time code.
 * Everything else arrives silently in Notification Center, and Home picks the important ones.
 * The user's own word wins: a muted channel, or a Teach "Quiet"/"Never" rule, never pops up.
 */
internal enum class NativeBannerKind { ORDINARY, FULL_SCREEN, CALL, ALARM }

internal object BannerPolicy {
    /** Calls and alarms retain their own screen; never race it with a Lumo overlay. */
    fun nativeKind(fullScreen: Boolean, category: String?): NativeBannerKind = when {
        fullScreen -> NativeBannerKind.FULL_SCREEN
        category == android.app.Notification.CATEGORY_CALL -> NativeBannerKind.CALL
        category == android.app.Notification.CATEGORY_ALARM -> NativeBannerKind.ALARM
        else -> NativeBannerKind.ORDINARY
    }

    fun interrupts(item: LumoNotificationItem, now: Long, rules: InboxRules, testData: Boolean,
                   skills: List<Skill> = UiConfigStore.currentSkills(), mode: UiNotificationMode = UiNotificationMode.NORMAL): Boolean {
        // docs/RULES.md "Real data": while device tests show test data, only "[Test]" posts may pop up, and vice versa.
        if (TestData.isTest(item) != testData) return false
        if (item.ongoing || item.media) return false
        val inbox = InboxModel.build(listOf(item), now, rules, modes = mapOf(item.packageName to mode), skills = skills)
        return inbox.needs.any { it.confident } || inbox.codes.any { it.confident }
    }
}

/**
 * NOTIF-3: one banner per notification. An app re-posts the same key for every update (a new
 * message, a progress tick, a re-sync); only a post whose words changed pops up again, and never
 * one the app marked "alert once". Forgotten when the notification is removed.
 */
internal class BannerMemory(private val capacity: Int = 128) {
    private val shown = object : LinkedHashMap<String, Int>(capacity, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Int>?): Boolean = size > capacity
    }

    /** True (and remembered) when this post should pop up. */
    @Synchronized
    fun fresh(item: LumoNotificationItem, alertOnce: Boolean): Boolean {
        val words = "${item.title}\n${item.text}".hashCode()
        val before = shown[item.key]
        if (before != null && (alertOnce || before == words)) return false
        shown[item.key] = words
        return true
    }

    @Synchronized
    fun forget(key: String) { shown.remove(key) }
}
