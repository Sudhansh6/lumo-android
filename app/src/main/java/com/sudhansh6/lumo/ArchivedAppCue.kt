package com.sudhansh6.lumo

import android.app.Activity
import android.content.Intent
import kotlinx.serialization.Serializable

/** A saved launcher suggestion contains no Intent, URI, arguments, or permission. */
@Serializable
data class ArchivedAppCue(val packageName: String, val label: String) {
    internal fun valid() = packageName.length <= 128 && PACKAGE.matches(packageName) &&
        label.isNotBlank() && label.length <= 100 && label.none { it.isISOControl() || it.category == CharCategory.FORMAT }

    internal fun resolve(activity: Activity): Intent? {
        if (!valid()) return null
        return runCatching { LauncherCueActions.resolve(activity, SkillAction("open", target = packageName)) }.getOrNull()
            ?.takeIf { it.component?.packageName == packageName }
    }

    /** Only the native button calls this, resolving against current installed apps again. */
    internal fun open(activity: Activity): Boolean {
        if (!activity.canOpenCue()) return false
        val intent = resolve(activity) ?: return false
        if (!activity.canOpenCue()) return false
        return runCatching { activity.startActivity(intent); true }.getOrDefault(false)
    }

    companion object {
        private val PACKAGE = Regex("[A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z][A-Za-z0-9_]*)+")

        internal fun from(action: MomentAction?): ArchivedAppCue? {
            val cue = action as? MomentAction.AppCue ?: return null
            if (!cue.deepLink.isNullOrEmpty() || cue.prefill.destination.isNotBlank()) return null
            return ArchivedAppCue(cue.packageName, cue.label.trim()).takeIf(ArchivedAppCue::valid)
        }
    }
}
