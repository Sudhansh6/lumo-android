package com.sudhansh6.lumo

import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.ParagraphStyle
import androidx.compose.ui.text.SpanStyle
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import android.os.SystemClock
import android.content.Intent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextDecoration
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import androidx.compose.ui.platform.LocalView
import kotlinx.coroutines.delay
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextIndent
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Editing commands the focused text run exposes to the toolbar and the "/" menu. */
internal class EditorActions(
    val indent: (Int) -> Unit,
    val setLinePrefix: (String) -> Unit,
    val insert: (String) -> Unit,
    val applySlash: (SlashCommand) -> Unit
)

internal enum class SlashCommand(val label: String, val icon: ImageVector, val prefix: String? = null, val alias: String = "") {
    TEXT("Text", NoteIcons.text, "", "paragraph plain"),
    TODO("To-do list", NoteIcons.checkbox, "[] ", "checkbox task"),
    HEADING("Heading", NoteIcons.heading, "# ", "title h1"),
    BULLET("Bulleted list", NoteIcons.bullets, "- ", "bullet"),
    NUMBERED("Numbered list", NoteIcons.numbered, "1. ", "ordered"),
    PAGE("Page", LumoIcons.page, alias = "subpage doc link"),
    VOICE("Voice note", LumoIcons.mic, alias = "audio record mic"),
    VIDEO("Video note", LumoIcons.camera, alias = "camera clip"),
    DIVIDER("Divider", NoteIcons.divider, alias = "rule line separator"),
    DATE("Today's date", LumoIcons.calendar, alias = "date day");

    fun matches(query: String) = query.isBlank() || label.contains(query, ignoreCase = true) ||
        alias.split(' ').any { it.startsWith(query, ignoreCase = true) }

    companion object {
        fun filtered(query: String) = entries.filter { it.matches(query) }
    }
}

private fun TextFieldValue.toEdit() = JournalEdit(text, selection.start, selection.end)
private fun JournalEdit.toValue() = TextFieldValue(text, TextRange(selectionStart, selectionEnd))
internal fun slashQueryAt(value: TextFieldValue): String? = JournalParser.slashQuery(value.toEdit())

/**
 * Calls [onDoubleTap] for a second quick tap on the same spot. Watches the Initial pass and consumes
 * nothing, so the text field still gets every event: the legacy text field only knows single tap and
 * long-press on touch (word selection on double-tap exists only in the TextFieldState field).
 */
private suspend fun PointerInputScope.detectDoubleTap(onDoubleTap: (Offset) -> Unit) {
    var lastUp = 0L
    var lastPosition = Offset.Zero
    val slop = 48.dp.toPx()
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        // A link took this press (detectLinkTap runs first): it is no tap of a double-tap.
        if (down.isConsumed) { lastUp = 0L; return@awaitEachGesture }
        val second = down.uptimeMillis - lastUp <= viewConfiguration.doubleTapTimeoutMillis &&
            (down.position - lastPosition).getDistance() <= slop
        var moved = false
        var up: PointerInputChange? = null
        while (true) {
            val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id } ?: break
            if ((change.position - down.position).getDistance() > viewConfiguration.touchSlop) moved = true
            if (!change.pressed) { up = change; break }
        }
        val tap = up?.takeIf { !moved && it.uptimeMillis - down.uptimeMillis < viewConfiguration.longPressTimeoutMillis }
        when {
            tap == null -> lastUp = 0L
            second -> { lastUp = 0L; onDoubleTap(tap.position) }
            else -> { lastUp = tap.uptimeMillis; lastPosition = tap.position }
        }
    }
}

/** A finger press held past the long-press timeout at [position] (root coordinates of [view]). */
private suspend fun pressAndHold(view: View, position: Offset) {
    val downTime = SystemClock.uptimeMillis()
    fun event(action: Int, time: Long): MotionEvent {
        val properties = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER }
        val coords = MotionEvent.PointerCoords().apply { x = position.x; y = position.y; pressure = 1f; size = 1f }
        return MotionEvent.obtain(
            downTime, time, action, 1, arrayOf(properties), arrayOf(coords), 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0
        )
    }
    event(MotionEvent.ACTION_DOWN, downTime).also { view.dispatchTouchEvent(it) }.recycle()
    delay(ViewConfiguration.getLongPressTimeout() + 60L)
    event(MotionEvent.ACTION_UP, SystemClock.uptimeMillis()).also { view.dispatchTouchEvent(it) }.recycle()
}

/**
 * A tap on a link: decided at finger-down from [linkAt] (null = not a link, the event passes through
 * untouched). A link press is consumed so the field neither focuses nor moves its caret.
 */
private suspend fun PointerInputScope.detectLinkTap(linkAt: (Offset) -> String?, onPeek: (String) -> Unit, onLink: (String) -> Unit) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        val url = linkAt(down.position) ?: return@awaitEachGesture
        down.consume()
        // Released before the long-press timeout: open. Held: peek, and swallow the rest of the press.
        val released = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
            while (true) {
                val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id } ?: return@withTimeoutOrNull false
                if ((change.position - down.position).getDistance() > viewConfiguration.touchSlop) return@withTimeoutOrNull false
                change.consume()
                if (!change.pressed) return@withTimeoutOrNull true
            }
            @Suppress("UNREACHABLE_CODE") false
        }
        when (released) {
            true -> onLink(url)
            null -> {
                onPeek(url)
                do { val event = awaitPointerEvent(PointerEventPass.Initial); event.changes.forEach { it.consume() } } while (event.changes.any { it.pressed })
            }
            false -> Unit
        }
    }
}

/**
 * What a tap on a run opens (P0: a tap on a page opens exactly that page). A page chip opens even while the
 * run is being edited, so the field never takes the tap (no caret, keyboard, slash menu or selection); a web
 * link opens only while not editing (once editing, taps edit, as in Notion). Pure, so it is unit-tested.
 */
internal object JournalLinks {
    /** The url a tap on transformed character [char] opens, or null (the tap belongs to the text). */
    fun target(styles: List<JournalStyleRange>, char: Int, editing: Boolean): String? {
        val url = styles.firstOrNull { it.style == JournalStyle.LINK && char >= it.start && char < it.end }?.url ?: return null
        return url.takeIf { NoteBody.pageId(it) != null || !editing }
    }
}

/** The character whose box holds [position] (not merely the nearest caret: a tap beside a chip is no chip tap). */
private fun TextLayoutResult.charAt(position: Offset): Int? {
    val offset = getOffsetForPosition(position)
    return listOf(offset - 1, offset).firstOrNull { it in 0 until layoutInput.text.length && getBoundingBox(it).contains(position) }
}

/** Reports each finger-down inside this element without consuming anything (Initial pass: parents first). */
internal fun Modifier.observePress(onPress: () -> Unit) = pointerInput(Unit) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        onPress()
    }
}

@Composable
internal fun JournalTextEditor(
    key: Any,
    text: String,
    hint: String?,
    focusRequest: Int,
    onTextChange: (String) -> Unit = {},
    onSliceEdit: ((JournalEdit) -> JournalEdit)? = null,
    onSlash: (String?) -> Unit,
    onFocus: (EditorActions) -> Unit,
    onBlur: () -> Unit,
    onPress: () -> Unit = {}
) {
    val fieldState = remember(key) { mutableStateOf(TextFieldValue(text, TextRange(text.length))) }
    var field by fieldState
    // The text this field last took from the journal. Compared during composition, not in an effect: an
    // effect runs a frame later with a stale `text` and would revert keystrokes typed in between (dropped
    // characters) and collapse the selection. Our own edits arrive here already applied to the field.
    val synced = remember(key) { arrayOf(text) }
    if (text != synced[0]) {
        synced[0] = text
        if (field.text != text) field = TextFieldValue(text, TextRange(text.length))
    }
    val press by rememberUpdatedState(onPress)
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val fieldCoordinates = remember { arrayOfNulls<LayoutCoordinates>(1) }
    val focusedAt = remember { longArrayOf(0L) }
    val focus = remember(key) { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    var focused by remember { mutableStateOf(false) }
    val density = LocalDensity.current
    val bodyStyle = NoteType.body.copy(color = LumoPalette.Label)
    val context = LocalContext.current

    // Only a new request focuses: an editor composed later (a day switch back to today) inherits the
    // last count and must not raise the keyboard unasked (QA Q43).
    val composedWith = remember { intArrayOf(focusRequest) }
    LaunchedEffect(focusRequest) {
        if (focusRequest > 0 && focusRequest != composedWith[0]) {
            field = field.copy(selection = TextRange(field.text.length))
            focus.requestFocus(); keyboard?.show()
        }
        composedWith[0] = focusRequest
    }

    fun commit(updated: TextFieldValue) {
        // Page editors may split a paste. Keep this field (and focus) on the bounded slice
        // containing the caret. The journal's unsplit input retains its original IME composition.
        val edit = updated.toEdit()
        val slice = onSliceEdit?.invoke(edit)
        val field = if (slice != null && slice != edit) slice.toValue() else updated
        fieldState.value = field
        if (slice == null) onTextChange(updated.text)
        onSlash(slashQueryAt(field))
    }

    val visualTransformation = remember(density, focused) { JournalTransformation(density, hideEmptyMarkers = !focused) }
    val decorations = visualTransformation.decorations(field.text)
    var peek by remember { mutableStateOf<String?>(null) }
    peek?.let { url -> LinkPeek(url) { peek = null } }
    // The link under the finger (JournalLinks: a page chip always opens; a web link only while not editing).
    val linkAt by rememberUpdatedState<(Offset) -> String?> { position ->
        layout?.charAt(position)?.let { JournalLinks.target(decorations, it, editing = focused) }
    }

    // Double-tap selects a word through the field's own long-press path, so the result is the native
    // one: word selection, both handles (drag to extend), and the Cut/Copy/Paste toolbar.
    val selectWordAt by rememberUpdatedState<(Offset) -> Unit> { position ->
        val coordinates = fieldCoordinates[0]?.takeIf { it.isAttached }
        if (coordinates != null) scope.launch {
            onSlash(null)
            // When the first tap also focused the field, let the keyboard finish opening first; a press
            // during that relayout selects the word but leaves the field showing only its caret handle.
            delay((focusedAt[0] + 400L - SystemClock.uptimeMillis()).coerceAtLeast(0L))
            pressAndHold(view, coordinates.localToRoot(position))
        }
    }
    val actions = EditorActions(
        indent = { direction ->
            val current = fieldState.value
            commit(JournalParser.indent(current.text, current.selection.start, current.selection.end, direction).toValue())
        },
        setLinePrefix = { prefix -> commit(JournalParser.withLinePrefix(fieldState.value.toEdit(), prefix, toggle = true).toValue()) },
        insert = { insertion ->
            val current = fieldState.value.toEdit()
            val start = minOf(current.selectionStart, current.selectionEnd).coerceIn(0, current.text.length)
            val needsSpace = insertion == "/" && start > 0 && !current.text[start - 1].isWhitespace()
            commit(JournalParser.insertText(current, (if (needsSpace) " " else "") + insertion).toValue())
        },
        applySlash = { command ->
            val stripped = JournalParser.withoutSlashToken(fieldState.value.toEdit())
            val updated = when {
                command.prefix != null -> JournalParser.withLinePrefix(stripped, command.prefix, toggle = false)
                command == SlashCommand.DIVIDER -> JournalParser.insertLine(stripped, "---")
                command == SlashCommand.DATE -> JournalParser.insertText(
                    stripped, "@" + LocalDate.now().format(DateTimeFormatter.ofPattern("MMMM d, yyyy", Locale.getDefault())) + " "
                )
                else -> stripped
            }
            commit(updated.toValue())
        }
    )

    Column(Modifier.fillMaxWidth()) {
        Box(Modifier.fillMaxWidth().padding(vertical = NoteType.blockGap).observePress { press() }) {
            if (hint != null && field.text.isEmpty()) Text(hint, style = bodyStyle.copy(color = LumoPalette.Label3))
            LumoTextFields.BasicTextField(
                value = field,
                onValueChange = { next ->
                    // Tapping a checkbox glyph ticks it (Notion behaviour) instead of just moving the caret.
                    if (next.text == field.text && next.selection.collapsed && next.selection != field.selection) {
                        JournalParser.toggledCheckbox(next.text, next.selection.start)?.let { toggled ->
                            commit(TextFieldValue(toggled, field.selection)); return@BasicTextField
                        }
                    }
                    val continuation = JournalParser.continueListOnEnter(field.text, next.text, next.selection.start)
                    val updated = continuation?.toValue() ?: next
                    if (updated.text == field.text) { fieldState.value = updated; onSlash(slashQueryAt(updated)); return@BasicTextField }
                    commit(updated)
                },
                modifier = Modifier.fillMaxWidth()
                    .onGloballyPositioned { fieldCoordinates[0] = it }
                    // Links first: a link press is consumed here, before double-tap or the field can see it.
                    .pointerInput(Unit) { detectLinkTap({ linkAt(it) }, onPeek = { url -> if (NoteBody.pageId(url) == null) peek = url }) { openNoteLink(context, it) } }
                    .pointerInput(Unit) { detectDoubleTap { selectWordAt(it) } }
                    .focusRequester(focus)
                    .onFocusChanged {
                        if (it.isFocused && !focused) { focusedAt[0] = SystemClock.uptimeMillis(); onFocus(actions) }
                        if (!it.isFocused && focused) onBlur()
                        focused = it.isFocused
                    }
                    .drawBehind {
                        val result = layout ?: return@drawBehind
                        if (result.lineCount == 0) return@drawBehind
                        val last = (result.layoutInput.text.length - 1).coerceAtLeast(0)
                        decorations.forEach { range ->
                            val first = result.getLineForOffset(range.start.coerceIn(0, last))
                            val final = result.getLineForOffset((range.end - 1).coerceIn(0, last))
                            val top = result.getLineTop(first)
                            val bottom = result.getLineBottom(final)
                            when (range.style) {
                                JournalStyle.RULE -> {
                                    val y = (top + bottom) / 2f
                                    drawLine(LumoPalette.Separator, Offset(0f, y), Offset(size.width, y), 1f) // 1 px
                                }
                                JournalStyle.QUOTE -> drawRect(LumoPalette.Label3, Offset(0f, top + 2.dp.toPx()), Size(3.dp.toPx(), bottom - top - 4.dp.toPx()))
                                JournalStyle.CALLOUT -> drawRoundRect(
                                    LumoPalette.TintFill, Offset(0f, top), Size(size.width, bottom - top), CornerRadius(8.dp.toPx())
                                )
                                else -> Unit
                            }
                        }
                    },
                textStyle = bodyStyle,
                visualTransformation = visualTransformation,
                onTextLayout = { layout = it }
            )
        }
        // Bare URL lines get their preview card under the run, once the run is not being edited
        // (so typing a URL never fetches partial addresses).
        if (!focused) LinkPreviews.bareUrls(field.text).forEach { LinkCard(it) }
    }
}

/**
 * Renders Markdown markers as glyphs. Always derived from the text it is handed (cached by that
 * text), so the offset mapping can never disagree with the field and trip Compose's mapping check.
 */
/** [hideEmptyMarkers]: while the run isn't being edited, a list marker with nothing after it isn't drawn (QA Q16). */
private class JournalTransformation(private val density: Density, private val hideEmptyMarkers: Boolean) : VisualTransformation {
    private var cachedSource: String? = null
    private var cached: Pair<JournalRenderedText, AnnotatedString>? = null

    private fun rendered(source: String): Pair<JournalRenderedText, AnnotatedString> {
        cached?.takeIf { cachedSource == source }?.let { return it }
        val rendered = JournalParser.render(source)
        return (rendered to annotate(rendered)).also { cachedSource = source; cached = it }
    }

    /** Ranges drawn behind the text (rules, quote bars, callout boxes) and tappable links, transformed offsets. */
    fun decorations(source: String): List<JournalStyleRange> = rendered(source).first.styles.filter {
        it.style == JournalStyle.RULE || it.style == JournalStyle.QUOTE || it.style == JournalStyle.CALLOUT || it.style == JournalStyle.LINK
    }

    override fun filter(text: AnnotatedString): TransformedText {
        val (rendered, annotated) = rendered(text.text)
        val mapping = object : OffsetMapping {
            override fun originalToTransformed(offset: Int): Int = rendered.originalToTransformed[offset.coerceIn(0, rendered.originalToTransformed.lastIndex)]
            override fun transformedToOriginal(offset: Int): Int = rendered.transformedToOriginal[offset.coerceIn(0, rendered.transformedToOriginal.lastIndex)]
        }
        return TransformedText(annotated, mapping)
    }

    private fun annotate(rendered: JournalRenderedText): AnnotatedString = annotateJournal(rendered, density, hideEmptyMarkers)
}

/** Reading type for notes (journal + pages): 17 sp body on a 26 sp line, per the reading-comfort spec (DES-6). */
internal object NoteType {
    // DES-6 reading comfort (docs/DESIGN_TOKENS.md, Notes): body 17/26 with the body tracking.
    val body = LumoType.body.copy(lineHeight = 26.sp)
    val h1 = SpanStyle(fontSize = 24.sp, fontWeight = FontWeight.SemiBold)
    val h2 = SpanStyle(fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
    val h3 = SpanStyle(fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
    /** Heading line heights (1.5× / 1.5× / body): the extra leading sits above the text, so a heading binds to what follows. */
    fun headingLine(depth: Int) = when (depth) { 1 -> 36.sp; 2 -> 30.sp; else -> body.lineHeight }
    /** An empty line between paragraphs: half a body line, not a full one (and never the cramped 10 sp). */
    val paragraphGap = 13.sp
    /** Rules: 1 px separator with 16 dp above and below. */
    val ruleMargin = 16.dp
    /** Bullets and numbers indent 22 dp per level; wrapped lines hang past the marker. */
    val listIndent = 22.dp
    val markerWidth = 16.dp
    val quoteInset = 14.dp
    val blockGap = LumoSpace.small / 2 // above and below each block: 12 dp between blocks

    // Notes layout tokens (DES-4): one gutter, reading width and bottom clearance for the journal and pages.
    val gutter = 20.dp
    val readingWidth = 640.dp
    val bottomClearance = 96.dp
    val editorMinHeight = 160.dp
    /** Glyphs inline with caption/footnote text (favicons, month chip, "has a page"); actionable glyphs use LumoSpace.iconRow. */
    val glyphSmall = 16.dp
}

/** Styles a rendered run: shared by the editor and the read-only renderers (toggles, table cells). */
internal fun annotateJournal(rendered: JournalRenderedText, density: Density, hideEmptyMarkers: Boolean = false): AnnotatedString {
    val builder = AnnotatedString.Builder(rendered.text)
    rendered.styles.forEach { range ->
        if (range.start >= range.end || range.end > rendered.text.length) return@forEach
        // QA Q16: an imported empty list item ("- " with nothing after it) shows no stray bullet outside editing.
        // Styling only (transparent, same width): the text, offsets and layout are unchanged.
        if (hideEmptyMarkers && range.style in MARKERS && emptyAfter(rendered.text, range.end)) {
            builder.addStyle(SpanStyle(color = Color.Transparent), range.start, range.end)
            return@forEach
        }
        val span = when (range.style) {
            JournalStyle.HEADING -> when (range.depth) { 1 -> NoteType.h1; 2 -> NoteType.h2; else -> NoteType.h3 }
            JournalStyle.HUMAN_DATE -> SpanStyle(color = LumoPalette.Tint)
            JournalStyle.BULLET -> SpanStyle(color = LumoPalette.Label2)
            JournalStyle.NUMBER -> SpanStyle(color = LumoPalette.Label)
            JournalStyle.CHECKBOX -> SpanStyle(fontSize = LumoType.title2.fontSize, color = LumoPalette.Tint)
            JournalStyle.BOLD -> SpanStyle(fontWeight = FontWeight.SemiBold)
            JournalStyle.RULE -> SpanStyle(fontSize = 1.sp, color = Color.Transparent)
            JournalStyle.QUOTE -> SpanStyle(color = LumoPalette.Label2)
            JournalStyle.CALLOUT -> SpanStyle(color = LumoPalette.Label)
            JournalStyle.LINK -> if (NoteBody.pageId(range.url.orEmpty()) != null) {
                SpanStyle(color = LumoPalette.Label, background = LumoPalette.Group, fontWeight = FontWeight.Medium) // page chip
            } else SpanStyle(color = LumoPalette.Tint, textDecoration = TextDecoration.Underline)
            JournalStyle.EQUATION -> SpanStyle(fontFamily = FontFamily.Monospace, fontSize = 14.sp, background = LumoPalette.Group)
            JournalStyle.LIST, JournalStyle.BLANK -> null
        }
        if (span != null) builder.addStyle(span, range.start, range.end)
        when (range.style) {
            JournalStyle.LIST -> {
                // Hanging indent: wrapped lines align under the text, past the bullet/number/box.
                val first = with(density) { (NoteType.listIndent * range.depth).toSp() }
                val rest = with(density) { (NoteType.listIndent * range.depth + NoteType.markerWidth).toSp() }
                builder.addStyle(ParagraphStyle(textIndent = TextIndent(first, rest)), range.start, range.end)
            }
            JournalStyle.QUOTE, JournalStyle.CALLOUT -> {
                val inset = with(density) { NoteType.quoteInset.toSp() }
                builder.addStyle(ParagraphStyle(textIndent = TextIndent(inset, inset)), range.start, range.end)
            }
            JournalStyle.BLANK -> builder.addStyle(ParagraphStyle(lineHeight = NoteType.paragraphGap), range.start, range.end)
            JournalStyle.HEADING -> builder.addStyle(
                ParagraphStyle(
                    lineHeight = NoteType.headingLine(range.depth),
                    lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Bottom, LineHeightStyle.Trim.None)
                ),
                range.start, range.end
            )
            // The rule's paragraph is its two margins; the line is drawn at its centre (drawBehind).
            JournalStyle.RULE -> builder.addStyle(
                ParagraphStyle(lineHeight = with(density) { (NoteType.ruleMargin * 2).toSp() }), range.start, range.end
            )
            else -> Unit
        }
    }
    return builder.toAnnotatedString()
}

private val MARKERS = setOf(JournalStyle.BULLET, JournalStyle.NUMBER, JournalStyle.CHECKBOX)

/** Nothing but spaces (or a checkbox's closing chars) between [from] and the end of its line. */
private fun emptyAfter(text: String, from: Int): Boolean {
    val end = text.indexOf('\n', from).let { if (it < 0) text.length else it }
    return text.substring(from, end).trim(' ', '\u00A0', ']', '[').isEmpty()
}

/** Opens a link from a note: Lumo pages go to the page route, everything else to the system. */
internal fun openNoteLink(context: android.content.Context, url: String) {
    val page = NoteBody.pageId(url)
    if (page != null) { LumoBus.publish("page.open", "id" to page); return }
    runCatching {
        context.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

/**
 * The "/" menu, docked flush on the keyboard toolbar like Notion's: one row per block type, at most
 * five visible (the rest scroll), filtered by what follows the slash.
 */
@Composable
internal fun SlashMenu(query: String, allowed: (SlashCommand) -> Boolean = { true }, onPick: (SlashCommand) -> Unit) {
    val commands = SlashCommand.filtered(query).filter(allowed)
    if (commands.isEmpty()) return
    Column(
        Modifier.fillMaxWidth().background(LumoPalette.Elevated)
            .heightIn(max = SLASH_ROW * 5).verticalScroll(rememberScrollState())
    ) {
        commands.forEach { command ->
            Row(
                Modifier.fillMaxWidth().height(SLASH_ROW).clickable { onPick(command) }.padding(horizontal = LumoSpace.inset),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(Modifier.size(36.dp).clip(RoundedCornerShape(LumoRadii.insetGroup)).background(LumoPalette.Group), contentAlignment = Alignment.Center) {
                    Icon(command.icon, null, tint = LumoPalette.Label2, modifier = Modifier.size(LumoSpace.iconRow))
                }
                Text(command.label, style = LumoType.body, color = LumoPalette.Label, modifier = Modifier.padding(start = LumoSpace.small))
            }
        }
    }
}

private val SLASH_ROW = LumoSpace.actionHeight

@Composable
internal fun KeyboardToolbar(
    onBlocks: () -> Unit,
    onChecklist: () -> Unit,
    onBullet: () -> Unit,
    onIndent: () -> Unit,
    onOutdent: () -> Unit,
    onMic: (() -> Unit)?,
    onHide: () -> Unit
) {
    Column(Modifier.fillMaxWidth().background(LumoPalette.Elevated)) {
        Box(Modifier.fillMaxWidth().height(LumoSpace.hairline).background(LumoPalette.Separator))
        Row(Modifier.fillMaxWidth().height(LumoSpace.rowHeight), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                ToolbarIcon(NoteIcons.add, "Add block", onBlocks)
                ToolbarIcon(NoteIcons.checkbox, "To-do", onChecklist)
                ToolbarIcon(NoteIcons.bullets, "Bulleted list", onBullet)
                ToolbarIcon(NoteIcons.indent, "Indent", onIndent)
                ToolbarIcon(NoteIcons.outdent, "Outdent", onOutdent)
                onMic?.let { ToolbarIcon(LumoIcons.mic, "Voice note", it) }
            }
            Box(Modifier.width(LumoSpace.hairline).height(LumoSpace.iconTile).background(LumoPalette.Separator))
            ToolbarIcon(NoteIcons.keyboardHide, "Hide keyboard", onHide)
        }
    }
}

@Composable
private fun ToolbarIcon(icon: ImageVector, label: String, onClick: () -> Unit) {
    Box(Modifier.size(LumoSpace.rowHeight).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
        Icon(icon, label, tint = LumoPalette.Label2, modifier = Modifier.size(LumoSpace.iconRow))
    }
}
