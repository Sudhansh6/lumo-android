package com.sudhansh6.lumo

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/* Settings' rows, shared by its pages (SettingsScreen, SettingsAiPage). Built on LumoComponents. */

@Composable
internal fun SettingsSection(title: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(LumoSpace.headerToGroup)) {
        LumoComponents.SectionHeader(title)
        LumoComponents.InsetGroup { content() }
    }
}

@Composable
internal fun SettingDivider() {
    HorizontalDivider(Modifier.padding(start = LumoSpace.inset), thickness = LumoSpace.hairline, color = LumoPalette.Separator)
}

@Composable
internal fun SettingActionRow(label: String, value: String, onClick: (() -> Unit)? = null, valueColor: Color? = null) {
    LumoComponents.ListRow(title = label, trailingValue = value, trailingColor = valueColor, chevron = onClick != null, onClick = onClick)
}

@Composable
internal fun SettingsFootnote(text: String, color: Color = LumoPalette.Label3) {
    Text(text, Modifier.padding(horizontal = LumoSpace.inset, vertical = LumoSpace.small), style = LumoType.footnote, color = color)
}

/** A row whose value opens a short menu of [options]; picking one saves it. */
@Composable
internal fun <T> SettingMenuRow(label: String, value: String, options: List<T>, optionLabel: (T) -> String, enabled: Boolean = true, onPick: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        SettingActionRow(label, value, if (enabled && options.isNotEmpty()) ({ open = true }) else null)
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            options.forEach { option ->
                DropdownMenuItem(text = { Text(optionLabel(option)) }, onClick = { open = false; onPick(option) })
            }
        }
    }
}

/**
 * A text or key field. [onValueChange] runs per key (the screen debounces the save); [onCommit] runs on
 * IME Done and when the field loses focus, so the value is saved before anything else happens.
 */
@Composable
internal fun SettingInputRow(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    onCommit: () -> Unit,
    secret: Boolean = false,
    revealed: Boolean = false,
    onReveal: () -> Unit = {}
) {
    var focused by remember { mutableStateOf(false) }
    val focusRequester = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    Row(
        Modifier.fillMaxWidth().heightIn(min = LumoSpace.appRowHeight).padding(horizontal = LumoSpace.inset, vertical = LumoSpace.small),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(LumoSpace.small)
    ) {
        Text(label, modifier = Modifier.width(LumoSpace.inputLabelWidth), style = LumoType.subhead, color = LumoPalette.Label2, maxLines = 2)
        Box(Modifier.weight(1f).clipToBounds()) {
            LumoTextFields.BasicTextField(
                value = value,
                onValueChange = onValueChange,
                modifier = Modifier.fillMaxWidth().focusRequester(focusRequester)
                    .onFocusChanged { state ->
                        if (focused && !state.isFocused) onCommit()
                        focused = state.isFocused
                    }
                    .alpha(if (focused) 1f else 0f),
                singleLine = true,
                textStyle = LumoType.callout.copy(color = LumoPalette.Label),
                keyboardOptions = KeyboardOptions(keyboardType = if (secret) KeyboardType.Password else KeyboardType.Uri, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { onCommit(); focusManager.clearFocus() }),
                visualTransformation = if (secret && !revealed) PasswordVisualTransformation() else VisualTransformation.None,
                decorationBox = { field ->
                    if (value.isEmpty()) Text(if (secret) "Not set" else "Enter value", style = LumoType.callout, color = LumoPalette.Label3)
                    field()
                }
            )
            if (!focused) {
                val displayValue = when {
                    value.isEmpty() -> if (secret) "Not set" else "Enter value"
                    secret && !revealed -> "\u2022".repeat(value.length.coerceAtMost(24))
                    else -> value
                }
                Text(
                    displayValue,
                    modifier = Modifier.fillMaxWidth().clickable { focusRequester.requestFocus() },
                    style = LumoType.callout.copy(color = if (value.isEmpty()) LumoPalette.Label3 else LumoPalette.Label),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        if (secret) Text(if (revealed) "Hide" else "Show", Modifier.heightIn(min = LumoSpace.rowHeight).clickable(onClick = onReveal).padding(vertical = LumoSpace.small), style = LumoType.caption, color = LumoPalette.Tint)
    }
}

@Composable
internal fun SettingSwitch(label: String, checked: Boolean, horizontalPadding: Dp = LumoSpace.inset, onChange: (Boolean) -> Unit) {
    LumoComponents.ListRow(title = label, trailing = { Switch(checked = checked, onCheckedChange = onChange) }, horizontalPadding = horizontalPadding)
}

@Composable
internal fun PermissionRow(name: String, granted: Boolean) {
    LumoComponents.ListRow(
        title = name,
        trailingValue = if (granted) "Ready" else "Not granted",
        trailingColor = if (granted) LumoPalette.Tint else LumoPalette.Label3
    )
}

@Composable
internal fun DeveloperCommand(name: String, command: String) {
    Column(Modifier.fillMaxWidth().padding(horizontal = LumoSpace.inset, vertical = LumoSpace.small), verticalArrangement = Arrangement.spacedBy(LumoSpace.tight)) {
        Text(name, style = LumoType.footnote, color = LumoPalette.Label2)
        Text(command, style = LumoType.caption, color = LumoPalette.Label3)
    }
}

/** Segmented tabs (one per provider): a track with the chosen segment raised. */
@Composable
internal fun SettingsTabs(options: List<String>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier.fillMaxWidth().clip(CircleShape).background(LumoPalette.Group).padding(LumoSpace.tight),
        horizontalArrangement = Arrangement.spacedBy(LumoSpace.tight)
    ) {
        options.forEachIndexed { index, option ->
            val chosen = index == selected
            Box(
                Modifier.weight(1f).heightIn(min = LumoSpace.rowHeight).clip(CircleShape)
                    .background(if (chosen) LumoPalette.Label.copy(alpha = 0.1f) else Color.Transparent)
                    .semantics { role = Role.Tab; this.selected = chosen }
                    .clickable { onSelect(index) },
                contentAlignment = Alignment.Center
            ) {
                Text(option, style = LumoType.subhead, color = if (chosen) LumoPalette.Label else LumoPalette.Label2, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

