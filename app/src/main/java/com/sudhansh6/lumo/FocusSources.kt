package com.sudhansh6.lumo

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import android.provider.CalendarContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import kotlinx.coroutines.CancellationException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

/** Bounded provider reads using the existing local index. */
internal object FocusSources {
    // Q45: existing notification index rows lack reliable mail provenance or an understanding result.
    // Omit them from automatic and user-kept retrieval until B·2 can supply that boundary.
    private val indexSources = setOf("sms", "notes", "note", "voice", "video", "calendar", "files")
    private val zone get() = ZoneId.systemDefault()
    private val transientVectors by lazy { android.util.LruCache<String, FloatArray>(96) }

    fun terms(title: String): FocusTerms = FocusCollection.expand(title, emptyList())

    suspend fun gather(context: Context, focus: Focus, terms: FocusTerms, feedback: FocusFeedback, now: ZonedDateTime, vector: FloatArray?,
                       engine: Embedder?, shared: List<FocusItem>, discover: Boolean, retained: List<FocusItem>): FocusModel {
        val profile = feedback.profile ?: FocusProfiles.local(focus.title, terms)
        val decisions = MemoryStore.skillState(context).decisions
        val queries = if (!discover) emptyList() else (listOf(terms.phrase) + terms.aliases + terms.words + feedback.weights.filterValues { it > 0 }.keys)
            .filter { it.isNotBlank() }.distinct().take(24)
        val sources = indexSources - if (allowed(context, Manifest.permission.READ_SMS)) emptySet() else setOf("sms")
        val indexed = LinkedHashMap<String, SearchHit>()
        if (vector != null) SearchIndex.focusSemantic(context, vector, sources, 100).filter { eligibleIndex(it) && (it.semanticScore ?: 0f) >= .47f }.forEach { indexed[it.id] = it }
        queries.forEach { query -> SearchIndex.focusSearch(context, query, sources, 64).filter(::eligibleIndex).forEach { indexed.putIfAbsent(it.id, it) } }
        feedback.kept.filterNot(::sharedId).forEach { id -> SearchIndex.getById(context, id)?.takeIf { it.source in sources && eligibleIndex(it) }?.let { indexed.putIfAbsent(id, it) } }
        // Existing vectors are reused. Search's optional background embeddings can be off, so
        // Focus also samples recent eligible rows with ephemeral USE vectors (never writes them).
        if (vector != null && engine != null) {
            val recent = SearchIndex.focusRecent(context, sources - "calendar", 32).filter { indexedItem(it) != null }
            val shortlist = (recent.take(12) + indexed.values.filter { it.semanticScore == null }.take(6)).distinctBy { it.id }
            for (hit in shortlist) {
                val key = MindLearning.digest("${hit.id}\n${hit.title}\n${hit.body}")
                val itemVector = transientVectors.get(key) ?: embedding(engine, "${hit.title}\n${hit.body.take(800)}")?.also { transientVectors.put(key, it) } ?: continue
                if (itemVector.size != vector.size) continue
                val similarity = itemVector.indices.sumOf { itemVector[it].toDouble() * vector[it] }.toFloat()
                if (similarity >= .47f) indexed[hit.id] = hit.copy(semanticScore = similarity)
            }
        }
        val floor = now.toLocalDate().minusDays(21).atStartOfDay(now.zone).toInstant()
        val ceiling = now.toLocalDate().plusDays(120).atStartOfDay(now.zone).toInstant()
        val testEvents = if (discover) fixtureCalendarEvents(context) else emptySet()
        val initialCalendar = if (!discover) emptyList() else calendar(context, floor, ceiling, testEvents) + queries.take(12).flatMap { query ->
            ContextStore.searchCalendar(context, query, 24).filterNot { it.id in testEvents || it.title.startsWith("[Test]", true) }.map { calendarItem(it, decisions) }
        }
        val preciseCalendar = initialCalendar.distinctBy { it.id }
        val rows = indexed.values.filterNot { it.source == "calendar" }.mapNotNull(::indexedItem).associateBy { it.id }.toMutableMap()
        preciseCalendar.forEach { row -> rows[row.id] = row.copy(semantic = indexed[row.id]?.semanticScore ?: 0f) }
        if (discover) {
            val rules = runCatching { InboxPreferences.read(context) }.getOrDefault(InboxRules())
            LumoNotificationListener.classifiedFeedItems().asSequence().take(64)
                .filterNot { WebMessages.owns(it.key) || InboxModel.kind(it, now.toInstant().toEpochMilli(), rules) in setOf(InboxKind.HIDDEN, InboxKind.HELD) }
                .mapNotNull { travelNotice(it, now.zone, decisions[it.key]) }.forEach { rows[it.id] = it }
        }
        retained.forEach { rows.putIfAbsent(it.id, it) }
        shared.forEach { rows[it.id] = it }
        matchDownloads(context, queries, null, feedback.kept).forEach { rows.putIfAbsent(it.id, it) }
        feedback.files.mapNotNull { pickedDownload(context, Uri.parse(it)) }.forEach { rows[it.id] = it }
        val initial = FocusCollection.rank(rows.values.toList(), terms, null, feedback)
        val dates = profile.dates() ?: FocusCollection.range(focus.title, initial, now)
        if (discover && dates != null) {
            val begin = dates.start.atStartOfDay(now.zone).toInstant()
            val end = dates.end.plusDays(1).atStartOfDay(now.zone).toInstant()
            if (begin < floor || end > ceiling) calendar(context, begin, end, testEvents).forEach { rows.putIfAbsent(it.id, it) }
            matchDownloads(context, queries, dates, feedback.kept).forEach { rows.putIfAbsent(it.id, it) }
        }
        photos(context, dates.takeIf { discover }, terms.place, feedback.kept).forEach { rows.putIfAbsent(it.id, it) }
        return project(focus, terms, feedback, dates, rows.values.toList(), now.zone)
    }

    // These canonical IDs can be nominated only by the shared read, never by stale FTS body/path.
    private fun sharedId(id: String) = AskEvidenceScope.notes.owns(id) || id.startsWith("email:") || id.startsWith("web:") || id.startsWith("message:web:")

    fun project(focus: Focus, terms: FocusTerms, feedback: FocusFeedback, dates: FocusDates?, rows: List<FocusItem>,
                zone: ZoneId = ZoneId.systemDefault()): FocusModel {
        val scope = focus.tripScope?.dates()
        val ranked = FocusCollection.rank(rows, terms, dates, feedback).mapNotNull { row ->
            if (scope == null || !row.kind.booking || row.id in feedback.kept) return@mapNotNull row
            val day = row.day ?: row.start?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() }
            when {
                day == null -> row.copy(score = minOf(row.score, FocusCollection.MATCH - .01f), evidence = "Trip date not confirmed")
                day in scope -> row
                else -> null
            }
        }.sortedByDescending { it.score }
        val main = dedupeBookings(ranked.filter { it.score >= FocusCollection.MATCH }).take(160)
        val tasks = main.filter { it.kind != FocusKind.PHOTO && it.citation == null }.flatMap(FocusCollection::tasks)
            .filterNot { it.id in feedback.removed }.distinctBy { it.id }.take(45)
            .map { if (it.id in feedback.checked) it.copy(done = !it.done) else it }
        val own = feedback.todos.map { FocusItem(it.id, FocusKind.TODO, it.title, source = "own", done = it.done, score = 1f) }
        val profile = feedback.profile ?: FocusProfiles.local(focus.title, terms)
        return FocusModel(focus, dates = dates, items = main + own + tasks, maybe = ranked.filter { it.score < FocusCollection.MATCH }.take(60),
            profile = profile, gaps = FocusProfiles.gaps(profile, dates, main, zone))
    }

    private fun dedupeBookings(rows: List<FocusItem>): List<FocusItem> {
        val seen = HashSet<String>()
        return rows.filter { row -> !row.kind.booking || seen.add("${row.kind}:${FocusCollection.normalize(row.title)}:${row.day}") }
    }

    internal fun travelNotice(item: LumoNotificationItem, zone: ZoneId, decision: Decision? = null): FocusItem? {
        if (item.debugTest || !item.canOpen || item.title.startsWith("[Test]", true)) return null
        val title = item.title.trim().take(CLASSIFIER_TITLE_LIMIT).ifBlank { return null }
        val text = item.text.take(CLASSIFIER_BODY_LIMIT)
        val kind = FocusCollection.classify(FocusKind.MESSAGE, ContextBuilder.meaning(ContextBuilder.notification(item), decision)).takeIf { it.booking } ?: return null
        return FocusCollection.dated(FocusItem("active:${item.key}", kind, title, text, "notification", "notification/${item.key}"), zone)
    }

    private fun eligibleIndex(hit: SearchHit): Boolean = !sharedId(hit.id) && hit.source in indexSources &&
        (hit.source !in setOf("notes", "note") || SearchOpen.isMedia(hit)) // Legacy text rows can duplicate deleted canonical pages/days.

    internal fun indexedItem(hit: SearchHit): FocusItem? {
        if (!eligibleIndex(hit) || hit.title.startsWith("[Test]", true) || hit.body.lineSequence().take(3).any { it.startsWith("[Test]", true) }) return null
        val base = when (hit.source) {
            "calendar" -> FocusKind.PLAN
            "notes", "note", "voice", "video" -> if (hit.id.startsWith("page:")) FocusKind.PAGE else FocusKind.NOTE
            "sms" -> FocusKind.MESSAGE
            "files" -> FocusKind.FILE
            else -> return null
        }
        if (base == FocusKind.MESSAGE && NotificationContent.isOtpOrSecurityCode(hit.title, hit.body)) return null
        val note = base == FocusKind.NOTE || base == FocusKind.PAGE
        val raw = hit.body.take(3_000)
        val text = if (note) NoteText.plain(raw).takeIf { !raw.contains("- [") } ?: raw else raw
        val heading = (if (note) NoteText.inline(hit.title) else hit.title).take(144).ifBlank { base.label }
        val title = if (heading in setOf("Note", "Voice note", "Video note") && text.isNotBlank())
            text.lineSequence().firstOrNull(String::isNotBlank)?.take(90) ?: heading else heading
        val start = if (base == FocusKind.PLAN) hit.id.substringAfterLast(':').toLongOrNull() else null
        val day = start?.let(::day) ?: hit.id.removePrefix("note:").removePrefix("journal-").let { runCatching { LocalDate.parse(it) }.getOrNull() }
        // Unclassified SMS and chats stay message rows, even if they contain booking vocabulary.
        return FocusCollection.dated(FocusItem(hit.id, base, title, text, hit.source,
            target = if (hit.source == "notes" && hit.id.startsWith("page:")) "lumo-page:${hit.id.removePrefix("page:")}" else hit.path,
            semantic = hit.semanticScore ?: 0f, start = start, day = day), zone)
    }

    private fun calendar(context: Context, from: Instant, until: Instant, excluded: Set<Long>): List<FocusItem> =
        ContextStore.calendar(context, from, until, 500).filterNot { it.id in excluded || it.title.startsWith("[Test]", true) }
            .let { rows -> val decisions = MemoryStore.skillState(context).decisions; rows.map { calendarItem(it, decisions) } }

    private fun fixtureCalendarEvents(context: Context): Set<Long> {
        if (!allowed(context, Manifest.permission.READ_CALENDAR)) return emptySet()
        return runCatching {
            val resolver = context.contentResolver
            val ids = resolver.query(CalendarContract.Calendars.CONTENT_URI, arrayOf(CalendarContract.Calendars._ID),
                "${CalendarContract.Calendars.CALENDAR_DISPLAY_NAME} = ? COLLATE NOCASE", arrayOf("Lumo Test"), null)?.use { rows ->
                buildList { while (rows.moveToNext() && size < 16) add(rows.getString(0)) }
            }.orEmpty()
            if (ids.isEmpty()) emptySet() else resolver.query(CalendarContract.Events.CONTENT_URI, arrayOf(CalendarContract.Events._ID),
                "${CalendarContract.Events.CALENDAR_ID} IN (${ids.joinToString(",") { "?" }})", ids.toTypedArray(), null)?.use { rows ->
                buildSet<Long> { while (rows.moveToNext()) add(rows.getLong(0)) }
            }.orEmpty()
        }.getOrDefault(emptySet())
    }
    private fun calendarItem(event: CalendarContext, decisions: Map<String, Decision>): FocusItem {
        val title = event.title.take(144).ifBlank { "Calendar event" }
        val text = listOf(event.location, event.description).filter(String::isNotBlank).joinToString("\n").take(3_000)
        val kind = ContextBuilder.calendar(event).let { FocusCollection.classify(FocusKind.PLAN, ContextBuilder.meaning(it, decisions[it.id])) }
        val allDay = event.startMillis % (24 * 3_600_000L) == 0L && event.endMillis - event.startMillis >= 24 * 3_600_000L
        val safeFlightTime = event.startMillis.takeIf { kind == FocusKind.FLIGHT && !allDay }
        val eventDay = if (allDay) Instant.ofEpochMilli(event.startMillis).atZone(java.time.ZoneOffset.UTC).toLocalDate() else day(event.startMillis)
        return FocusCollection.dated(FocusItem("calendar:${event.id}:${event.startMillis}", kind, title, text, "calendar",
            CalendarContract.Events.CONTENT_URI.buildUpon().appendPath(event.id.toString()).build().toString(), start = event.startMillis,
            end = event.endMillis.takeIf { it > event.startMillis }, day = eventDay, departure = safeFlightTime), zone)
    }

    private fun day(ms: Long): LocalDate = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()
    private fun allowed(context: Context, permission: String) = SearchRepository.hasPermission(context, permission)

    private fun matchDownloads(context: Context, queries: List<String>, dates: FocusDates?, kept: Set<String>): List<FocusItem> {
        val resolver = context.contentResolver
        val uri = MediaStore.Downloads.EXTERNAL_CONTENT_URI
        val name = MediaStore.Downloads.DISPLAY_NAME
        val modified = MediaStore.Downloads.DATE_MODIFIED
        val clauses = mutableListOf<String>()
        val args = mutableListOf<String>()
        for (query in queries.take(24)) { clauses += "$name LIKE ?"; args += "%$query%" }
        if (dates != null) {
            clauses += "$modified BETWEEN ? AND ?"
            args += dates.start.atStartOfDay(zone).toEpochSecond().toString()
            args += dates.end.plusDays(1).atStartOfDay(zone).toEpochSecond().toString()
        }
        kept.asSequence().filter { it.startsWith("download:") }.mapNotNull { it.substringAfter(':').toLongOrNull() }.take(64).forEach { id ->
            clauses += "${MediaStore.Downloads._ID} = ?"; args += id.toString()
        }
        if (clauses.isEmpty()) return emptyList()
        return runCatching {
            resolver.query(uri, arrayOf(MediaStore.Downloads._ID, name, MediaStore.Downloads.MIME_TYPE, modified),
                clauses.joinToString(" OR ", "(", ")"), args.toTypedArray(), "$modified DESC")?.use { cursor ->
                buildList {
                    while (cursor.moveToNext() && size < 80) {
                        val id = cursor.getLong(0)
                        val title = cursor.getString(1)?.take(144) ?: continue
                        if (title.startsWith("[Test]", true)) continue
                        val mime = cursor.getString(2).orEmpty()
                        val target = ContentUris.withAppendedId(uri, id)
                        val text = if (mime.startsWith("text/") || title.endsWith(".md", true)) runCatching {
                            resolver.openInputStream(target)?.use { input ->
                                val bytes = ByteArray(8_192)
                                val length = input.read(bytes)
                                if (length > 0) bytes.decodeToString(endIndex = length).take(3_000) else ""
                            }
                        }.getOrNull().orEmpty() else ""
                        val timestamp = cursor.getLong(3) * 1000L
                        add(FocusCollection.dated(FocusItem("download:$id", FocusKind.FILE, title,
                            text, "downloads", target.toString(), day = timestamp.takeIf { it > 0 }?.let(::day)), zone))
                    }
                }
            }.orEmpty()
        }.getOrDefault(emptyList())
    }

    private fun pickedDownload(context: Context, uri: Uri): FocusItem? = runCatching {
        if (uri.scheme != "content" || context.contentResolver.persistedUriPermissions.none { it.uri == uri && it.isReadPermission }) return null
        val name = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { rows ->
            if (rows.moveToFirst()) rows.getString(0) else null
        }?.take(144)?.ifBlank { "Attached file" } ?: return null
        FocusItem(pickedId(uri), FocusKind.FILE, name, source = "downloads", target = uri.toString())
    }.getOrNull()

    fun pickedId(uri: Uri) = "picked:${MindLearning.digest(uri.toString())}"

    private fun photos(context: Context, dates: FocusDates?, place: FocusPlace?, kept: Set<String>): List<FocusItem> {
        val keptIds = kept.mapNotNull { it.takeIf { ref -> ref.startsWith("photo:") }?.substringAfter(':')?.toLongOrNull()?.toString() }.take(64)
        if (dates == null && keptIds.isEmpty()) return emptyList()
        val read = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE
        if (!allowed(context, read)) return emptyList()
        val resolver = context.contentResolver
        val uri = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val date = MediaStore.Images.Media.DATE_TAKEN
        val added = MediaStore.Images.Media.DATE_ADDED
        val args = mutableListOf<String>()
        val clauses = mutableListOf<String>()
        if (dates != null) {
            val from = dates.start.atStartOfDay(zone).toInstant().toEpochMilli()
            val until = dates.end.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
            clauses += "(($date >= ? AND $date < ?) OR (($date IS NULL OR $date = 0) AND $added >= ? AND $added < ?))"
            args += listOf(from.toString(), until.toString(), (from / 1000).toString(), (until / 1000).toString())
        }
        if (keptIds.isNotEmpty()) {
            clauses += "${MediaStore.Images.Media._ID} IN (${keptIds.joinToString(",") { "?" }})"
            args += keptIds
        }
        val locationAllowed = place != null && allowed(context, Manifest.permission.ACCESS_MEDIA_LOCATION)
        return runCatching {
            resolver.query(uri, arrayOf(MediaStore.Images.Media._ID, date, added),
                clauses.joinToString(" OR ", "(", ")"), args.toTypedArray(), "$date DESC")?.use { cursor ->
                buildList {
                    while (cursor.moveToNext() && size < 80) {
                        val id = cursor.getLong(0)
                        val media = ContentUris.withAppendedId(uri, id)
                        val takenAt = cursor.getLong(1).takeIf { it > 0 }
                        val time = takenAt ?: cursor.getLong(2) * 1000L
                        val gps = if (locationAllowed && takenAt != null) coordinates(context, media) else null
                        add(FocusItem("photo:$id", FocusKind.PHOTO, "Photo · ${day(time)}", source = "photos", target = media.toString(),
                            day = day(time), latitude = gps?.get(0)?.toDouble(), longitude = gps?.get(1)?.toDouble()))
                    }
                }
            }.orEmpty()
        }.getOrDefault(emptyList())
    }

    private fun coordinates(context: Context, uri: Uri): FloatArray? = runCatching {
        context.contentResolver.openInputStream(MediaStore.setRequireOriginal(uri))?.use { source ->
            FloatArray(2).takeIf { ExifInterface(source).getLatLong(it) }
        }
    }.getOrNull()

    suspend fun embedding(engine: Embedder?, title: String): FloatArray? = try { engine?.embed(title) }
    catch (cancelled: CancellationException) { throw cancelled }
    catch (_: Exception) { null }
}
