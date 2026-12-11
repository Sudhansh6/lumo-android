package com.sudhansh6.lumo

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import java.net.URLEncoder

/**
 * The one resolver for a Moment's suggested actions (INTERFACE.md "Moments and AppCue v1"), shared by Home and Ask.
 * Runs only after the user taps; never launches anything by itself. A ride cue opens the app with the destination
 * prefilled and never orders a ride. Directions always works, through Maps or the browser.
 */
object MomentActions {
    /** Whether an AppCue can be shown: its app is installed and launchable (visible through the manifest's launcher query). */
    fun available(context: Context, cue: MomentAction.AppCue): Boolean =
        runCatching { context.packageManager.getLaunchIntentForPackage(cue.packageName) != null }.getOrDefault(false)

    /** [id] is "<momentId>#<actionIndex>", resolved against the stored moments, never against page content. */
    fun perform(context: Context, id: String): Boolean {
        val momentId = id.substringBeforeLast('#')
        val index = id.substringAfterLast('#').toIntOrNull() ?: return false
        val action = MomentStore.active(context).firstOrNull { it.id == momentId }?.suggestedActions?.getOrNull(index) ?: return false
        if (context.phoneLocked()) return false
        if (action is MomentAction.Intent && action.kind == MomentIntentKind.DIRECTIONS) return openDirections(context, action.prefill.destination)
        if (action is MomentAction.AppCue) return open(context, action)
        val intent = intentFor(context, action) ?: return false
        return runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            .onFailure { LumoLog.record(LogEvent.APP_LAUNCH_FAILED, failure = it) }.isSuccess
    }

    /** Opens one catalog cue (AppCues) on the user's tap: its notification, its link or geo query in that app, else the app. */
    fun open(context: Context, cue: MomentAction.AppCue): Boolean {
        val link = cue.deepLink.orEmpty()
        if (context.phoneLocked()) return false
        if (link.startsWith(AppCues.NOTIFICATION)) {
            val (key, revision) = NotificationTap.cardTarget(link.removePrefix(AppCues.NOTIFICATION)) ?: return false
            if (revision == null) return false // A cached cue without a revision cannot identify what was tapped.
            return NotificationTap.open(context, key, revision)
        }
        if (link == directionsUrl(cue.prefill.destination)) return openDirections(context, cue.prefill.destination)
        val intent = cueIntent(context, cue) ?: return false
        fun launch(target: Intent): Boolean = !context.phoneLocked() && runCatching {
            context.startActivity(target.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure { LumoLog.record(LogEvent.APP_LAUNCH_FAILED, failure = it) }.isSuccess
        val destination = cue.prefill.destination
        val fallback = destination.isNotBlank() && Rides.forPackage(cue.packageName) != null
        fun copyDestination() {
            Handler(Looper.getMainLooper()).post {
                if (!context.phoneLocked()) runCatching {
                    (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(
                        ClipData.newPlainText("Destination", destination).apply {
                            description.extras = android.os.PersistableBundle().apply {
                                putBoolean("android.content.extra.IS_SENSITIVE", true)
                            }
                        }
                    )
                    Toast.makeText(context, "Couldn’t prefill. Destination copied.", Toast.LENGTH_SHORT).show()
                }
            }
        }
        if (launch(intent)) {
            if (fallback && intent.action != Intent.ACTION_VIEW) copyDestination()
            return true
        }
        if (!fallback || intent.action != Intent.ACTION_VIEW) return false
        val app = context.packageManager.getLaunchIntentForPackage(cue.packageName) ?: return false
        return launch(app).also { if (it) copyDestination() }
    }

    fun intentFor(context: Context, action: MomentAction): Intent? = when (action) {
        is MomentAction.Intent -> when (action.kind) {
            MomentIntentKind.DIRECTIONS -> normalizedDestination(action.prefill.destination)?.let {
                Intent(Intent.ACTION_VIEW, Uri.parse(directionsUrl(it)))
            }
        }
        is MomentAction.AppCue -> cueIntent(context, action)
        is MomentAction.Inline -> null
    }

    private val locationUrl = Regex("^[A-Za-z][A-Za-z0-9+.-]*://.*")
    internal fun normalizedDestination(destination: String): String? = destination.trim().takeIf { place ->
        place.isNotEmpty() && place.length <= 200 && !locationUrl.matches(place) &&
            place.none { it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt() }
    }

    internal fun directionsUrl(destination: String) = "https://www.google.com/maps/dir/?api=1&destination=" + encode(destination)

    /** Prefer Maps when installed, then its documented web route with the same destination. */
    internal fun openDirections(context: Context, destination: String): Boolean {
        if (context.phoneLocked()) return false
        val place = normalizedDestination(destination) ?: return false
        val link = Uri.parse(directionsUrl(place))
        fun attempt(target: String?): Boolean = !context.phoneLocked() && runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, link).setPackage(target).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.isSuccess
        return attempt(AppCues.MAPS) || attempt(null)
    }

    /** A ride app's own link with the drop-off words filled in (rides.json); the user still confirms there. */
    private fun addressLink(cue: MomentAction.AppCue) =
        Rides.forPackage(cue.packageName)?.let { Rides.addressLink(it, cue.prefill.destination) }

    private fun cueIntent(context: Context, cue: MomentAction.AppCue): Intent? {
        val packages = context.packageManager
        val launch = packages.getLaunchIntentForPackage(cue.packageName) ?: return null
        // A caller's link (e.g. Ride compare's, with coordinates) wins over the address-only one. Only https, geo, or the
        // ride service's own documented app link, and only into the cue's package.
        val prefix = Rides.forPackage(cue.packageName)?.linkPrefix
        val link = cue.deepLink?.takeIf { it.startsWith("https://") || it.startsWith("geo:") || prefix != null && it.startsWith(prefix) }
            ?: addressLink(cue)
        val view = link?.let { Intent(Intent.ACTION_VIEW, Uri.parse(it)).setPackage(cue.packageName) }
        return view?.takeIf { it.resolveActivity(packages) != null } ?: launch
    }

    private fun encode(value: String) = URLEncoder.encode(value.take(200), "UTF-8").replace("+", "%20")
}
