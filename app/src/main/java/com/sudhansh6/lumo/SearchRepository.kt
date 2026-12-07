package com.sudhansh6.lumo

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.CalendarContract
import android.provider.ContactsContract
import android.provider.MediaStore
import android.provider.Settings
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.Locale

private data class SearchShortcut(val label: String, val keywords: String, val action: String, val detail: String = keywords)

object SearchRepository {
    /** The bar's local typed-answer stage; memory only, independent of indexed-search debounce. */
    internal fun instantAnswer(query: String, rates: AnswerRateTable? = AnswerRates.table.value): InstantAnswer? = Answers.parse(query, rates)

    /** SET-2: Lumo's own Settings, findable by name or by what's in it; opens the shell's Settings route. */
    internal const val LUMO_SETTINGS = "lumo.settings"

    private val settings = listOf(
        SearchShortcut(
            "Lumo settings",
            "lumo preferences ai model provider api key developer token usage embeddings cloud banners notifications pop-ups classifier privacy",
            LUMO_SETTINGS,
            "AI, sources, privacy, voice and more"
        ),
        // R31: each Lumo Settings page by name or what it holds; opens that page.
        SearchShortcut("Sources", "connect accounts gmail mail calendar notion whatsapp instagram websites log in sync", "$LUMO_SETTINGS:SOURCES", "Lumo settings"),
        SearchShortcut("AI models", "cloud ai provider api key gemini openai claude model ask home transcription", "$LUMO_SETTINGS:AI", "Lumo settings"),
        SearchShortcut("Privacy", "cloud consent data retention private local only", "$LUMO_SETTINGS:PRIVACY", "Lumo settings"),
        SearchShortcut("Voice", "voice notes transcription speech languages live talk", "$LUMO_SETTINGS:VOICE", "Lumo settings"),
        SearchShortcut("Phone", "calls dialer default phone app caller", "$LUMO_SETTINGS:PHONE", "Lumo settings"),
        SearchShortcut("Display & search", "home layout search results theme banners", "$LUMO_SETTINGS:DISPLAY", "Lumo settings"),
        SearchShortcut("Wi-Fi", "wireless internet network", Settings.ACTION_WIFI_SETTINGS),
        SearchShortcut("Bluetooth", "wireless headphones devices", Settings.ACTION_BLUETOOTH_SETTINGS),
        SearchShortcut("Display", "screen brightness timeout", Settings.ACTION_DISPLAY_SETTINGS),
        SearchShortcut("Sound", "volume ringtone vibration", Settings.ACTION_SOUND_SETTINGS),
        SearchShortcut("Notifications", "alerts app notifications", Settings.ACTION_APP_NOTIFICATION_SETTINGS),
        SearchShortcut("Battery", "power battery usage", Settings.ACTION_BATTERY_SAVER_SETTINGS),
        SearchShortcut("Location", "gps location permissions", Settings.ACTION_LOCATION_SOURCE_SETTINGS),
        SearchShortcut("Security", "privacy lock screen security", Settings.ACTION_SECURITY_SETTINGS),
        SearchShortcut("Storage", "files storage space", Settings.ACTION_INTERNAL_STORAGE_SETTINGS),
        SearchShortcut("Apps", "applications default apps permissions", Settings.ACTION_APPLICATION_SETTINGS)
    )
    @Volatile private var appCache: List<SearchHit>? = null
    @Volatile private var appEntries: List<AppMatcher.Entry>? = null
    private val feedbackTracker = SearchFeedbackTracker()
    private val appVersion = MutableStateFlow(0)
    internal val appChanges = appVersion.asStateFlow()

    fun search(
        context: Context,
        query: String,
        kinds: Set<String>? = null,
        limit: Int = 60,
        trackUserFeedback: Boolean = true,
        webSources: Set<String>? = null,
        /** False when the caller already shows [instantApps] (Search's first stage). */
        includeApps: Boolean = true,
        onlyIds: Set<String>? = null,
    ): List<SearchHit> {
        if (query.isBlank() || limit <= 0 || onlyIds?.isEmpty() == true) return emptyList()
        val app = context.applicationContext
        fun includes(source: String) = kinds == null || source in kinds
        // Only non-web connectors (Gmail IMAP) here; Web sources are SearchIndex rows of source "web" (WebSourceIndex).
        val messages = if (includes("context")) webMessageHits(ContextStore.connectorItems(app), query, webSources) else emptyList()
        val dynamic = buildList {
            if (includeApps && includes("apps")) addAll(apps(app, query))
            if (includes("settings")) addAll(settings(query))
            if (includes("calendar") && hasPermission(app, Manifest.permission.READ_CALENDAR)) addAll(calendar(app, query))
            if (includes("contacts") && hasPermission(app, Manifest.permission.READ_CONTACTS)) addAll(contacts(app, query))
            if (includes("files") && hasPermission(app, Manifest.permission.READ_EXTERNAL_STORAGE)) addAll(files(app, query))
        }
        val phone = if (includeApps && includes("apps")) phoneApp(app).takeIf { onlyIds == null || it.id in onlyIds } else null
        // Apps are matched in memory (AppMatcher), so they are never written to the index on a keystroke.
        dynamic.filterNot { it.source == "apps" }.forEach { SearchIndex.upsert(app, it) }
        // Notes rows indexed before NoteText (or by older builds) may still hold Markdown: show plain text.
        // Kinds apply before ranking, so excluded sources never crowd out allowed ones.
        val indexed = SearchIndex.search(app, query, sources = (kinds ?: SearchTool.KINDS).minus(setOf("apps", "context", "notification")), onlyIds = onlyIds)
            .filterNot { it.source == "apps" || it.source == "context" }
            .map { if (it.source == "notes") it.copy(title = NoteText.inline(it.title), body = NoteText.plain(it.body)) else it }
        val appHits = dynamic.filter { it.source == "apps" && (onlyIds == null || it.id in onlyIds) }
        val lexical = (indexed + dynamic.filterNot { it.source == "apps" } + messages).filter { onlyIds == null || it.id in onlyIds }
        val merged = HybridRanking.merge(lexical, emptyList(), limit = 60)
        val selected = if (kinds == null) merged else merged.filter { it.source in kinds }
        val bound = limit.coerceAtMost(60)
        val ranked = PhoneSearch.finish(query, phone,
            appHits + SearchFeedbackStore.rank(app, selected, bound), bound)
        if (trackUserFeedback) trackDisplayedResults(app, query, ranked)
        return ranked
    }

    /** Local-only semantic pass shared by the phone UI and agent search. Lexical results remain available offline. */
    internal suspend fun withMeaning(context: Context, query: String, lexical: List<SearchHit>,
                                     kinds: Set<String>? = null, limit: Int = 60, onlyIds: Set<String>? = null): List<SearchHit> = withContext(Dispatchers.IO) {
        if (onlyIds?.isEmpty() == true) return@withContext emptyList()
        val safeQuery = query.trim().take(180)
        val sources = SearchMeaning.sources(kinds).filterTo(linkedSetOf()) { source ->
            when (source) {
                "sms" -> hasPermission(context, Manifest.permission.READ_SMS)
                "files" -> hasPermission(context, Manifest.permission.READ_EXTERNAL_STORAGE)
                else -> true
            }
        }
        if (safeQuery.length < EmbeddingFacts.MIN_QUERY_CHARS || sources.isEmpty() || !SettingsStore.read(context).embeddingsEnabled) {
            return@withContext lexical.take(limit)
        }
        val semantic = try {
            val vector = SearchMeaning.encode(context.applicationContext, safeQuery)
            SearchIndex.semanticSearch(context, vector, limit = limit, sources = sources, onlyIds = onlyIds)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { emptyList() }
        val apps = lexical.filter { it.source == "apps" }
        PhoneSearch.finish(query, if (kinds == null || "apps" in kinds) phoneApp(context).takeIf { onlyIds == null || it.id in onlyIds } else null,
            apps + SearchMeaning.merge(lexical.filterNot { it.source == "apps" }, semantic, sources, limit), limit)
    }

    fun hasPermission(context: Context, permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    private fun trackDisplayedResults(context: Context, query: String, hits: List<SearchHit>) {
        val ignored = feedbackTracker.update(query, hits)
        if (ignored.isNotEmpty()) SearchFeedbackStore.recordIgnored(context, ignored)
    }

    fun invalidateApps() = synchronized(this) {
        appCache = null; appEntries = null; AppMeaning.invalidate()
        appVersion.value++
    }

    /**
     * Search's first stage: apps for [query] from memory, best first, cheap enough for every keystroke. The first
     * call after an app change lists the launcher apps; Search preloads that off the main thread ([preloadApps]).
     */
    fun instantApps(context: Context, query: String, limit: Int = 8): List<SearchHit> {
        val app = context.applicationContext
        val entries = appEntries ?: synchronized(this) { appEntries ?: AppMeaning.entries(app, installedApps(app)).also { appEntries = it } }
        val phone = phoneApp(app)
        return AppMatcher.rank(entries, query, SearchSuggestions.launchesCached(app), System.currentTimeMillis(), limit,
            phoneId = phone.id, phoneRequested = PhoneSearch.requested(query.trim().lowercase(Locale.ROOT)))
    }

    /** Off the main thread: warm local matching. Package hooks own vocabulary refresh scheduling. */
    fun preloadApps(context: Context) {
        instantApps(context, "a", 1)
    }

    /** App-only pickers use the same matcher as Search; their empty state lists every launchable app. */
    internal fun appChoices(context: Context, query: String): List<SearchHit> =
        if (query.isBlank()) installedApps(context).sortedBy { it.title.lowercase(Locale.ROOT) }
        else instantApps(context, query, limit = Int.MAX_VALUE)

    fun launch(context: Context, hit: SearchHit): Boolean {
        val opened = runCatching {
            when (hit.source) {
                "apps" -> return@runCatching launchApp(context, hit)
                "call_log" -> return@runCatching SearchOpen.callHistoryNumber(hit)?.let { LumoPhoneEntry.open(context, it) } == true
                "settings" -> {
                    val action = hit.path.removePrefix("settings:")
                    if (action.startsWith(LUMO_SETTINGS)) {
                        SettingsRoute.request(action.substringAfter("$LUMO_SETTINGS:", "").let { name -> SettingsPage.entries.firstOrNull { it.name == name } })
                        context.startActivity(MainActivity.settingsIntent(context))
                    } else context.startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
                WebSourceIndex.SOURCE -> WebSiteOpen.open(context, hit.path)
                EmailRules.SOURCE -> EmailSync.openMailApp(context)
                "contacts", "calendar", "sms" -> context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(hit.path)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                "files" -> {
                    val mime = hit.body.substringAfter("mime:", "*/*").substringBefore('\n').ifBlank { "*/*" }
                    context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(hit.path), mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
                }
                "notes" -> {
                    if (!SearchOpen.isMedia(hit)) return@runCatching false
                    val file = java.io.File(context.filesDir, hit.path)
                    val uri = androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
                    val mime = if (hit.path.endsWith(".mp4")) "video/mp4" else "audio/mp4"
                    context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
                }
                else -> return@runCatching false
            }
            true
        }.getOrDefault(false)
        if (opened) {
            SearchFeedbackStore.recordOpened(context, hit)
            feedbackTracker.opened(hit)
        }
        return opened
    }

    internal fun launchApp(context: Context, hit: SearchHit): Boolean {
        val component = appComponent(hit) ?: return false
        val opened = if (component == LumoPhoneEntry.component(context)) LumoPhoneEntry.open(context) else runCatching {
            context.startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setComponent(component).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.isSuccess
        if (opened) {
            SearchSuggestions.recordLaunch(context, component.flattenToString())
            HomeAppsNow.record(context, component.flattenToString())
        }
        return opened
    }

    internal fun appComponent(hit: SearchHit): ComponentName? = if (hit.source == "apps" && hit.path.startsWith("app:"))
        ComponentName.unflattenFromString(hit.path.removePrefix("app:")) else null

    /**
     * The first suggestion is Lumo Phone. Then use launch history, common defaults and alphabetical apps.
     */
    fun suggestedApps(context: Context, limit: Int = 4): List<SearchHit> {
        val app = context.applicationContext
        val installed = installedApps(app)
        val byComponent = installed.associateBy { it.path.removePrefix("app:") }
        val logged = SearchSuggestions.rank(SearchSuggestions.launches(app), System.currentTimeMillis()).mapNotNull(byComponent::get)
        val defaults = listOf(
            Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:")),
            Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA),
            Intent(Intent.ACTION_VIEW, Uri.parse("https://"))
        ).mapNotNull { intent ->
            val pkg = runCatching { app.packageManager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName }.getOrNull()
            installed.firstOrNull { it.body == pkg }
        }
        return (listOf(phoneApp(app)) + logged + defaults + installed.sortedBy { it.title.lowercase(Locale.ROOT) }).distinctBy { it.path }.take(limit)
    }

    private fun appHit(component: ComponentName, label: String): SearchHit {
        val path = "app:${component.flattenToString()}"
        return SearchHit(path, label, component.packageName, "apps", path, 1f)
    }

    internal fun phoneApp(context: Context) = appHit(LumoPhoneEntry.component(context), "Lumo Phone")

    @Suppress("DEPRECATION")
    internal fun installedApps(context: Context): List<SearchHit> = appCache ?: synchronized(this) {
        appCache ?: run {
            val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val systemPhone = runCatching { context.getSystemService(android.telecom.TelecomManager::class.java)?.systemDialerPackage }.getOrNull()
            val external = context.packageManager.queryIntentActivities(intent, PackageManager.MATCH_ALL)
                .filter { it.activityInfo.packageName != context.packageName }
                .map { info ->
                    val component = ComponentName(info.activityInfo.packageName, info.activityInfo.name)
                    val label = info.loadLabel(context.packageManager).toString()
                    appHit(component, label)
                }.distinctBy { it.path }
            val labeled = PhoneSearch.labelSystem(external, systemPhone) {
                systemPhone?.let { context.packageManager.getLaunchIntentForPackage(it)?.component }?.let { "app:${it.flattenToString()}" }
            }
            (listOf(phoneApp(context)) + labeled).also { appCache = it }
        }
    }

    private fun apps(context: Context, query: String): List<SearchHit> = instantApps(context, query)

    // Notifications use guarded SearchIndex rows; this path is only for web connectors.
    internal fun webMessageHits(items: List<WebContextItem>, query: String, sources: Set<String>? = null): List<SearchHit> {
        val terms = query.trim().lowercase(Locale.ROOT).split(Regex("\\s+")).filter(String::isNotBlank)
        if (terms.isEmpty()) return emptyList()
        fun matches(value: String) = terms.all { it in value.lowercase(Locale.ROOT) }
        return buildList {
            items.forEach { item ->
                if (sources != null && item.source !in sources) return@forEach
                val title = item.from.ifBlank { item.source.replaceFirstChar { it.titlecase(Locale.ROOT) } }
                if (matches("$title ${item.preview}")) {
                    add(SearchHit("message:web:${item.source}:${item.thread}", title, item.preview, "context", "message:web:${item.source}:${item.thread}", 0.85f))
                }
            }
        }
    }

    internal fun settings(query: String): List<SearchHit> {
        val q = query.trim().lowercase(Locale.ROOT).filter(Char::isLetterOrDigit)
        return settings.asSequence().filter { "${it.label} ${it.keywords}".lowercase(Locale.ROOT).filter(Char::isLetterOrDigit).contains(q) }
            .map { SearchHit("settings:${it.action}", it.label, it.detail, "settings", "settings:${it.action}", 0.95f) }.toList()
    }

    private fun contacts(context: Context, query: String): List<SearchHit> = runCatching {
        val result = ArrayList<SearchHit>()
        val projection = arrayOf(ContactsContract.Contacts._ID, ContactsContract.Contacts.DISPLAY_NAME, ContactsContract.Contacts.LOOKUP_KEY)
        val selection = "${ContactsContract.Contacts.DISPLAY_NAME} LIKE ?"
        context.contentResolver.query(ContactsContract.Contacts.CONTENT_URI, projection, selection, arrayOf("%${query.trim()}%"), "${ContactsContract.Contacts.DISPLAY_NAME} COLLATE NOCASE ASC")?.use { cursor ->
            while (cursor.moveToNext() && result.size < 30) {
                val id = cursor.getLong(0)
                val name = cursor.getString(1).orEmpty()
                val lookup = cursor.getString(2).orEmpty()
                val uri = ContactsContract.Contacts.getLookupUri(id, lookup)
                result += SearchHit("contact:$id", name, "Contact", "contacts", uri.toString(), 1f)
            }
        }
        result
    }.getOrDefault(emptyList())

    private fun calendar(context: Context, query: String): List<SearchHit> {
        val nowMillis = System.currentTimeMillis()
        val from = java.time.Instant.ofEpochMilli(nowMillis)
        val through = from.plusMillis(SearchProviderRules.CALENDAR_WINDOW_MS)
        val terms = query.trim().lowercase(Locale.ROOT).split(Regex("\\s+")).filter(String::isNotBlank)
        return ContextStore.calendar(context, from, through, SearchProviderRules.MAX_ROWS_PER_PROVIDER)
            .asSequence()
            .filterNot { it.calendar.equals(TestData.CALENDAR, ignoreCase = true) }
            .filter { event -> terms.all { term -> term in "${event.title} ${event.location} ${event.description}".lowercase(Locale.ROOT) } }
            .take(30)
            .map { event ->
                val date = java.text.DateFormat.getDateTimeInstance().format(java.util.Date(event.startMillis))
                SearchHit(
                    "calendar:${event.id}:${event.startMillis}", event.title,
                    listOf(date, event.location, event.description).filter(String::isNotBlank).joinToString(" · "),
                    "calendar", CalendarContract.Events.CONTENT_URI.buildUpon().appendPath(event.id.toString()).build().toString(), 1f
                )
            }.toList()
    }

    private fun files(context: Context, query: String): List<SearchHit> = runCatching {
        val result = ArrayList<SearchHit>()
        val projection = arrayOf(MediaStore.Files.FileColumns._ID, MediaStore.Files.FileColumns.DISPLAY_NAME, MediaStore.Files.FileColumns.MIME_TYPE)
        val pattern = "%${query.trim()}%"
        val selection = "${MediaStore.Files.FileColumns.DISPLAY_NAME} LIKE ? OR ${MediaStore.Files.FileColumns.MIME_TYPE} LIKE ?"
        context.contentResolver.query(MediaStore.Files.getContentUri("external"), projection, selection, arrayOf(pattern, pattern), "${MediaStore.Files.FileColumns.DATE_MODIFIED} DESC")?.use { cursor ->
            while (cursor.moveToNext() && result.size < 40) {
                val id = cursor.getLong(0)
                val name = cursor.getString(1).orEmpty()
                val mime = cursor.getString(2).orEmpty().ifBlank { "application/octet-stream" }
                val uri = MediaStore.Files.getContentUri("external").buildUpon().appendPath(id.toString()).build()
                result += SearchHit("file:$id", name, "mime:$mime", "files", uri.toString(), if (name.contains(query, true)) 1f else 0.7f)
            }
        }
        result
    }.getOrDefault(emptyList())

}

internal object SearchMeaning {
    val indexSources = setOf("notes", "email", "web", "sms", "files")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()
    private var model: Embedder? = null
    private var idle: Job? = null

    fun sources(kinds: Set<String>?) = if (kinds == null) indexSources else indexSources intersect kinds

    fun merge(lexical: List<SearchHit>, semantic: List<SearchHit>, allowed: Set<String>, limit: Int): List<SearchHit> {
        val relevant = semantic.filter { it.source in allowed && (it.semanticScore ?: 0f) >= .42f }
        return if (relevant.isEmpty()) lexical.take(limit) else HybridRanking.merge(lexical, relevant, limit = limit)
    }

    suspend fun encode(context: Context, query: String): FloatArray = lock.withLock {
        idle?.cancel()
        try { (model ?: OnDeviceEmbedder(context).also { model = it }).embed(query) }
        finally {
            idle = scope.launch {
                delay(60_000)
                lock.withLock { model?.close(); model = null }
            }
        }
    }
}

/** Shared local search entry point for agent tool registries. It never performs cloud egress. */
internal object SearchTool {
    const val NAME = "search"
    const val MAX_LIMIT = 20
    val KINDS: Set<String> = setOf("notes", "calendar", "contacts", "sms", "call_log", "app_session", "place", "files", "apps", "settings", "context", "web", "email")

    suspend fun search(context: Context, query: String, kinds: Set<String>? = null, limit: Int = 8, onlyIds: Set<String>? = null): List<SearchHit> = withContext(Dispatchers.IO) {
        val safeQuery = query.trim().take(180)
        if (safeQuery.isBlank()) return@withContext emptyList()
        val selectedKinds = kinds?.mapTo(LinkedHashSet<String>()) { it.trim().lowercase(Locale.ROOT) }
        if (selectedKinds != null && (selectedKinds.isEmpty() || selectedKinds.any { it !in KINDS })) return@withContext emptyList()
        val bound = limit.coerceIn(1, MAX_LIMIT)
        val lexical = SearchRepository.search(context, safeQuery, selectedKinds, bound, trackUserFeedback = false, onlyIds = onlyIds)
        val hits = SearchRepository.withMeaning(context, safeQuery, lexical, selectedKinds, bound, onlyIds)
        SearchFeedbackStore.recordUsedByAgent(context, hits)
        hits
    }


}
