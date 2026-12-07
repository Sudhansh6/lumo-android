package com.sudhansh6.lumo

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.LocalDate

/** Read-only phone facts; no identifiers, no content. */
internal object PhoneStatus {
    fun summary(context: Context): String {
        val stat = android.os.StatFs(android.os.Environment.getDataDirectory().path)
        fun gb(bytes: Long) = String.format(java.util.Locale.ROOT, "%.1f GB", bytes / 1e9)
        val battery = context.getSystemService(android.os.BatteryManager::class.java)
        val level = battery?.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY)?.takeIf { it in 0..100 }
        val charging = battery?.isCharging == true
        val net = context.getSystemService(android.net.ConnectivityManager::class.java)
            ?.let { it.getNetworkCapabilities(it.activeNetwork) }
        val network = when {
            net == null -> "offline"
            net.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
            net.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR) -> "mobile data"
            else -> "online"
        }
        return buildString {
            append(gb(stat.availableBytes)).append(" free of ").append(gb(stat.totalBytes))
            level?.let { append(" · battery ").append(it).append('%').append(if (charging) ", charging" else "") }
            append(" · ").append(network)
        }
    }
}

/** Catalogue describes typed inputs only. Neither decide nor Query can authorize a mutation. */
data class Tool(val id: String, val description: String, val params: Map<String, EntityType>)

internal object Tools {
    /** The existing GenUI Query bridge. A non-string or unknown argument is never coerced into a value. */
    suspend fun run(context: Context, id: String, args: JsonObject): JsonObject {
        if (args.values.any { it !is JsonPrimitive || !it.isString }) return failure("Choose valid typed values.")
        return run(context, id, args.mapValues { (it.value as JsonPrimitive).content })
    }

    suspend fun run(context: Context, id: String, args: Map<String, String>): JsonObject = withContext(Dispatchers.IO) {
        val tool = catalogue.firstOrNull { it.id == id } ?: return@withContext failure("Unknown tool.")
        if (args.keys != tool.params.keys) return@withContext failure("Choose all the required values.")
        if (!FocusRuntime.unlocked(context) || TestData.shown(context)) return@withContext failure("Use this on your unlocked phone outside Test data mode.")
        when (id) {
            "flights" -> {
                val airports = PhoneEntities.airports(context).associateBy { it.code }
                val from = airports[args.getValue("from")]
                val to = airports[args.getValue("to")]
                val date = runCatching { LocalDate.parse(args.getValue("date")) }.getOrNull()
                if (from == null || to == null || from == to || date == null || date.isBefore(LocalDate.now())) failure("Choose two airports and a future date.")
                else Flights.read(context, from, to, date)
            }
            // These are preview data. Only existing native tap handlers can open or act.
            "open_app" -> {
                val pkg = args.getValue("app")
                if (context.packageManager.getLaunchIntentForPackage(pkg) == null) failure("That app is not installed.")
                else buildJsonObject { put("action", "app.open"); put("id", pkg); put("label", "Open app"); put("preview", true) }
            }
            "directions", "ride", "call", "brightness", "volume" -> buildJsonObject {
                put("preview", true); put("tool", id); put("args", JsonObject(args.mapValues { JsonPrimitive(it.value) }))
                put("message", "Review this action before continuing.")
            }
            "phone_status" -> buildJsonObject { put("text", PhoneStatus.summary(context)) }
            else -> failure("This needs the main conversation.")
        }
    }

    val catalogue = listOf(
        Tool("flights", "Read one-way flight prices from Google Flights for two airports and a departure date; never book.", linkedMapOf("from" to EntityType.AIRPORT, "to" to EntityType.AIRPORT, "date" to EntityType.DATE)),
        Tool("ride", "Preview driving directions and ride fares to a known place, starting at the recent phone location.", mapOf("to" to EntityType.PLACE)),
        Tool("directions", "Preview a Maps link to a known place. Do not start navigation.", mapOf("to" to EntityType.PLACE)),
        Tool("open_app", "Offer to open an installed app, only when opening that app is the whole request.", mapOf("app" to EntityType.APP)),
        Tool("call", "Prepare a native call preview for one saved contact; never place the call.", mapOf("person" to EntityType.PERSON)),
        Tool("brightness", "Preview setting screen brightness to an explicit absolute percentage (0–100), not a relative adjustment.", mapOf("percent" to EntityType.COUNT)),
        Tool("volume", "Preview setting media volume to an explicit absolute percentage (0–100), not a relative adjustment.", mapOf("percent" to EntityType.COUNT)),
        Tool("phone_status", "Read this phone's free storage, battery level and charging, and network type.", emptyMap())
    )
    fun failure(message: String) = buildJsonObject { put("error", message) }

}
