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
    const val COMPAT_HOST = "compat-host"
    const val COMPAT_DESKTOP = "compat-desktop"
    const val COMMAND = 1
    const val REPLY = 2
    enum class Step { SEED, CHECK, EMPTY, ERASE, AUTHOR, CHECK_FOREIGN, PREVIEW, APPLY, REFRESH, UNDO, REMOVED, PUBLIC_COMPAT }
    enum class Phase(val directorySlot: Int, val directoryStep: Step) {
        DIRECTORY_A_SEED(0, Step.SEED), DIRECTORY_B_SEED(1, Step.SEED),
        DIRECTORY_A_CHECK(0, Step.CHECK), DIRECTORY_B_CHECK(1, Step.CHECK),
        DIRECTORY_RELINK(2, Step.EMPTY), DIRECTORY_A_ERASE(0, Step.ERASE),
        DIRECTORY_B_ERASE(1, Step.ERASE), DIRECTORY_A_EMPTY(0, Step.EMPTY), DIRECTORY_B_EMPTY(1, Step.EMPTY),
        DIRECTORY_B_FOREIGN(1, Step.CHECK_FOREIGN), DIRECTORY_A_AUTHOR(0, Step.AUTHOR),
        LIFECYCLE_PREVIEW(0, Step.PREVIEW), LIFECYCLE_APPLY(0, Step.APPLY),
        LIFECYCLE_REFRESH(0, Step.REFRESH), LIFECYCLE_UNDO(0, Step.UNDO), LIFECYCLE_REMOVED(0, Step.REMOVED),
        PUBLIC_COMPATIBILITY(0, Step.PUBLIC_COMPAT),
    }
    enum class Outcome { OK, FAILED, COMPAT_SIGN_IN, COMPAT_UNSUPPORTED, COMPAT_REDIRECT, COMPAT_ROUTE, COMPAT_INCONCLUSIVE }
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

    enum class Lifecycle(val command: String, val phase: Phase, val label: String) {
        LINK("link synthetic reader", Phase.DIRECTORY_A_SEED, "Link practice site"),
        REVIEW("review synthetic reader", Phase.LIFECYCLE_PREVIEW, "Learn and review reader"),
        APPLY("apply synthetic reader", Phase.LIFECYCLE_APPLY, "Apply practice reader"),
        REFRESH("refresh synthetic reader", Phase.LIFECYCLE_REFRESH, "Refresh practice site"),
        UNDO("undo synthetic reader", Phase.LIFECYCLE_UNDO, "Undo practice reader"),
        UNLINK("unlink synthetic reader", Phase.DIRECTORY_A_ERASE, "Unlink practice site"),
    }

    enum class LinkView { LINKED, REVIEW, APPLIED, CLEANUP }
    private const val VIEW = "stage"
    const val LIFECYCLE_UPDATED = "sources.synthetic.updated"
    private fun lifecyclePrefs(context: Context) = context.getSharedPreferences("synthetic_reader_lifecycle", Context.MODE_PRIVATE)
    fun linkView(context: Context): LinkView? {
        if (context.phoneLocked() || TestData.shown(context)) return null
        val prefs = lifecyclePrefs(context)
        if (prefs.getString(RUN, null) == null) return null
        return LinkView.entries.firstOrNull { it.name == prefs.getString(VIEW, null) } ?: LinkView.CLEANUP
    }

    fun lifecycleRequest(text: String): Lifecycle? = text.takeIf { it.length < 80 }
        ?.trim()?.trimEnd('?', '!', '.')?.lowercase(Locale.ROOT)?.let { value ->
            Lifecycle.entries.singleOrNull { it.command == value }
        }

    suspend fun lifecycle(context: Context, action: Lifecycle): String = one.withLock {
        val app = context.applicationContext
        if (app.phoneLocked() || TestData.shown(app)) return "Unlock the phone to check the synthetic reader."
        val prefs = lifecyclePrefs(app)
        val previous = withContext(Dispatchers.IO) { prefs.getString(RUN, null) }
        val current = linkView(app)
        if (previous != null && SourceProfileScope.fixture(previous) == null) return "The practice connection couldn’t be resumed."
        if (previous == null && action != Lifecycle.LINK) return "No practice site is linked. Link it in Sources first."
        if (previous != null && action == Lifecycle.LINK) return "The practice site is already linked. Unlink it first."
        if (action == Lifecycle.REVIEW && current != LinkView.LINKED) return "Undo the current practice reader before learning another."
        if (action == Lifecycle.APPLY && current != LinkView.REVIEW) return "No practice reader is awaiting review."
        if (action == Lifecycle.REFRESH && current != LinkView.APPLIED) return "No practice reader has been applied."
        if (action == Lifecycle.UNDO && current !in setOf(LinkView.REVIEW, LinkView.APPLIED)) return "No practice reader to undo."
        val id = previous ?: UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        val job = MindSourceJobs.Job(UUID.randomUUID(), now, now)
        if (MindDeviceRuntime.localJobStep(app, job.frame(MindCompanionWire.Kind.SOURCE_BEGIN, now)) !=
            MindCompanionWire.Outcome.RUN_LOCAL) return "The Mind couldn’t start the practice site check."

        val boots = hashSetOf<String>()
        suspend fun cold(phase: Phase): Boolean {
            val outcome = step(app, id, phase)
            delay(750)
            return !app.phoneLocked() && outcome != null && outcome.outcome == Outcome.OK && boots.add(outcome.boot)
        }
        suspend fun mark(view: LinkView?): Boolean = withContext(Dispatchers.IO) {
            if (view == null) prefs.edit().remove(RUN).remove(VIEW).commit()
            else prefs.edit().putString(RUN, id).putString(VIEW, view.name).commit()
        }
        // A crash between phases leaves a visible Unlink recovery, not a reused grant. Begin
        // Unlink by revoking reads, then erase and independently check only this exact fixture.
        val success = when (action) {
            Lifecycle.LINK -> mark(LinkView.CLEANUP) && cold(action.phase) && mark(LinkView.LINKED)
            Lifecycle.REVIEW -> mark(LinkView.CLEANUP) && cold(action.phase) && mark(LinkView.REVIEW)
            Lifecycle.APPLY -> mark(LinkView.CLEANUP) && cold(action.phase) && mark(LinkView.APPLIED)
            Lifecycle.REFRESH -> cold(action.phase)
            Lifecycle.UNDO -> mark(LinkView.CLEANUP) && cold(action.phase) &&
                cold(Phase.LIFECYCLE_REMOVED) && mark(LinkView.LINKED)
            Lifecycle.UNLINK -> mark(LinkView.CLEANUP) && cold(action.phase) &&
                cold(Phase.DIRECTORY_A_EMPTY) && mark(null)
        }
        LumoBus.publish(LIFECYCLE_UPDATED)
        val done = if (success) MindCompanionWire.Kind.SOURCE_SYNCED else MindCompanionWire.Kind.SOURCE_FAILED
        if (MindDeviceRuntime.localJobStep(app, job.frame(done, System.currentTimeMillis()))?.name != done.name)
            return "The Mind couldn’t finish recording the check. Review the practice connection in Sources."
        if (!success) return "The practice check didn’t pass. Review or unlink the practice connection in Sources."
        when (action) {
            Lifecycle.LINK -> "Practice site linked in an isolated browser. No account was opened."
            Lifecycle.REVIEW -> "Practice reader ready for review. It found 3 records and matched 4 new ones. Nothing is active yet."
            Lifecycle.APPLY -> "Practice reader saved locally."
            Lifecycle.REFRESH -> "Saved practice reader found 4 new records after a cold browser restart."
            Lifecycle.UNDO -> "Practice reader removed. The practice site remains linked."
            Lifecycle.UNLINK -> "Practice site unlinked. A fresh browser confirmed its test storage was cleared."
        }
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

    suspend fun compatibility(context: Context, request: PublicBrowserCompatibility.Request): String = one.withLock {
        val app = context.applicationContext
        if (app.phoneLocked() || TestData.shown(app)) return "Open Home on the unlocked phone to check browser compatibility."
        val profile = PublicBrowserCompatibility.profile(WebSites.all(app), request.source)
            ?.takeIf { !request.desktop || it.desktop }
            ?: return "There is no isolated public browser check for that source in this mode. No account was opened."
        val result = step(app, UUID.randomUUID().toString(), Phase.PUBLIC_COMPATIBILITY, profile.host, request.desktop)?.outcome
        when (result) {
            Outcome.COMPAT_SIGN_IN -> "The public sign-in screen loaded in a fresh phone browser. No account was linked; signed-in reads and replies weren’t tested."
            Outcome.COMPAT_UNSUPPORTED -> "The site displayed a browser support warning in a fresh phone browser. No account was opened."
            Outcome.COMPAT_REDIRECT -> "The public page redirected to another origin. The check stopped before sign-in; no account was opened."
            Outcome.COMPAT_ROUTE -> "The public page redirected to a different path on the same site. The check stopped before sign-in; no account was opened."
            else -> "The isolated browser check couldn’t verify the public sign-in screen. No account was opened."
        }
    }

    private suspend fun step(app: Context, run: String, phase: Phase, compatHost: String? = null,
                             desktop: Boolean = false): Reply? = withContext(Dispatchers.Main.immediate) {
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
                    data = Bundle().apply { putString(RUN, run); putString(PHASE, phase.name); compatHost?.let { putString(COMPAT_HOST, it); putBoolean(COMPAT_DESKTOP, desktop) } }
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
