package com.sudhansh6.lumo

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri

internal object LauncherCueActions {
    private val packageId = Regex("[A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z][A-Za-z0-9_]*)+")

    internal fun allowed(rule: SkillAction, self: String): Boolean = when (rule.tool) {
        "scan" -> rule.target in setOf("", "paytm", "gpay")
        "open" -> rule.target != self && rule.target.length <= 128 && packageId.matches(rule.target) && (rule.uri.isBlank() || SkillEngine.safeAppUri(rule.uri))
        else -> false
    }

    /** IO: resolve the exact launchable package before returning to the foreground dispatch gate. */
    fun resolve(context: Context, rule: SkillAction): Intent? {
        if (!allowed(rule, context.packageName)) return null
        return when (rule.tool) {
            "scan" -> Intent(context, LauncherPayScanActivity::class.java).putExtra(LauncherPayScanActivity.PREFERRED, rule.target)
            "open" -> {
                val target = rule.target
                if (rule.uri.isNotBlank()) {
                    val view = Intent(Intent.ACTION_VIEW, Uri.parse(rule.uri)).setPackage(target)
                    val activity = context.packageManager.resolveActivity(view, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo ?: return null
                    return view.takeIf { activity.launchableIn(target) }?.setComponent(ComponentName(target, activity.name))
                }
                val main = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(target)
                val info = try {
                    context.packageManager.queryIntentActivities(main, 0).firstOrNull { it.activityInfo.launchableIn(target) }
                } catch (_: RuntimeException) { null }
                val component = info?.activityInfo ?: return null
                main.setComponent(ComponentName(target, component.name)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
            }
            else -> null
        }
    }
}

internal fun Activity.canOpenCue() = !isFinishing && !isDestroyed && hasWindowFocus() && !phoneLocked()

private fun Activity.startCue(intent: Intent): Boolean {
    if (!canOpenCue()) return false
    return try { startActivity(intent); true } catch (_: RuntimeException) { false }
}

private fun ActivityInfo.launchableIn(expected: String) = packageName == expected && exported && enabled &&
    applicationInfo.enabled && applicationInfo.flags and ApplicationInfo.FLAG_SUSPENDED == 0

/** Labels and packages belong to Lumo, not the QR. No chooser or implicit fallback, even if the app disappears. */
internal enum class UpiHandler(val title: String, val pkg: String, val preference: String) {
    PAYTM("Paytm", "net.one97.paytm", "paytm"),
    GPAY("Google Pay", "com.google.android.apps.nbu.paisa.user", "gpay"),
    PHONEPE("PhonePe", "com.phonepe.app", "phonepe");

    private fun resolve(context: Context, request: UpiPayRequest): Intent? {
        val view = Intent(Intent.ACTION_VIEW, Uri.parse(request.handoffUri())).setPackage(pkg)
        val info = context.packageManager.resolveActivity(view, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo ?: return null
        return if (info.launchableIn(pkg)) view.setComponent(ComponentName(pkg, info.name)) else null
    }

    fun openReviewed(activity: Activity, request: UpiPayRequest): Boolean {
        if (!activity.canOpenCue()) return false
        val view = try { resolve(activity, request) } catch (_: RuntimeException) { null }
        return view != null && activity.startCue(view)
    }

    companion object {
        fun installed(context: Context, request: UpiPayRequest, preferred: String): List<UpiHandler> = choices(preferred) {
            try { it.resolve(context, request) != null } catch (_: RuntimeException) { false }
        }

        internal fun choices(preferred: String, canHandle: (UpiHandler) -> Boolean): List<UpiHandler> =
            entries.filter(canHandle).sortedBy { it.preference != preferred }
    }
}
