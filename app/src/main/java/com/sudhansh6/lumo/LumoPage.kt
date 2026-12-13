package com.sudhansh6.lumo

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.add
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.mandatorySystemGestures
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/**
 * Every page's one row under the shell header (which stays on every page and is the only big header):
 * back arrow, the page [title] in title2, then [actions] at the right (History, ⋮, Reset). Pushed pages
 * (Settings and its pages, Sources, Lumo's mind, Apps, Activity, Focus, the Controls editor) pass [onBack]:
 * the arrow and the system Back gesture/key both call it, returning to the previous page. A page never draws
 * its own back control or registers its own page-level Back; handlers for things inside the page (a sheet, a
 * draft) compose after this bar, so they take Back first while they're up. Pager pages (Ask) pass null.
 */
@Composable
internal fun PageBar(onBack: (() -> Unit)?, modifier: Modifier = Modifier, title: String? = null, actions: @Composable RowScope.() -> Unit = {}) {
    if (onBack != null) BackHandler(enabled = LocalPageActive.current, onBack = onBack)
    Row(
        modifier.fillMaxWidth().heightIn(min = LumoSpace.rowHeight)
            .padding(start = if (onBack == null) LumoSpace.inset else LumoSpace.tight, end = LumoSpace.tight),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (onBack != null) PressSurface(onClick = onBack, shape = CircleShape, color = Color.Transparent, modifier = Modifier.size(LumoSpace.rowHeight), contentAlignment = Alignment.Center) {
            Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back", modifier = Modifier.size(LumoSpace.iconTile), tint = LumoPalette.Label)
        }
        Text(title.orEmpty(), Modifier.weight(1f).padding(start = if (onBack == null) 0.dp else LumoSpace.tight).semantics { heading() },
            style = LumoType.title2, color = LumoPalette.Label, maxLines = 1, overflow = TextOverflow.Ellipsis)
        actions()
    }
}

/**
 * The standard pushed page: [PageBar] with its [title], then its one [subtitle] status line and [content]
 * at the list inset, ending with breathing room above the navigation bar. [scroll] false
 * hands scrolling to the content (a LazyColumn with `Modifier.weight(1f)` and [pageBottomPadding]).
 * Edge-to-edge pages (a web page, the Controls editor) use [PageBar] directly.
 */
@Composable
internal fun LumoPage(
    title: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    scroll: Boolean = true,
    actions: @Composable RowScope.() -> Unit = {},
    content: @Composable ColumnScope.() -> Unit
) {
    Column(modifier.fillMaxSize()) {
        PageBar(onBack, title = title, actions = actions)
        Column(
            Modifier.weight(1f).fillMaxWidth().then(if (scroll) Modifier.verticalScroll(rememberScrollState()) else Modifier)
                .padding(horizontal = LumoSpace.inset),
            verticalArrangement = Arrangement.spacedBy(LumoSpace.section)
        ) {
            if (subtitle != null) Text(subtitle, style = LumoType.subhead, color = LumoPalette.Label2)
            content()
            // Breathing room above the bottom edge, the same on every page.
            if (scroll) Spacer(Modifier.windowInsetsBottomHeight(BottomEdge))
        }
    }
}

/** The same bottom breathing room for a page whose content scrolls itself ([LumoPage] `scroll = false`). */
@Composable
internal fun pageBottomPadding(): PaddingValues = BottomEdge.add(WindowInsets(bottom = LumoSpace.section)).asPaddingValues()

/**
 * The bottom edge that content and inputs clear: the navigation bar, or, while Lumo hides it (immersive),
 * the home/back gesture strip that stays (32 dp on the S9). `navigationBars` alone is 0 then, which left
 * the panels' last row inside the gesture strip.
 */
internal val BottomEdge: WindowInsets
    @Composable get() = WindowInsets.navigationBars.union(WindowInsets.mandatorySystemGestures).only(WindowInsetsSides.Bottom)
