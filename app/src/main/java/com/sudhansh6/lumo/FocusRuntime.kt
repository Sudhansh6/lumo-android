package com.sudhansh6.lumo

import android.app.KeyguardManager
import android.content.Context
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.File
import java.time.ZonedDateTime

/** Background events and opening a card are not an explicit refresh. */
internal fun UiConfig.collectFocusSources(explicitRefresh: Boolean) = focusAutoCollect || explicitRefresh

/** Owns collection read models; source content is not copied into durable Focus files. */
internal object FocusRuntime {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val refreshes = FocusRefreshes()
    val refreshStatus = refreshes.state
    private data class Change(val live: Boolean, val sequence: Long)
    @Volatile private var sequence = 0L
    private val changes = Channel<Change>(Channel.CONFLATED)
    @Synchronized private fun changed(live: Boolean) { changes.trySend(Change(live, ++sequence)) }
    // Under lock: a debounced source event already covered by an explicit scan needn't rerun that scan.
    private val covered = mutableMapOf<String, Long>()
    private val lock = Mutex()
    private val state = MutableStateFlow<Map<String, FocusModel>>(emptyMap())
    val models = state.asStateFlow()
    // The one Home scope: a Focus is Home filtered to it (null = all of Home). Lock and Exit clear it.
    private val scoped = MutableStateFlow<String?>(null)
    val active = scoped.asStateFlow()
    private val homeRequests = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val openHomeRequests = homeRequests.asSharedFlow()

    fun tabs(context: Context) = combine(FocusStore.revisions, active) { _, id ->
        FocusTabs.snapshot(FocusStore.list(context.applicationContext), id)
    }.distinctUntilChanged().flowOn(Dispatchers.IO)
    private val cloudAttempted = mutableMapOf<String, String>()
    private val vectors = mutableMapOf<String, Pair<String, FloatArray>>()
    private val sources = setOf("notification.posted", "notification.removed", "calendar.changed", "note.saved", "note.edited", "note.deleted",
        "notes.imported", "transcript.ready", "search.indexed", "context.web", "context.email")
    private const val CHIP_MS = 20_000L
    @Volatile private var lastScan = 0L
    private var engine: OnDeviceEmbedder? = null
    @Volatile private var evidenceRevision = 0L
    private var started = false
    private var mediaObserver: ContentObserver? = null

    @Synchronized fun start(context: Context) {
        if (started) return
        started = true
        val app = context.applicationContext
        FocusLink.provider = object : FocusLink.Provider {
            override fun summary(focus: Focus, now: ZonedDateTime): FocusSummary? {
                if (!unlocked(app)) return null
                val model = state.value[focus.id]?.takeIf { it.focus.title == focus.title } ?: FocusModel(focus, gathering = true)
                return FocusRuntime.summary(model, now)
            }

            override fun open(context: Context, id: String) = FocusRuntime.open(context, id)
        }
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            LumoBus.events.collect { event ->
                when {
                    event.type == "view.updated" && event.payload["source"] == "focus" -> {
                        val focuses = FocusStore.list(app)
                        refreshes.retain(focuses); changed(false)
                        // A deleted (or merged-away) Focus can't stay Home's scope; Undo brings the Focus back, not the scope.
                        scoped.value?.let { id -> if (focuses.none { it.id == id }) exit() }
                    }
                    event.type == "view.updated" && event.payload["source"] == "cloud_consent" -> changed(false)
                    event.type == "screen.off" || event.type == "screen.changed" && !unlocked(app) ||
                        event.type == "view.updated" && event.payload["source"] == "test-data" -> { close(); invalidateEvidence() }
                    event.type == "view.updated" && event.payload["source"] == "notes" ||
                        event.type in setOf("note.edited", "note.deleted", "notes.imported") -> invalidateEvidence("notes")
                    event.type == "view.updated" && event.payload["source"] == "notification-understanding" -> changed(true)
                    event.type in sources -> changed(true)
                    event.type == "screen.changed" && (state.value.isEmpty() || System.currentTimeMillis() - lastScan > 60_000) -> changed(true)
                }
            }
        }
        scope.launch {
            for (first in changes) {
                delay(450)
                var event = first
                while (true) { val next = changes.tryReceive().getOrNull() ?: break; event = next.copy(live = event.live && next.live) }
                try { lock.withLock { reconcile(app, event) } }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { LumoLog.focusFailure(FocusFailureReason.REFRESH) }
            }
        }
        scope.launch {
            val config = UiConfigStore.shared(app.filesDir)
            config.load()
            config.state.map { it.config.focusAutoCollect }.distinctUntilChanged().drop(1).collect { invalidateEvidence() }
        }
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) { changed(true) }
        }
        mediaObserver = observer
        listOf(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, MediaStore.Downloads.EXTERNAL_CONTENT_URI).forEach { uri ->
            runCatching { app.contentResolver.registerContentObserver(uri, true, observer) }
        }
        changed(false)
    }

    fun open(context: Context, id: String): Boolean {
        if (!select(context, id)) return false
        homeRequests.tryEmit(id)
        return true
    }

    /** Choose the common tab without changing the screen (for example after a swipe inside Notes). */
    fun select(context: Context, id: String?): Boolean {
        if (!unlocked(context)) return false
        if (id == null) { exit(); return true }
        if (FocusStore.list(context).none { it.id == id }) return false
        scoped.value = id
        FocusSeen.mark(context, id)
        if (state.value[id]?.let { !it.unavailable } != true) changed(false)
        return true
    }
    fun exit() { scoped.value = null }
    private fun close() = exit()

    /** Lock, owner/folder changes and local edits win over both cached cards and in-flight discovery. No source data on the bus. */
    @Synchronized fun invalidateEvidence(source: String? = null) {
        if (!started) return
        evidenceRevision++
        refreshes.invalidate(source)
        val previous = state.value
        state.update { models -> if (source == null) emptyMap() else models.mapValues { (_, model) -> model.withoutSource(source) } }
        changed(false)
        if (previous != state.value) LumoBus.publish("view.updated", "source" to "focus.collection")
    }
    /** The tap publishes its waiting state before IO or mutex acquisition. Opening the card doesn't call this. */
    fun refresh(context: Context, focus: Focus, savedOnly: Boolean = false) {
        val app = context.applicationContext
        if (!unlocked(app)) return
        refreshes.start(scope, focus, savedOnly) { run ->
            fun checkCurrent() {
                if (!refreshes.current(run) || !unlocked(app) || FocusStore.list(app).none(run::matches)) {
                    refreshes.discard(run)
                    throw CancellationException("Focus changed")
                }
            }
            var before: FocusMatches? = null
            var first = true
            try {
                performFocusRefresh(run.savedOnly, canSync = {
                    checkCurrent(); UiConfigStore.shared(app.filesDir).load().config.focusAutoCollect
                }, scan = { allowCloud ->
                    checkCurrent()
                    refreshes.update(run) { it.copy(stage = "Waiting to check saved copies") }
                    lock.withLock {
                        checkCurrent()
                        if (first) before = FocusMatches.from(state.value[focus.id]?.takeIf { run.matches(it.focus) })
                        first = false
                        val since = sequence
                        val next = scan(app, focus, live = false, allowCloud = allowCloud, run = run, before = before)
                        if (!next.unavailable) covered[focus.id] = since
                    }
                }, syncStatus = { message -> refreshes.update(run) { it.copy(stage = null, sync = message) } },
                    refreshSources = { report -> ConnectorScheduler.refreshFocusSources(app, report) })
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                LumoLog.focusFailure(FocusFailureReason.REFRESH)
                refreshes.update(run) { it.copy(local = "Couldn’t finish refreshing this focus") }
            } finally {
                // A grant can disappear while this run owns discovery. Restore the ordinary, policy-gated projection.
                if (!run.savedOnly && refreshes.current(run) && unlocked(app) && state.value[focus.id]?.gathering != false) changed(false)
            }
        }
    }

    fun unlocked(context: Context) = !TestData.shown(context) && context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == false

    fun summary(model: FocusModel, now: ZonedDateTime): FocusSummary = FocusSummary(
        model.summary(now.toLocalDate()), ownTodo(model) ?: chip(model, now.toInstant().toEpochMilli()),
        model.profile?.kind == FocusProfileKind.TRIP || model.items.any { it.kind.booking }, model.profile?.includesLine()
    )

    // Only a to-do the user explicitly added to this focus. Mined checkboxes may belong to someone else.
    private fun ownTodo(model: FocusModel) = model.items.firstOrNull {
        it.kind == FocusKind.TODO && it.source == "own" && it.id.startsWith("own:") && !it.done && it.title.isNotBlank()
    }?.let { "To do: ${it.title.take(80)}" }

    fun chip(model: FocusModel, now: Long): String? = if (model.addedAt > 0 && now in model.addedAt until model.addedAt + CHIP_MS) "Added to ${model.focus.title}" else null

    suspend fun items(context: Context, name: String, allowCloud: Boolean = false): FocusModel? = withContext(Dispatchers.IO) {
        if (!unlocked(context)) return@withContext null
        val focus = FocusStore.list(context).firstOrNull { FocusCollection.normalize(it.title) == FocusCollection.normalize(name) } ?: return@withContext null
        state.value[focus.id]?.takeIf { it.focus.title == focus.title && !it.unavailable }?.let { return@withContext it }
        lock.withLock {
            if (unlocked(context) && FocusStore.list(context).any { it.id == focus.id && it.title == focus.title })
                scan(context.applicationContext, focus, live = false, allowCloud = allowCloud, publish = false) else null
        }
    }

    /** Save is independent of the composable lifetime. Retrieval is queued; neither operation navigates. */
    fun saveDetails(context: Context, focus: Focus, edit: FocusDetailEdit) = scope.async {
        val app = context.applicationContext
        val value = edit.changedValue() ?: return@async true
        if (!unlocked(app)) return@async false
        try {
            refreshes.forget(focus.id)
            if (edit.field == FocusField.NAME) FocusStore.rename(app, focus.id, value, expectedTitle = focus.title)
            else lock.withLock {
                val revision = evidenceRevision
                val current = FocusStore.list(app).firstOrNull { it.id == focus.id && it.title == focus.title } ?: return@withLock false
                val feedback = FocusFiles.read(app.filesDir, current)
                val model = state.value[current.id]?.takeIf { it.focus.title == current.title }
                val local = FocusProfiles.local(current, FocusSources.terms(current.title))
                val profile = model?.profile ?: FocusProfiles.current(current.title, local, feedback)
                val next = edit.applyTo(profile) ?: return@withLock false
                if (!unlocked(app)) return@withLock false
                FocusFiles.write(app.filesDir, current, feedback.copy(profile = next, profileTitle = current.title))
                set((model ?: FocusModel(current, gathering = true)).copy(focus = current, profile = next), revision)
                changed(false)
                true
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { false }
    }

    suspend fun resolveRelated(context: Context, id: String, otherId: String, combine: Boolean, manual: Boolean = false,
                               expected: Pair<Focus, Focus>? = null): Boolean = withContext(Dispatchers.IO) {
        lock.withLock {
            if (!unlocked(context) || id == otherId) return@withLock false
            val active = FocusStore.list(context).associateBy { it.id }
            val left = active[id] ?: return@withLock false
            val right = active[otherId] ?: return@withLock false
            if (expected != null && (left != expected.first || right != expected.second)) return@withLock false
            val mine = FocusFiles.read(context.filesDir, left)
            val theirs = FocusFiles.read(context.filesDir, right)
            fun model(focus: Focus, saved: FocusFeedback): FocusModel {
                val profile = saved.profile?.takeIf { saved.profileTitle == focus.title }
                return state.value[focus.id]?.takeIf { it.focus.title == focus.title }
                    ?: FocusModel(focus, profile = profile, dates = profile?.dates())
            }
            val current = model(left, mine)
            val other = model(right, theirs)
            if (!manual && current.related?.id != otherId) return@withLock false
            if (combine) {
                if (!FocusStore.finishMerge(context, left, right) {
                    FocusFiles.write(context.filesDir, left, FocusProfiles.merge(mine, theirs, current, other))
                }) return@withLock false
            } else {
                FocusFiles.write(context.filesDir, current.focus, mine.copy(ignoredRelated = mine.ignoredRelated + otherId))
                FocusFiles.write(context.filesDir, other.focus, theirs.copy(ignoredRelated = theirs.ignoredRelated + id))
            }
            refreshes.forget(id); refreshes.forget(otherId)
            changed(false)
            true
        }
    }

    private suspend fun reconcile(context: Context, event: Change) {
        if (!unlocked(context)) return
        lastScan = System.currentTimeMillis()
        val focuses = FocusStore.list(context)
        val known = focuses.mapTo(HashSet()) { it.id }
        state.update { it.filterKeys(known::contains) }
        refreshes.retain(focuses)
        covered.keys.retainAll(known)
        vectors.keys.retainAll(known)
        cloudAttempted.keys.retainAll(known)
        val undo = FocusStore.pendingUndo(lastScan)
        FocusFiles.prune(context.filesDir, focuses + listOfNotNull(undo?.focus))
        if (undo != null) scope.launch {
            delay((undo.expiresAt - System.currentTimeMillis()).coerceAtLeast(0))
            lock.withLock {
                val restorable = FocusStore.pendingUndo(System.currentTimeMillis())?.focus
                FocusFiles.prune(context.filesDir, FocusStore.list(context) + listOfNotNull(restorable))
            }
        }
        if (focuses.isEmpty()) {
            engine?.close(); engine = null
            return
        }
        // Pin and publish the offline profile before native model startup or a cloud attempt.
        for (focus in focuses) {
            if (state.value[focus.id]?.focus?.title != focus.title) {
                set(FocusModel(focus, gathering = true, profile = FocusProfiles.local(focus, FocusSources.terms(focus.title))))
            }
        }
        val auto = UiConfigStore.shared(context.filesDir).load().config.focusAutoCollect
        for (focus in focuses) if (unlocked(context) && (auto || state.value[focus.id]?.gathering != false) &&
            refreshStatus.value[focus.id]?.active != true && (covered[focus.id] ?: -1L) < event.sequence) scan(context, focus, event.live)
        suggestRelated(context, focuses)
    }

    private fun suggestRelated(context: Context, focuses: List<Focus>) {
        val revision = evidenceRevision
        val current = state.value
        for (focus in focuses) {
            val model = current[focus.id] ?: continue
            val ignored = FocusFiles.read(context.filesDir, focus).ignoredRelated
            val other = current.values.firstOrNull { candidate ->
                if (candidate.focus.id == focus.id || candidate.focus.id in ignored || candidate.gathering) false
                else FocusProfiles.related(model, candidate) || FocusProfiles.meaningDuplicate(model, candidate,
                    FocusEvidence.cosine(vectors[focus.id]?.second, vectors[candidate.focus.id]?.second))
            }?.focus
            if (model.related != other) set(model.copy(related = other), revision)
        }
    }

    private suspend fun scan(context: Context, focus: Focus, live: Boolean, allowCloud: Boolean = true,
                             run: FocusRefreshRun? = null, before: FocusMatches? = null, publish: Boolean = true): FocusModel {
        val explicit = run != null
        val revision = evidenceRevision
        fun progress(change: (FocusRefreshStatus) -> FocusRefreshStatus) {
            synchronized(this) { if (run != null && revision == evidenceRevision) refreshes.update(run, change) }
        }
        fun stage(text: String) = progress { it.copy(stage = text) }
        val origin = when { explicit -> UsageOrigin.USER; live -> UsageOrigin.PROACTIVE; else -> UsageOrigin.BACKGROUND }
        stage("Checking saved copies")
        val config = UiConfigStore.shared(context.filesDir).load().config
        val discover = config.collectFocusSources(explicit)
        val prior = state.value[focus.id]?.takeIf { it.focus.title == focus.title }
        val store = PhoneAskEvidenceStore(context)
        var failure = FocusFailureReason.REFRESH
        val model = try {
            val base = FocusSources.terms(focus.title)
            val saved = FocusFiles.read(context.filesDir, focus)
            val local = FocusProfiles.local(focus, base)
            var profile = FocusProfiles.current(focus.title, local, saved)
            if (focus.tripScope?.dates() != null) profile = profile.copy(kind = local.kind, start = local.start, end = local.end)
            val cloud = discover && allowCloud && FocusCloud.enabled(context)
            if (allowCloud && !cloud) cloudAttempted.remove(focus.id)
            else if (cloud && focus.tripScope == null && !profile.edited && cloudAttempted[focus.id] != focus.title) {
                cloudAttempted[focus.id] = focus.title
                stage("Checking what this focus includes")
                profile = withContext(origin) { FocusCloud.profile(context, focus.title, local) }
            }
            val feedback = saved.copy(profile = profile, profileTitle = focus.title)
            if (publish && allowCloud && revision == evidenceRevision && unlocked(context) && (run == null || refreshes.current(run))) {
                failure = FocusFailureReason.SAVE
                if (saved != feedback) FocusFiles.write(context.filesDir, focus, feedback) else FocusFiles.ensure(context.filesDir, focus, feedback)
                failure = FocusFailureReason.REFRESH
            }
            stage("Checking saved copies")
            if (engine == null && (discover || feedback.kept.any { it.startsWith("email:") })) {
                runCatching { OnDeviceEmbedder(context) }.getOrNull()?.let { localEngine ->
                    engine = localEngine
                }
            }
            var localCoverage: String? = null
            suspend fun shared(aliases: List<String>): List<FocusItem> {
                stage("Checking saved copies")
                return FocusLocalEvidence.collect(store, focus.title, feedback.kept, discover,
                    { account, m -> ContextBuilder.mail(account, m).let { ContextBuilder.meaning(it, MemoryStore.skillState(context).decisions[it.id]) } }, java.time.ZoneId.systemDefault(), aliases,
                    onCoverage = { coverage ->
                        localCoverage = coverage
                        progress { it.copy(coverage = coverage) }
                    })
            }
            // Manual edits reproject the last explicit read; they never nominate new source rows.
            val retained = if (discover) emptyList() else (prior?.items.orEmpty() + prior?.maybe.orEmpty())
                .filter { row -> row.kind != FocusKind.TODO && row.id !in feedback.removed &&
                    (row.citation == null || FocusLocalEvidence.resolve(store, focus.title, row.citation) != null) }
            suspend fun collect(profile: FocusProfile, rows: List<FocusItem>): FocusModel {
                stage("Ranking related items")
                val query = profile.retrievalQuery(focus.title)
                val vector = if (!discover) null else vectors[focus.id]?.takeIf { it.first == query }?.second ?: FocusSources.embedding(engine, query)?.also {
                    vectors[focus.id] = query to it
                }
                return FocusSources.gather(context, focus, profile.terms(base), feedback.copy(profile = profile), ZonedDateTime.now(), vector, engine, rows, discover, retained)
            }
            val result = collectFocusPasses(profile, base, discover, ::shared, ::collect).copy(localCoverage = localCoverage)
            if (cloud && revision == evidenceRevision && unlocked(context) && (run == null || refreshes.current(run)))
                withContext(origin) { FocusCloud.rerank(context, result) } else result.copy(manualOnly = !discover)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) {
            LumoLog.focusFailure(failure)
            progress { it.copy(local = "Couldn’t finish checking saved copies", stage = null) }
            FocusModel(focus, unavailable = true)
        }
        if (revision != evidenceRevision || !unlocked(context) || run != null && !refreshes.current(run) ||
            (discover && !UiConfigStore.shared(context.filesDir).state.value.config.collectFocusSources(explicit)) ||
            FocusStore.list(context).none { it.id == focus.id && it.title == focus.title }) {
            if (run != null) refreshes.update(run) { it.copy(local = "Saved copies changed during the check", coverage = null, stage = null) }
            return FocusModel(focus, unavailable = true)
        }
        // A tool read never publishes. A deliberate offline check can publish its local rows just like Refresh.
        if (!publish || model.unavailable && prior != null && !prior.gathering && !prior.unavailable) return model
        val addition = !model.unavailable && FocusCollection.attached(prior, model.items, live)
        return model.copy(addedAt = if (addition) System.currentTimeMillis() else prior?.addedAt ?: 0L).also { next ->
            if (!set(next, revision, run)) return FocusModel(focus, unavailable = true)
            if (run != null) FocusMatches.from(next)?.let { matches -> progress { it.copy(local = matches.summary(before), stage = null) } }
            if (addition) scope.launch {
                delay(CHIP_MS)
                if (state.value[focus.id]?.addedAt == next.addedAt) LumoBus.publish("view.updated", "source" to "focus.collection")
            }
        }
    }

    @Synchronized private fun set(model: FocusModel, revision: Long = evidenceRevision, run: FocusRefreshRun? = null): Boolean {
        if (revision != evidenceRevision || run != null && !refreshes.current(run)) return false
        val previous = state.value[model.focus.id]
        if (previous == model) return true
        state.update { it + (model.focus.id to model) }
        val today = ZonedDateTime.now().toLocalDate()
        // The offline action publishes directly to the local Focus flow, not to app-wide refresh listeners.
        if (run?.savedOnly != true && (previous?.summary(today) != model.summary(today) || previous.addedAt != model.addedAt ||
                previous.profile != model.profile || previous.localCoverage != model.localCoverage || ownTodo(previous) != ownTodo(model)))
            LumoBus.publish("view.updated", "source" to "focus.collection")
        return true
    }
}

/** Private, readable Markdown. Persists item references, weights and user-entered tasks, not source content. */
internal object FocusFiles {
    private val json = Json { ignoreUnknownKeys = true }
    private val header = Regex("^feedback: (.+)$", RegexOption.MULTILINE)
    private val validSuffix = Regex("-[a-f0-9]{20}\\.md$")
    private fun suffix(focus: Focus) = "-${MindLearning.digest(focus.id)}.md"
    private fun directory(files: File): File = MindFiles.child(MindFiles.readyRoot(files), "focus").apply { mkdirs() }
    private fun slug(focus: Focus) = FocusCollection.normalize(focus.title).replace(Regex("[^a-z0-9]+"), "-").trim('-').take(64).ifEmpty { "focus" }
    private fun current(files: File, focus: Focus) = MindFiles.child(directory(files), slug(focus) + suffix(focus))
    private fun existing(files: File, focus: Focus) = MindFiles.children(directory(files)).filter { it.name.endsWith(suffix(focus)) }

    fun read(files: File, focus: Focus): FocusFeedback {
        val file = current(files, focus).takeIf(File::isFile) ?: existing(files, focus).firstOrNull() ?: return FocusFeedback()
        if (file.length() !in 1..256_000L) return FocusFeedback()
        val row = header.find(file.readText())?.groupValues?.get(1) ?: return FocusFeedback()
        return runCatching { json.decodeFromString(FocusFeedback.serializer(), row) }.getOrDefault(FocusFeedback())
    }

    fun ensure(files: File, focus: Focus, feedback: FocusFeedback) { if (!current(files, focus).isFile) write(files, focus, feedback) }
    fun write(files: File, focus: Focus, feedback: FocusFeedback) {
        val dest = current(files, focus)
        MemoryStore.writeAtomically(dest, buildString {
            append("---\nfeedback: ").append(json.encodeToString(FocusFeedback.serializer(), feedback)).append("\n---\n# ").append(focus.title).append("\n\n")
            append("Kept: ${feedback.kept.size} · Removed: ${feedback.removed.size} · Files attached: ${feedback.files.size}\n\n## Learned terms\n")
            if (feedback.weights.isEmpty()) append("No feedback yet.\n")
            feedback.weights.toSortedMap().forEach { (term, weight) -> append("- $term: ${if (weight > 0) "+" else ""}$weight\n") }
            append("\n## Your to-dos\n")
            feedback.todos.forEach { append("- [${if (it.done) "x" else " "}] ${it.title}\n") }
        })
        existing(files, focus).filterNot { it == dest }.forEach { it.delete() }
    }

    fun prune(files: File, focuses: List<Focus>) {
        val keep = focuses.mapTo(HashSet(), ::suffix)
        MindFiles.children(directory(files)).forEach { file ->
            if (file.isFile && validSuffix.find(file.name)?.value?.let { it !in keep } == true) file.delete()
        }
    }
}

/** Local function shared by typed Ask and transcribed Live turns. No collection rows are sent to Gemini. */
internal object FocusTool {
    const val NAME = "focus_items"
    private val call = Regex("(?i)^focus_items\\s*\\(\\s*['\"]?(.+?)['\"]?\\s*\\)$")
    private val question = Regex("(?i)^(?:what(?:'s| is) in|show(?: me)?|list(?: items in)?|open|what do i have for)\\s+(?:my\\s+)?(?:focus\\s+)?(.+?)(?:\\s+focus)?[?.!]*$")

    fun name(text: String): String? = (call.matchEntire(text.trim()) ?: question.matchEntire(text.trim()))?.groupValues?.get(1)?.trim()?.take(100)
    fun explicit(text: String): Boolean = text.trim().startsWith(NAME, ignoreCase = true) ||
        (question.matches(text.trim()) && Regex("(?i)\\bfocus\\b").containsMatchIn(text))
    suspend fun items(context: Context, name: String, allowCloud: Boolean = false): FocusModel? =
        FocusRuntime.items(context, name, allowCloud = allowCloud)

    fun render(model: FocusModel): String = when {
        model.gathering -> "I’m still gathering items for ${model.focus.title} on this phone."
        model.unavailable -> "I couldn’t load ${model.focus.title}. Open its Focus card to retry."
        else -> buildString {
            append(model.focus.title).append(" — ").append(model.summary(ZonedDateTime.now().toLocalDate()))
            model.items.filter { it.kind != FocusKind.PHOTO }.take(10).forEach { item ->
                append("\n• ").append(item.citation?.sourceLabel ?: item.kind.label).append(": ").append(item.title)
            }
        }
    }
}

/** When each Focus was last opened, for its Home tab dot. Local only; ids, no content. */
internal object FocusSeen {
    private fun prefs(context: Context) = context.getSharedPreferences("focus_seen", Context.MODE_PRIVATE)
    fun at(context: Context, id: String): Long = prefs(context).getLong(id, 0L)
    fun mark(context: Context, id: String) { prefs(context).edit().putLong(id, System.currentTimeMillis()).apply() }
}
