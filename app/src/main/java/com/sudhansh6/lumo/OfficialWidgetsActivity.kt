package com.sudhansh6.lumo

import android.app.Activity
import android.app.NotificationManager
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.os.Process
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Persist exact placements/pending IDs only. No widget text, credentials, or shortcuts are copied. */
private class OfficialWidgetStore(context: Context) {
    private val prefs = context.getSharedPreferences("official_widget_host_v1", Context.MODE_PRIVATE)
    private fun encode(value: WidgetPlacement): JSONObject = JSONObject().put("id", value.id)
        .put("package", value.provider.pkg).put("component", value.provider.component).put("focus", value.focus ?: JSONObject.NULL)
    private fun JSONObject.placement(): WidgetPlacement = WidgetPlacement(getInt("id"),
        WidgetIdentity(getString("package"), getString("component")), if (isNull("focus")) null else getString("focus"))
    fun list(): List<WidgetPlacement> = prefs.all.entries.mapNotNull { (key, value) ->
        if (!key.startsWith("placement:")) return@mapNotNull null
        runCatching { JSONObject(value as String).placement() }.getOrNull()?.takeIf { key == "placement:${it.id}" }
    }.sortedBy { it.id }
    fun pending(): WidgetAdd? = runCatching {
        val value = JSONObject(prefs.getString("pending", "")!!)
        WidgetAdd(value.placement(), WidgetStep.valueOf(value.getString("step")))
    }.getOrNull()
    fun stage(value: WidgetAdd) = prefs.edit().putString("pending", encode(value.placement).put("step", value.step.name).toString()).commit()
    fun save(value: WidgetPlacement) = prefs.edit().remove("pending").putString("placement:${value.id}", encode(value).toString()).commit()
    fun clear() = prefs.edit().remove("pending").commit()
    fun markRemoved(id: Int) = prefs.edit().remove("placement:$id").putBoolean("removed:$id", true).commit()
    fun removedIds() = prefs.all.keys.mapNotNull { it.takeIf { it.startsWith("removed:") }?.removePrefix("removed:")?.toIntOrNull() }
    fun finishRemoval(id: Int) = prefs.edit().remove("removed:$id").commit()
}

/** Native host in an optional Apps sheet. Context can recommend, but only a tap on Add starts binding. */
class OfficialWidgetsActivity : ComponentActivity() {
    private val widgetManager by lazy { AppWidgetManager.getInstance(this) }
    private val widgetHost by lazy { AppWidgetHost(this, HOST_ID) }
    private val store by lazy { OfficialWidgetStore(this) }
    private var focus: String? = null
    private var reviewTarget: String? = null
    private var owned: Int? = null
    private var hosting = false
    private var visibleWidgets by mutableStateOf(false)
    private var pending by mutableStateOf(false)
    private var saved by mutableStateOf(emptyList<WidgetPlacement>())
    private var hint by mutableStateOf("")
    private val lockedReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_SCREEN_OFF) stopHost()
        }
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        focus = intent.getStringExtra(EXTRA_FOCUS)
        reviewTarget = intent.getStringExtra(EXTRA_REVIEW)
        if (!allowed() || !scopeExists()) { finish(); return }
        owned = state?.getInt(STATE_PENDING)?.takeIf { it > 0 }
        store.pending()?.takeIf { owned == null && activeAdd != it.placement.id }?.let(::abort)
        reload()
        setContent { LumoTheme { WidgetScreen() } }
    }

    @androidx.compose.runtime.Composable
    private fun WidgetScreen() {
        var packageFilter by rememberSaveable { mutableStateOf<String?>(null) }
        var catalog by remember { mutableStateOf(emptyList<WidgetOption>()) }
        var proposed by remember { mutableStateOf(emptyList<WidgetOption>()) }
        var loaded by remember { mutableStateOf(false) }
        LaunchedEffect(visibleWidgets) {
            loaded = false
            catalog = emptyList()
            proposed = emptyList()
            if (visibleWidgets) {
                val (inventory, evidence) = withContext(Dispatchers.IO) { OfficialWidgetCatalog.options(this@OfficialWidgetsActivity) to evidence() }
                if (visibleWidgets && allowed()) {
                    catalog = inventory
                    loaded = true
                    proposed = WidgetHostPolicy.suggestions(inventory, evidence, System.currentTimeMillis(), true)
                }
            }
        }
        LumoPage(if (focus == null) "Official widgets" else "Focus widgets", onBack = ::finish) {
            if (visibleWidgets && allowed()) {
                SettingsFootnote("Installed apps supply these widgets. Lumo cards such as Coming up stay separate.")
                if (hint.isNotBlank()) SettingsFootnote(hint)
                reviewTarget?.let { target ->
                    val option = WidgetHostPolicy.review(catalog, target)
                    val added = option != null && saved.any { it.provider == option.identity }
                    SettingsSection("Review widget") {
                        when {
                            !loaded -> SettingsFootnote("Checking installed widgets…")
                            option == null -> SettingsFootnote("This widget is no longer available.")
                            added -> SettingActionRow(option.label, "Already added")
                            else -> optionRow(option)
                        }
                    }
                }
                if (saved.isNotEmpty()) SettingsSection("Added here") {
                    saved.forEach { entry ->
                        key(entry.id) {
                            val info = current(entry.id)?.takeIf { idOf(it) == entry.provider }
                            SettingActionRow(info?.let(::optionOf)?.label ?: "Widget unavailable", "Remove", onClick = { remove(entry) })
                            if (info != null) {
                                val density = LocalDensity.current
                                val height = with(density) { info.minHeight.toDp() }.coerceIn(72.dp, 420.dp)
                                AndroidView(factory = { context -> widgetHost.createView(context, entry.id, info).also { view ->
                                    view.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
                                        if (allowed() && (r-l != or-ol || b-t != ob-ot)) {
                                            val w = with(density) { (r-l).toDp().value.toInt() }
                                            val h = with(density) { (b-t).toDp().value.toInt() }
                                            if (w > 0 && h > 0) runCatching { view.updateAppWidgetSize(null, w, h, w, h) }
                                        }
                                    }
                                } }, modifier = Modifier.fillMaxWidth().height(height))
                            }
                            SettingDivider()
                        }
                    }
                }
                if (reviewTarget == null && proposed.isNotEmpty()) SettingsSection("Suggested from recent apps") {
                    proposed.forEach { widget -> optionRow(widget) }
                }
                if (reviewTarget == null) SettingsSection("Browse installed apps") {
                    val packages = catalog.map { it.identity.pkg }.distinct().sortedBy(::appLabel)
                    SettingMenuRow("App", packageFilter?.let(::appLabel) ?: "Choose", packages, ::appLabel) { packageFilter = it }
                    if (packages.isEmpty()) SettingsFootnote("Android has not listed any eligible widgets.")
                    catalog.filter { it.identity.pkg == packageFilter }.forEach { widget -> optionRow(widget) }
                }
            }
        }
    }

    @androidx.compose.runtime.Composable
    private fun optionRow(widget: WidgetOption) {
        SettingActionRow("${widget.label} · ${appLabel(widget.identity.pkg)}", "Add", if (pending) null else ({ add(widget) }))
    }

    override fun onStart() {
        super.onStart()
        ContextCompat.registerReceiver(this, lockedReceiver, IntentFilter(Intent.ACTION_SCREEN_OFF), ContextCompat.RECEIVER_NOT_EXPORTED)
    }
    override fun onResume() {
        super.onResume()
        if (allowed() && scopeExists()) {
            hosting = runCatching { widgetHost.startListening(); true }.getOrDefault(false)
            visibleWidgets = hosting
            reload()
        } else stopHost()
    }
    override fun onPause() { stopHost(); super.onPause() }
    override fun onStop() { unregisterReceiver(lockedReceiver); super.onStop() }
    override fun onSaveInstanceState(state: Bundle) {
        owned?.let { state.putInt(STATE_PENDING, it) }
        super.onSaveInstanceState(state)
    }
    override fun onDestroy() {
        if (isFinishing) store.pending()?.takeIf { it.placement.id == owned }?.let(::abort)
        super.onDestroy()
    }

    private fun stopHost() {
        visibleWidgets = false
        if (hosting) runCatching { widgetHost.stopListening() }
        hosting = false
    }
    private fun allowed() = OfficialWidgetCatalog.allowed(this)
    private fun scopeExists() = focus == null || FocusStore.list(this).any { it.id == focus }
    private fun current(id: Int): AppWidgetProviderInfo? = if (!allowed()) null else runCatching {
        widgetManager.getAppWidgetInfo(id)?.takeIf { it.profile == Process.myUserHandle() }
    }.getOrNull()
    private fun idOf(info: AppWidgetProviderInfo) = OfficialWidgetCatalog.identity(info)
    private fun optionOf(info: AppWidgetProviderInfo) = OfficialWidgetCatalog.option(this, info)
    private fun appLabel(pkg: String): String = runCatching {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
    }.getOrDefault(pkg).replace(Regex("[\\p{Cc}\\p{Cf}]"), " ").take(120)

    /** Only package IDs and timestamps from the already permitted local listener; never text or any cloud call. */
    private fun evidence(): List<WidgetEvidence> {
        if (!allowed() || focus != null) return emptyList()
        val listener = ComponentName(this, LumoNotificationListener::class.java)
        if (getSystemService(NotificationManager::class.java)?.isNotificationListenerAccessGranted(listener) != true) return emptyList()
        return LumoNotificationListener.feedItems().filterNot { it.debugTest }.map { WidgetEvidence(it.packageName, it.postTime) }
    }

    private fun reload() {
        pending = store.pending() != null
        saved = if (allowed() && scopeExists()) store.list().filter { it.focus == focus } else emptyList()
        if (allowed()) store.removedIds().forEach { id ->
            runCatching { widgetHost.deleteAppWidgetId(id) }.onSuccess { store.finishRemoval(id) }
        }
    }

    private fun add(option: WidgetOption) {
        if (!visibleWidgets || !allowed() || !scopeExists() || store.pending() != null || store.list().size >= 15) return
        if (reviewTarget != null && store.list().any { it.provider == option.identity && it.focus == focus }) return
        val info = OfficialWidgetCatalog.available(this).find { idOf(it) == option.identity } ?: return
        val component = info.provider ?: return
        val id = runCatching { widgetHost.allocateAppWidgetId() }.getOrNull()?.takeIf { it > 0 } ?: return
        val add = WidgetAdd(WidgetPlacement(id, option.identity, focus), WidgetStep.BIND)
        if (!store.stage(add)) { runCatching { widgetHost.deleteAppWidgetId(id) }; return }
        owned = id
        activeAdd = id
        pending = true
        try {
            if (!allowed()) { abort(add); return }
            val options = Bundle().apply { putInt(AppWidgetManager.OPTION_APPWIDGET_HOST_CATEGORY, AppWidgetProviderInfo.WIDGET_CATEGORY_HOME_SCREEN) }
            if (widgetManager.bindAppWidgetIdIfAllowed(id, Process.myUserHandle(), component, options)) {
                next(WidgetStep.BIND, id, true)
            } else startActivityForResult(Intent(AppWidgetManager.ACTION_APPWIDGET_BIND).apply {
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER, component)
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER_PROFILE, Process.myUserHandle())
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_OPTIONS, options)
            }, BIND)
        } catch (_: RuntimeException) { abort(add) }
    }

    @Deprecated("Android's widget host configure API reports a request code.")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val step = when (requestCode) { BIND -> WidgetStep.BIND; CONFIGURE -> WidgetStep.CONFIGURE; else -> return }
        val id = data?.takeIf { it.hasExtra(AppWidgetManager.EXTRA_APPWIDGET_ID) }?.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, -1)
        next(step, id, resultCode == Activity.RESULT_OK)
    }

    private fun next(step: WidgetStep, id: Int?, approved: Boolean) {
        val add = store.pending()?.takeIf { it.placement.id == owned } ?: return
        val current = current(add.placement.id)
        when (WidgetHostPolicy.complete(add, step, id, approved, current?.let(::idOf), current?.configure != null,
            allowed(), scopeExists() && add.placement.focus == focus)) {
            WidgetNext.IGNORE -> Unit
            WidgetNext.CANCEL -> abort(add)
            WidgetNext.CONFIGURE -> {
                if (!store.stage(add.copy(step = WidgetStep.CONFIGURE))) { abort(add); return }
                runCatching { widgetHost.startAppWidgetConfigureActivityForResult(this, add.placement.id, 0, CONFIGURE, null) }
                    .onFailure { abort(add) }
            }
            WidgetNext.SAVE -> if (store.save(add.placement)) {
                clearOwner(add.placement.id)
                hint = "Official widget added."
                reload()
            } else abort(add)
        }
    }

    private fun abort(add: WidgetAdd) {
        val id = add.placement.id
        if (store.pending()?.placement?.id != id) return
        if (runCatching { widgetHost.deleteAppWidgetId(id); true }.getOrDefault(false)) store.clear()
        clearOwner(id)
        hint = "Widget was not added."
        reload()
    }
    private fun clearOwner(id: Int) {
        if (owned == id) owned = null
        if (activeAdd == id) activeAdd = null
    }
    private fun remove(entry: WidgetPlacement) {
        if (!visibleWidgets || !allowed() || !scopeExists() || entry.focus != focus || entry !in store.list()) return
        if (store.markRemoved(entry.id)) reload()
    }

    companion object {
        private const val HOST_ID = 40201
        private const val BIND = 7101
        private const val CONFIGURE = 7102
        private const val STATE_PENDING = "pending_widget_id"
        private const val EXTRA_REVIEW = "com.sudhansh6.lumo.widget_review"
        private const val EXTRA_FOCUS = "com.sudhansh6.lumo.widget_focus"
        private var activeAdd: Int? = null
        internal fun review(context: Context, option: WidgetOption, focus: String?) = Intent(context, OfficialWidgetsActivity::class.java).apply {
            putExtra(EXTRA_REVIEW, "${option.identity.pkg}/${option.identity.component}")
            focus?.let { putExtra(EXTRA_FOCUS, it) }
        }

        internal fun open(context: Context) {
            if (!context.phoneLocked()) context.startActivity(Intent(context, OfficialWidgetsActivity::class.java).apply {
                FocusRuntime.active.value?.let { putExtra(EXTRA_FOCUS, it) }
            })
        }
    }
}
