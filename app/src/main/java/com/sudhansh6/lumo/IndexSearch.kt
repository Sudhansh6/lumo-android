package com.sudhansh6.lumo

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.Locale
import java.util.concurrent.TimeUnit

/** FTS4-backed document rows for user notes and dynamic Android sources. */
data class SearchHit(
    val id: String,
    val title: String,
    val body: String,
    val source: String,
    val path: String = "",
    val lexicalScore: Float = 0f,
    val semanticScore: Float? = null,
    val rankingBoost: Float = 0f,
    /** When the item happened (message, mail, call, note edit); 0 when unknown or timeless. */
    val at: Long = 0L
)

object FtsQueryBuilder {
    private val words = Regex("[\\p{L}\\p{N}_-]+")

    private val glue = setOf("a", "an", "the", "i", "me", "my", "about", "for", "of", "from", "to", "in", "is", "was", "where", "what")

    internal fun terms(input: String, plain: Boolean = false): List<String> {
        val tokens = words.findAll(input.lowercase(Locale.ROOT)).map { it.value }.distinct().toList()
        return (if (plain) tokens else tokens.filterNot { it in glue }.ifEmpty { tokens }).take(12)
    }

    /** FTS4 needs the prefix wildcard inside the quoted token, especially in multi-token expressions. */
    fun build(input: String, plain: Boolean = false): String =
        terms(input, plain).joinToString(" AND ") { "\"${it.replace("\"", "\"\"")}*\"" }
}

private const val INTERNAL_DOCUMENT_WHERE = "source = 'context' OR path = 'view.json' OR path = 'memory.json' OR path LIKE 'view/%' OR path LIKE 'context/%' OR path LIKE 'agents/%'"

object HybridRanking {
    fun merge(lexical: List<SearchHit>, semantic: List<SearchHit>, sourceFilter: String? = null, limit: Int = 60,
              now: Long = System.currentTimeMillis()): List<SearchHit> {
        val combined = LinkedHashMap<String, SearchHit>()
        (lexical + semantic).forEach { hit ->
            if (SearchIndex.isInternal(hit)) return@forEach
            if (sourceFilter != null && sourceFilter != "all" && hit.source != sourceFilter) return@forEach
            val old = combined[hit.id]
            combined[hit.id] = if (old == null) hit else old.copy(
                lexicalScore = maxOf(old.lexicalScore, hit.lexicalScore),
                semanticScore = listOfNotNull(old.semanticScore, hit.semanticScore).maxOrNull(),
                rankingBoost = maxOf(old.rankingBoost, hit.rankingBoost),
                at = maxOf(old.at, hit.at)
            )
        }
        return combined.values.sortedWith(
            compareByDescending<SearchHit> { score(it) * recency(it, now) + it.rankingBoost }
                .thenByDescending { it.lexicalScore }
                .thenByDescending { it.id }
        ).take(limit)
    }

    private fun score(hit: SearchHit): Float = hit.semanticScore?.let {
        val share = UiConfigStore.currentRanking().meaningShare.toFloat()
        (1 - share) * hit.lexicalScore + share * ((it + 1f) / 2f)
    } ?: hit.lexicalScore
    private const val DAY = 86_400_000.0
    /** Days for a conversation-like item's weight to halve. Timeless sources (apps, contacts, files, settings) don't decay. */

    /**
     * Time factor in (0.4, 1]: recent messages and mail beat old ones with the same match, but an old exact match
     * still outranks a weak recent one. Calendar favours the nearest upcoming events (start time is in the id).
     */
    internal fun recency(hit: SearchHit, now: Long): Float {
        if (hit.source == "calendar") {
            val start = hit.id.substringAfterLast(':').toLongOrNull() ?: return 1f
            val days = (start - now) / DAY
            return if (days >= 0) (0.6 + 0.4 * Math.pow(0.5, days / 7)).toFloat() else (0.4 + 0.6 * Math.pow(0.5, -days / 2)).toFloat()
        }
        val half = UiConfigStore.currentRanking().halfLifeDays[hit.source] ?: return 1f
        if (hit.at <= 0) return 1f
        val age = ((now - hit.at) / DAY).coerceAtLeast(0.0)
        return (0.4 + 0.6 * Math.pow(0.5, age / half)).toFloat()
    }
}

private class SearchDatabase(context: Context) : SQLiteOpenHelper(context, "lumo-search.db", null, 5) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE VIRTUAL TABLE documents USING fts4(id UNINDEXED, title, body, source, path, updatedAt UNINDEXED, tokenize=unicode61)")
        db.execSQL("CREATE TABLE vectors(id TEXT PRIMARY KEY NOT NULL, value BLOB NOT NULL, updatedAt INTEGER NOT NULL)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) db.execSQL("CREATE TABLE IF NOT EXISTS vectors(id TEXT PRIMARY KEY NOT NULL, value BLOB NOT NULL, updatedAt INTEGER NOT NULL)")
        if (oldVersion < 3) {
            db.execSQL("DELETE FROM vectors WHERE id IN (SELECT id FROM documents WHERE $INTERNAL_DOCUMENT_WHERE)")
            db.execSQL("DELETE FROM documents WHERE $INTERNAL_DOCUMENT_WHERE")
        }
        if (oldVersion < 5) {
            db.execSQL("DELETE FROM vectors WHERE id IN (SELECT id FROM documents WHERE source = 'notification')")
            db.execSQL("DELETE FROM documents WHERE source = 'notification'")
            db.execSQL("DROP TABLE IF EXISTS notification_history")
        }
    }
}

object SearchIndex {
    internal const val MIND_SOURCE = "mind-local"
    @Volatile private var database: SearchDatabase? = null
    private val lock = Any()

    private fun db(context: Context): SQLiteDatabase {
        val helper = database ?: synchronized(lock) {
            database ?: SearchDatabase(context.applicationContext).also { database = it }
        }
        return helper.writableDatabase
    }

    fun upsert(context: Context, block: JournalBlock) {
        val kind = when (block.kind) { NoteKind.TEXT -> "notes"; NoteKind.VOICE -> "notes"; NoteKind.VIDEO -> "notes" }
        val mediaName = block.mediaPath?.substringAfterLast('/')?.substringBeforeLast('.')?.replace('-', ' ')
        upsert(context, SearchHit(
            id = "note:${block.id}",
            title = when (block.kind) { NoteKind.TEXT -> "Note"; NoteKind.VOICE -> "Voice note"; NoteKind.VIDEO -> "Video note" } + (mediaName?.let { " · $it" } ?: ""),
            body = block.text,
            source = kind,
            path = block.mediaPath ?: "pages/${block.id}.json"
        ), block.updatedAt)
    }

    fun upsert(context: Context, hit: SearchHit, updatedAt: Long = System.currentTimeMillis()) {
        val database = db(context)
        if (isInternal(hit)) {
            synchronized(lock) {
                database.beginTransaction()
                try {
                    database.delete("documents", "id = ?", arrayOf(hit.id))
                    database.delete("vectors", "id = ?", arrayOf(hit.id))
                    database.setTransactionSuccessful()
                } finally { database.endTransaction() }
            }
            return
        }
        synchronized(lock) {
            database.beginTransaction()
            try {
                val current = database.rawQuery("SELECT title,body,source,path,updatedAt FROM documents WHERE id = ?", arrayOf(hit.id)).use { cursor ->
                    if (cursor.moveToFirst()) List(5) { cursor.getString(it) } else null
                }
                val incoming = listOf(hit.title, hit.body, hit.source, hit.path)
                if (current?.take(4) == incoming && current[4].toLongOrNull() == updatedAt) {
                    database.setTransactionSuccessful()
                    return
                }
                if (current?.take(4) != incoming) database.delete("vectors", "id = ?", arrayOf(hit.id))
                database.delete("documents", "id = ?", arrayOf(hit.id))
                val values = ContentValues().apply {
                    put("id", hit.id); put("title", hit.title); put("body", hit.body)
                    put("source", hit.source); put("path", hit.path); put("updatedAt", updatedAt)
                }
                database.insert("documents", null, values)
                database.setTransactionSuccessful()
            } finally { database.endTransaction() }
        }
    }

    fun delete(context: Context, id: String) {
        val database = db(context)
        synchronized(lock) {
            database.delete("documents", "id = ?", arrayOf(id))
            database.delete("vectors", "id = ?", arrayOf(id))
        }
    }

    internal fun replaceSource(context: Context, source: String, entries: List<IndexedSearchHit>) {
        val app = context.applicationContext
        val uniqueEntries = entries.distinctBy { it.hit.id }
        require(uniqueEntries.all { it.hit.source == source }) { "All indexed rows must match source $source" }
        uniqueEntries.forEach { upsert(app, it.hit, it.updatedAt) }
        val keep = uniqueEntries.mapTo(HashSet()) { it.hit.id }
        val database = db(app)
        synchronized(lock) {
            database.beginTransaction()
            try {
                val stale = database.rawQuery("SELECT id FROM documents WHERE source = ?", arrayOf(source)).use { cursor ->
                    buildList { while (cursor.moveToNext()) { val id = cursor.getString(0); if (id !in keep) add(id) } }
                }
                stale.forEach { id ->
                    database.delete("documents", "id = ?", arrayOf(id))
                    database.delete("vectors", "id = ?", arrayOf(id))
                }
                database.setTransactionSuccessful()
            } finally { database.endTransaction() }
        }
    }

    fun getById(context: Context, id: String): SearchHit? = db(context).rawQuery(
        "SELECT id,title,body,source,path FROM documents WHERE id = ?", arrayOf(id)
    ).use { cursor ->
        if (!cursor.moveToFirst() || (cursor.getString(3) == "calendar" &&
                !CalendarSources.indexedEventAllowed(id, ContextStore.calendarEventIds(context).orEmpty()))) null
        else SearchHit(cursor.getString(0), cursor.getString(1), cursor.getString(2), cursor.getString(3), cursor.getString(4))
    }

    fun search(context: Context, query: String, limit: Int = 40, sources: Set<String>? = null, onlyIds: Set<String>? = null): List<SearchHit> =
        if (sources?.isEmpty() == true || onlyIds?.isEmpty() == true) emptyList() else lexical(context, query, limit, mind = false, sources = sources.orEmpty(), onlyIds = onlyIds)

    /** Nominate IDs only. Account/folder/chat scope applies before the limit; Ask reads content from the live store. */
    internal fun evidenceIds(context: Context, source: String, prefixes: List<String>, query: String?, limit: Int): List<String> {
        val match = query?.let { FtsQueryBuilder.build(it, plain = true) }
        if (match?.isBlank() == true || prefixes.isEmpty() || limit <= 0) return emptyList()
        // Prefixes come from local validated registry IDs / folder hashes, never from the question.
        val scope = prefixes.joinToString(" OR ") { "id GLOB ?" }
        return db(context).rawQuery(
            "SELECT id FROM documents WHERE ${if (match != null) "documents MATCH ? AND " else ""}source = ? AND ($scope) ORDER BY CAST(updatedAt AS INTEGER) DESC LIMIT ?",
            (listOfNotNull(match, source) + prefixes.map { "$it*" } + limit.toString()).toTypedArray()
        ).use { rows -> buildList { while (rows.moveToNext()) add(rows.getString(0)) } }
    }

    internal fun searchMind(context: Context, query: String, limit: Int): List<SearchHit> = lexical(context, query, limit, mind = true)

    internal fun focusRecent(context: Context, sources: Set<String>, limit: Int): List<SearchHit> {
        if (sources.isEmpty()) return emptyList()
        val marks = sources.joinToString(",") { "?" }
        return db(context).rawQuery("SELECT id,title,body,source,path FROM documents WHERE source IN ($marks) ORDER BY CAST(updatedAt AS INTEGER) DESC LIMIT ?",
            (sources.toList() + limit.toString()).toTypedArray()).use { rows ->
            buildList { while (rows.moveToNext()) add(SearchHit(rows.getString(0), rows.getString(1).orEmpty(), rows.getString(2).orEmpty(), rows.getString(3), rows.getString(4).orEmpty())) }
        }
    }

    internal fun focusSearch(context: Context, query: String, sources: Set<String>, limit: Int): List<SearchHit> =
        if (sources.isEmpty()) emptyList() else lexical(context, query, limit, mind = false, sources = sources)

    private fun lexical(context: Context, query: String, limit: Int, mind: Boolean, sources: Set<String> = emptySet(), onlyIds: Set<String>? = null): List<SearchHit> {
        val fullMatch = FtsQueryBuilder.build(query, plain = mind)
        val match = if (mind) fullMatch.replace(" AND ", " OR ") else fullMatch
        if (match.isBlank()) return emptyList()
        val database = db(context)
        val terms = FtsQueryBuilder.terms(query, plain = mind)
        val scope = if (sources.isEmpty()) "" else " AND source IN (${sources.joinToString(",") { "?" }})"
        val ids = onlyIds?.let { " AND id IN (${it.joinToString(",") { "?" }})" }.orEmpty()
        fun read(expression: String) = database.rawQuery(
            "SELECT id, title, body, source, path, updatedAt FROM documents WHERE documents MATCH ? AND source ${if (mind) "=" else "!="} ?$scope$ids ORDER BY CAST(updatedAt AS INTEGER) DESC LIMIT ?",
            (listOf(expression, MIND_SOURCE) + sources + onlyIds.orEmpty() + (if (mind) limit else maxOf(limit, 256)).toString()).toTypedArray()
        ).use { cursor ->
            buildList {
                val calendarIds by lazy { ContextStore.calendarEventIds(context).orEmpty() }
                while (cursor.moveToNext()) {
                    if (cursor.getString(3) == "calendar" && !CalendarSources.indexedEventAllowed(cursor.getString(0), calendarIds)) continue
                    val title = cursor.getString(1).orEmpty()
                    val body = cursor.getString(2).orEmpty()
                    val haystack = "$title $body".lowercase(Locale.ROOT)
                    val matched = terms.count { it in haystack }
                    val score = if (terms.isEmpty()) 0f else matched.toFloat() / terms.size
                    add(SearchHit(cursor.getString(0), title, body, cursor.getString(3), cursor.getString(4), score, at = cursor.getString(5)?.toLongOrNull() ?: 0L))
                }
            }
        }
        val exact = read(match)
        if (mind) return exact
        // Long natural-language queries often contain a few words that are absent from an otherwise relevant hit.
        val hits = if (exact.isEmpty() && " AND " in match) read(match.replace(" AND ", " OR ")) else exact
        return hits.sortedByDescending { it.lexicalScore }.distinctBy { it.id }.take(limit)
    }

    fun saveVector(context: Context, id: String, vector: FloatArray) {
        val database = db(context)
        val bytes = java.nio.ByteBuffer.allocate(vector.size * 4).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        vector.forEach(bytes::putFloat)
        val values = ContentValues().apply { put("id", id); put("value", bytes.array()); put("updatedAt", System.currentTimeMillis()) }
        database.insertWithOnConflict("vectors", null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun semanticSearch(context: Context, query: FloatArray, limit: Int = 20, onlyIds: Set<String>? = null,
                       sources: Set<String>? = null): List<SearchHit> =
        if (sources?.isEmpty() == true) emptyList() else semantic(context, query, limit, onlyIds, mind = false, sources = sources.orEmpty())

    internal fun semanticMind(context: Context, query: FloatArray, limit: Int, onlyIds: Set<String>): List<SearchHit> =
        semantic(context, query, limit, onlyIds, mind = true)

    internal fun focusSemantic(context: Context, query: FloatArray, sources: Set<String>, limit: Int): List<SearchHit> =
        if (sources.isEmpty()) emptyList() else semantic(context, query, limit, null, mind = false, sources = sources)

    private fun semantic(context: Context, query: FloatArray, limit: Int, onlyIds: Set<String>?, mind: Boolean,
                         sources: Set<String> = emptySet()): List<SearchHit> {
        if (onlyIds != null && onlyIds.isEmpty()) return emptyList()
        val database = db(context)
        val scope = " WHERE d.source ${if (mind) "=" else "!="} ?"
        val selection = onlyIds?.let { " AND d.id IN (${it.joinToString(",") { "?" }})" }.orEmpty()
        val bySource = if (sources.isEmpty()) "" else " AND d.source IN (${sources.joinToString(",") { "?" }})"
        val vectors = database.rawQuery(
            "SELECT d.id,d.title,d.body,d.source,d.path,v.value FROM documents d JOIN vectors v ON d.id=v.id$scope$selection$bySource",
            (listOf(MIND_SOURCE) + onlyIds.orEmpty() + sources).toTypedArray()
        )
        val calendarIds by lazy { ContextStore.calendarEventIds(context).orEmpty() }
        return vectors.use { cursor ->
            val hits = ArrayList<SearchHit>()
            while (cursor.moveToNext()) {
                if (cursor.getString(3) == "calendar" && !CalendarSources.indexedEventAllowed(cursor.getString(0), calendarIds)) continue
                val bytes = cursor.getBlob(5) ?: continue
                val buffer = java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                val candidate = FloatArray(bytes.size / 4) { buffer.float }
                val similarity = cosineSimilarity(query, candidate)
                hits += SearchHit(cursor.getString(0), cursor.getString(1), cursor.getString(2), cursor.getString(3), cursor.getString(4), semanticScore = similarity)
            }
            hits.sortedByDescending { it.semanticScore }.take(limit)
        }
    }

    internal fun removeStaleMindRows(context: Context, liveIds: Set<String>) {
        val database = db(context)
        synchronized(lock) {
            database.beginTransaction()
            try {
                val stale = database.rawQuery("SELECT id FROM documents WHERE source = ?", arrayOf(MIND_SOURCE)).use { rows ->
                    buildList { while (rows.moveToNext()) rows.getString(0).let { if (it !in liveIds) add(it) } }
                }
                stale.forEach { id ->
                    database.delete("documents", "id = ?", arrayOf(id))
                    database.delete("vectors", "id = ?", arrayOf(id))
                }
                database.setTransactionSuccessful()
            } finally { database.endTransaction() }
        }
    }

    fun unembedded(context: Context, limit: Int = 30): List<SearchHit> {
        return db(context).rawQuery(
            "SELECT d.id,d.title,d.body,d.source,d.path FROM documents d LEFT JOIN vectors v ON d.id=v.id WHERE v.id IS NULL AND d.source IN (${SearchMeaning.indexSources.joinToString(",") { "?" }}) ORDER BY CAST(d.updatedAt AS INTEGER) DESC LIMIT ?",
            (SearchMeaning.indexSources.toList() + limit.toString()).toTypedArray()
        ).use { cursor ->
            buildList { while (cursor.moveToNext()) add(SearchHit(cursor.getString(0), cursor.getString(1), cursor.getString(2), cursor.getString(3), cursor.getString(4))) }
        }
    }

    fun catchUp(context: Context) {
        val app = context.applicationContext
        purgeInternalRows(db(app))
        val notes = NoteStore.all(app)
        notes.forEach { upsert(app, it) }
        ContextStore.journalNotes(app).forEach { note ->
            upsert(app, SearchHit("journal:${note.createdAt}:${note.text.hashCode()}", "Journal entry", note.text, "notes", "journal.md"))
        }
        val liveNoteIds = notes.mapTo(HashSet()) { "note:${it.id}" }
        val database = db(app)
        val staleNoteIds = database.rawQuery("SELECT id FROM documents WHERE id LIKE 'note:%'", null).use { cursor ->
            buildList { while (cursor.moveToNext()) { val id = cursor.getString(0); if (id !in liveNoteIds) add(id) } }
        }
        if (staleNoteIds.isNotEmpty()) synchronized(lock) {
            database.beginTransaction()
            try {
                staleNoteIds.forEach { id ->
                    database.delete("documents", "id = ?", arrayOf(id))
                    database.delete("vectors", "id = ?", arrayOf(id))
                }
                database.setTransactionSuccessful()
            } finally { database.endTransaction() }
        }
        SearchProviderIndexer.catchUp(app)
    }

    internal fun isInternal(hit: SearchHit): Boolean {
        val path = hit.path.replace('\\', '/').trimStart('/')
        return hit.source in setOf("context", "notification") || path == "view.json" || path == "memory.json" ||
            path.startsWith("view/") || path.startsWith("context/") || path.startsWith("agents/")
    }

    private fun purgeInternalRows(database: SQLiteDatabase) = synchronized(lock) {
        database.beginTransaction()
        try {
            database.execSQL("DELETE FROM vectors WHERE id IN (SELECT id FROM documents WHERE $INTERNAL_DOCUMENT_WHERE)")
            database.execSQL("DELETE FROM documents WHERE $INTERNAL_DOCUMENT_WHERE")
            database.setTransactionSuccessful()
        } finally { database.endTransaction() }
    }

    fun ensurePeriodicCatchUp(context: Context) {
        val manager = WorkManager.getInstance(context.applicationContext)
        val localOnly = Constraints.Builder().setRequiredNetworkType(NetworkType.NOT_REQUIRED).build()
        val bootstrap = OneTimeWorkRequestBuilder<IndexCatchUpWorker>().setConstraints(localOnly).build()
        manager.enqueueUniqueWork("lumo-index-bootstrap", ExistingWorkPolicy.KEEP, bootstrap)
        val request = PeriodicWorkRequestBuilder<IndexCatchUpWorker>(15, TimeUnit.MINUTES)
            .setConstraints(localOnly)
            .build()
        manager.enqueueUniquePeriodicWork("lumo-index-catch-up", ExistingPeriodicWorkPolicy.UPDATE, request)
        val fitRequest = PeriodicWorkRequestBuilder<SearchWeightFitWorker>(24, TimeUnit.HOURS)
            .setConstraints(localOnly)
            .setInitialDelay(SearchWeightFitWorker.delayUntilNextRun(), TimeUnit.MILLISECONDS)
            .build()
        manager.enqueueUniquePeriodicWork("lumo-search-weight-fit", ExistingPeriodicWorkPolicy.UPDATE, fitRequest)
    }

    private fun cosineSimilarity(a: FloatArray, b: FloatArray): Float {
        if (a.isEmpty() || a.size != b.size) return -1f
        var dot = 0.0; var aa = 0.0; var bb = 0.0
        for (i in a.indices) { dot += a[i] * b[i]; aa += a[i] * a[i]; bb += b[i] * b[i] }
        return if (aa == 0.0 || bb == 0.0) -1f else (dot / kotlin.math.sqrt(aa * bb)).toFloat()
    }
}

class IndexCatchUpWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = runCatching {
        SearchIndex.catchUp(applicationContext)
        EmailAccounts.backfillSearch(applicationContext)
        val settings = SettingsStore.read(applicationContext)
        // Search hits mix sources and do not have a per-source cloud grant. Keep vectors local.
        val embedder = if (settings.embeddingsEnabled) {
            runCatching { OnDeviceEmbedder(applicationContext) }.getOrNull()
        } else null
        if (embedder != null) {
            try {
                val until = System.currentTimeMillis() + EmbeddingFacts.RUN_BUDGET_MS
                for (hit in SearchIndex.unembedded(applicationContext, EmbeddingFacts.ITEMS_PER_RUN)) {
                    if (System.currentTimeMillis() > until || isStopped) break
                    val content = "${hit.title}\n${hit.body}".trim()
                    if (content.isNotBlank()) runCatching { SearchIndex.saveVector(applicationContext, hit.id, embedder.embed(content)) }
                }
            } finally { embedder.close() }
        }
        LumoBus.publish("search.indexed")
        Result.success()
    }.getOrElse { Result.retry() }
}
