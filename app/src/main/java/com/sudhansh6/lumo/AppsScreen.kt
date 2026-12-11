package com.sudhansh6.lumo

import android.content.Context
import android.content.Intent
import android.widget.Toast
import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

private data class LaunchableApp(val hit: SearchHit, val icon: Bitmap)
private const val APP_GRID_COLUMNS = 4

@Composable
fun AppsScreen(onClose: () -> Unit) {
    val context = LocalContext.current
    var apps by remember { mutableStateOf<List<LaunchableApp>>(emptyList()) }
    LaunchedEffect(Unit) {
        apps = withContext(Dispatchers.IO) {
            runCatching {
                SearchRepository.installedApps(context).mapNotNull { hit ->
                    val component = SearchRepository.appComponent(hit) ?: return@mapNotNull null
                    runCatching {
                        val icon = context.packageManager.getActivityIcon(component).toBitmap(48, 48, Bitmap.Config.ARGB_8888)
                        LaunchableApp(hit, icon)
                    }.getOrNull()
                }.sortedBy { it.hit.title.lowercase(Locale.ROOT) }
            }.onFailure { LumoLog.record(LogEvent.APPS_LOAD_FAILED, failure = it) }.getOrDefault(emptyList())
        }
    }
    val sections = remember(apps) { apps.groupBy { it.hit.title.firstOrNull()?.uppercaseChar() ?: '#' }.toSortedMap() }

    LumoPage("Apps", onBack = onClose, scroll = false) {
        LumoComponents.InsetGroup {
            LumoComponents.ListRow(
                title = "Search",
                subtitle = "Search apps, notes and more",
                leadingIcon = LumoIcons.search,
                chevron = true,
                onClick = { openUnifiedSearch(context) }
            )
            SettingDivider()
            LumoComponents.ListRow("Official widgets", subtitle = "Suggestions from installed apps", chevron = true,
                onClick = { OfficialWidgetsActivity.open(context) })
        }
        LazyColumn(Modifier.weight(1f), contentPadding = pageBottomPadding(), verticalArrangement = Arrangement.spacedBy(LumoSpace.tight)) {
            sections.forEach { (letter, entries) ->
                item(key = "section-$letter") {
                    LumoComponents.SectionHeader(letter.toString(), Modifier.padding(start = LumoSpace.inset, top = LumoSpace.section, bottom = LumoSpace.headerToGroup))
                }
                item(key = "group-$letter") {
                    LumoComponents.InsetGroup {
                        Column(Modifier.padding(horizontal = LumoSpace.tight)) {
                            entries.chunked(APP_GRID_COLUMNS).forEach { rowApps ->
                                Row(Modifier.fillMaxWidth()) {
                                    rowApps.forEach { app ->
                                        PressSurface(
                                            onClick = {
                                                if (!SearchRepository.launchApp(context, app.hit)) Toast.makeText(context, "Couldn't open this app.", Toast.LENGTH_SHORT).show()
                                            },
                                            shape = RoundedCornerShape(LumoRadii.insetGroup),
                                            modifier = Modifier.weight(1f).heightIn(min = LumoSpace.appRowHeight),
                                            color = Color.Transparent,
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Column(
                                                Modifier.fillMaxWidth().padding(horizontal = LumoSpace.tight, vertical = LumoSpace.tight),
                                                horizontalAlignment = Alignment.CenterHorizontally,
                                                verticalArrangement = Arrangement.Center
                                            ) {
                                                Image(app.icon.asImageBitmap(), contentDescription = null, modifier = Modifier.size(LumoSpace.appIcon))
                                                Spacer(Modifier.height(LumoSpace.tight))
                                                Text(app.hit.title, style = LumoType.caption, color = LumoPalette.Label, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                                            }
                                        }
                                    }
                                    repeat(APP_GRID_COLUMNS - rowApps.size) { Spacer(Modifier.weight(1f)) }
                                }
                            }
                        }
                    }
                }
            }
            if (apps.isEmpty()) item { LumoComponents.EmptyState("No apps available", modifier = Modifier.fillMaxWidth().padding(vertical = LumoSpace.section)) }
        }
    }
}

private fun openUnifiedSearch(context: Context) {
    context.startActivity(
        Intent(context, MainActivity::class.java)
            .putExtra("genui_search", "")
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
    )
}

