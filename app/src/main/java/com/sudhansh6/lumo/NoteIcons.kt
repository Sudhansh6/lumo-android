package com.sudhansh6.lumo

import androidx.compose.ui.graphics.vector.ImageVector

/**
 * The editor's glyphs that [LumoIcons] doesn't carry, drawn with the same helper (24dp grid, 1.75dp round
 * stroke), so Notes never mixes filled Material icons with the stroke set.
 */
internal object NoteIcons {
    val text: ImageVector by lazy {
        lumoStrokeVector("note-text") { strokeLine(5f, 7f, 19f, 7f); strokeLine(5f, 12f, 19f, 12f); strokeLine(5f, 17f, 14f, 17f) }
    }
    val checkbox: ImageVector by lazy {
        lumoStrokeVector("note-checkbox") {
            strokeRoundRect(5f, 5f, 19f, 19f, 3f)
            moveTo(8.5f, 12f); lineTo(11f, 14.5f); lineTo(15.5f, 9.5f)
        }
    }
    val heading: ImageVector by lazy {
        lumoStrokeVector("note-heading") { strokeLine(7f, 5f, 7f, 19f); strokeLine(17f, 5f, 17f, 19f); strokeLine(7f, 12f, 17f, 12f) }
    }
    val bullets: ImageVector by lazy {
        lumoStrokeVector("note-bullets") {
            listOf(7f, 12f, 17f).forEach { y -> strokeCircle(5.5f, y, 1f); strokeLine(9f, y, 19f, y) }
        }
    }
    val numbered: ImageVector by lazy {
        lumoStrokeVector("note-numbered") {
            moveTo(5f, 6f); lineTo(6.5f, 5f); lineTo(6.5f, 10f)
            moveTo(5f, 14.5f); lineTo(8f, 14.5f); lineTo(5f, 19f); lineTo(8f, 19f)
            strokeLine(11f, 7.5f, 19f, 7.5f); strokeLine(11f, 16.5f, 19f, 16.5f)
        }
    }
    val divider: ImageVector by lazy { lumoStrokeVector("note-divider") { strokeLine(4f, 12f, 20f, 12f) } }
    val add: ImageVector by lazy { lumoStrokeVector("note-add") { strokeLine(12f, 5f, 12f, 19f); strokeLine(5f, 12f, 19f, 12f) } }
    val keyboardHide: ImageVector by lazy {
        lumoStrokeVector("note-keyboard-hide") {
            strokeRoundRect(3f, 4f, 21f, 14f, 2.5f)
            strokeLine(7f, 9f, 17f, 9f)
            moveTo(9f, 17.5f); lineTo(12f, 20f); lineTo(15f, 17.5f)
        }
    }
    val indent: ImageVector by lazy {
        lumoStrokeVector("note-indent") {
            strokeLine(4f, 6f, 20f, 6f); strokeLine(11f, 12f, 20f, 12f); strokeLine(4f, 18f, 20f, 18f)
            moveTo(5f, 9f); lineTo(8f, 12f); lineTo(5f, 15f)
        }
    }
    val outdent: ImageVector by lazy {
        lumoStrokeVector("note-outdent") {
            strokeLine(4f, 6f, 20f, 6f); strokeLine(11f, 12f, 20f, 12f); strokeLine(4f, 18f, 20f, 18f)
            moveTo(8f, 9f); lineTo(5f, 12f); lineTo(8f, 15f)
        }
    }
    val back: ImageVector by lazy { lumoStrokeVector("note-back") { moveTo(15f, 5f); lineTo(8f, 12f); lineTo(15f, 19f) } }
    val up: ImageVector by lazy { lumoStrokeVector("note-up") { moveTo(5f, 15f); lineTo(12f, 8f); lineTo(19f, 15f) } }
    val unfold: ImageVector by lazy {
        lumoStrokeVector("note-unfold") { moveTo(8f, 9f); lineTo(12f, 5f); lineTo(16f, 9f); moveTo(8f, 15f); lineTo(12f, 19f); lineTo(16f, 15f) }
    }

    /** For tests: every glyph, by name. */
    internal val all: List<Pair<String, ImageVector>> by lazy {
        listOf("text" to text, "checkbox" to checkbox, "heading" to heading, "bullets" to bullets, "numbered" to numbered,
            "divider" to divider, "add" to add, "keyboardHide" to keyboardHide, "indent" to indent, "outdent" to outdent, "back" to back, "up" to up, "unfold" to unfold)
    }
}
