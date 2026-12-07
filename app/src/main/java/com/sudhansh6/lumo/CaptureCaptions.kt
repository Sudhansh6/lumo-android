package com.sudhansh6.lumo

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity

/** A small rolling window over the shared live transcript. New wrapped lines enter at the bottom. */
@Composable
internal fun CaptureCaptions(text: String, modifier: Modifier = Modifier, lines: Int = 3) {
    if (text.isBlank()) return
    val tail = captionTail(text)
    val scroll = rememberScrollState()
    val style = LumoType.body
    val height = with(LocalDensity.current) { style.lineHeight.toDp() } * lines
    LaunchedEffect(tail) {
        snapshotFlow { scroll.maxValue }.collect { if (it != Int.MAX_VALUE) scroll.scrollTo(it) }
    }
    Text(tail, modifier.fillMaxWidth().heightIn(max = height).verticalScroll(scroll), style = style, color = LumoPalette.Label)
}

// Bound text layout during long takes without splitting a surrogate pair at the cutoff.
internal fun captionTail(text: String): String {
    var start = (text.length - 2048).coerceAtLeast(0)
    if (start > 0 && text[start].isLowSurrogate()) start++
    return text.substring(start)
}
