package com.sudhansh6.lumo

import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** One colour scheme: every Lumo colour, Compose and HTML (lumo-tokens.css is generated from these). */
internal class LumoScheme(
    val canvas: Color, val canvasGlow: Color, val group: Color, val groupPressed: Color, val elevated: Color,
    val separator: Color, val label: Color, val tint: Color, val tintFillAlpha: Float, val lilac: Color,
    val aiLemon: Color, val amber: Color, val danger: Color, val scrim: Color,
)

internal object LumoPalette {
    val DarkScheme = LumoScheme(
        canvas = Color(0xFF0B0E0D), canvasGlow = Color(0xFF1B2A23), group = Color(0xFF151A18), groupPressed = Color(0xFF1C2320),
        elevated = Color(0xFF1B2120), separator = Color.White.copy(alpha = 0.08f), label = Color(0xFFF2F1EC),
        tint = Color(0xFF9FD4AE), tintFillAlpha = 0.18f, lilac = Color(0xFFC4B9E8), aiLemon = Color(0xFFF7E282),
        amber = Color(0xFFE8C089), danger = Color(0xFFEE8B80), scrim = Color.Black.copy(alpha = 0.55f),
    )
    /** R17: the same roles on a warm paper canvas; green and the yellow dot darken just enough to read on it. */
    val LightScheme = LumoScheme(
        canvas = Color(0xFFF4F3EE), canvasGlow = Color(0xFFDCE9DF), group = Color(0xFFFFFFFF), groupPressed = Color(0xFFECEBE5),
        elevated = Color(0xFFFFFFFF), separator = Color.Black.copy(alpha = 0.08f), label = Color(0xFF1B1F1D),
        tint = Color(0xFF2E7D4F), tintFillAlpha = 0.14f, lilac = Color(0xFF6B58B0), aiLemon = Color(0xFFE2C23E),
        amber = Color(0xFFA8681E), danger = Color(0xFFC0453A), scrim = Color.Black.copy(alpha = 0.2f),
    )

    /** Settings › Display › Appearance: follow the phone, or always light or dark. */
    enum class Appearance(val label: String) { SYSTEM("Follow phone"), LIGHT("Light"), DARK("Dark") }
    private const val PREFS = "lumo.appearance"
    /** Snapshot state, so every screen recomposes when either input flips. */
    var appearance by mutableStateOf(Appearance.SYSTEM)
        private set
    private var phoneDark by mutableStateOf(true)
    val dark: Boolean get() = when (appearance) { Appearance.LIGHT -> false; Appearance.DARK -> true; Appearance.SYSTEM -> phoneDark }
    val scheme: LumoScheme get() = if (dark) DarkScheme else LightScheme

    /** The phone's dark mode (LumoApplication, on start and on every configuration change). */
    fun sync(configuration: android.content.res.Configuration) {
        phoneDark = configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK != android.content.res.Configuration.UI_MODE_NIGHT_NO
    }
    fun load(context: android.content.Context) {
        val saved = context.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE).getString("mode", null)
        appearance = Appearance.entries.firstOrNull { it.name == saved } ?: Appearance.SYSTEM
    }
    fun choose(context: android.content.Context, value: Appearance) {
        appearance = value
        context.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE).edit().putString("mode", value.name).apply()
    }

    val Canvas get() = scheme.canvas
    val CanvasGlow get() = scheme.canvasGlow
    val Group get() = scheme.group
    val GroupPressed get() = scheme.groupPressed
    val Elevated get() = scheme.elevated
    val Separator get() = scheme.separator
    val Label get() = scheme.label
    val Label2 get() = Label.copy(alpha = 0.62f)
    val Label3 get() = Label.copy(alpha = 0.38f)
    val Tint get() = scheme.tint
    val TintFill get() = Tint.copy(alpha = scheme.tintFillAlpha)
    val Lilac get() = scheme.lilac
    /** The Lumo logo's pale-yellow orb (its core fades to white); only the shared AI orb uses it, never text, buttons, or fills. */
    val AiLemon get() = scheme.aiLemon
    val Amber get() = scheme.amber
    val Danger get() = scheme.danger
    val Scrim get() = scheme.scrim

    // Deprecated compatibility aliases remain only while other screens still reference them.
    @Deprecated("Use Canvas", ReplaceWith("LumoPalette.Canvas"))
    val Ink get() = Canvas
    @Deprecated("Use Elevated", ReplaceWith("LumoPalette.Elevated"))
    val InkRaised get() = Elevated
    @Deprecated("Use Group", ReplaceWith("LumoPalette.Group"))
    val Surface get() = Group
    @Deprecated("Use GroupPressed", ReplaceWith("LumoPalette.GroupPressed"))
    val SurfaceSoft get() = GroupPressed
    @Deprecated("Use Label", ReplaceWith("LumoPalette.Label"))
    val Text get() = Label
    @Deprecated("Use Label2", ReplaceWith("LumoPalette.Label2"))
    val TextMuted get() = Label2
    @Deprecated("Use Label3", ReplaceWith("LumoPalette.Label3"))
    val TextQuiet get() = Label3
    @Deprecated("Use Tint", ReplaceWith("LumoPalette.Tint"))
    val Jade get() = Tint
}

internal object LumoRadii {
    val insetGroup = 12.dp
    val notificationCard = 18.dp
    val controlTile = 20.dp
    val sheet = 28.dp
    val pill = 999.dp
}

internal object LumoSpace {
    val tight = 4.dp
    val compact = 8.dp
    val small = 12.dp
    val inset = 16.dp
    val section = 28.dp
    val headerToGroup = 8.dp
    val statusHeight = 32.dp
    val rowHeight = 48.dp
    val appRowHeight = 56.dp
    val searchFieldHeight = 48.dp
    val actionHeight = 52.dp
    val inputBottomMargin = 20.dp
    val iconRow = 22.dp
    val iconTile = 24.dp
    val appIcon = 28.dp
    val hairline = 0.5.dp
    /** Small lilac inference mark; AI orbs use the dedicated sizes below. */
    val inferenceDot = 6.dp
    val aiDotInline = 12.dp
    val aiDotCard = 16.dp
    val aiDotPresence = 28.dp
    val inputLabelWidth = 112.dp
    val trailingValueMaxWidth = 144.dp
    val dialogMaxHeight = 420.dp
}

internal object LumoMotion {
    val contentEasing: Easing = FastOutSlowInEasing
    val aiOrbEasing: Easing = androidx.compose.animation.core.CubicBezierEasing(0.42f, 0f, 0.58f, 1f)
    const val aiOrbCycleMs = 2_400
    const val aiOrbIdleScale = 1.06f
    const val aiOrbActiveScale = 1.14f
    const val contentFadeMs = 220
    val contentOffset = 8.dp
    const val pressMs = 90
    const val pressScale = 0.97f
    const val sheetDampingRatio = 0.86f
    const val sheetStiffness = 380f
    val flingVelocityDpPerSecond = 1200.dp
}

/**
 * Both bundled fonts are variable (Fraunces defaults to wght 900, Manrope to wght 200), so each
 * declared weight sets the wght axis explicitly; otherwise every role renders at the default instance
 * (or a faux bold of it).
 */
@OptIn(ExperimentalTextApi::class)
private fun variableFont(resId: Int, weight: FontWeight) =
    Font(resId, weight, variationSettings = FontVariation.Settings(FontVariation.weight(weight.weight)))

private val LumoDisplay = FontFamily(listOf(FontWeight.Normal, FontWeight.Medium).map { variableFont(R.font.fraunces, it) })
private val LumoText = FontFamily(
    listOf(FontWeight.Normal, FontWeight.Medium, FontWeight.SemiBold, FontWeight.Bold).map { variableFont(R.font.manrope, it) }
)

internal object LumoType {
    /** Page titles (Notes): Manrope, like Notion's page title. Proposed for DESIGN_TOKENS v2 type roles. */
    val pageTitle = TextStyle(fontFamily = LumoText, fontWeight = FontWeight.SemiBold, fontSize = 30.sp, lineHeight = 36.sp, letterSpacing = (-0.4).sp)
    val largeTitle = TextStyle(fontFamily = LumoDisplay, fontWeight = FontWeight.Normal, fontSize = 34.sp, lineHeight = 41.sp, letterSpacing = (-0.4).sp)
    val title1 = TextStyle(fontFamily = LumoDisplay, fontWeight = FontWeight.Medium, fontSize = 26.sp, lineHeight = 32.sp, letterSpacing = (-0.2).sp)
    val title2 = TextStyle(fontFamily = LumoText, fontWeight = FontWeight.SemiBold, fontSize = 20.sp, lineHeight = 25.sp, letterSpacing = (-0.2).sp)
    val headline = TextStyle(fontFamily = LumoText, fontWeight = FontWeight.SemiBold, fontSize = 17.sp, lineHeight = 22.sp, letterSpacing = (-0.2).sp)
    val body = TextStyle(fontFamily = LumoText, fontWeight = FontWeight.Normal, fontSize = 17.sp, lineHeight = 24.sp, letterSpacing = (-0.2).sp)
    val callout = TextStyle(fontFamily = LumoText, fontWeight = FontWeight.Normal, fontSize = 16.sp, lineHeight = 21.sp, letterSpacing = (-0.1).sp)
    val subhead = TextStyle(fontFamily = LumoText, fontWeight = FontWeight.Normal, fontSize = 15.sp, lineHeight = 20.sp, letterSpacing = (-0.1).sp)
    val footnote = TextStyle(fontFamily = LumoText, fontWeight = FontWeight.Normal, fontSize = 13.sp, lineHeight = 18.sp)
    val caption = TextStyle(fontFamily = LumoText, fontWeight = FontWeight.Medium, fontSize = 12.sp, lineHeight = 16.sp)
    val sectionHeader = TextStyle(fontFamily = LumoText, fontWeight = FontWeight.Medium, fontSize = 13.sp, lineHeight = 18.sp)
    val statusRow = TextStyle(fontFamily = LumoText, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, lineHeight = 20.sp, fontFeatureSettings = "tnum")
    /** PATTERNS §4 Lock: the huge statusRow-tabular clock (proposed DESIGN_TOKENS role). */
    // The clock face (largeTitle's Fraunces) at the lock size: one clock font on lock, Home and NC.
    val lockClock = TextStyle(fontFamily = LumoDisplay, fontWeight = FontWeight.Normal, fontSize = 96.sp, lineHeight = 104.sp, letterSpacing = (-2).sp, fontFeatureSettings = "tnum")
}

/** Read during composition, so it follows [LumoPalette.dark]. */
private fun lumoColors() = (if (LumoPalette.dark) darkColorScheme() else androidx.compose.material3.lightColorScheme()).copy(
    primary = LumoPalette.Tint,
    onPrimary = LumoPalette.Canvas,
    primaryContainer = LumoPalette.TintFill,
    onPrimaryContainer = LumoPalette.Label,
    secondary = LumoPalette.Lilac,
    onSecondary = LumoPalette.Canvas,
    tertiary = LumoPalette.Amber,
    background = LumoPalette.Canvas,
    surface = LumoPalette.Group,
    surfaceVariant = LumoPalette.Elevated,
    onBackground = LumoPalette.Label,
    onSurface = LumoPalette.Label,
    onSurfaceVariant = LumoPalette.Label2,
    outline = LumoPalette.Separator,
    error = LumoPalette.Danger
)

private val LumoTypography = Typography(
    displayLarge = LumoType.largeTitle,
    displayMedium = LumoType.title1,
    displaySmall = LumoType.title2,
    headlineLarge = LumoType.headline,
    headlineMedium = LumoType.body,
    headlineSmall = LumoType.callout,
    titleLarge = LumoType.subhead,
    titleMedium = LumoType.footnote,
    titleSmall = LumoType.caption,
    bodyLarge = LumoType.body,
    bodyMedium = LumoType.subhead,
    bodySmall = LumoType.footnote,
    labelLarge = LumoType.caption,
    labelMedium = LumoType.sectionHeader,
    labelSmall = LumoType.caption
)

private val LumoTextSelectionColors = TextSelectionColors(
    handleColor = LumoPalette.Tint,
    backgroundColor = LumoPalette.Tint.copy(alpha = 0.32f)
)

private val LumoShapes = Shapes(
    extraSmall = androidx.compose.foundation.shape.RoundedCornerShape(LumoRadii.insetGroup),
    small = androidx.compose.foundation.shape.RoundedCornerShape(LumoRadii.insetGroup),
    medium = androidx.compose.foundation.shape.RoundedCornerShape(LumoRadii.notificationCard),
    large = androidx.compose.foundation.shape.RoundedCornerShape(LumoRadii.controlTile),
    extraLarge = androidx.compose.foundation.shape.RoundedCornerShape(LumoRadii.sheet)
)

@Composable
fun LumoTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = lumoColors(), typography = LumoTypography, shapes = LumoShapes) {
        CompositionLocalProvider(LocalTextSelectionColors provides LumoTextSelectionColors, content = content)
    }
}
