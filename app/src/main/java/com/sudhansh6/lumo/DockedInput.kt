package com.sudhansh6.lumo

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.foundation.layout.add
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp

/** DESIGN_TOKENS "Inputs dock at the bottom": r24, 52 dp. Ask A for `LumoRadii.input` / a Surface2 token; Group is the field fill today. */
private val DockedRadius = 24.dp
private val DockedButton = 44.dp
private val DockedButtonFill = 36.dp

/**
 * Focus state of one [DockedInput], shared with the content above it so a tap or a drag there can
 * dismiss the keyboard ([dismissesDockedInput], [DismissDockedInputOnDrag]).
 */
@Stable
class DockedInputState {
    /** True while the field has focus (the keyboard is up or opening). */
    var focused by mutableStateOf(false)
        internal set
    internal var hide: () -> Unit = {}
    /** Typed values recognized in the text; each is drawn as a tinted chip over its span (visual only). */
    internal var entities by mutableStateOf<List<Entity>>(emptyList())

    /** When Lumo last hid the keyboard itself (a tap or drag above the field), so Back can be told apart. */
    var dismissedAt = 0L
        private set

    /** Hides the keyboard and clears focus; a no-op when the field isn't focused. */
    fun dismiss() { if (focused) dismissedAt = android.os.SystemClock.uptimeMillis(); hide() }
}

@Composable
fun rememberDockedInputState(): DockedInputState = remember { DockedInputState() }

/** On the content above the input (thread, results, empty space): a tap there hides the keyboard. */
fun Modifier.dismissesDockedInput(state: DockedInputState): Modifier =
    pointerInput(state) { detectTapGestures { state.dismiss() } }

/** Hides the keyboard as soon as the user starts dragging a scrollable (e.g. `LazyListState.interactionSource`). */
@Composable
fun DismissDockedInputOnDrag(state: DockedInputState, interactions: InteractionSource) {
    LaunchedEffect(state, interactions) {
        interactions.interactions.collect { if (it is DragInteraction.Start) state.dismiss() }
    }
}

/**
 * The one primary text input (Ask, Search, the Write pill, GenUI forms' main field). It is the only
 * layout on a screen that reads insets: `ime ∪` [BottomEdge] while focused, else [BottomEdge], so it
 * rests above the nav bar or gesture strip with the keyboard down and rides on the keyboard when up. Screens
 * must not add imePadding or IME chrome. While focused, Back hides the keyboard first; when the
 * keyboard goes away by any route, focus clears, so the next Back belongs to the screen again.
 * Place it as the last child of a full-height Column, below a `weight(1f)` content area.
 */
@Composable
fun DockedInput(
    value: String,
    onValueChange: (String) -> Unit,
    onSubmit: () -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    state: DockedInputState = rememberDockedInputState(),
    leading: (@Composable () -> Unit)? = null,
    trailing: @Composable RowScope.() -> Unit = {},
    imeAction: ImeAction = ImeAction.Send,
    focusRequester: FocusRequester? = null,
    maxLines: Int = 5,
    inputLabel: String? = null,
    onImeComposition: ((Boolean) -> Unit)? = null,
    enterSubmits: Boolean = false
) {
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val context = androidx.compose.ui.platform.LocalContext.current.applicationContext
    var lexicon by remember { mutableStateOf<Entities?>(null) }
    LaunchedEffect(state.focused) {
        lexicon = if (state.focused) kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { PhoneEntities.read(context) } else null
        if (!state.focused) state.entities = emptyList()
    }
    LaunchedEffect(value, lexicon) {
        state.entities = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { lexicon?.recognize(value).orEmpty() }
    }
    SideEffect {
        state.hide = {
            keyboard?.hide()
            focusManager.clearFocus()
        }
    }
    // The field keeps its own selection; a value set from outside (a recent search, a prefill, a
    // hardware key typed before focus) puts the caret at its end, never at 0.
    var edited by remember { mutableStateOf(TextFieldValue(value, TextRange(value.length))) }
    val field = if (edited.text == value) edited else TextFieldValue(value, TextRange(value.length))
    // Hold the lookup while composing; a programmatic change replaces the unfinished candidate.
    if (onImeComposition != null) SideEffect { onImeComposition(field.composition != null) }
    val chips = state.entities.filter { it.start < it.end && it.end <= field.text.length }
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    BackHandler(enabled = state.focused) { state.dismiss() }

    Row(
        modifier
            // The one place the keyboard inset is applied: the bar sits a compact gap above the
            // keyboard (or the nav bar), never less than its resting margin. One continuous value, so
            // it follows the keyboard frame by frame instead of switching when the keyboard settles.
            .windowInsetsPadding(DockedInsets)
            .padding(start = LumoSpace.inset, end = LumoSpace.inset, top = LumoSpace.compact)
            .fillMaxWidth()
            .heightIn(min = LumoSpace.actionHeight)
            .background(LumoPalette.Group, RoundedCornerShape(DockedRadius))
            .padding(start = if (leading == null) 20.dp else LumoSpace.small, end = LumoSpace.tight),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (leading != null) {
            leading()
            Spacer(Modifier.size(LumoSpace.compact))
        }
        LumoTextFields.BasicTextField(
            value = field,
            onValueChange = { next ->
                edited = next
                onImeComposition?.invoke(next.composition != null)
                if (next.text != value) onValueChange(next.text)
            },
            modifier = Modifier
                .weight(1f)
                .padding(vertical = LumoSpace.small)
                .then(if (inputLabel != null) Modifier.semantics { contentDescription = inputLabel } else Modifier)
                .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
                .onFocusChanged { state.focused = it.isFocused }
                .then(if (enterSubmits) Modifier.onPreviewKeyEvent { event ->
                    if (event.key != Key.Enter || event.isShiftPressed || field.composition != null) false
                    else {
                        if (event.type == KeyEventType.KeyUp) onSubmit()
                        true
                    }
                } else Modifier)
                // Pills use unscrolled text positions: draw them only while the text isn't scrolled sideways.
                .drawBehind { layout?.takeIf { it.size.width <= size.width + 1f }?.let { chips.forEach { chip -> drawChip(it, chip) } } },
            visualTransformation = if (chips.isEmpty()) VisualTransformation.None else ChipText(chips),
            onTextLayout = { layout = it },
            textStyle = LumoType.body.copy(color = LumoPalette.Label),
            maxLines = maxLines,
            keyboardOptions = KeyboardOptions(imeAction = imeAction),
            keyboardActions = KeyboardActions(onAny = { if (onImeComposition == null || field.composition == null) onSubmit() }),
            decorationBox = { inner ->
                Box {
                    if (value.isEmpty()) Text(placeholder, style = LumoType.body, color = LumoPalette.Label3)
                    inner()
                }
            }
        )
        trailing()
    }
}

/** Entity spans in Tint over a TintFill pill; one-line spans only (a wrapped span keeps just its tint). */
private class ChipText(private val chips: List<Entity>) : VisualTransformation {
    override fun filter(text: AnnotatedString) = TransformedText(
        AnnotatedString(text.text, chips.map { AnnotatedString.Range(SpanStyle(color = LumoPalette.Tint), it.start, it.end) }),
        OffsetMapping.Identity
    )
}

private fun DrawScope.drawChip(layout: TextLayoutResult, chip: Entity) {
    if (layout.getLineForOffset(chip.start) != layout.getLineForOffset(chip.end - 1)) return
    val first = layout.getBoundingBox(chip.start)
    val last = layout.getBoundingBox(chip.end - 1)
    val pad = LumoSpace.tight.toPx()
    drawRoundRect(LumoPalette.TintFill, Offset(first.left - pad, first.top), Size(last.right - first.left + 2 * pad, first.height), CornerRadius(first.height / 2))
}

/** Trailing mic / send / stop button for [DockedInput]: 44 dp target, 36 dp fill (send = Tint fill + Canvas glyph, the one primary). */
@Composable
fun DockedInputButton(icon: ImageVector, label: String, fill: Color, tint: Color, onClick: () -> Unit) {
    PressSurface(onClick = onClick, shape = CircleShape, modifier = Modifier.size(DockedButton), color = Color.Transparent, contentAlignment = Alignment.Center) {
        Box(Modifier.size(DockedButtonFill).background(fill, CircleShape), contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = label, modifier = Modifier.size(LumoSpace.iconRow), tint = tint)
        }
    }
}

/** max(keyboard or bottom edge + compact gap, resting margin): see [DockedInput]. */
private val DockedInsets: WindowInsets
    @Composable get() = WindowInsets.ime.union(BottomEdge)
        .add(WindowInsets(bottom = LumoSpace.compact))
        .union(WindowInsets(bottom = 20.dp))
