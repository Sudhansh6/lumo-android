package com.sudhansh6.lumo

import android.Manifest
import android.app.NotificationManager
import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect

internal fun Context.holdsPhoneRole(): Boolean =
    getSystemService(RoleManager::class.java)?.isRoleHeld(RoleManager.ROLE_DIALER) == true

@Composable
internal fun PhoneRoleSettings() {
    val context = LocalContext.current
    val roles = context.getSystemService(RoleManager::class.java)
    val available = roles?.isRoleAvailable(RoleManager.ROLE_DIALER) == true
    var held by remember { mutableStateOf(context.holdsPhoneRole()) }
    fun notificationsOn() = context.getSystemService(NotificationManager::class.java)?.areNotificationsEnabled() == true
    var notifications by remember { mutableStateOf(notificationsOn()) }
    var notificationDenied by remember { mutableStateOf(false) }
    fun fullScreenOn() = Build.VERSION.SDK_INT < 34 || context.getSystemService(NotificationManager::class.java)?.canUseFullScreenIntent() == true
    var fullScreen by remember { mutableStateOf(fullScreenOn()) }
    var unavailable by remember { mutableStateOf(false) }
    val choose = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        held = context.holdsPhoneRole()
    }
    val notify = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        notifications = notificationsOn(); notificationDenied = !granted
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { held = context.holdsPhoneRole(); notifications = notificationsOn(); fullScreen = fullScreenOn() }
    SettingsSection("Calls") {
        SettingActionRow("Default phone app", if (!available) "Unavailable" else if (held) "Lumo" else "Choose", if (!available) null else ({
            unavailable = runCatching {
                choose.launch(if (held) Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS) else roles!!.createRequestRoleIntent(RoleManager.ROLE_DIALER))
            }.isFailure
        }))
        SettingsFootnote(if (unavailable) "Open Default apps in Android Settings to choose a phone app."
            else "Choose Lumo in Android to use its call screen. You can switch back in Default apps.")
        if (held && !notifications) {
            SettingDivider()
            SettingActionRow("Call notifications", if (notificationDenied) "Settings" else "Allow", onClick = {
                if (Build.VERSION.SDK_INT >= 33 && !notificationDenied) notify.launch(Manifest.permission.POST_NOTIFICATIONS)
                else runCatching { context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)) }
            })
        }
        if (held && notifications && !fullScreen && Build.VERSION.SDK_INT >= 34) {
            SettingDivider()
            SettingActionRow("Full-screen incoming calls", "Settings", onClick = {
                runCatching { context.startActivity(Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.parse("package:${context.packageName}"))) }
            })
        }
    }
    SettingsFootnote("Caller details and typed questions stay on this phone. Unlock to see them. Calls are not recorded.")
}
