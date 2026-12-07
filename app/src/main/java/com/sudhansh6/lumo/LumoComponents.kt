package com.sudhansh6.lumo

import android.animation.ValueAnimator
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp

/** Shared v2 Compose components. Surfaces keep ownership of their state, routing, and motion. */
object LumoComponents {
    enum class CardVariant { Default, Tinted, Hero }
    enum class PillVariant { Primary, Secondary, Quiet }
    enum class AiDotSize(val diameter: Dp, val cssToken: String) {
        Inline(LumoSpace.aiDotInline, "inline"),
        Card(LumoSpace.aiDotCard, "card"),
        Presence(LumoSpace.aiDotPresence, "presence")
    }

    @Composable
    fun InsetGroup(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
        Surface(modifier = modifier.fillMaxWidth(), shape = RoundedCornerShape(LumoRadii.insetGroup), color = LumoPalette.Group) {
            Column(content = content)
        }
    }

    /** One accessible list row; separators stay inside the group and begin at the text column. */
    @Composable
    fun ListRow(
        title: String,
        modifier: Modifier = Modifier,
        subtitle: String? = null,
        leadingIcon: ImageVector? = null,
        trailingValue: String? = null,
        trailingColor: Color? = null,
        chevron: Boolean = false,
        trailing: (@Composable RowScope.() -> Unit)? = null,
        onClick: (() -> Unit)? = null,
        divider: Boolean = false,
        enabled: Boolean = true,
        horizontalPadding: Dp = LumoSpace.inset,
        titleColor: Color = LumoPalette.Label
    ) {
        val dividerInset = if (leadingIcon == null) horizontalPadding else horizontalPadding + LumoSpace.iconRow + LumoSpace.small
        val row = @Composable {
            Row(
                Modifier.fillMaxWidth().heightIn(min = LumoSpace.rowHeight)
                    .padding(horizontal = horizontalPadding, vertical = LumoSpace.small),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(LumoSpace.small)
            ) {
                if (leadingIcon != null) Icon(leadingIcon, contentDescription = null, modifier = Modifier.size(LumoSpace.iconRow), tint = LumoPalette.Label2)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(LumoSpace.tight)) {
                    Text(title, style = LumoType.body, color = if (enabled) titleColor else LumoPalette.Label3)
                    if (subtitle != null) Text(subtitle, style = LumoType.footnote, color = LumoPalette.Label2)
                }
                when {
                    trailing != null -> trailing.invoke(this)
                    trailingValue != null -> Text(trailingValue, Modifier.widthIn(max = LumoSpace.trailingValueMaxWidth), style = LumoType.subhead, color = trailingColor ?: if (onClick != null) LumoPalette.Tint else LumoPalette.Label2, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (chevron) Icon(LumoIcons.chevron, contentDescription = null, modifier = Modifier.size(LumoSpace.iconRow), tint = LumoPalette.Label3)
            }
        }
        val rowModifier = modifier.fillMaxWidth().then(if (onClick != null && enabled) Modifier.semantics { role = Role.Button } else Modifier)
        if (onClick != null && enabled) {
            PressSurface(onClick = onClick, shape = RectangleShape, modifier = rowModifier, color = Color.Transparent, contentAlignment = Alignment.CenterStart) { row() }
        } else {
            Box(rowModifier) { row() }
        }
        if (divider) HorizontalDivider(
            modifier = Modifier.padding(start = dividerInset),
            thickness = LumoSpace.hairline,
            color = LumoPalette.Separator
        )
    }

    @Composable
    fun Card(
        variant: CardVariant = CardVariant.Default,
        modifier: Modifier = Modifier,
        content: @Composable ColumnScope.() -> Unit
    ) {
        val color = when (variant) {
            CardVariant.Default -> LumoPalette.Group
            CardVariant.Tinted -> LumoPalette.TintFill
            CardVariant.Hero -> LumoPalette.Elevated
        }
        Surface(modifier = modifier.fillMaxWidth(), shape = RoundedCornerShape(LumoRadii.notificationCard), color = color) {
            Column(Modifier.padding(LumoSpace.inset), content = content)
        }
    }

    @Composable
    fun Chip(label: String, modifier: Modifier = Modifier, icon: ImageVector? = null, selected: Boolean = false) {
        val fill = if (selected) LumoPalette.TintFill else LumoPalette.GroupPressed
        val tint = if (selected) LumoPalette.Tint else LumoPalette.Label2
        Surface(modifier = modifier, shape = CircleShape, color = fill) {
            Row(Modifier.padding(horizontal = LumoSpace.small, vertical = LumoSpace.tight), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(LumoSpace.tight)) {
                if (icon != null) Icon(icon, contentDescription = null, modifier = Modifier.size(LumoSpace.iconRow), tint = tint)
                Text(label, style = LumoType.caption, color = tint, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }

    @Composable
    fun FilterChip(label: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, icon: ImageVector? = null) {
        PressSurface(
            onClick = onClick,
            shape = CircleShape,
            modifier = modifier.heightIn(min = LumoSpace.rowHeight).semantics { this.selected = selected },
            color = if (selected) LumoPalette.TintFill else LumoPalette.GroupPressed,
            contentAlignment = Alignment.Center
        ) {
            Row(Modifier.padding(horizontal = LumoSpace.small), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(LumoSpace.tight)) {
                if (icon != null) Icon(icon, contentDescription = null, modifier = Modifier.size(LumoSpace.iconRow), tint = if (selected) LumoPalette.Tint else LumoPalette.Label2)
                Text(label, style = LumoType.caption, color = if (selected) LumoPalette.Tint else LumoPalette.Label2, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }

    /** The separator is attached to the following phrase, so FlowRow never strands it at line end. */
    @OptIn(ExperimentalLayoutApi::class)
    @Composable
    fun StatusPhrase(icon: ImageVector, phrases: List<String>, modifier: Modifier = Modifier) {
        Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
            Icon(icon, contentDescription = null, modifier = Modifier.padding(top = LumoSpace.tight).size(LumoSpace.iconRow), tint = LumoPalette.Label2)
            Spacer(Modifier.width(LumoSpace.compact))
            FlowRow(
                Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(LumoSpace.compact),
                verticalArrangement = Arrangement.spacedBy(LumoSpace.tight)
            ) {
                phrases.filter(String::isNotBlank).forEachIndexed { index, phrase ->
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(LumoSpace.tight)) {
                        if (index > 0) Text("·", style = LumoType.subhead, color = LumoPalette.Label3)
                        Text(phrase, style = LumoType.subhead, color = LumoPalette.Label2, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }

    @Composable
    fun PillButton(
        label: String,
        variant: PillVariant,
        onClick: () -> Unit,
        modifier: Modifier = Modifier,
        leadingIcon: ImageVector? = null,
        enabled: Boolean = true
    ) {
        val fill = when (variant) {
            PillVariant.Primary -> LumoPalette.Tint
            PillVariant.Secondary -> LumoPalette.TintFill
            PillVariant.Quiet -> Color.Transparent
        }
        val tint = when {
            !enabled -> LumoPalette.Label3
            variant == PillVariant.Primary -> LumoPalette.Canvas
            variant == PillVariant.Secondary -> LumoPalette.Tint
            else -> LumoPalette.Tint
        }
        val content: @Composable RowScope.() -> Unit = {
            if (leadingIcon != null) Icon(leadingIcon, contentDescription = null, modifier = Modifier.size(LumoSpace.iconRow), tint = tint)
            Text(label, style = LumoType.headline, color = tint, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (enabled) {
            PressSurface(onClick = onClick, shape = CircleShape, modifier = modifier.heightIn(min = LumoSpace.actionHeight), color = fill, contentAlignment = Alignment.Center) {
                Row(Modifier.padding(horizontal = LumoSpace.inset), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(LumoSpace.compact), content = content)
            }
        } else {
            Surface(modifier = modifier.heightIn(min = LumoSpace.actionHeight), shape = CircleShape, color = fill.copy(alpha = 0.38f)) {
                Row(Modifier.padding(horizontal = LumoSpace.inset), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(LumoSpace.compact), content = content)
            }
        }
    }

    @Composable
    fun SectionHeader(title: String, modifier: Modifier = Modifier) {
        Text(title, modifier = modifier, style = LumoType.sectionHeader, color = LumoPalette.Label3)
    }

    /** The Lumo logo's orb (white core, pale-yellow body, soft edge) marking AI-generated or AI-acting content. Motion is transform/opacity only. */
    @Composable
    fun AiDot(
        modifier: Modifier = Modifier,
        label: String = "AI-generated",
        size: AiDotSize = AiDotSize.Inline,
        active: Boolean = false,
        voiceLevel: Float = 0f
    ) {
        // Breathes only while AI is working (or hearing voice). An idle orb is still: an endless idle loop redrew the
        // whole window ~25 fps on the S9 and made every tap lag.
        val motionEnabled = (active || voiceLevel > 0f) && ValueAnimator.areAnimatorsEnabled() && LocalPageActive.current
        val phase = if (!motionEnabled) null else {
            val transition = rememberInfiniteTransition(label = "lumo-ai-orb")
            transition.animateFloat(
                initialValue = 0f,
                targetValue = 1f,
                animationSpec = infiniteRepeatable(
                    animation = tween(LumoMotion.aiOrbCycleMs / 2, easing = LumoMotion.aiOrbEasing),
                    repeatMode = RepeatMode.Reverse
                ),
                label = "lumo-ai-orb-phase"
            )
        }
        val maximumScale = if (active) LumoMotion.aiOrbActiveScale else LumoMotion.aiOrbIdleScale
        Box(
            modifier.size(size.diameter)
                .graphicsLayer {
                    val progress = phase?.value?.let { maxOf(it, voiceLevel.coerceIn(0f, 1f)) } ?: 0f
                    val scale = 1f + (maximumScale - 1f) * progress
                    scaleX = scale
                    scaleY = scale
                    alpha = if (!motionEnabled) 1f else if (active) 0.9f + 0.1f * progress else 0.85f + 0.15f * progress
                }
                .drawBehind {
                    val radius = this.size.minDimension / 2f
                    drawCircle(
                        brush = Brush.radialGradient(
                            0f to lerp(LumoPalette.AiLemon, Color.White, 0.8f),
                            0.5f to lerp(LumoPalette.AiLemon, Color.White, 0.4f),
                            0.76f to LumoPalette.AiLemon,
                            0.86f to LumoPalette.AiLemon.copy(alpha = 0.45f),
                            1f to Color.Transparent,
                            center = center,
                            radius = radius
                        ),
                        radius = radius
                    )
                }
                .semantics { contentDescription = label }
        )
    }

    @Composable
    fun EmptyState(title: String, detail: String? = null, modifier: Modifier = Modifier, icon: ImageVector? = null) {
        Box(modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(LumoSpace.compact)) {
                if (icon != null) Icon(icon, contentDescription = null, modifier = Modifier.size(LumoSpace.iconTile), tint = LumoPalette.Label3)
                Text(title, style = LumoType.title2, color = LumoPalette.Label, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                if (detail != null) Text(detail, style = LumoType.subhead, color = LumoPalette.Label2, maxLines = 3, overflow = TextOverflow.Ellipsis, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            }
        }
    }

    @Composable
    fun ProgressLine(progress: Float, modifier: Modifier = Modifier) {
        val fraction = progress.coerceIn(0f, 1f)
        Canvas(modifier.fillMaxWidth().heightIn(min = LumoSpace.hairline)) {
            val y = size.height / 2f
            val width = size.height.coerceAtLeast(1f)
            drawLine(LumoPalette.GroupPressed, Offset(0f, y), Offset(size.width, y), width, StrokeCap.Round)
            if (fraction > 0f) drawLine(LumoPalette.Tint, Offset(0f, y), Offset(size.width * fraction, y), width, StrokeCap.Round)
        }
    }

    @Composable
    fun Stat(value: String, caption: String, modifier: Modifier = Modifier) {
        Column(modifier, verticalArrangement = Arrangement.spacedBy(LumoSpace.tight)) {
            Text(value, style = LumoType.title1.copy(fontFeatureSettings = "tnum"), color = LumoPalette.Label, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(caption, style = LumoType.footnote, color = LumoPalette.Label2, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }

    /** Typed card chrome only; card data and actions remain in the owning surface. */
    @Composable
    fun TypedCard(
        header: @Composable ColumnScope.() -> Unit,
        rows: @Composable ColumnScope.() -> Unit,
        modifier: Modifier = Modifier,
        footer: (@Composable ColumnScope.() -> Unit)? = null,
        primaryAction: (@Composable () -> Unit)? = null
    ) {
        Card(CardVariant.Hero, modifier) {
            Column(verticalArrangement = Arrangement.spacedBy(LumoSpace.compact)) {
                header()
                rows()
                footer?.invoke(this)
                if (primaryAction != null) Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) { primaryAction() }
            }
        }
    }

    /** Surface scaffold only: the owner supplies scrim, drag state, dismissal, and sheet motion. */
    @Composable
    fun Sheet(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
        Surface(
            modifier = modifier.fillMaxWidth(),
            shape = RoundedCornerShape(topStart = LumoRadii.sheet, topEnd = LumoRadii.sheet),
            color = LumoPalette.Elevated
        ) { Column(Modifier.padding(horizontal = LumoSpace.inset, vertical = LumoSpace.small), content = content) }
    }

    /** Existing IME/inset implementation is the single owner; this wrapper re-exports it here. */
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
        imeAction: androidx.compose.ui.text.input.ImeAction = androidx.compose.ui.text.input.ImeAction.Send,
        focusRequester: androidx.compose.ui.focus.FocusRequester? = null,
        maxLines: Int = 5
    ) {
        com.sudhansh6.lumo.DockedInput(value, onValueChange, onSubmit, placeholder, modifier, state, leading, trailing, imeAction, focusRequester, maxLines)
    }
}
