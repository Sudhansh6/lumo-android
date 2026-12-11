package com.sudhansh6.lumo

import android.content.Context
import android.text.format.DateFormat
import android.util.AtomicFile
import android.webkit.WebView
import androidx.core.app.NotificationManagerCompat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.time.ZonedDateTime

/** Builds and retains complete GenUI pages. Disk, crypto, source reads and rendering run off main. */
internal object GenUiPage {
    private const val CACHE_REVISION = "home-freshness-v5-no-saved-live-messages"
    private const val BASE_URL = "https://lumo.local/"
    @Volatile private var template: String? = null
    @Volatile private var activeHome: HomePage? = null
    @Volatile var lastHome: HomePage? = null
        private set
    private val restored = CompletableDeferred<HomePage?>()
    private val commits = Channel<HomePage>(Channel.CONFLATED)

    @Serializable
    data class HomePage(val html: String, val next: Long?, val cues: Map<String, MomentAction.AppCue>,
                        val scope: String, @kotlinx.serialization.Transient val skills: List<SkillHit> = emptyList(),
                        @kotlinx.serialization.Transient val diskHtml: String? = null) {
        fun beforeBoundary(now: Long = System.currentTimeMillis()): HomePage? = takeIf { next == null || now < next }
        fun forScope(current: String): HomePage? = takeIf { scope == current }?.beforeBoundary()

        // A live message can be read or answered after this paint, including from a different app.
        // The disk frame cannot prove that such a row is still actionable on the next launch.
        fun diskFrame(): HomePage? = diskHtml?.let { staticHtml ->
            if (skills.any { hit -> hit.items.any { "home_message" in it.facts } }) null else copy(html = staticHtml)
        }
    }

    fun activate(page: HomePage) { HomeCueTokens.replace(page.cues); CardActions.activateSkills(page.skills); activeHome = page }
    suspend fun previous(): HomePage? = restored.await()?.beforeBoundary()

    // The display cache must not cross a build, grant, account selection, source removal or Notes deletion.
    private suspend fun scope(context: Context): String = WebHash.short(listOf(
        CACHE_REVISION, BuildConfig.VERSION_CODE, UiConfigStore.shared(context.filesDir).load().revision, TestData.shown(context),
        ActionPolicy.decide(ActionPolicy.READ_CONTEXT), ContextStore.canReadCalendar(context),
        CalendarSources.selected(context).sorted().joinToString(","),
        NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName),
        WebSources.all(context).map { it.id }.sorted().joinToString(","),
        File(context.filesDir, "pages").lastModified(), FocusRuntime.active.value,
    ).joinToString("|"))

    /** One process-lifetime IO consumer: restore once, then persist only pages the WebView actually committed. */
    suspend fun prepare(context: Context) {
        val file = AtomicFile(File(context.cacheDir, "home-frame.enc"))
        try {
            val currentScope = scope(context) // Load UI config before the first full build, even on a cache miss.
            if (file.baseFile.isFile) {
                val plain = SettingsStore.decryptContextRecord(file.readFully().decodeToString())
                lastHome = plain?.let { Json.decodeFromString(HomePage.serializer(), it) }?.forScope(currentScope)
                if (lastHome == null) file.delete()
            }
        } catch (failure: Exception) {
            file.delete()
            LumoLog.record(LogEvent.HOME_CACHE_FAILED, failure = failure)
        } finally { restored.complete(lastHome) }
        for (page in commits) {
            try {
                val bytes = SettingsStore.encryptContextRecord(Json.encodeToString(HomePage.serializer(), page)).encodeToByteArray()
                val stream = file.startWrite()
                try { stream.write(bytes); file.finishWrite(stream) }
                catch (failure: Exception) { file.failWrite(stream); throw failure }
            } catch (failure: Exception) { LumoLog.record(LogEvent.HOME_CACHE_FAILED, failure = failure) }
        }
    }

    fun committed(html: String) {
        val page = activeHome?.takeIf { it.html == html } ?: return
        if (lastHome === page) return
        lastHome = page
        page.diskFrame()?.let { commits.trySend(it) }
    }

    /** The local HomeFloor, in sections or in the declarative, locally rendered launcher feed. */
    suspend fun home(context: Context, onEvidence: ((List<CalendarContext>, List<LumoNotificationItem>) -> Unit)? = null,
                     cachedRides: Boolean = false): HomePage {
        val now = ZonedDateTime.now()
        val scope = scope(context)
        val config = UiConfigStore.shared(context.filesDir).load().config
        // A saved vertical feed no longer replaces Home. Home uses sections and local extras.
        // The one Focus entry point: Home scoped to the active Focus, or all of Home.
        val project = HomeFloor.snapshot(context, now, onEvidence, config.notificationRules, cachedRides)
        val local = project(FocusRuntime.active.value)
        val extras = homeExtras(context, config, now)
        val apps = AppCues.phone(context)
        val shortcuts = config.pinnedShortcuts.mapNotNull { pin ->
            val label = pin.actionId?.let(HomeLayout::label)
                ?: pin.packageName?.takeIf(apps::installed)?.let(apps::label)
                ?: pin.url?.let { runCatching { java.net.URI(it).host }.getOrNull() }
            label?.takeIf(String::isNotBlank)?.let { HomeShortcutLink(pin.id, pin.label ?: it, primary = pin.label != null) }
        }
        val at = now.toInstant().toEpochMilli()
        val readingItems = if (!TestData.shown(context) && config.homeSections.any { it.id == UiHomeSectionId.READING && it.visible }) {
            val sources = WebSources.all(context).filter { source ->
                !WebSites.forUrl(context, source.url).let { it.messages || it.quotes } && source.state == WebSourceState.SYNCED
            }.associateBy { it.id }
            sources.keys.asSequence().flatMap { ContextStore.webItems(context, it).asSequence() }
                .filter { item -> sources[item.source]?.let { WebUrls.sameSite(it.url, item.url) } == true }
                .filter { item -> config.homeSignalPolicy.readingCutoff(item)?.let { at < it } ?: true }
                .sortedByDescending { it.ts }.distinctBy { it.url }.take(3).toList()
        } else emptyList()
        val reading = readingItems.map { TimelineRow("", it.from.ifBlank { WebUrls.origin(it.url).orEmpty() }, uri = it.url) }
        var next = (readingItems.mapNotNull(config.homeSignalPolicy::readingCutoff) + listOfNotNull(local.nextRideChange)).minOrNull()
        val cues = HashMap<String, MomentAction.AppCue>()
        val sections = HomeRenderer.sections(now, local, config.homeSections, shortcuts, reading, cueRef = { cue ->
            val token = "c${cues.size}"
            cues[token] = cue
            CueRef(token, AppCues.iconDataUri(context, cue.packageName))
        }, extras = extras, appIcon = { AppCues.iconDataUri(context, it) })
        val html = HomeRenderer.assemble(sections)
        val tabs = (listOf(null) + FocusTabs.ordered(local.focuses, local.collectionId, FocusCard::id, FocusCard::pinned).map(FocusCard::id))
        val tab = tabs.indexOf(local.collectionId)
        val neighbors = buildString {
            for (index in listOf(tab - 1, tab + 1).filter { it in tabs.indices }) {
                val id = tabs[index]
                val near = project(id)
                next = (listOfNotNull(next, near.nextRideChange)).minOrNull()
                append(HomeRenderer.neighbor(id, HomeRenderer.sections(now, near, config.homeSections, shortcuts, reading,
                    extras = extras, cueRef = { CueRef("", AppCues.iconDataUri(context, it.packageName)) },
                    appIcon = { AppCues.iconDataUri(context, it) })))
            }
        }
        val disk = wrap(context, html)
        return HomePage(if (neighbors.isEmpty()) disk else wrap(context, html + neighbors), next, cues, scope, local.skills, disk)
    }

    fun card(context: Context, card: AskCard): String = wrap(context, HomeRenderer.card(card))

    /** Synthetic projection through production renderers; the caller supplies a no-bridge preview WebView. */
    fun previewLauncherHome(context: Context, config: UiConfig): String {
        val now = ZonedDateTime.now()
        val local = LocalHome(
            skills = listOf(SkillHit(Skill("preview", "[Test] Reply requested", listOf(SkillMatch(source = "notification")),
                SkillShow("needs", actions = listOf(SkillAction("open")))),
                listOf(Item("preview-message", "notification", title = "[Test] Can we move lunch?", at = now.toInstant().toEpochMilli())))),
            pages = listOf(PageChip("p-preview-weekend", null, "Weekend plans"), PageChip("p-preview-reading", null, "Reading list")),
        )
        val html = HomeRenderer.render(now, local, config.homeSections,
            extras = HomeExtras(routines = HomeRoutines.rows(config, now, DateFormat.is24HourFormat(context))))
        return wrap(context, html)
    }

    fun wrap(context: Context, trustedContent: String): String = template(context).replace("{{CONTENT}}", trustedContent)
    fun load(webView: WebView, page: String) = webView.loadDataWithBaseURL(BASE_URL, page, "text/html", "UTF-8", null)

    /** Extract only trusted content for an in-place update. */
    fun contentOf(context: Context, page: String): String? {
        val shell = template(context)
        val at = shell.indexOf("{{CONTENT}}").takeIf { it >= 0 } ?: return null
        val before = shell.substring(0, at)
        val after = shell.substring(at + "{{CONTENT}}".length)
        if (page.length < before.length + after.length || !page.startsWith(before) || !page.endsWith(after)) return null
        return page.substring(before.length, page.length - after.length)
    }

    private fun template(context: Context): String = template ?: run {
        fun asset(name: String) = context.assets.open("genui/$name").bufferedReader().use { it.readText() }
        asset("shell.html").replace("{{CSS}}", asset("components.css") + "\n" + asset("lumo-tokens.css") + "\n" + asset("glyphs.css") + "\n" + asset("lumo-glyphs.css") + "\n" + asset("openui.css"))
            .replace("{{OPENUI}}", asset("openui-host.js") + "\n" + asset("openui.js"))
    }.also { template = it }
}
