package com.sudhansh6.lumo

import org.junit.Assert.*
import org.junit.Test

class PhoneLevelTest {
    internal class Hardware(var raw: Int = 102, var max: Int = 255) : LevelHardware {
        var access = true; var writes = 0; var opens = 0; var mismatch = false; var reportsWrite = true
        var blocked: LevelStatus.Blocked? = null; var breakReadback = false
        override fun read(kind: PhoneLevel): LevelStatus = blocked ?: LevelStatus.Known(NativeLevel(raw, 0, max), access)
        override fun write(review: LevelReview): Boolean {
            writes++; this.raw = review.target + if (mismatch) 1 else 0
            if (breakReadback) blocked = LevelStatus.Blocked("Adaptive brightness is on.", LevelSettings.DISPLAY)
            return reportsWrite
        }
        override fun open(settings: LevelSettings): Boolean { opens++; return true }
    }
    private val light = PhoneLevel.LIGHT
    private val sound = PhoneLevel.SOUND


    @Test fun relativeVersusPointsEdgesAndExactDirection() {
        val h = Hardware(); val e = PhoneLevelExecutor(h)
        fun target(request: LevelRequest) = e.prepare(request).review?.target
        assertEquals(92, target(LevelRequest(light, LevelUnit.RELATIVE_PERCENT, -10))); assertEquals(77, target(LevelRequest(light, LevelUnit.POINTS, -10))); assertEquals(26, target(LevelRequest(light, LevelUnit.EXACT, 10)))
        assertNull(target(LevelRequest(light, LevelUnit.EXACT, 70, -1))); assertNull(target(LevelRequest(light, LevelUnit.EXACT, 10, 1))); assertNull(target(LevelRequest(light, LevelUnit.EXACT, 40)))
        h.raw = 6; assertNull(target(LevelRequest(light, LevelUnit.POINTS, -10))); assertEquals(32, target(LevelRequest(light, LevelUnit.POINTS, 10))); h.raw = 3; assertNull(target(LevelRequest(light, LevelUnit.POINTS, -10)))
        h.raw = 250; assertEquals(255, target(LevelRequest(light, LevelUnit.POINTS, 10))); h.raw = 255; assertNull(target(LevelRequest(light, LevelUnit.POINTS, 10)))
        assertNull(target(LevelRequest(light, LevelUnit.EXACT, 0))); assertEquals(5, target(LevelRequest(light, LevelUnit.EXACT, 2))); assertEquals(0, h.writes)
        h.raw = 0; h.max = 15; assertNull(target(LevelRequest(sound, LevelUnit.RELATIVE_PERCENT, 20))); assertEquals(2, target(LevelRequest(sound, LevelUnit.POINTS, 10)))
        val r = e.prepare(LevelRequest(sound, LevelUnit.EXACT, 50)); assertTrue(r.text.contains("53%")); assertEquals(8, r.review?.target)
    }
    @Test fun reviewDoesNotWriteAndStaleCannotApply() {
        val h = Hardware(); val e = PhoneLevelExecutor(h)
        val r = requireNotNull(e.prepare(LevelRequest(light, LevelUnit.POINTS, -10)).review); assertEquals(0, h.writes)
        h.raw--; assertTrue(e.apply(r).text.contains("changed")); assertEquals(0, h.writes)
        h.raw++; assertTrue(e.apply(r).text.contains("set to 30%")); assertEquals(1, h.writes)
        e.apply(r); assertEquals(1, h.writes)
    }
    @Test fun nativeGestureAndAskUseIdenticalCheckedWrite() {
        val a = Hardware(); val b = Hardware(); val ask = PhoneLevelExecutor(a); val ui = PhoneLevelExecutor(b)
        val user = ask.apply(requireNotNull(ask.prepare(LevelRequest(light, LevelUnit.EXACT, 61)).review)); assertEquals(user, ui.gesture(light, .61f)); assertEquals(a.raw, b.raw)
        ui.gesture(light, Float.NaN); ui.gesture(light, 3f); assertEquals(1, b.writes)
    }
    @Test fun blockedAccessAdaptiveLockAndFixedVolumeDoNotWriteOrLaunch() {
        val h = Hardware(); val e = PhoneLevelExecutor(h)
        val r = requireNotNull(e.prepare(LevelRequest(light, LevelUnit.EXACT, 80)).review); h.access = false
        assertEquals(LevelSettings.ACCESS, e.prepare(LevelRequest(light, LevelUnit.EXACT, 80)).settings); assertEquals(LevelSettings.ACCESS, e.apply(r).settings)
        assertTrue(e.prepare(LevelRequest(light, LevelUnit.READ)).text.contains("40%"))
        for (reason in listOf(LevelStatus.Blocked("Adaptive brightness", LevelSettings.DISPLAY), LevelStatus.Blocked("Locked"), LevelStatus.Blocked("Fixed", LevelSettings.SOUND))) {
            h.blocked = reason; assertEquals(reason.text, e.gesture(light, .8f).text); assertEquals(reason.text, e.apply(r).text)
        }
        assertEquals(0, h.writes); assertEquals(0, h.opens); e.open(LevelSettings.ACCESS); assertEquals(1, h.opens); assertEquals(0, h.writes)
    }
    @Test fun refusedClampedAndUnreadableWritesNeverReportSuccess() {
        for (h in listOf(Hardware().apply { mismatch = true }, Hardware().apply { reportsWrite = false }, Hardware().apply { breakReadback = true })) {
            val r = PhoneLevelExecutor(h).gesture(light, .8f); assertFalse(r.text, r.text.contains("is set to")); assertTrue(r.text.contains("verif")); assertEquals(1, h.writes)
        }
    }
}
