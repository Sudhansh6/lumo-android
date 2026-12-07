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
        val intent = intentFor(context, action) ?: return false
        return runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            .onFailure { LumoLog.record(LogEvent.APP_LAUNCH_FAILED, failure = it) }.isSuccess
    }

    /** Opens one catalog cue (AppCues) on the user's tap: its notification, its link or geo query in that app, else the app. */
    fun open(context: Context, cue: MomentAction.AppCue): Boolean {
        val link = cue.deepLink.orEmpty()
        if (link.startsWith(AppCues.NOTIFICATION)) return NotificationTap.open(context, link.removePrefix(AppCues.NOTIFICATION))
        val intent = cueIntent(context, cue) ?: return false
        // FLOWS.md: an app without a documented prefill opens with the destination on the clipboard.
        val destination = cue.prefill.destination
        if (cue.deepLink == null && addressLink(cue) == null && destination.isNotBlank()) {
            Handler(Looper.getMainLooper()).post {
                runCatching {
                    (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Destination", destination))
                    Toast.makeText(context, "Destination copied", Toast.LENGTH_SHORT).show()
                }
            }
        }
        return runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            .onFailure { LumoLog.record(LogEvent.APP_LAUNCH_FAILED, failure = it) }.isSuccess
    }

    fun intentFor(context: Context, action: MomentAction): Intent? = when (action) {
        is MomentAction.Intent -> when (action.kind) {
            MomentIntentKind.DIRECTIONS -> Intent(Intent.ACTION_VIEW, Uri.parse(directionsUrl(action.prefill.destination)))
        }
        is MomentAction.AppCue -> cueIntent(context, action)
        is MomentAction.Inline -> null
    }

    internal fun directionsUrl(destination: String) = "https://www.google.com/maps/dir/?api=1&destination=" + encode(destination)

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
