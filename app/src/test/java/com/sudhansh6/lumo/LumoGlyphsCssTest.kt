package com.sudhansh6.lumo

import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathNode
import androidx.compose.ui.graphics.vector.VectorGroup
import androidx.compose.ui.graphics.vector.VectorPath
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Home's GenUI glyphs come from A2's LumoIcons (one source of truth). assets/genui/lumo-glyphs.css is generated from
 * the vectors below; this test fails when it drifts and writes the regenerated file to build/lumo-glyphs.css to copy over.
 * Home glyph names with no LumoIcons equivalent yet keep glyphs.css (Material Rounded) until A2 adds them.
 */
class LumoGlyphsCssTest {
    private val home: Map<String, ImageVector> = linkedMapOf(
        "flight" to LumoIcons.flight, "car" to LumoIcons.ride, "event" to LumoIcons.calendar,
        "delivery" to LumoIcons.packageBox, "note" to LumoIcons.note, "link" to LumoIcons.link,
        "purchase" to LumoIcons.payment, "food" to LumoIcons.food, "reading" to LumoIcons.page,
        "schedule" to LumoIcons.timer, "chevron" to LumoIcons.chevron, "mic" to LumoIcons.mic,
        "project" to LumoIcons.space
    )

    private fun css(): String = buildString {
        append("/* Generated from LumoIcons (A2) by LumoGlyphsCssTest: 24 grid, 1.75 stroke, round caps and joins. Do not edit. */\n")
        home.forEach { (name, icon) ->
            append(".g-$name{--g:url(\"data:image/svg+xml;utf8,<svg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 24 24' fill='none' ")
            append("stroke='black' stroke-width='${LumoIcons.StrokeWidthDp}' stroke-linecap='round' stroke-linejoin='round'>")
            paths(icon.root).forEach { append("<path d='$it'/>") }
            append("</svg>\")}\n")
        }
    }

    private fun paths(group: VectorGroup): List<String> = group.flatMap { node ->
        when (node) {
            is VectorGroup -> paths(node)
            is VectorPath -> listOf(node.pathData.joinToString(" ", transform = ::svg))
        }
    }

    private fun n(v: Float): String = if (v == v.toInt().toFloat()) v.toInt().toString() else "%.3f".format(java.util.Locale.ROOT, v).trimEnd('0').trimEnd('.')

    private fun svg(p: PathNode): String = when (p) {
        is PathNode.MoveTo -> "M${n(p.x)} ${n(p.y)}"
        is PathNode.RelativeMoveTo -> "m${n(p.dx)} ${n(p.dy)}"
        is PathNode.LineTo -> "L${n(p.x)} ${n(p.y)}"
        is PathNode.RelativeLineTo -> "l${n(p.dx)} ${n(p.dy)}"
        is PathNode.HorizontalTo -> "H${n(p.x)}"
        is PathNode.RelativeHorizontalTo -> "h${n(p.dx)}"
        is PathNode.VerticalTo -> "V${n(p.y)}"
        is PathNode.RelativeVerticalTo -> "v${n(p.dy)}"
        is PathNode.CurveTo -> "C${n(p.x1)} ${n(p.y1)} ${n(p.x2)} ${n(p.y2)} ${n(p.x3)} ${n(p.y3)}"
        is PathNode.RelativeCurveTo -> "c${n(p.dx1)} ${n(p.dy1)} ${n(p.dx2)} ${n(p.dy2)} ${n(p.dx3)} ${n(p.dy3)}"
        is PathNode.ReflectiveCurveTo -> "S${n(p.x1)} ${n(p.y1)} ${n(p.x2)} ${n(p.y2)}"
        is PathNode.RelativeReflectiveCurveTo -> "s${n(p.dx1)} ${n(p.dy1)} ${n(p.dx2)} ${n(p.dy2)}"
        is PathNode.QuadTo -> "Q${n(p.x1)} ${n(p.y1)} ${n(p.x2)} ${n(p.y2)}"
        is PathNode.RelativeQuadTo -> "q${n(p.dx1)} ${n(p.dy1)} ${n(p.dx2)} ${n(p.dy2)}"
        is PathNode.ReflectiveQuadTo -> "T${n(p.x)} ${n(p.y)}"
        is PathNode.RelativeReflectiveQuadTo -> "t${n(p.dx)} ${n(p.dy)}"
        is PathNode.ArcTo -> "A${n(p.horizontalEllipseRadius)} ${n(p.verticalEllipseRadius)} ${n(p.theta)} ${if (p.isMoreThanHalf) 1 else 0} ${if (p.isPositiveArc) 1 else 0} ${n(p.arcStartX)} ${n(p.arcStartY)}"
        is PathNode.RelativeArcTo -> "a${n(p.horizontalEllipseRadius)} ${n(p.verticalEllipseRadius)} ${n(p.theta)} ${if (p.isMoreThanHalf) 1 else 0} ${if (p.isPositiveArc) 1 else 0} ${n(p.arcStartDx)} ${n(p.arcStartDy)}"
        PathNode.Close -> "Z"
    }

    @Test fun homeGlyphsAreGeneratedFromLumoIcons() {
        val file = listOf(File("src/main/assets/genui/lumo-glyphs.css"), File("app/src/main/assets/genui/lumo-glyphs.css")).first { it.parentFile.isDirectory }
        val expected = css()
        val actual = file.takeIf(File::isFile)?.readText()
        if (actual != expected) File(if (file.path.startsWith("app/")) "app/build" else "build", "lumo-glyphs.css").apply { parentFile?.mkdirs() }.writeText(expected)
        assertEquals("lumo-glyphs.css drifted from LumoIcons; copy build/lumo-glyphs.css over it", expected, actual)
    }

    @Test fun everyMappedGlyphExistsInHomesCatalog() {
        val material = File(listOf("src/main/assets/genui/glyphs.css", "app/src/main/assets/genui/glyphs.css").first { File(it).isFile }).readText()
        home.keys.forEach { assertTrue("unknown Home glyph $it", material.contains(".g-$it{")) }
    }
}
