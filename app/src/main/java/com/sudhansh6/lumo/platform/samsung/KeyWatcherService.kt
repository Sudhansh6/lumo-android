package com.sudhansh6.lumo

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.min

/**
 * Side key input. One UI consumes the Bixby key before apps or accessibility services see it,
 * but logs one `startBixbyService … interactive=<screen on>` line per key edge. This service tails
 * that line (READ_LOGS, granted via adb), classifies edges with [BixbyGestureDetector], and routes a
 * double press: to the open camera (its shutter), else to the voice note (starts it, or Done when open).
 * A single press does nothing: it fired by accident too often.
 */
class KeyWatcherService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private val detector = BixbyGestureDetector()
    private val stopping = AtomicBoolean(false)
    @Volatile private var process: Process? = null
    @Volatile private var readerThread: Thread? = null
    private var retryDelayMs = INITIAL_RETRY_MS
    private var lastEdgeTimeMs = 0L
    private val startedAtMs = System.currentTimeMillis()

    override fun onCreate() {
        super.onCreate()
        active = this
        createNotificationChannel()
        startForeground(NOTIFICATION_ID, buildNotification())
        startReaderIfNeeded()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startReaderIfNeeded()
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        stopping.set(true)
        if (active === this) active = null
        handler.removeCallbacksAndMessages(null)
        process?.destroy()
        readerThread?.interrupt()
        super.onDestroy()
    }

    /** Main thread only. */
    private fun onEdge(timeMs: Long) {
        val gesture = detector.onEdge(timeMs) ?: return
        val target = if (VideoNoteActivity.resumed) VideoNoteActivity::class.java else VoiceNoteActivity::class.java
        LumoLog.record(LogEvent.KEY_GESTURE, state = gesture)
        runCatching { startActivity(Intent(this, target).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            .onFailure { LumoLog.record(LogEvent.KEY_ACTIVITY_FAILED, failure = it) }
    }

    private fun startReaderIfNeeded() {
        if (stopping.get() || readerThread?.isAlive == true) return
        readerThread = Thread({ readLogcatUntilStopped() }, "LumoKey-logcat").apply { start() }
    }

    private fun readLogcatUntilStopped() {
        while (!stopping.get()) {
            try {
                val child = ProcessBuilder("logcat", "-v", "epoch", "-T", "1", "PhoneWindowManagerExtension:D", "*:S")
                    .redirectErrorStream(true)
                    .start()
                process = child
                LumoLog.record(LogEvent.KEY_READER_STARTED)
                retryDelayMs = INITIAL_RETRY_MS
                BufferedReader(InputStreamReader(child.inputStream)).use { reader ->
                    while (!stopping.get()) {
                        val line = reader.readLine() ?: break
                        val edge = parseEdge(line) ?: continue
                        // `-T 1` replays the newest buffered line on every (re)start; drop stale or repeated edges.
                        if (edge.first <= lastEdgeTimeMs || edge.first < startedAtMs - STALE_GRACE_MS) continue
                        lastEdgeTimeMs = edge.first
                        handler.post { onEdge(edge.first) }
                    }
                }
                val exitCode = runCatching { child.waitFor() }.getOrDefault(-1)
                if (!stopping.get()) LumoLog.record(LogEvent.KEY_READER_EXITED, code = exitCode)
            } catch (error: Exception) {
                if (!stopping.get()) LumoLog.record(LogEvent.KEY_READER_FAILED, failure = error)
            } finally {
                process?.destroy()
                process = null
            }
            if (stopping.get()) return
            try {
                Thread.sleep(retryDelayMs)
            } catch (_: InterruptedException) {
                if (stopping.get()) return
            }
            retryDelayMs = min(retryDelayMs * 2, MAX_RETRY_MS)
        }
    }

    private fun createNotificationChannel() {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Side key", NotificationManager.IMPORTANCE_MIN)
        )
    }

    private fun buildNotification(): Notification {
        val openApp = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Side key ready")
            .setOngoing(true)
            .setContentIntent(openApp)
            .build()
    }

    companion object {
        private const val TAG = "LumoKey"
        private const val CHANNEL_ID = "lumo_side_key"
        private const val NOTIFICATION_ID = 7021
        private const val INITIAL_RETRY_MS = 1_000L
        private const val MAX_RETRY_MS = 30_000L
        private const val STALE_GRACE_MS = 1_000L
        @Volatile private var active: KeyWatcherService? = null

        /** Parses `<epoch.millis> … startBixbyService … interactive=<bool>` into (timeMs, screenOn). */
        internal fun parseEdge(line: String): Pair<Long, Boolean>? {
            if (!line.contains("startBixbyService")) return null
            val stamp = line.trimStart().substringBefore(' ')
            val seconds = stamp.substringBefore('.').toLongOrNull() ?: return null
            val millis = stamp.substringAfter('.', "0").take(3).padEnd(3, '0').toLongOrNull() ?: 0L
            val screenOn = line.substringAfter("interactive=", "true").startsWith("true")
            return seconds * 1_000 + millis to screenOn
        }

        fun start(context: Context) {
            runCatching { context.startForegroundService(Intent(context, KeyWatcherService::class.java)) }
                .onFailure { LumoLog.record(LogEvent.KEY_WATCHER_START_FAILED, failure = it) }
        }

        /** Debug builds: feed synthetic edges through the production classifier and routing. */
        fun injectEdges(offsetsMs: List<Long>): Boolean {
            val service = active ?: return false
            val start = System.currentTimeMillis()
            offsetsMs.forEach { offset -> service.handler.postDelayed({ service.onEdge(start + offset) }, offset) }
            return true
        }
    }
}
