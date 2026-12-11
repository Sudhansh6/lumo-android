package com.sudhansh6.lumo

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.util.Base64
import java.io.ByteArrayOutputStream
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.ConcurrentHashMap

/**
 * The AppCue catalog: calendar and note apps use structured fields; a classified notification may open only
 * its original post. A cue is offered only when its app is installed and runs only on the user's tap
 * ([MomentActions.open]). No notification content supplies a cross-app destination.
 *
 * `deepLink` carries the target: an https link (opened in that package), a `geo:` query, or `notification:<key>`
 * for the notification's own contentIntent.
 */
object AppCues {
    const val MAPS = "com.google.android.apps.maps"
    const val NOTIFICATION = "notification:"
    internal const val JOIN_WINDOW_MS = 10 * 60_000L
    private const val MAX_PER_ROW = 2

    /** What the rules may ask about the phone; Android-backed in [phone], faked in tests. */
    interface Apps {
        fun installed(packageName: String): Boolean
        fun label(packageName: String): String?
        /** The installed package that opens [url] (a Meet app, else the browser), or null. */
        fun handler(url: String): String? = null
    }

    private val meetingLink = Regex("https://(?:meet\\.google\\.com/[a-z]{3,4}-[a-z]{4}-[a-z]{3,4}|[\\w.-]*zoom\\.us/(?:j|my|w)/[\\w?=&./-]+|teams\\.microsoft\\.com/l/meetup-join/[\\w%./?=&-]+|teams\\.live\\.com/meet/[\\w?=&./-]+)", RegexOption.IGNORE_CASE)
    private val meetingApps = mapOf("meet.google.com" to "com.google.android.apps.tachyon", "zoom.us" to "us.zoom.videomeetings", "teams." to "com.microsoft.teams")
    private val noteLinks = listOf(Regex("https://(?:www\\.)?notion\\.(?:so|site)/[\\w./?=&#%-]+", RegexOption.IGNORE_CASE) to ("notion.id" to "Notion"),
        Regex("https://(?:drive|docs)\\.google\\.com/[\\w./?=&#%-]+", RegexOption.IGNORE_CASE) to ("com.google.android.apps.docs" to "Drive"))

    fun isMeetingCue(cue: MomentAction.AppCue) = cue.deepLink?.let(meetingLink::matches) == true

    /** Cues for a calendar event: join its meeting link from T−10 min, else directions to its place (with leave-by). */
    fun forEvent(event: CalendarContext, now: Instant, zone: ZoneId, apps: Apps, time: DateTimeFormatter, leaveByMillis: Long? = null): List<MomentAction.AppCue> {
        val nowMs = now.toEpochMilli()
        val cues = mutableListOf<MomentAction.AppCue>()
        meetingLink.find("${event.location} ${event.description}")?.value?.let { link ->
            val inWindow = nowMs >= event.startMillis - JOIN_WINDOW_MS && nowMs < event.endMillis
            val pkg = meetingApps.entries.firstOrNull { link.contains(it.key, ignoreCase = true) }?.value?.takeIf(apps::installed) ?: apps.handler(link)
            if (inWindow && pkg != null) {
                val start = Instant.ofEpochMilli(event.startMillis).atZone(zone)
                val reason = if (event.startMillis > nowMs) "Starts at ${time.format(start)}" else "Started at ${time.format(start)}"
                cues += cue("Join in ${name(pkg, apps)}", pkg, link, reason)
            }
        }
        val place = event.location.takeUnless(meetingLink::containsMatchIn)?.let(MomentActions::normalizedDestination)
        val directions = place?.let(MomentActions::directionsUrl)
        val mapsHandler = directions?.let { if (apps.installed(MAPS)) MAPS else apps.handler(it) }
        if (place != null && directions != null && mapsHandler != null && event.endMillis > nowMs) {
            val reason = leaveByMillis?.takeIf { it > nowMs }?.let { "Leave by about ${time.format(Instant.ofEpochMilli(it).atZone(zone))}" } ?: "To ${place.take(40)}"
            cues += cue("Directions in Maps", mapsHandler, directions, reason, place)
        }
        return cues.take(MAX_PER_ROW)
    }

    /** The classifier can select only a tap into the original notification, not a different app or action. */
    internal fun forNotification(item: LumoNotificationItem, apps: Apps): MomentAction.AppCue? {
        if (!item.canOpen || item.businessKind == null || NotificationSignals.of(item) == NotificationSignal.SECURITY ||
            NotificationContent.isOtpOrSecurityCode(item.title, item.text) || !apps.installed(item.packageName)) return null
        val own = item.app.ifBlank { apps.label(item.packageName).orEmpty() }.ifBlank { "the app" }
        return cue("Open in $own", item.packageName, NOTIFICATION + NotificationTap.cardId(item.key, NotificationTap.revision(item)), "Original notification")
    }

    /** Cues for a note: its Notion or Drive links. */
    fun forNote(text: String, apps: Apps): List<MomentAction.AppCue> = noteLinks.mapNotNull { (pattern, app) ->
        val link = pattern.find(text)?.value ?: return@mapNotNull null
        if (!apps.installed(app.first)) null else cue("Open in ${app.second}", app.first, link, "Linked in this note")
    }.take(MAX_PER_ROW)

    private fun cue(label: String, pkg: String, link: String?, reason: String, destination: String = "") =
        MomentAction.AppCue(label, pkg, link, MomentPrefill(destination), reason)

    private fun name(pkg: String, apps: Apps): String = when (pkg) {
        "com.google.android.apps.tachyon" -> "Meet"
        "us.zoom.videomeetings" -> "Zoom"
        "com.microsoft.teams" -> "Teams"
        else -> apps.label(pkg) ?: "the app"
    }


    /** PackageManager-backed [Apps]; labels and link handlers are cached per process. */
    fun phone(context: Context): Apps = object : Apps {
        private val pm = context.packageManager
        override fun installed(packageName: String) = runCatching { pm.getLaunchIntentForPackage(packageName) != null }.getOrDefault(false)
        override fun label(packageName: String) = labels.getOrPut(packageName) {
            runCatching { pm.getApplicationLabel(pm.getApplicationInfo(packageName, 0)).toString() }.getOrDefault("")
        }.ifEmpty { null }
        override fun handler(url: String): String? = runCatching {
            pm.resolveActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)), PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
                ?.takeUnless { it == "android" || it.isBlank() }
        }.getOrNull()
    }

    private val labels = ConcurrentHashMap<String, String>()
    private val icons = ConcurrentHashMap<String, String>()

    /** The app's real launcher icon as a small PNG data URI for the Home WebView ("" when unavailable). */
    fun iconDataUri(context: Context, packageName: String): String = icons.getOrPut(packageName) {
        runCatching {
            val drawable = context.packageManager.getApplicationIcon(packageName)
            val size = 48
            val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            drawable.setBounds(0, 0, size, size)
            drawable.draw(Canvas(bitmap))
            val out = ByteArrayOutputStream()
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            "data:image/png;base64," + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
        }.getOrDefault("")
    }
}
