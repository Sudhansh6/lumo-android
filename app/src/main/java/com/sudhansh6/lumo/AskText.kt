package com.sudhansh6.lumo

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.ParagraphStyle
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextIndent
import androidx.compose.ui.unit.sp

/**
 * R32: an answer's light structure. Blank lines separate paragraphs, "- " or "* " lines are bullets with a
 * hanging indent, and **bold** is bold. Anything else (headings, tables) stays as the plain text it is.
 */
internal object AskText {
    private val bullet = Regex("""^\s*(?:[-*•]|\d+[.)])\s+""")
    private val bold = Regex("""\*\*(.+?)\*\*""")

    fun format(text: String): AnnotatedString = buildAnnotatedString {
        val blocks = text.trim().split(Regex("""\n\s*\n""")).map(String::trim).filter(String::isNotEmpty)
        blocks.forEachIndexed { b, block ->
            val lines = block.lines().map(String::trimEnd).filter(String::isNotBlank)
            lines.forEachIndexed { i, line ->
                val item = bullet.find(line)
                val ordered = item?.value?.trim()?.firstOrNull()?.isDigit() == true
                if (i > 0) append("\n") else if (b > 0) append("\n\n")
                val indent = if (item != null) TextIndent(firstLine = 0.sp, restLine = 16.sp) else TextIndent.None
                withStyle(ParagraphStyle(textIndent = indent)) {
                    if (item != null) append(if (ordered) item.value.trim() + " " else "•  ")
                    inline(if (item != null) line.substring(item.range.last + 1) else line)
                }
            }
        }
    }

    private fun AnnotatedString.Builder.inline(line: String) {
        var at = 0
        bold.findAll(line).forEach { m ->
            append(line.substring(at, m.range.first))
            pushStyle(SpanStyle(fontWeight = FontWeight.SemiBold)); append(m.groupValues[1]); pop()
            at = m.range.last + 1
        }
        append(line.substring(at))
    }
}
