package com.sudhansh6.lumo

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.Context
import android.os.Build
import android.os.Process
import android.os.UserManager

/** Read-only device catalog. Widget binding and RemoteViews stay in OfficialWidgetsActivity. */
internal object OfficialWidgetCatalog {
    fun allowed(context: Context): Boolean {
        val user = context.getSystemService(UserManager::class.java) ?: return false
        if (context.phoneLocked() || !user.isUserUnlocked) return false
        // API 29 cannot check this app's managed-profile flag through the public API.
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) !user.isManagedProfile else user.isSystemUser
    }

    fun available(context: Context): List<AppWidgetProviderInfo> = if (!allowed(context)) emptyList() else runCatching {
        AppWidgetManager.getInstance(context).getInstalledProvidersForProfile(Process.myUserHandle()).filter {
            it.profile == Process.myUserHandle() &&
                it.widgetCategory and AppWidgetProviderInfo.WIDGET_CATEGORY_HOME_SCREEN != 0 &&
                it.widgetFeatures and AppWidgetProviderInfo.WIDGET_FEATURE_HIDE_FROM_PICKER == 0
        }
    }.getOrDefault(emptyList())

    fun identity(info: AppWidgetProviderInfo): WidgetIdentity? =
        info.provider?.let { WidgetIdentity(it.packageName, it.className) }

    fun option(context: Context, info: AppWidgetProviderInfo): WidgetOption? = identity(info)?.let { id ->
        val label = runCatching { info.loadLabel(context.packageManager) }.getOrNull().orEmpty()
            .replace(Regex("""[\p{Cc}\p{Cf}]"""), " ").trim().take(120).ifBlank { id.pkg }
        WidgetOption(id, label)
    }

    fun options(context: Context) = available(context).mapNotNull { option(context, it) }

    fun review(context: Context, target: String): WidgetOption? =
        WidgetHostPolicy.review(options(context), target)
}
