package com.sudhansh6.lumo

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * What the user taught Lumo Inbox, in Mind's `system/preferences.md` (local; never sent to a model).
 * One cache so the shade and Settings never read a half-written change.
 */
internal object InboxPreferences {
    @Volatile private var cached: InboxRules? = null

    fun read(context: Context): InboxRules = cached ?: InboxRules.parse(MindFiles.preferences(context.applicationContext.filesDir)).also { cached = it }

    /** The new rules, effective immediately (main thread); [write] persists them. */
    fun remember(rules: InboxRules) { cached = rules }

    fun write(context: Context, rules: InboxRules) {
        cached = rules
        MindFiles.editPreferences(context.applicationContext.filesDir, rules.toMarkdown())
        LumoBus.publish("notification.prefs.changed")
    }
}

/** Settings → Notifications: every Teach rule, each removable (the brief's "reversible in Settings"). */
@Composable
internal fun InboxSettingsSection() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var rules by remember { mutableStateOf<InboxRules?>(null) }
    LaunchedEffect(Unit) { rules = withContext(Dispatchers.IO) { InboxPreferences.read(context) } }

    Column(Modifier.fillMaxWidth().padding(vertical = 14.dp)) {
        Text("Taught to Lumo Inbox", Modifier.padding(start = 16.dp, bottom = LumoSpace.headerToGroup), style = LumoType.sectionHeader, color = LumoPalette.Label3)
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(LumoRadii.insetGroup)).background(LumoPalette.Group)) {
            val list = rules?.rules.orEmpty()
            if (list.isEmpty()) Text(
                "Nothing yet. Long-press a notification in Lumo Inbox to always show, quiet or hide a person or app.",
                Modifier.padding(horizontal = 16.dp, vertical = 12.dp), style = LumoType.footnote, color = LumoPalette.Label2
            )
            list.forEachIndexed { i, rule ->
                if (i > 0) Box(Modifier.padding(start = 16.dp).fillMaxWidth().height(LumoSpace.hairline).background(LumoPalette.Separator))
                Row(Modifier.fillMaxWidth().heightIn(min = LumoSpace.rowHeight).padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text(rule.label, style = LumoType.body, color = LumoPalette.Label)
                        Text(when (rule.action) {
                            TeachAction.ALWAYS_PERSON, TeachAction.ALWAYS_APP -> "Always shown, never held"
                            TeachAction.QUIET_APP -> "Quiet: goes to Held"
                            TeachAction.NEVER_APP -> "Never shown in Inbox; still in History"
                        }, style = LumoType.footnote, color = LumoPalette.Label2)
                    }
                    TextPill("Remove") {
                        val next = (rules ?: InboxRules()).without(rule)
                        rules = next
                        InboxPreferences.remember(next)
                        scope.launch(Dispatchers.IO) { InboxPreferences.write(context, next) }
                    }
                }
            }
        }
    }
}
