package com.sudhansh6.lumo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SystemLogTest {
    private val raw = listOf(
        "--------- beginning of crash",
        "1763560000.100  4321  4321 E AndroidRuntime: FATAL EXCEPTION: main",
        "1763560000.101  4321  4321 E AndroidRuntime: Process: com.google.android.apps.maps, PID: 4321",
        "1763560000.102  4321  4321 E AndroidRuntime: java.lang.IllegalStateException: boom",
        "1763560000.103  4321  4321 E AndroidRuntime: \tat com.example.Foo.bar(Foo.kt:1)",
        "1763560100.000  1000  1200 E ActivityManager: ANR in com.spotify.music (com.spotify.music/.MainActivity)",
        "1763560200.000   555   555 F DEBUG   : pid: 555, tid: 556, name: RenderThread  >>> com.android.chrome <<<",
        "1763560300.500  2000  2001 E WifiService: scan failed",
        "not a log line"
    )

    @Test fun parsesEpochLines() {
        val line = SystemLog.parse(raw[7])!!
        assertEquals(SystemLog.Line(1_763_560_300_500, 2000, 'E', "WifiService", "scan failed"), line)
        assertNull(SystemLog.parse(raw[0]))
        assertEquals("DEBUG", SystemLog.parse(raw[6])!!.tag)
    }

    @Test fun findsCrashesNativeCrashesAndFreezes() {
        val problems = SystemLog.problems(raw.mapNotNull(SystemLog::parse))
        assertEquals(
            listOf(
                SystemLog.Problem(1_763_560_000_100, SystemLog.Kind.CRASH, "com.google.android.apps.maps", "java.lang.IllegalStateException: boom"),
                SystemLog.Problem(1_763_560_100_000, SystemLog.Kind.FREEZE, "com.spotify.music", "com.spotify.music/.MainActivity"),
                SystemLog.Problem(1_763_560_200_000, SystemLog.Kind.NATIVE_CRASH, "com.android.chrome", "pid: 555, tid: 556")
            ),
            problems
        )
        val snapshot = SystemLog.Snapshot(true, problems, emptyList())
        val label = { pkg: String -> pkg.substringAfterLast('.').replaceFirstChar { it.uppercase() } }
        assertEquals("2 crashes and 1 not responding: Maps, Music, Chrome.", SystemLog.summary(snapshot, 0, label))
        assertNull(SystemLog.summary(snapshot, 1_763_560_300_000, label))
    }

    @Test fun snapshotTimesOutEvenWhenThePipeDoesNotReachEofAndStopsTheChild() {
        val stopped = java.util.concurrent.CountDownLatch(1)
        val blocked = object : java.io.InputStream() {
            override fun read(): Int { stopped.await(); return -1 }
        }
        val child = object : Process() {
            override fun getInputStream() = blocked
            override fun getErrorStream() = byteArrayOf().inputStream()
            override fun getOutputStream() = java.io.ByteArrayOutputStream()
            override fun exitValue() = 0
            override fun waitFor() = 0
            override fun destroy() = stopped.countDown()
        }
        org.junit.Assert.assertThrows(java.util.concurrent.TimeoutException::class.java) { SystemLog.readLines(child, 25) }
        assertEquals(0L, stopped.count)
    }

    @Test fun routesLogQuestions() {
        listOf("What crashed today?", "why does Maps keep freezing", "show the system log", "any ANRs?").forEach { assertTrue(it, SystemLogQuestion.matches(it)) }
        listOf("What's on my calendar?", "add a timer").forEach { assertFalse(it, SystemLogQuestion.matches(it)) }
    }
}
