@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.sudhansh6.lumo

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp

/** Debug-only route for visual review. Every example uses synthetic copy and local state. */
class ComponentGalleryActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { LumoTheme { ComponentGallery() } }
    }
}

@Composable
fun ComponentGallery() {
    var input by remember { mutableStateOf("A synthetic note") }
    val inputState = rememberDockedInputState()
    Column(Modifier.fillMaxSize().background(LumoPalette.Canvas)) {
        LazyColumn(
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(horizontal = LumoSpace.inset, vertical = LumoSpace.small),
            verticalArrangement = Arrangement.spacedBy(LumoSpace.compact)
        ) {
            item {
                Text("Component gallery", style = LumoType.largeTitle, color = LumoPalette.Label)
            }
            item { LumoComponents.SectionHeader("Inset group · list rows") }
            item {
                LumoComponents.InsetGroup {
                    LumoComponents.ListRow("Wi-Fi", subtitle = "Connected · strong signal", leadingIcon = LumoIcons.wifi3, trailingValue = "On", divider = true)
                    LumoComponents.ListRow("Bluetooth", subtitle = "Paired devices", leadingIcon = LumoIcons.bluetoothConnected, chevron = true, divider = true)
                    LumoComponents.ListRow("Ringer", leadingIcon = LumoIcons.silent, trailingValue = "Silent")
                }
            }
            item { LumoComponents.SectionHeader("Cards · default, tinted, hero") }
            item {
                LumoComponents.Card(LumoComponents.CardVariant.Default) {
                    Text("Default card", style = LumoType.headline, color = LumoPalette.Label)
                    Text("A related object, grouped without borders.", style = LumoType.subhead, color = LumoPalette.Label2)
                }
            }
            item {
                LumoComponents.Card(LumoComponents.CardVariant.Tinted) {
                    Text("Selected card", style = LumoType.headline, color = LumoPalette.Label)
                    Text("Tint marks an active choice.", style = LumoType.subhead, color = LumoPalette.Label2)
                }
            }
            item {
                LumoComponents.Card(LumoComponents.CardVariant.Hero) {
                    Text("Hero card", style = LumoType.title2, color = LumoPalette.Label)
                    Text("A larger object surface with one clear hierarchy.", style = LumoType.body, color = LumoPalette.Label2)
                }
            }
            item { LumoComponents.SectionHeader("Chips · idle and selected") }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(LumoSpace.compact)) {
                    LumoComponents.Chip("Wi-Fi", icon = LumoIcons.wifi3)
                    LumoComponents.Chip("Bluetooth", icon = LumoIcons.bluetooth, selected = true)
                    LumoComponents.FilterChip("Focus", selected = false, onClick = {})
                    LumoComponents.FilterChip("Sleep", selected = true, onClick = {}, icon = LumoIcons.sleep)
                }
            }
            item { LumoComponents.SectionHeader("Status phrase · wraps at phrase boundaries") }
            item {
                LumoComponents.InsetGroup(Modifier.padding(vertical = LumoSpace.tight)) {
                    LumoComponents.StatusPhrase(LumoIcons.silent, listOf("Silent", "on Wi-Fi", "Bluetooth on", "charged"))
                    LumoComponents.StatusPhrase(LumoIcons.batteryCharging, listOf("Charging", "on Wi-Fi", "Focus on"))
                }
            }
            item { LumoComponents.SectionHeader("Pill buttons · primary, secondary, quiet, disabled") }
            item {
                Column(verticalArrangement = Arrangement.spacedBy(LumoSpace.compact)) {
                    LumoComponents.PillButton("Primary action", LumoComponents.PillVariant.Primary, {}, leadingIcon = LumoIcons.check)
                    LumoComponents.PillButton("Secondary action", LumoComponents.PillVariant.Secondary, {})
                    LumoComponents.PillButton("Quiet action", LumoComponents.PillVariant.Quiet, {})
                    LumoComponents.PillButton("Unavailable action", LumoComponents.PillVariant.Primary, {}, enabled = false)
                }
            }
            item { LumoComponents.SectionHeader("Empty state") }
            item {
                LumoComponents.Card {
                    LumoComponents.EmptyState("Nothing here", "Your items will appear here.", Modifier.fillMaxWidth().padding(vertical = LumoSpace.section), LumoIcons.page)
                }
            }
            item { LumoComponents.SectionHeader("Progress · 0, 45, 100 percent") }
            item {
                Column(verticalArrangement = Arrangement.spacedBy(LumoSpace.compact)) {
                    LumoComponents.ProgressLine(0f)
                    LumoComponents.ProgressLine(0.45f)
                    LumoComponents.ProgressLine(1f)
                }
            }
            item { LumoComponents.SectionHeader("Stats") }
            item {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(LumoSpace.small)) {
                    LumoComponents.Stat("84%", "Battery", Modifier.weight(1f))
                    LumoComponents.Stat("3", "Sources", Modifier.weight(1f))
                    LumoComponents.Stat("12 min", "Until arrival", Modifier.weight(1f))
                }
            }
            item { LumoComponents.SectionHeader("Typed card · header, rows, footer, action") }
            item {
                LumoComponents.TypedCard(
                    header = {
                        Text("Synthetic train ticket", style = LumoType.headline, color = LumoPalette.Label)
                        Text("Central station · Harbor station", style = LumoType.title2, color = LumoPalette.Label)
                    },
                    rows = {
                        LumoComponents.ListRow("Departs", trailingValue = "18:10")
                        LumoComponents.ListRow("Platform", trailingValue = "2")
                    },
                    footer = { Text("Example data · not a real booking", style = LumoType.footnote, color = LumoPalette.Label3) },
                    primaryAction = { LumoComponents.PillButton("View details", LumoComponents.PillVariant.Primary, {}, leadingIcon = LumoIcons.chevron) }
                )
            }
            item { LumoComponents.SectionHeader("Sheet scaffold") }
            item {
                LumoComponents.Sheet {
                    Text("Sample sheet", style = LumoType.title2, color = LumoPalette.Label)
                    Text("The owner supplies drag state, scrim and dismissal.", style = LumoType.subhead, color = LumoPalette.Label2)
                }
            }
            item { LumoComponents.SectionHeader("Lumo icons · 24 dp, 1.75 dp stroke") }
            item {
                LumoComponents.InsetGroup {
                    androidx.compose.foundation.layout.FlowRow(
                        Modifier.fillMaxWidth().padding(LumoSpace.small),
                        horizontalArrangement = Arrangement.spacedBy(LumoSpace.compact),
                        verticalArrangement = Arrangement.spacedBy(LumoSpace.compact)
                    ) {
                        LumoIcons.all.forEach { named ->
                            Column(
                                Modifier.widthIn(min = LumoSpace.appIcon + LumoSpace.section).padding(vertical = LumoSpace.tight),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(LumoSpace.tight)
                            ) {
                                Icon(named.image, contentDescription = named.name, modifier = Modifier.size(LumoSpace.iconTile), tint = LumoPalette.Label2)
                                Text(named.name, style = LumoType.caption, color = LumoPalette.Label3, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                            }
                        }
                    }
                }
            }
        }
        LumoComponents.DockedInput(
            value = input,
            onValueChange = { input = it },
            onSubmit = { inputState.dismiss() },
            placeholder = "Write, or hold to talk",
            state = inputState,
            leading = { Icon(LumoIcons.note, contentDescription = null, modifier = Modifier.padding(start = LumoSpace.compact), tint = LumoPalette.Label2) }
        )
    }
}

@Preview(showBackground = true, widthDp = 360, heightDp = 800)
@Composable
private fun ComponentGalleryPreview() {
    LumoTheme { ComponentGallery() }
}
