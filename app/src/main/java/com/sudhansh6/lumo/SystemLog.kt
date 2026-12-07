package com.sudhansh6.lumo

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

/**
 * Android's system log as device-level context (PLAT-3): app crashes, native crashes and "not
 * responding" freezes from the crash, main and system buffers, plus the latest errors. Needs
 * READ_LOGS (granted over adb); without it logcat shows only Lumo's own lines, so [read] says so.
 * Read on demand, on the phone only: log lines can hold personal data and never leave the phone.
 */
internal object SystemLog {
    data class Line(val at: Long, val pid: Int, val priority: Char, val tag: String, val message: String)

    enum class Kind(val label: String) { CRASH("Crashed"), NATIVE_CRASH("Crashed (native)"), FREEZE("Not responding") }

    /** One app problem: [app] is a package or process name. */
    data class Problem(val at: Long, val kind: Kind, val app: String, val detail: String)

    data class Snapshot(val readable: Boolean, val problems: List<Problem>, val errors: List<Line>, val available: Boolean = readable) {
        fun problemsSince(at: Long) = problems.filter { it.at >= at }
        fun errorsSince(at: Long) = errors.filter { it.at >= at }
    }

    fun canRead(context: Context) = context.checkSelfPermission(Manifest.permission.READ_LOGS) == PackageManager.PERMISSION_GRANTED

    /** Blocking (call off the main thread); bounded to [MAX_LINES] lines and [TIMEOUT_S] seconds. */
    fun read(context: Context): Snapshot {
        if (!canRead(context)) return Snapshot(readable = false, problems = emptyList(), errors = emptyList())
        val lines = try {
            val process = ProcessBuilder("logcat", "-d", "-v", "epoch", "-b", "crash", "-b", "main", "-b", "system", "-t", "$MAX_LINES", "*:E")
                .redirectErrorStream(true).start()
            readLines(process, TIMEOUT_S * 1_000)
        } catch (interrupted: InterruptedException) {
            throw interrupted
        } catch (_: Exception) {
            return Snapshot(readable = true, problems = emptyList(), errors = emptyList(), available = false)
        }
        return Snapshot(readable = true, problems = problems(lines), errors = lines.filter { it.tag !in problemTags }.takeLast(MAX_ERRORS))
    }

    /** Bound the pipe read itself, not just waitFor() after EOF. A screen closing interrupts get(). */
    internal fun readLines(process: Process, timeoutMs: Long): List<Line> {
        val read = FutureTask {
            var seen = 0
            val lines = process.inputStream.bufferedReader().useLines { seq ->
                seq.take(MAX_LINES).onEach { seen++ }.mapNotNull(::parse).toList()
            }
            // A short read should end normally. Never interpret logcat failing as an empty buffer.
            if (seen < MAX_LINES) check(process.waitFor() == 0)
            lines
        }
        return try {
            Thread(read, "device-log-snapshot").apply { isDaemon = true; start() }
            read.get(timeoutMs, TimeUnit.MILLISECONDS)
        } finally {
            process.destroyForcibly()
            read.cancel(true)
        }
    }

    private val linePattern = Regex("""^\s*(\d+)\.(\d{3})\s+(\d+)\s+\d+\s+([VDIWEF])\s+(.*?)\s*: ?(.*)$""")

    /** `logcat -v epoch`: "1763560000.123  1234  1240 E Tag     : message". */
    fun parse(raw: String): Line? {
        val m = linePattern.find(raw) ?: return null
        val (seconds, millis, pid, priority, tag, message) = m.destructured
        return Line(seconds.toLong() * 1_000 + millis.toLong(), pid.toInt(), priority.first(), tag.take(64), message.take(400))
    }

    /** Java crashes (AndroidRuntime FATAL EXCEPTION blocks), native crashes (debuggerd ">>> name <<<") and ANRs. */
    fun problems(lines: List<Line>): List<Problem> {
        val out = mutableListOf<Problem>()
        var crash: Triple<Long, Int, String?>? = null // at, pid, process
        for (line in lines) {
            val m = line.message
            when {
                line.tag == "AndroidRuntime" && m.startsWith("FATAL EXCEPTION") -> crash = Triple(line.at, line.pid, null)
                line.tag == "AndroidRuntime" && crash != null && line.pid == crash.second && m.startsWith("Process: ") ->
                    crash = crash.copy(third = m.removePrefix("Process: ").substringBefore(',').trim())
                line.tag == "AndroidRuntime" && crash != null && line.pid == crash.second && crash.third != null -> {
                    out += Problem(crash.first, Kind.CRASH, crash.third!!, m.trim().take(160))
                    crash = null
                }
                line.tag == "DEBUG" && ">>> " in m && " <<<" in m ->
                    out += Problem(line.at, Kind.NATIVE_CRASH, m.substringAfter(">>> ").substringBefore(" <<<").trim(), m.substringBefore(", name:").trim().take(160))
                line.tag == "ActivityManager" && m.startsWith("ANR in ") ->
                    out += Problem(line.at, Kind.FREEZE, m.removePrefix("ANR in ").substringBefore(' ').trim(), m.substringAfter(" (", "").substringBefore(')').take(160))
            }
        }
        return out.sortedBy { it.at }
    }

    /** One sentence of device context for Ask: what crashed or froze since [since]; null when nothing. */
    fun summary(snapshot: Snapshot, since: Long, label: (String) -> String): String? {
        val recent = snapshot.problemsSince(since)
        if (recent.isEmpty()) return null
        val apps = recent.groupBy { label(it.app) }.entries.sortedByDescending { it.value.size }
            .joinToString(", ") { (name, list) -> if (list.size > 1) "$name ×${list.size}" else name }
        val crashes = recent.count { it.kind != Kind.FREEZE }
        val freezes = recent.size - crashes
        val counts = listOfNotNull(
            crashes.takeIf { it > 0 }?.let { "$it ${if (it == 1) "crash" else "crashes"}" },
            freezes.takeIf { it > 0 }?.let { "$it not responding" }
        ).joinToString(" and ")
        return "$counts: $apps."
    }

    /** An app's launcher label for a package or process name ("com.foo:remote"); the name itself when unknown. */
    fun appLabel(context: Context, app: String): String {
        val pkg = app.substringBefore(':')
        return runCatching { context.packageManager.run { getApplicationLabel(getApplicationInfo(pkg, 0)).toString() } }.getOrDefault(pkg)
    }

    private val problemTags = setOf("AndroidRuntime", "DEBUG")
    private const val MAX_LINES = 3_000
    private const val MAX_ERRORS = 60
    private const val TIMEOUT_S = 3L
}

/** Settings' projection, separate from the on-device Ask reader. Unknown strings never pass through. */
internal data class DeviceLogView(val readable: Boolean, val available: Boolean, val at: Long,
    val problemCount: Int, val errorCount: Int, val rows: List<DiagnosticEntry>) {
    companion object {
        fun from(snapshot: SystemLog.Snapshot, now: Long, zone: ZoneId): DeviceLogView {
            val midnight = Instant.ofEpochMilli(now).atZone(zone).toLocalDate().atStartOfDay(zone).toInstant().toEpochMilli()
            val problems = snapshot.problems.filter { it.at in midnight..now }
            val errors = snapshot.errors.filter { it.at > now - DiagnosticHistory.HOUR_MS && it.at <= now &&
                !(it.tag == "ActivityManager" && it.message.startsWith("ANR in ")) }
            val rows = problems.map { DiagnosticEntry(it.at, "Android app", it.kind.label) } + errors.map { line ->
                // The process name, free-form log tag, raw message and exception can all contain private data.
                val component = when (line.tag) {
                    "WifiService", "ConnectivityService" -> "Android connectivity"
                    "AudioService", "AudioFlinger" -> "Android audio"
                    "CameraService" -> "Android camera"
                    "ActivityManager", "ActivityTaskManager" -> "Android apps"
                    "LumoLog" -> "Lumo"
                    else -> "Android log"
                }
                val event = if (line.tag == "LumoLog") LogEvent.entries.find { it.name == line.message.substringBefore(' ') } else null
                DiagnosticEntry(line.at, event?.component ?: component, event?.problem ?: "An error was reported; details are hidden.")
            }
            return DeviceLogView(snapshot.readable, snapshot.available, now, problems.size, errors.size, rows.sortedByDescending { it.at })
        }
    }
}

/** Ask questions the system log answers ("what crashed today?", "why does Maps keep freezing?"). */
internal object SystemLogQuestion {
    const val WINDOW_MS = 24 * 3_600_000L
    private val pattern = Regex("""(?i)\b(crash(e[sd]|ing)?|froze|freez(e|es|ing)|not responding|anrs?|system log|logcat|error log)\b""")
    fun matches(text: String) = pattern.containsMatchIn(text)
}
