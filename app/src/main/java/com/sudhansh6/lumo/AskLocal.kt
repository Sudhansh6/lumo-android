package com.sudhansh6.lumo

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.net.Uri
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.Locale

/**
 * Ask without cloud AI (v1). Keyword rules pick an AppCue or a simple interface edit, and anything else
 * is answered from on-phone search. Nothing here sends data off the phone or opens an app by itself:
 * a cue is resolved to an intent here, and it is started only when the user taps it (U21).
 */
internal object AskLocal {
    private const val MAX_PLACE = 120

    /** Plain text only: no control characters or links, at most 120 characters, never blank. */
    fun cleanPlace(raw: String): String? = raw.replace(Regex("""[\p{Cntrl}]"""), " ")
        .replace(Regex("""\s+"""), " ").trim().trimEnd('.', '?', '!')
        .takeIf { it.isNotBlank() && !it.contains("://") }?.take(MAX_PLACE)

    data class ResolvedCue(val intent: Intent, val label: String, val icon: Drawable?)

    /** Ride apps (rides.json) and Directions; an installed app opens its link, otherwise an https link opens on the web. */
    fun resolve(context: Context, action: MomentAction): ResolvedCue? {
        val pm = context.packageManager
        return when (action) {
            is MomentAction.AppCue -> {
                val place = cleanPlace(action.prefill.destination)
                val service = Rides.forPackage(action.packageName)
                val link = if (service != null && place != null) Rides.addressLink(service, place) else null
                if (service == null || link == null) {
                    val intent = pm.getLaunchIntentForPackage(action.packageName) ?: return null
                    val info = pm.getApplicationInfo(action.packageName, 0)
                    return ResolvedCue(intent, "Open ${pm.getApplicationLabel(info)}", pm.getApplicationIcon(info))
                }
                val installed = runCatching { pm.getApplicationInfo(service.pkg, 0) }.getOrNull()
                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(link))
                if (installed != null) ResolvedCue(intent.setPackage(service.pkg), "Open in ${service.name}", runCatching { pm.getApplicationIcon(installed) }.getOrNull())
                else if (link.startsWith("https://")) ResolvedCue(intent, "Open ${service.name} on the web", null)
                else null
            }
            is MomentAction.Intent -> {
                val place = cleanPlace(action.prefill.destination) ?: return null
                val destination = MomentActions.normalizedDestination(place) ?: return null
                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(MomentActions.directionsUrl(destination)))
                val maps = Intent(intent).setPackage(AppCues.MAPS)
                val handler = pm.resolveActivity(maps, PackageManager.MATCH_DEFAULT_ONLY)
                if (handler != null) ResolvedCue(maps, "Directions in Maps", runCatching { handler.loadIcon(pm) }.getOrNull())
                else ResolvedCue(intent, "Directions on the web", null)
            }
            is MomentAction.Inline -> null
        }
    }

    /** Called only from the user's tap on the cue. */
    fun open(context: Context, cue: ResolvedCue): Boolean {
        if (context.phoneLocked()) return false
        return runCatching {
            context.startActivity(Intent(cue.intent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.recoverCatching {
            check(!context.phoneLocked() && cue.intent.data?.scheme == "https")
            context.startActivity(Intent(cue.intent).setPackage(null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.isSuccess
    }

    // Match whole requests: a question, a condition or a sender-specific request is not a global setting.
    private val stopWords = setOf(
        "what", "whats", "what's", "when", "where", "who", "how", "is", "are", "was", "the", "a", "an", "my", "me", "do", "does",
        "did", "i", "on", "in", "of", "for", "to", "about", "show", "find", "search", "tell", "any", "have", "has", "there",
        "can", "you", "please", "it", "that", "this", "with", "and", "or", "at", "from", "left", "anything", "something"
    )

    fun keywords(text: String): String = text.lowercase(Locale.ROOT)
        .split(Regex("""[^\p{L}\p{N}'-]+""")).filter { it.length > 1 && it !in stopWords }.take(4).joinToString(" ")

    /** On-phone search (notes, calendar, apps, contacts, messages) as a typed card; null when nothing matches. */
    suspend fun search(context: Context, text: String): AskCard? {
        val query = keywords(text).ifBlank { return null }
        val hits = runCatching { SearchTool.search(context, query) }.getOrDefault(emptyList()).take(4)
        if (hits.isEmpty()) return null
        return AskCard("On this phone", hits.map { hit ->
            val source = sourceLabel(hit.source)
            ReadingItem(hit.title.take(80), source)
        })
    }

    private fun sourceLabel(source: String) = when (source) {
        "apps" -> "App"
        "calendar" -> "Calendar"
        "contacts" -> "Contact"
        "sms" -> "Text message"
        "call_log" -> "Call history"
        "app_session" -> "App session"
        "place" -> "Approximate place"
        "notification" -> "Notification"
        "settings" -> "Setting"
        "files" -> "File"
        "web" -> "Website"
        "email" -> "Email"
        "messages", "notifications" -> "Message"
        "notes" -> "Note"
        else -> "Note"
    }
}
