package com.sudhansh6.lumo

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.net.URI

/** Lumo-owned presentation and routing preferences. Applying these never invokes a tile action. */
@Serializable
data class UiConfig(
    val controlCenter: List<UiTile> = defaultTiles,
    val homeSections: List<UiHomeSection> = HomeLayout.defaults,
    val notificationRules: Map<String, UiNotificationMode> = emptyMap(),
    val gestures: UiGestures = UiGestures(),
    val accent: UiAccent = UiAccent.JADE,
    val statusRow: List<UiStatusItem> = UiStatusItem.entries,
    val pinnedShortcuts: List<UiPinnedShortcut> = emptyList(),
    val skills: List<Skill> = emptyList(),
    val homePlace: String = "",
    val focusAutoCollect: Boolean = true,
    val notificationDetailMode: NotificationDetailMode = NotificationDetailMode.FOCUSED,
    val homePage: LauncherHomePage = LauncherHomePage(),
    val launcherQueries: Map<String, LauncherFeedQuery> = LauncherProject.defaults,
    val searchRanking: UiSearchRanking = UiSearchRanking(),
    val homeSignalPolicy: HomeSignalPolicy = HomeSignalPolicy(),
    val authoredConnectors: Map<String, AuthoredConnector> = emptyMap(),
    val sourcePresentation: Map<String, SourcePresentation> = emptyMap(),
    val messageReaders: Map<String, MessageReader> = emptyMap(),
    val nativeNoticeWorkflows: Map<String, NativeNoticeWorkflow> = emptyMap()
)

/** R13: Search's ranking weights, Lumo-editable through change_interface. Defaults are the tuned values. */
@Serializable
data class UiSearchRanking(
    /** Added to a result the user opened before, fading over three weeks. */
    val openBoost: Double = 0.22,
    /** Added to a result Ask used as evidence. */
    val agentBoost: Double = 0.10,
    /** Taken from a result shown and passed over. */
    val ignorePenalty: Double = 0.14,
    /** How much meaning counts against matching words, 0–1. */
    val meaningShare: Double = 0.35,
    /** Days for a source's results to halve in weight; sources not listed never fade. */
    val halfLifeDays: Map<String, Double> = mapOf("sms" to 3.0, "call_log" to 3.0, "web" to 3.0, "email" to 10.0, "notes" to 45.0),
)

private val defaultTiles = listOf(
    UiTile("connectivity", UiTileKind.CONNECTIVITY, UiTileSize.LARGE),
    UiTile("brightness", UiTileKind.BRIGHTNESS, UiTileSize.TALL),
    UiTile("volume", UiTileKind.VOLUME, UiTileSize.TALL),
    UiTile("flashlight", UiTileKind.FLASHLIGHT),
    UiTile("silent", UiTileKind.SILENT),
    UiTile("dnd", UiTileKind.DND),
    UiTile("rotation", UiTileKind.ROTATION_LOCK),
    UiTile("battery", UiTileKind.BATTERY)
)

@Serializable
data class UiTile(
    val id: String,
    val kind: UiTileKind,
    val size: UiTileSize = UiTileSize.SMALL,
    @SerialName("package") val packageName: String? = null,
    val url: String? = null,
    val actionId: UiDestination? = null,
    val seconds: Int? = null
)

@Serializable
enum class UiTileSize(val columns: Int, val rows: Int) {
    @SerialName("1x1") SMALL(1, 1),
    @SerialName("2x1") WIDE(2, 1),
    @SerialName("2x2") LARGE(2, 2),
    @SerialName("1x2") TALL(1, 2)
}

enum class UiTileParameter(val key: String) {
    PACKAGE("package"), URL("url"), ACTION_ID("actionId"), SECONDS("seconds")
}

@Serializable
enum class UiTileKind(val parameter: UiTileParameter? = null) {
    @SerialName("connectivity") CONNECTIVITY,
    @SerialName("wifi") WIFI,
    @SerialName("hotspot") HOTSPOT,
    @SerialName("mobile_data") MOBILE_DATA,
    @SerialName("airplane") AIRPLANE,
    @SerialName("bluetooth") BLUETOOTH,
    @SerialName("flashlight") FLASHLIGHT,
    @SerialName("silent") SILENT,
    @SerialName("dnd") DND,
    @SerialName("rotation_lock") ROTATION_LOCK,
    @SerialName("battery") BATTERY,
    @SerialName("brightness") BRIGHTNESS,
    @SerialName("volume") VOLUME,
    @SerialName("timer") TIMER(UiTileParameter.SECONDS),
    @SerialName("camera") CAMERA,
    @SerialName("voice_note") VOICE_NOTE,
    @SerialName("video_note") VIDEO_NOTE,
    @SerialName("app_shortcut") APP_SHORTCUT(UiTileParameter.PACKAGE),
    @SerialName("web_shortcut") WEB_SHORTCUT(UiTileParameter.URL),
    @SerialName("lumo_action") LUMO_ACTION(UiTileParameter.ACTION_ID);

    val isSlider: Boolean get() = this == BRIGHTNESS || this == VOLUME
}

@Serializable
data class UiHomeSection(val id: UiHomeSectionId, val visible: Boolean = true)

@Serializable
enum class UiHomeSectionId {
    @SerialName("generated") GENERATED,
    @SerialName("needs_you") NEEDS_YOU,
    @SerialName("recent_updates") RECENT_UPDATES,
    @SerialName("coming_up") COMING_UP,
    @SerialName("focus") FOCUS,
    @SerialName("recent_notes") RECENT_NOTES,
    @SerialName("pinned_shortcuts") PINNED_SHORTCUTS,
    @SerialName("quick_capture") QUICK_CAPTURE,
    @SerialName("reading") READING
}

/** Where a tap on a supported WhatsApp Web preview opens. Not a system notification setting. */
@Serializable
enum class NotificationDetailMode(val destinationLabel: String) {
    @SerialName("focused") FOCUSED("Lumo"),
    @SerialName("source") SOURCE("WhatsApp Web")
}

@Serializable
enum class UiNotificationMode {
    @SerialName("normal") NORMAL,
    @SerialName("quiet") QUIET,
    @SerialName("digest") DIGEST,
    @SerialName("mute") MUTE
}

@Serializable
data class UiGestures(
    val swipeLeft: UiDestination = UiDestination.SEARCH,
    val swipeRight: UiDestination = UiDestination.ASK,
    val swipeUp: UiDestination = UiDestination.NOTES,
    val sideKeySingle: UiDestination = UiDestination.NONE,
    val sideKeyDouble: UiDestination = UiDestination.VOICE_NOTE
)

@Serializable
enum class UiDestination {
    @SerialName("none") NONE,
    @SerialName("home") HOME,
    @SerialName("search") SEARCH,
    @SerialName("notes") NOTES,
    @SerialName("ask") ASK,
    @SerialName("activity") ACTIVITY,
    @SerialName("apps") APPS,
    @SerialName("settings") SETTINGS,
    @SerialName("controls") CONTROLS,
    @SerialName("notifications") NOTIFICATIONS,
    @SerialName("camera") CAMERA,
    @SerialName("voice_note") VOICE_NOTE,
    @SerialName("video_note") VIDEO_NOTE,
    @SerialName("live") LIVE
}

/** v2 has one interactive tint. Its semantic colors are not alternative accents. */
@Serializable
enum class UiAccent { @SerialName("jade") JADE }

@Serializable
enum class UiStatusItem {
    @SerialName("time") TIME,
    @SerialName("signal") SIGNAL,
    @SerialName("wifi") WIFI,
    @SerialName("battery") BATTERY,
    @SerialName("battery_percent") BATTERY_PERCENT
}

@Serializable
data class UiPinnedShortcut(
    val id: String,
    @SerialName("package") val packageName: String? = null,
    val url: String? = null,
    val actionId: UiDestination? = null,
    val label: String? = null
)

internal object UiConfigValidator {
    const val MAX_TILES = 24
    const val MAX_RULES = 100
    const val MAX_SHORTCUTS = 12
    private val itemId = Regex("[a-z][a-z0-9_-]{0,47}")
    private val appId = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)*")

    fun normalize(config: UiConfig): UiConfig {
        val tiles = config.controlCenter.take(MAX_TILES).mapIndexed { index, item ->
            normalizeTile(item, "/controlCenter/$index")
        }
        checkUnique(tiles.map { it.id }, "/controlCenter")
        checkUnique(config.homeSections.map { it.id }, "/homeSections")
        val rules = config.notificationRules.entries.take(MAX_RULES).associate { (app, mode) ->
            validatePackage(app, "/notificationRules (key)")
            app to mode
        }
        val shortcuts = config.pinnedShortcuts.take(MAX_SHORTCUTS).mapIndexed { index, shortcut ->
            val path = "/pinnedShortcuts/$index"
            validateId(shortcut.id, "$path/id")
            require(listOf(shortcut.packageName, shortcut.url, shortcut.actionId).count { it != null } == 1) {
                "$path requires exactly one of package, url, actionId."
            }
            shortcut.packageName?.let { validatePackage(it, "$path/package") }
            shortcut.url?.let { validateUrl(it, "$path/url") }
            shortcut.actionId?.let { validateAction(it, "$path/actionId") }
            require(shortcut.label == null || shortcut.label.trim().length in 1..48) { "$path/label must be 1–48 characters." }
            shortcut.copy(label = shortcut.label?.trim())
        }
        checkUnique(shortcuts.map { it.id }, "/pinnedShortcuts")
        require(config.skills.size <= 100) { "At most 100 saved skills." }
        checkUnique(config.skills.map { it.id }, "/skills")
        config.skills.forEach(SkillEngine::validate)
        require(config.homePlace.length <= 240)
        require(config.authoredConnectors.size <= 16 && config.authoredConnectors.keys.all(WebSourceIds::isSafe))
        config.authoredConnectors.values.forEach(AuthoredConnector::validated)
        require(config.messageReaders.size <= 16 && config.messageReaders.keys.all(WebSourceIds::isSafe))
        config.messageReaders.values.forEach(MessageReader::validated)
        require(config.sourcePresentation.size <= SourcePresentation.LIMIT && config.sourcePresentation.keys.all { SourcePresentation.validKey(it) })
        config.sourcePresentation.values.forEach(SourcePresentation::validated)
        require(config.nativeNoticeWorkflows.size <= 16 && config.nativeNoticeWorkflows.keys.all(NativeNoticeWorkflow::validPackage))
        config.nativeNoticeWorkflows.values.forEach(NativeNoticeWorkflow::validated)
        return LauncherProject.validate(config.copy(
            controlCenter = tiles,
            homeSections = config.homeSections.toList(),
            notificationRules = rules,
            statusRow = listOf(UiStatusItem.TIME) + config.statusRow.filter { it != UiStatusItem.TIME }.distinct(),
            pinnedShortcuts = shortcuts,
            skills = config.skills.toList(),
            homeSignalPolicy = config.homeSignalPolicy.validated(),
            searchRanking = config.searchRanking.let { r ->
                require(r.halfLifeDays.size <= 24 && r.halfLifeDays.keys.all { Regex("[a-z_]{1,24}").matches(it) }) { "/searchRanking/halfLifeDays: up to 24 lower-case source ids." }
                r.copy(openBoost = r.openBoost.coerceIn(0.0, 1.0), agentBoost = r.agentBoost.coerceIn(0.0, 1.0),
                    ignorePenalty = r.ignorePenalty.coerceIn(0.0, 1.0), meaningShare = r.meaningShare.coerceIn(0.0, 1.0),
                    halfLifeDays = r.halfLifeDays.mapValues { it.value.coerceIn(0.5, 365.0) })
            }
        ))
    }

    fun normalizeTile(tile: UiTile, path: String = "/controlCenter"): UiTile {
        validateId(tile.id, "$path/id")
        val params = listOfNotNull(
            tile.packageName?.let { UiTileParameter.PACKAGE }, tile.url?.let { UiTileParameter.URL },
            tile.actionId?.let { UiTileParameter.ACTION_ID }, tile.seconds?.let { UiTileParameter.SECONDS }
        )
        val parameter = tile.kind.parameter
        require(params.all { it == parameter }) { "$path accepts only ${parameter?.key ?: "no parameters"}." }
        when (parameter) {
            UiTileParameter.PACKAGE -> validatePackage(requireNotNull(tile.packageName) { "$path/package is required." }, "$path/package")
            UiTileParameter.URL -> validateUrl(requireNotNull(tile.url) { "$path/url is required." }, "$path/url")
            UiTileParameter.ACTION_ID -> validateAction(requireNotNull(tile.actionId) { "$path/actionId is required." }, "$path/actionId")
            UiTileParameter.SECONDS, null -> Unit
        }
        val size = when {
            tile.kind == UiTileKind.CONNECTIVITY -> UiTileSize.LARGE
            tile.size == UiTileSize.TALL && !tile.kind.isSlider -> UiTileSize.WIDE
            else -> tile.size
        }
        val seconds = if (parameter == UiTileParameter.SECONDS) (tile.seconds ?: 300).coerceIn(1, 86_400) else null
        return tile.copy(size = size, seconds = seconds)
    }

    private fun checkUnique(ids: List<Any>, path: String) {
        require(ids.size == ids.toSet().size) { "$path requires unique ids." }
    }

    private fun validateId(id: String, path: String) {
        require(itemId.matches(id)) { "$path must start with a lowercase letter and use 1–48 lowercase letters, digits, _ or -." }
    }

    private fun validatePackage(name: String, path: String) {
        require(name.length <= 128 && appId.matches(name)) { "$path must be an Android package name." }
    }

    private fun validateUrl(url: String, path: String) {
        val uri = if (url.length <= 512) runCatching { URI(url) }.getOrNull() else null
        require(uri != null && uri.scheme.equals("https", ignoreCase = true) && uri.host != null &&
            (uri.port == -1 || uri.port in 1..65_535) && uri.rawUserInfo == null &&
            uri.rawQuery == null && uri.rawFragment == null
        ) { "$path must be an HTTPS bookmark (up to 512 characters, with no credentials, query or fragment)." }
    }

    private fun validateAction(action: UiDestination, path: String) {
        require(action != UiDestination.NONE) { "$path must be a Lumo destination, not none." }
    }
}
