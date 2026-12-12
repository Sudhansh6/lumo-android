package com.sudhansh6.lumo

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Device diagnostic only. Requests contain a synthetic UUID and phase, not a URL or user session. */
internal object SourceProfileProbe {
    private val one = Mutex()
    const val RUN = "fixture-run"
    const val PHASE = "fixture-phase"
    const val OUTCOME = "fixture-outcome"
    const val BOOT = "fixture-boot"
    const val COMMAND = 1
    const val REPLY = 2
    enum class Step { SEED, CHECK, EMPTY, ERASE, AUTHOR, CHECK_FOREIGN }
    enum class Phase(val directorySlot: Int, val directoryStep: Step) {
        DIRECTORY_A_SEED(0, Step.SEED), DIRECTORY_B_SEED(1, Step.SEED),
        DIRECTORY_A_CHECK(0, Step.CHECK), DIRECTORY_B_CHECK(1, Step.CHECK),
        DIRECTORY_RELINK(2, Step.EMPTY), DIRECTORY_A_ERASE(0, Step.ERASE),
        DIRECTORY_B_ERASE(1, Step.ERASE), DIRECTORY_A_EMPTY(0, Step.EMPTY), DIRECTORY_B_EMPTY(1, Step.EMPTY),
        DIRECTORY_B_FOREIGN(1, Step.CHECK_FOREIGN), DIRECTORY_A_AUTHOR(0, Step.AUTHOR),
    }
    enum class Outcome { OK, FAILED }
    data class Reply(val outcome: Outcome, val boot: String)

    fun accepts(text: String): Boolean = text.length < 80 &&
        text.trim().trimEnd('?', '!', '.').lowercase(Locale.ROOT) in
            setOf("check browser source isolation", "check browser storage isolation")

    fun acceptsReader(text: String): Boolean = text.length < 80 &&
        text.trim().trimEnd('?', '!', '.').lowercase(Locale.ROOT) == "check signed-in reader authoring"

    suspend fun checkReader(context: Context): String {
        val app = context.applicationContext
        if (app.phoneLocked() || TestData.shown(app)) return "Unlock the phone to check signed-in reader authoring."
        val now = System.currentTimeMillis()
        val job = MindSourceJobs.Job(UUID.randomUUID(), now, now)
        if (MindDeviceRuntime.localJobStep(app, job.frame(MindCompanionWire.Kind.SOURCE_BEGIN, now)) !=
            MindCompanionWire.Outcome.RUN_LOCAL) return "The Mind couldn’t start the synthetic reader check."
        val result = check(app, author = true)
        val done = if (result.startsWith(READER_OK)) MindCompanionWire.Kind.SOURCE_SYNCED else MindCompanionWire.Kind.SOURCE_FAILED
        if (MindDeviceRuntime.localJobStep(app, job.frame(done, System.currentTimeMillis()))?.name != done.name)
            return "The Mind couldn’t finish the synthetic reader check."
        return result
    }

    private const val READER_OK = "Synthetic signed-in reader passed locally:"

    suspend fun check(context: Context, author: Boolean = false): String = one.withLock {
        val app = context.applicationContext
        if (app.phoneLocked() || TestData.shown(app)) return "Unlock the phone to check local browser storage isolation."
        val prefs = app.getSharedPreferences("source_directory_probe_pending", Context.MODE_PRIVATE)
        val boots = hashSetOf<String>()
        suspend fun runStep(id: String, phase: Phase): Boolean {
            val reply = step(app, id, phase)
            delay(750)
            return reply != null && reply.outcome == Outcome.OK && boots.add(reply.boot)
        }
        suspend fun clean(id: String): Boolean {
            val a = runStep(id, Phase.DIRECTORY_A_ERASE)
            val b = runStep(id, Phase.DIRECTORY_B_ERASE)
            val aChecked = a && runStep(id, Phase.DIRECTORY_A_EMPTY)
            val bChecked = b && runStep(id, Phase.DIRECTORY_B_EMPTY)
            return aChecked && bChecked
        }
        val stranded = withContext(Dispatchers.IO) { prefs.getString(RUN, null) }
        if (stranded != null && (SourceProfileScope.fixture(stranded) == null || !clean(stranded)))
            return "An earlier synthetic storage check hasn’t been cleaned up. No accounts were opened."
        val id = UUID.randomUUID().toString()
        if (!withContext(Dispatchers.IO) { prefs.edit().putString(RUN, id).commit() })
            return "Couldn’t start the synthetic storage check."
        val isolation = listOf(Phase.DIRECTORY_A_SEED, Phase.DIRECTORY_B_SEED, Phase.DIRECTORY_A_CHECK,
            Phase.DIRECTORY_B_CHECK, Phase.DIRECTORY_RELINK).all { runStep(id, it) }
        val reader = !author || isolation && runStep(id, Phase.DIRECTORY_B_FOREIGN) && runStep(id, Phase.DIRECTORY_A_AUTHOR)
        val cleaned = clean(id)
        if (cleaned) withContext(Dispatchers.IO) { prefs.edit().remove(RUN).commit() }
        if (!cleaned) "The browser storage check didn’t finish; synthetic cleanup is pending. No accounts were opened."
        else if (!isolation) "The browser storage isolation check didn’t pass. No accounts were opened."
        else if (!reader) "The synthetic signed-in reader check didn’t pass. No accounts were opened."
        else if (author) "$READER_OK separate storage, wrong-source denial, learned and repaired mappings, sign-out denial, and cleanup. No accounts were opened and no reader was saved."
        else "Cold browser storage isolation passed locally: separate cookies and storage, new link empty, off-site navigation blocked, and synthetic cleanup verified. No accounts were opened."
    }

    private suspend fun step(app: Context, run: String, phase: Phase): Reply? = withContext(Dispatchers.Main.immediate) {
        if (app.phoneLocked()) return@withContext null
        val result = CompletableDeferred<Reply?>()
        val receiver = Messenger(Handler(Looper.getMainLooper()) { msg ->
            if (msg.what != REPLY || msg.sendingUid != app.applicationInfo.uid) return@Handler false
            val boot = msg.data.getString(BOOT).orEmpty()
            val outcome = Outcome.entries.firstOrNull { it.name == msg.data.getString(OUTCOME) }
            result.complete(outcome?.takeIf { boot.matches(Regex("[a-f0-9-]{36}")) }?.let { Reply(it, boot) })
            true
        })
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                if (result.isCompleted) return
                val message = Message.obtain(null, COMMAND).apply {
                    replyTo = receiver
                    data = Bundle().apply { putString(RUN, run); putString(PHASE, phase.name) }
                }
                if (runCatching { Messenger(binder).send(message) }.isFailure) result.complete(null)
            }
            override fun onServiceDisconnected(name: ComponentName) { result.complete(null) }
            override fun onBindingDied(name: ComponentName) { result.complete(null) }
            override fun onNullBinding(name: ComponentName) { result.complete(null) }
        }
        if (!runCatching { app.bindService(Intent(app, SourceProfileProbeService::class.java), connection, Context.BIND_AUTO_CREATE) }
                .getOrDefault(false)) return@withContext null
        try { withTimeoutOrNull(49_000) { result.await() } }
        finally { runCatching { app.unbindService(connection) } }
    }
}
