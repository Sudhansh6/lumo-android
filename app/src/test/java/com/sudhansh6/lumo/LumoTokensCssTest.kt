package com.sudhansh6.lumo

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.isSpecified
import java.io.File
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * GenUI's design tokens come from A2's LumoTheme (one source of truth): assets/genui/lumo-tokens.css is generated from
 * LumoPalette, LumoSpace, LumoRadii, LumoMotion and LumoType below; this test fails when it drifts and writes the regenerated file
 * to build/lumo-tokens.css to copy over. It also checks any handwritten components.css :root colours against LumoPalette.
 */
class LumoTokensCssTest {
    private fun colors(s: LumoScheme) = linkedMapOf(
        "canvas" to s.canvas, "group" to s.group, "groupPressed" to s.groupPressed,
        "elevated" to s.elevated, "separator" to s.separator, "label" to s.label,
        "label2" to s.label.copy(alpha = 0.62f), "label3" to s.label.copy(alpha = 0.38f), "tint" to s.tint,
        "tintFill" to s.tint.copy(alpha = s.tintFillAlpha), "lilac" to s.lilac, "ai-lemon" to s.aiLemon,
        "amber" to s.amber, "danger" to s.danger
    )
    private val colors = colors(LumoPalette.DarkScheme)
    private val sizes = linkedMapOf(
        "space-tight" to LumoSpace.tight, "space-compact" to LumoSpace.compact, "space-small" to LumoSpace.small,
        "inset" to LumoSpace.inset, "section" to LumoSpace.section, "header-gap" to LumoSpace.headerToGroup,
        "row-height" to LumoSpace.rowHeight, "icon-row" to LumoSpace.iconRow, "icon-tile" to LumoSpace.iconTile,
        "ai-dot-inline" to LumoSpace.aiDotInline, "ai-dot-card" to LumoSpace.aiDotCard, "ai-dot-presence" to LumoSpace.aiDotPresence,
        "radius-group" to LumoRadii.insetGroup, "radius-card" to LumoRadii.notificationCard,
        "radius-tile" to LumoRadii.controlTile, "radius-sheet" to LumoRadii.sheet, "radius-pill" to LumoRadii.pill
    )
    private val types = linkedMapOf(
        "large-title" to LumoType.largeTitle, "page-title" to LumoType.pageTitle, "title1" to LumoType.title1, "title2" to LumoType.title2,
        "headline" to LumoType.headline, "body" to LumoType.body, "callout" to LumoType.callout, "subhead" to LumoType.subhead,
        "footnote" to LumoType.footnote, "caption" to LumoType.caption, "section-header" to LumoType.sectionHeader
    )

    private fun n(v: Float) = if (v == v.toInt().toFloat()) v.toInt().toString()
        else "%.2f".format(Locale.ROOT, v).trimEnd('0').trimEnd('.').replace(Regex("^(-?)0\\."), "$1.")

    internal fun css(color: Color): String {
        val r = Math.round(color.red * 255); val g = Math.round(color.green * 255); val b = Math.round(color.blue * 255)
        return if (color.alpha >= 1f) "#%02X%02X%02X".format(r, g, b) else "rgba($r,$g,$b,${n(color.alpha)})"
    }

    private fun px(d: Dp) = "${n(d.value)}px"

    private fun font(t: TextStyle): String {
        val family = if (t.fontFamily == LumoType.largeTitle.fontFamily) "Fraunces,serif" else "Manrope,sans-serif"
        return "${t.fontWeight?.weight ?: 400} ${n(t.fontSize.value)}px/${n(t.lineHeight.value)}px $family"
    }

    private fun track(t: TextStyle) = if (t.letterSpacing.isSpecified) "${n(t.letterSpacing.value)}px" else "0"

    private fun generated(): String = buildString {
        append("/* Generated from A2's LumoTheme by LumoTokensCssTest. Do not edit. Use with `font:var(--type-X);letter-spacing:var(--track-X)`. */\n")
        append(":root{")
        colors.forEach { (k, v) -> append("--$k:${css(v)};") }
        sizes.forEach { (k, v) -> append("--$k:${px(v)};") }
        append("--target:44px;") // DESIGN_TOKENS: touch targets ≥ 44 dp
        append("--ai-orb-cycle:${LumoMotion.aiOrbCycleMs}ms;")
        append("--ai-orb-half-cycle:${LumoMotion.aiOrbCycleMs / 2}ms;")
        append("--ai-orb-idle-scale:${n(LumoMotion.aiOrbIdleScale)};--ai-orb-active-scale:${n(LumoMotion.aiOrbActiveScale)};")
        types.forEach { (k, t) -> append("--type-$k:${font(t)};--track-$k:${track(t)};") }
        append("}\n")
        // R17: the light scheme; the shell sets data-theme from the phone's dark mode.
        append(":root[data-theme=light]{")
        colors(LumoPalette.LightScheme).forEach { (k, v) -> append("--$k:${css(v)};") }
        append("}\n")
    }

    private fun asset(name: String) = listOf("src/main/assets/genui/$name", "app/src/main/assets/genui/$name").map(::File).first { it.parentFile.isDirectory }

    @Test fun tokensAreGeneratedFromLumoTheme() {
        val file = asset("lumo-tokens.css")
        val expected = generated()
        val actual = file.takeIf(File::isFile)?.readText()
        if (actual != expected) File(if (file.path.startsWith("app/")) "app/build" else "build", "lumo-tokens.css").apply { parentFile?.mkdirs() }.writeText(expected)
        assertEquals("lumo-tokens.css drifted from LumoTheme; copy build/lumo-tokens.css over it", expected, actual)
    }

    @Test fun componentsRootColoursMatchLumoPalette() {
        val root = asset("components.css").readText().let { it.substring(it.indexOf(":root{"), it.indexOf('}', it.indexOf(":root{"))) }
        colors.forEach { (k, v) ->
            val declared = Regex("--${Regex.escape(k)}:([^;]+);").find(root)?.groupValues?.get(1) ?: return@forEach
            assertEquals("--$k", css(v).lowercase(Locale.ROOT), declared.lowercase(Locale.ROOT))
        }
        assertFalse("AI lemon comes from generated lumo-tokens.css, not a duplicate components.css token", root.contains("--ai-lemon:") || root.contains("--ai-accent:"))
    }
}
