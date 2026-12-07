package com.sudhansh6.lumo

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import android.content.Context
import kotlinx.serialization.json.*
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.logging.Logger

/** A revision identifies exactly one published config, including when Undo restores old content. */
data class UiConfigSnapshot(val revision: Long, val config: UiConfig)

/** One store in the shell process, with all I/O and mutations serialized off the main thread. */
class UiConfigStore internal constructor(private val filesDir: File) {
    private val file = File(filesDir, "ui-config.json")
    private val mutex = Mutex()
    private var document: UiConfigDocument? = null
    private val mutableState = MutableStateFlow(UiConfigSnapshot(0, UiConfig()))
    val state: StateFlow<UiConfigSnapshot> = mutableState.asStateFlow()

    /** Load disk once; callers can collect [state] while this runs. */
    suspend fun load(): UiConfigSnapshot = withContext(Dispatchers.IO) {
        mutex.withLock { loadLocked().snapshot() }
    }

    /** Validate and commit the entire change, or throw without publishing it. Null means no change. */
    suspend fun update(
        expectedRevision: Long? = null,
        transform: (UiConfig) -> UiConfig
    ): UiConfigSnapshot? = withContext(Dispatchers.IO) {
        mutex.withLock {
            val previous = loadLocked()
            require(expectedRevision == null || previous.revision == expectedRevision) {
                "The interface changed. Read the current interface and retry the change."
            }
            val next = UiConfigValidator.normalize(transform(previous.current))
            if (next == previous.current) return@withLock null
            commitLocked(previous.copy(
                revision = previous.revision + 1,
                current = next,
                history = (previous.history + previous.current).takeLast(UNDO_LIMIT)
            ))
        }
    }

    /** Undo only the specified revision for a snackbar, or the latest change if unspecified. */
    suspend fun undo(expectedRevision: Long? = null): UiConfigSnapshot? = withContext(Dispatchers.IO) {
        mutex.withLock {
            val previous = loadLocked()
            if (expectedRevision != null && previous.revision != expectedRevision) return@withLock null
            val restored = previous.history.lastOrNull() ?: return@withLock null
            commitLocked(previous.copy(
                revision = previous.revision + 1,
                current = restored,
                history = previous.history.dropLast(1)
            ))
        }
    }

    private fun loadLocked(): UiConfigDocument = document ?: (read() ?: UiConfigDocument(
        SCHEMA_VERSION, 0, UiConfig(), emptyList()
    )).also(::publishLocked)

    private fun read(): UiConfigDocument? = try {
        if (!file.exists()) null else {
            require(file.length() in 1..MAX_DOCUMENT_BYTES)
            val stored = json.decodeFromString<UiConfigDocument>(migrateSkills(file.readText()))
            require(stored.schemaVersion in 1..SCHEMA_VERSION && stored.revision in 0 until Long.MAX_VALUE)
            fun normalize(config: UiConfig): UiConfig {
                val sections = if (stored.schemaVersion == 1) HomeLayout.migrateV1(config) else config
                // Before v5 these two settings never routed the pager. Preserve its actual behavior, not inert stored values.
                return UiConfigValidator.normalize(if (stored.schemaVersion < 5) sections.copy(
                    gestures = sections.gestures.copy(swipeLeft = UiDestination.SEARCH, swipeRight = UiDestination.ASK)
                ) else sections)
            }
            stored.copy(
                schemaVersion = SCHEMA_VERSION,
                current = normalize(stored.current),
                history = stored.history.takeLast(UNDO_LIMIT).map(::normalize)
            )
        }
    } catch (_: IOException) {
        fallback()
    } catch (_: IllegalArgumentException) {
        fallback()
    }

    private fun fallback(): UiConfigDocument? {
        logger.warning("Interface config could not be loaded; using defaults.")
        return null
    }

    private fun commitLocked(next: UiConfigDocument): UiConfigSnapshot {
        val bytes = json.encodeToString(UiConfigDocument.serializer(), next).encodeToByteArray()
        check(bytes.size.toLong() <= MAX_DOCUMENT_BYTES) { "The interface config is too large." }
        val temp = File.createTempFile("ui-config-", ".tmp", filesDir)
        try {
            FileOutputStream(temp).use {
                it.write(bytes)
                it.fd.sync()
            }
            Files.move(temp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            if (temp.exists()) temp.delete()
        }
        publishLocked(next)
        return next.snapshot()
    }

    private fun publishLocked(next: UiConfigDocument) {
        document = next
        mutableState.value = next.snapshot()
    }

    companion object {
    /** [origin] stamps a skill the first time it is saved; an edit keeps the origin it already has. */
    fun applyEdits(current: List<Skill>, edits: List<SkillEdit>, builtins: List<Skill> = emptyList(), origin: String = ""): List<Skill> {
        val saved = current.associateBy { it.id }.toMutableMap()
        edits.forEach { edit -> if (edit.op == "upsert") {
            val skill = requireNotNull(edit.skill)
            val builtIn = (builtins + builtins()).any { it.id == edit.id }
            val kept = if (builtIn) "Built in" else saved[edit.id]?.origin?.takeIf(String::isNotBlank) ?: skill.origin.ifBlank { origin }
            saved[edit.id] = skill.copy(origin = kept)
        } else {
            saved.remove(edit.id)
            builtins.firstOrNull { it.id == edit.id }?.let { saved[edit.id] = it.copy(enabled = false) }
        } }
        return saved.values.toList()
    }



    @Volatile private var builtins: List<Skill>? = null
    fun builtins(): List<Skill> = builtins.orEmpty()
    fun builtins(context: Context): List<Skill> = builtins ?: context.assets.list("skills")!!.filter { it.endsWith(".json") }.sorted()
        .map { name -> context.assets.open("skills/$name").bufferedReader().use { SkillEngine.decode(it.readText()) } }.also { builtins = it }
    fun all(context: Context, config: UiConfig) = merge(builtins(context), config.skills)
    fun currentSkills(): List<Skill> = merge(builtins.orEmpty(), instance?.state?.value?.config?.skills.orEmpty())
    fun currentRanking(): UiSearchRanking = instance?.state?.value?.config?.searchRanking ?: UiSearchRanking()
    /** "Learned by Lumo · Dec 5": how a skill's origin reads. */
    fun origin(who: String, at: java.time.LocalDate = LumoTime.now().toLocalDate()): String =
        "$who · " + at.format(java.time.format.DateTimeFormatter.ofPattern("MMM d"))
    fun merge(builtins: List<Skill>, saved: List<Skill>): List<Skill> = (builtins.associateBy { it.id } + saved.associateBy { it.id }).values.toList()

    private fun migrateSkills(raw: String): String {
        val root = SkillEngine.json.parseToJsonElement(raw).jsonObject
        fun config(value: JsonElement): JsonElement {
            val fields = value.jsonObject.toMutableMap()
            val legacy = fields.remove("launcherRules") as? JsonArray ?: return value
            val migrated = legacy.map { element ->
                val r = element.jsonObject
                fun field(key: String) = r[key]?.jsonPrimitive?.content.orEmpty()
                val trigger = field("trigger")
                val literal = field("match")
                val cue = field("cue")
                val match = when (trigger) {
                    "time" -> SkillMatch(source = "device", facts = setOf("routine"))
                    "battery_low" -> SkillMatch(source = "device", facts = setOf("battery_low"))
                    "dining" -> SkillMatch(source = "calendar", title = literal.takeIf(String::isNotBlank)?.let(Regex::escape))
                    "calendar" -> SkillMatch(source = "calendar", title = literal.takeIf(String::isNotBlank)?.let(Regex::escape))
                    "whatsapp_web" -> SkillMatch(source = "web", text = literal.takeIf(String::isNotBlank)?.let(Regex::escape))
                    else -> SkillMatch(source = "notification", text = literal.takeIf(String::isNotBlank)?.let(Regex::escape))
                }
                val action = when (cue) {
                    "scan_pay" -> SkillAction("scan", target = field("target"))
                    "open_app" -> SkillAction("open", target = field("target"))
                    "open_source" -> SkillAction("open")
                    else -> null
                }
                SkillEngine.validate(Skill(field("id"), field("label"), listOf(match),
                    SkillShow(if (trigger in setOf("calendar", "dining")) "coming" else "now", actions = listOfNotNull(action)),
                    window = if (trigger == "time") SkillWhen(routine = literal) else if (trigger == "dining" && literal.isBlank()) SkillWhen(answers = mapOf("dining" to Threshold(gte = .8))) else null,
                    ask = if (trigger == "dining" && literal.isBlank()) mapOf("dining" to Question("noul", "Is this a real meal or restaurant plan for this user?")) else emptyMap(),
                    enabled = r["enabled"]?.jsonPrimitive?.boolean ?: true))
            }
            val current = fields["skills"]?.let { SkillEngine.json.decodeFromJsonElement<List<Skill>>(it) }.orEmpty()
            fields["skills"] = SkillEngine.json.encodeToJsonElement((current + migrated).distinctBy { it.id })
            return JsonObject(fields)
        }
        return JsonObject(root.toMutableMap().apply {
            root["current"]?.let { put("current", config(it)) }
            (root["history"] as? JsonArray)?.let { put("history", JsonArray(it.map(::config))) }
        }).toString()
    }


        const val SCHEMA_VERSION = 7
        private const val UNDO_LIMIT = 20
        private const val MAX_DOCUMENT_BYTES = 2L * 1024 * 1024
        // Retired fields (e.g. launcherPages) in an older document are dropped, not a reason to reset the whole config.
        private val json = Json { encodeDefaults = true; ignoreUnknownKeys = true }
        private val logger = Logger.getLogger("LumoUiConfig")
        private var instance: UiConfigStore? = null

        /** Pass the application filesDir; obtaining the store does not touch disk. */
        fun shared(filesDir: File): UiConfigStore = synchronized(this) {
            val store = instance ?: UiConfigStore(filesDir).also { instance = it }
            require(store.filesDir == filesDir) { "Use the application's filesDir for the shared interface store." }
            store
        }
    }
}

@Serializable
private data class UiConfigDocument(
    val schemaVersion: Int,
    val revision: Long,
    val current: UiConfig,
    val history: List<UiConfig>
) {
    fun snapshot() = UiConfigSnapshot(revision, current)
}
