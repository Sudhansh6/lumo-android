package com.sudhansh6.lumo

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.ContactsContract
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/**
 * Native side of an OpenUI card. The program runs in the WebView on the official @openuidev/lang-core
 * (assets/genui/vendor, unmodified) with Lumo's component library (openui-host.js). Native owns only what the page
 * may not do itself: `ui.query` runs a tool (Tools.run) and answers through `LumoOpenUI.answer`, `ui.open` opens a
 * safe link, `ui.ask` fills Ask, `ui.height` sizes the card. Main thread only; GenUiBridge posts here.
 */
internal class OpenUiBridge(
    private val scope: CoroutineScope,
    private val tool: suspend (String, JsonObject) -> JsonElement?,
    private val open: (String) -> Unit,
    private val ask: (String) -> Unit,
    private val readOnly: Boolean = false,
) {
    /** Runs a script in the card's page; set once the WebView exists. */
    var script: (String) -> Unit = {}
    var height by mutableIntStateOf(0)
        private set

    fun handle(id: String, payload: String) {
        if (readOnly && id != "ui.height") return
        val p = runCatching { Json.parseToJsonElement(payload).jsonObject }.getOrNull() ?: return
        fun str(key: String) = (p[key] as? JsonPrimitive)?.contentOrNull.orEmpty()
        fun int(key: String) = (p[key] as? JsonPrimitive)?.intOrNull
        when (id) {
            "ui.query" -> {
                val call = int("id") ?: return
                val args = p["args"] as? JsonObject ?: JsonObject(emptyMap())
                scope.launch { script(answer(call, tool(str("tool"), args))) }
            }
            "ui.open" -> open(str("url"))
            "ui.ask" -> ask(str("text").take(300))
            "ui.height" -> height = (int("h") ?: 0).coerceIn(0, 4_000)
        }
    }

    companion object {
        /** The card's markup: the program and any initial `$values`, as escaped attributes the host reads. */
        fun content(source: String, state: Map<String, String>): String =
            "<div class=\"ou-mount\" data-program=\"${esc(source)}\" data-state=\"${esc(JsonObject(state.mapValues { JsonPrimitive(it.value) }).toString())}\"></div>"

        /** A tool result for call [id]; JSON is a JS literal, and a failed call answers null (the query keeps its defaults). */
        fun answer(id: Int, result: JsonElement?): String = "LumoOpenUI.answer($id, ${result ?: JsonNull})"

        private fun esc(s: String) = buildString(s.length) {
            for (c in s) when (c) { '&' -> append("&amp;"); '<' -> append("&lt;"); '>' -> append("&gt;"); '"' -> append("&quot;"); '\'' -> append("&#39;"); else -> append(c) }
        }
    }
}

/**
 * An OpenUI program in the one GenUI renderer (GenerativeSurface's locked WebView and shell), sized to its content.
 * [state] fills `$variables` over the program's defaults, e.g. a saved template filled from typed entities.
 */
@Composable
internal fun OpenUiSurface(source: String, modifier: Modifier = Modifier, state: Map<String, String> = emptyMap(),
                           readOnly: Boolean = false) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val bridge = remember(source, state, readOnly) {
        OpenUiBridge(scope,
            tool = { id, args ->
                try { withContext(Dispatchers.IO) { Tools.run(context.applicationContext, id, args) } }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (failure: Exception) { LumoLog.record(LogEvent.GENUI_OPEN_FAILED, failure = failure); null }
            },
            open = { CardActions.open(context, it) },
            ask = { LumoBus.publish("ask", "text" to it) }, readOnly = readOnly)
    }
    var page by remember(bridge) { mutableStateOf<String?>(null) }
    var gone by remember(bridge) { mutableStateOf(false) }
    LaunchedEffect(bridge) { page = withContext(Dispatchers.IO) { GenUiPage.wrap(context, OpenUiBridge.content(source, state)) } }
    val current = page ?: return
    if (gone) return
    AndroidView(
        modifier = modifier.fillMaxWidth().height(maxOf(bridge.height, 1).dp),
        factory = { createLockedWebView(it, ui = bridge, onGone = { gone = true }).also { view -> bridge.script = { js -> view.evaluateJavascript(js, null) } } },
        update = { view -> if (view.shown != current) view.show(current) },
        onRelease = { it.destroy() })
}

internal fun openUiOptions(context: Context, type: String, query: String, near: String): String = buildJsonArray {
    fun option(value: String, title: String, detail: String) = add(buildJsonObject { put("value", value); put("title", title); put("detail", detail) })
    when (type) {
        "airport" -> {
            val all = Airports.all(context)
            if (query.isBlank()) Airports.near(all, near).forEach { (a, km) -> option(a.code, "${a.code} · ${a.city}", "${a.name} · $km km") }
            else Airports.search(all, query).forEach { a -> option(a.code, "${a.code} · ${a.city}", "${a.name} · ${a.country}") }
        }
        // The same gate as every on-phone context read: unlocked, outside Test data, policy AUTO, permission granted.
        "person" -> if (query.isNotBlank() && !context.phoneLocked() && !TestData.shown(context) &&
            ActionPolicy.decide(ActionPolicy.READ_CONTEXT) == ActionDisposition.AUTO &&
            context.checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED) {
            runCatching {
                context.contentResolver.query(ContactsContract.Contacts.CONTENT_URI, arrayOf(ContactsContract.Contacts.DISPLAY_NAME),
                    "${ContactsContract.Contacts.DISPLAY_NAME} LIKE ?", arrayOf("%${query.trim()}%"), "${ContactsContract.Contacts.DISPLAY_NAME} COLLATE NOCASE ASC")
                    ?.use { c -> while (c.moveToNext() && c.position < 6) c.getString(0)?.let { option(it, it, "") } }
            }.onFailure { LumoLog.record(LogEvent.GENUI_OPEN_FAILED, failure = it) }
        }
    }
}.toString()
