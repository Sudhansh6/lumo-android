package com.sudhansh6.lumo

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.webkit.MimeTypeMap
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** A structural block, read-only (media embeds render through JournalMedia). */
@Composable
internal fun NoteBlockView(block: NoteBlock, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().padding(vertical = NoteType.blockGap)) {
        when (block) {
            is NoteBlock.Image -> ImageBlock(block)
            is NoteBlock.FileLink -> Chip(LumoIcons.file, block.name) { context -> openNoteFile(context, block.path) }
            is NoteBlock.PageLink -> PagePreview(block)
            is NoteBlock.Table -> TableBlock(block)
            is NoteBlock.Toggle -> ToggleBlock(block)
            // A saved Ask card shows as the card, not its program.
            is NoteBlock.Code -> if (block.language == "openui") OpenUiSurface(block.text) else CodeBlock(block)
            is NoteBlock.Media -> Chip(LumoIcons.file, block.embed.path.substringAfterLast('/')) { context ->
                openNoteFile(context, block.embed.path)
            }
        }
    }
}

/** Read-only rendering of a body (toggle contents): the same text styles and blocks as the editor. */
@Composable
internal fun ReadOnlyBody(lines: List<String>) {
    Column(Modifier.fillMaxWidth()) {
        NoteBody.parts(lines).forEach { part ->
            when (part) {
                is BodyPart.Text -> if (part.text.isNotEmpty()) {
                    ReadOnlyText(part.text)
                    LinkPreviews.bareUrls(part.text).forEach { LinkCard(it) }
                }
                is BodyPart.Block -> NoteBlockView(part.span.block)
            }
        }
    }
}

/** Styled, read-only text whose links open on tap. */
@Composable
internal fun ReadOnlyText(source: String, modifier: Modifier = Modifier, maxLines: Int = Int.MAX_VALUE) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val rendered = remember(source) { JournalParser.render(source) }
    val annotated = remember(rendered, density) { annotateJournal(rendered, density, hideEmptyMarkers = true) }
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    var peek by remember { mutableStateOf<String?>(null) }
    fun linkAt(position: Offset): String? {
        val offset = layout?.getOffsetForPosition(position) ?: return null
        return rendered.styles.firstOrNull { it.style == JournalStyle.LINK && offset >= it.start && offset < it.end }?.url
    }
    peek?.let { url -> LinkPeek(url) { peek = null } }
    Text(
        annotated,
        modifier.pointerInput(rendered) {
            detectTapGestures(
                onTap = { position -> linkAt(position)?.let { openNoteLink(context, it) } },
                onLongPress = { position -> linkAt(position)?.takeIf { NoteBody.pageId(it) == null }?.let { peek = it } }
            )
        },
        style = NoteType.body.copy(color = LumoPalette.Label),
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
        onTextLayout = { layout = it }
    )
}

@Composable
/** A file or link in a note body: the shared chip (A2's LumoComponents), opening on tap. */
private fun Chip(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: (Context) -> Unit) {
    val context = LocalContext.current
    LumoComponents.FilterChip(label, selected = false, onClick = { onClick(context) }, icon = icon)
}

@Composable
private fun ToggleBlock(block: NoteBlock.Toggle) {
    var open by remember { mutableStateOf(false) }
    val angle by animateFloatAsState(if (open) 90f else 0f, label = "toggle")
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(LumoRadii.insetGroup)).clickable { open = !open }.heightIn(min = LumoSpace.rowHeight),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(LumoIcons.chevron, if (open) "Collapse" else "Expand", tint = LumoPalette.Label2, modifier = Modifier.size(LumoSpace.iconRow).rotate(angle))
            Box(Modifier.padding(start = LumoSpace.tight).weight(1f)) { ReadOnlyText(block.summary.ifBlank { "Toggle" }) }
        }
        AnimatedVisibility(open) {
            Box(Modifier.padding(start = 26.dp)) { ReadOnlyBody(block.lines) }
        }
    }
}

@Composable
private fun CodeBlock(block: NoteBlock.Code) {
    Box(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(LumoRadii.insetGroup)).background(LumoPalette.Group)
            .horizontalScroll(rememberScrollState()).padding(LumoSpace.small)
    ) {
        Text(block.text, style = NoteType.body.copy(fontFamily = FontFamily.Monospace, fontSize = 13.sp, lineHeight = 20.sp), color = LumoPalette.Label, softWrap = false)
    }
}

/** A GFM table as a grid that scrolls sideways; columns size to their longest cell (clamped). */
@Composable
private fun TableBlock(block: NoteBlock.Table) {
    val columns = block.rows.maxOfOrNull { it.size } ?: 0
    if (columns == 0) return
    val widths = (0 until columns).map { column ->
        val longest = block.rows.maxOf { it.getOrNull(column).orEmpty().length }
        (longest * 8 + 24).coerceIn(80, 240).dp
    }
    Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(LumoRadii.insetGroup)).background(LumoPalette.Group).horizontalScroll(rememberScrollState())) {
        Column {
            block.rows.forEachIndexed { index, row ->
                Row(if (index == 0) Modifier.background(LumoPalette.Elevated) else Modifier) {
                    widths.forEachIndexed { column, width ->
                        Box(Modifier.width(width).padding(horizontal = LumoSpace.compact, vertical = 6.dp)) {
                            val cell = row.getOrNull(column).orEmpty()
                            if (index == 0) Text(cell, style = NoteType.body.copy(fontWeight = FontWeight.SemiBold, fontSize = 14.sp), color = LumoPalette.Label2, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            else ReadOnlyText(cell, maxLines = 4)
                        }
                    }
                }
                if (index < block.rows.lastIndex) Box(Modifier.width(widths.fold(0.dp) { a, b -> a + b }).heightIn(min = LumoSpace.hairline).background(LumoPalette.Separator))
            }
        }
    }
}

@Composable
private fun ImageBlock(block: NoteBlock.Image) {
    val context = LocalContext.current
    val bitmap by produceState<Bitmap?>(null, block.path) {
        value = withContext(Dispatchers.IO) { noteFile(context, block.path)?.let { decodeSampled(it, 1440) } }
    }
    var zoomed by remember { mutableStateOf(false) }
    val image = bitmap
    if (image == null) {
        Chip(LumoIcons.file, block.alt.ifBlank { block.path.substringAfterLast('/') }) { openNoteFile(it, block.path) }
        return
    }
    Image(
        image.asImageBitmap(), block.alt,
        Modifier.fillMaxWidth().aspectRatio(image.width.toFloat() / image.height.coerceAtLeast(1)).clip(RoundedCornerShape(LumoRadii.insetGroup))
            .clickable { zoomed = true },
        contentScale = ContentScale.Fit
    )
    if (zoomed) Dialog(onDismissRequest = { zoomed = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        var scale by remember { mutableFloatStateOf(1f) }
        var pan by remember { mutableStateOf(Offset.Zero) }
        Box(
            Modifier.fillMaxSize().background(Color.Black)
                .pointerInput(Unit) {
                    detectTransformGestures { _, panChange, zoom, _ ->
                        scale = (scale * zoom).coerceIn(1f, 5f)
                        pan = if (scale == 1f) Offset.Zero else pan + panChange
                    }
                }
                .pointerInput(Unit) { detectTapGestures(onTap = { zoomed = false }, onDoubleTap = { scale = if (scale > 1f) 1f else 2.5f; pan = Offset.Zero }) },
            contentAlignment = Alignment.Center
        ) {
            Image(
                image.asImageBitmap(), block.alt,
                Modifier.fillMaxWidth().graphicsLayer { scaleX = scale; scaleY = scale; translationX = pan.x; translationY = pan.y },
                contentScale = ContentScale.Fit
            )
        }
    }
}

/** A media path from a note, resolved inside filesDir/notes only. */
internal fun noteFile(context: Context, path: String): File? = runCatching {
    val root = File(context.filesDir, "notes").canonicalFile
    File(root, path).canonicalFile.takeIf { it.path.startsWith(root.path + File.separator) && it.isFile }
}.getOrNull()

private fun decodeSampled(file: File, maxSide: Int): Bitmap? = runCatching {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path, bounds)
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxSide) sample *= 2
    BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
}.getOrNull()

/** "Open with" for a file in a note. */
internal fun openNoteFile(context: Context, path: String) {
    val file = noteFile(context, path) ?: return
    runCatching {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(file.extension.lowercase()) ?: "*/*"
        val view = Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        context.startActivity(Intent.createChooser(view, file.name).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

/**
 * A link's preview card (bookmark): title, description, favicon + site, og:image thumbnail. Loading,
 * a failed fetch, or previews turned off all show the icon + domain chip instead, never a broken box.
 */
@Composable
internal fun LinkCard(url: String, modifier: Modifier = Modifier) {
    if (!LocalPageNetworkPreviews.current) {
        // A local-only page never contacts a link destination just because the page or a peek opened.
        Box(modifier) { Chip(LumoIcons.link, LinkPreviews.domain(url)) { openNoteLink(it, url) } }
        return
    }
    val context = LocalContext.current
    val preview by produceState<LinkPreview?>(LinkPreviews.cached(context, url), url) {
        value = withContext(Dispatchers.IO) { if (LinkPreviews.enabled(context)) LinkPreviews.load(context, url) else null }
    }
    val card = preview?.takeIf { it.ok && LinkPreviews.enabled(context) }
    Box(modifier.fillMaxWidth().padding(vertical = NoteType.blockGap)) {
        if (card == null) {
            Chip(LumoIcons.link, LinkPreviews.domain(url)) { openNoteLink(it, url) }
            return@Box
        }
        val thumb by produceState<Bitmap?>(null, url, card.fetchedAt) {
            value = withContext(Dispatchers.IO) { LinkPreviews.thumbnail(context, url).takeIf(File::isFile)?.let { decodeSampled(it, 480) } }
        }
        val icon by produceState<Bitmap?>(null, url, card.fetchedAt) {
            value = withContext(Dispatchers.IO) { LinkPreviews.favicon(context, url).takeIf(File::isFile)?.let { decodeSampled(it, 64) } }
        }
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(LumoRadii.insetGroup)).background(LumoPalette.Group)
                .clickable { openNoteLink(context, url) }.heightIn(min = 72.dp)
        ) {
            Column(Modifier.weight(1f).padding(LumoSpace.small)) {
                if (card.title.isNotBlank()) Text(card.title, style = NoteType.body.copy(fontWeight = FontWeight.SemiBold, fontSize = 15.sp, lineHeight = 20.sp), color = LumoPalette.Label, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (card.description.isNotBlank()) Text(card.description, Modifier.padding(top = 2.dp), style = LumoType.footnote, color = LumoPalette.Label2, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    val favicon = icon
                    if (favicon != null) Image(favicon.asImageBitmap(), null, Modifier.size(NoteType.glyphSmall).clip(RoundedCornerShape(3.dp)))
                    else Icon(LumoIcons.link, null, tint = LumoPalette.Label3, modifier = Modifier.size(NoteType.glyphSmall))
                    Text(card.siteName.ifBlank { LinkPreviews.domain(url) }, Modifier.padding(start = 6.dp), style = LumoType.caption, color = LumoPalette.Label3, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            thumb?.let { image ->
                Image(image.asImageBitmap(), null, Modifier.width(96.dp).aspectRatio(1f, matchHeightConstraintsFirst = true).heightIn(min = 72.dp, max = 112.dp), contentScale = ContentScale.Crop)
            }
        }
    }
}

/** Long-press peek of a link: the same card, over the page. */
@Composable
internal fun LinkPeek(url: String, onDismiss: () -> Unit) {
    Dialog(onDismissRequest = onDismiss) {
        Column(Modifier.clip(RoundedCornerShape(LumoRadii.notificationCard)).background(LumoPalette.Elevated).padding(LumoSpace.small)) {
            LinkCard(url)
            Text(url, Modifier.padding(horizontal = LumoSpace.tight, vertical = LumoSpace.compact), style = LumoType.caption, color = LumoPalette.Label3, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}


/** What an inline page preview shows; [missing] = the link points at no stored page. */
internal data class PagePreviewInfo(val icon: String?, val title: String, val excerpt: String, val children: Int, val missing: Boolean)

internal fun pagePreviewInfo(context: Context, block: NoteBlock.PageLink, tree: NotePageTree? = null): PagePreviewInfo {
    val page = runCatching { NoteStore.page(context, block.id) }.getOrNull()
        ?: return NotePageTree.iconAndTitle(block.title).let { (icon, title) -> PagePreviewInfo(icon, title, "", 0, missing = true) }
    val (icon, title) = NotePageTree.iconAndTitle(page.title.ifBlank { block.title })
    val children = (tree?.takeIf { it.rootId == page.space } ?: NoteStore.navigationTree(context, page.space)).childCount(page.id)
    return PagePreviewInfo(icon, title, NoteText.excerpt(page.body), children, missing = false)
}

/**
 * A page linked from a day or page body, shown as an inline page (Notion): its icon, title, first
 * line and child-page count; tap opens it in the page route. Never a raw link.
 */
@Composable
private fun PagePreview(block: NoteBlock.PageLink) {
    val context = LocalContext.current
    val fallback = remember(block) { NotePageTree.iconAndTitle(block.title).let { (icon, title) -> PagePreviewInfo(icon, title, "", 0, missing = false) } }
    val tree = LocalPageTree.current
    val info by produceState(fallback, block.id, tree) { value = withContext(Dispatchers.IO) { pagePreviewInfo(context, block, tree) } }
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(LumoRadii.insetGroup)).background(LumoPalette.Group)
            .clickable(enabled = !info.missing) { LumoBus.publish("page.open", "id" to block.id) }
            .heightIn(min = 52.dp).padding(horizontal = LumoSpace.small, vertical = LumoSpace.compact),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(28.dp), contentAlignment = Alignment.Center) {
            val icon = info.icon
            if (icon != null) Text(icon, fontSize = 18.sp)
            else Icon(LumoIcons.page, null, tint = LumoPalette.Label2, modifier = Modifier.size(LumoSpace.iconRow))
        }
        Column(Modifier.weight(1f).padding(start = LumoSpace.compact)) {
            Text(
                info.title, style = NoteType.body.copy(fontWeight = FontWeight.Medium),
                color = if (info.missing) LumoPalette.Label3 else LumoPalette.Label, maxLines = 1, overflow = TextOverflow.Ellipsis
            )
            val second = if (info.missing) "Page not found" else info.excerpt
            if (second.isNotBlank()) Text(second, style = LumoType.footnote, color = LumoPalette.Label3, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (info.children > 0) Text(
            if (info.children == 1) "1 page" else "${info.children} pages",
            Modifier.padding(start = LumoSpace.compact), style = LumoType.caption, color = LumoPalette.Label3
        )
        if (!info.missing) Icon(LumoIcons.chevron, null, tint = LumoPalette.Label3, modifier = Modifier.size(LumoSpace.iconRow))
    }
}
