package com.sudhansh6.lumo

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import com.sudhansh6.lumo.LumoComponents.PillVariant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.withContext

/**
 * Ask's native card renderer on the shared LumoComponents chrome (TypedCard, ListRow, PillButton, StatusPhrase,
 * LumoIcons). Same data and rules as HomeRenderer.typed: absent fields aren't drawn, buttons are the user's taps
 * (CardActions), and a long-press on a card or item asks about it in place.
 */
@Composable
internal fun AskCardView(card: AskCard, modifier: Modifier = Modifier) {
    val typed = card.typed
    if (typed != null) return TypedCardView(typed, modifier)
    val context = LocalContext.current
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(LumoSpace.compact)) {
        if (card.header.isNotBlank()) LumoComponents.SectionHeader(card.header, Modifier.padding(horizontal = LumoSpace.inset))
        LumoComponents.InsetGroup {
            card.rows.forEachIndexed { index, row ->
                LumoComponents.ListRow(
                    row.title, subtitle = row.source.ifBlank { null }, chevron = row.uri.isNotBlank(),
                    onClick = row.uri.takeIf(String::isNotBlank)?.let { uri -> { CardActions.open(context, uri) } },
                    divider = index < card.rows.lastIndex
                )
            }
        }
    }
}

@Composable
internal fun TypedCardView(typed: TypedCard, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val card = liveRides(typed)
    val follow = TypedCardViews.follow(card)
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(LumoSpace.tight)) {
        // The Ride card shows its source (which plan it's for) inside; every other kind shows provenance above.
        if (card.source.isNotBlank() && card !is TypedCard.Ride) {
            Text(card.source, Modifier.padding(horizontal = LumoSpace.inset), style = LumoType.footnote, color = LumoPalette.Label2)
        }
        LumoComponents.TypedCard(
            header = { Header(card) },
            rows = { Rows(card) },
            modifier = Modifier.followOnLongPress(follow),
            footer = TypedCardViews.ctas(card).takeIf { it.isNotEmpty() }?.let { ctas -> { CtaRow(ctas) } },
            primaryAction = TypedCardViews.primary(card)?.let { cta -> { LumoComponents.PillButton(cta.label, PillVariant.Primary, { CardActions.run(context, cta) }) } }
        )
    }
}

/** Pure parts of the native renderer: what each kind follows up on, its CTA row, and its one primary action. */
internal object TypedCardViews {
    fun follow(card: TypedCard): String = when (card) {
        is TypedCard.Flight -> "the flight ${card.fromLine} ${card.toLine}"
        is TypedCard.Trip -> card.title
        is TypedCard.ScheduleConflict -> "Calendar conflicts"
        is TypedCard.Ride -> "a ride to ${card.drop}"
        is TypedCard.ProductGrid -> card.title
        is TypedCard.ProductSheet -> card.item.follow
        is TypedCard.Restaurant -> card.name
        is TypedCard.Package -> card.title
        is TypedCard.Bill -> "my bills"
        is TypedCard.RideCompare -> card.header
        is TypedCard.Done -> card.title
    }

    /** Secondary CTAs in the footer row (links or bridge actions only; a CTA with neither is not drawn). */
    fun ctas(card: TypedCard): List<CardCta> = when (card) {
        is TypedCard.Flight -> listOfNotNull(card.open, card.ride)
        is TypedCard.ScheduleConflict -> listOf(card.review)
        is TypedCard.Ride -> card.ctas
        is TypedCard.ProductSheet -> card.item.ctas
        is TypedCard.Restaurant -> card.ctas
        is TypedCard.Package -> card.ctas
        is TypedCard.Bill -> listOf(card.open)
        is TypedCard.RideCompare -> listOfNotNull(card.route)
        is TypedCard.Trip, is TypedCard.ProductGrid, is TypedCard.Done -> emptyList()
    }.filter(::actionable)

    /** The card's one primary pill: Done's Undo-style pill, or RideCompare's cheapest booking. */
    fun primary(card: TypedCard): CardCta? = when (card) {
        is TypedCard.Done -> card.pill
        is TypedCard.RideCompare -> card.primary
        else -> null
    }?.takeIf(::actionable)

    fun actionable(cta: CardCta): Boolean = (cta.uri.isNotBlank() && HomeSpecRules.isSafeUri(cta.uri)) || cta.action.isNotBlank()

    /** Flight columns: (big, small) pairs, as HomeRenderer.typed draws them. */
    fun flightColumns(card: TypedCard.Flight): List<Pair<String, String>> = listOfNotNull(
        card.day?.let { it to "Flight date" },
        (card.departs ?: card.fromCode)?.let { card.departs.orEmpty().ifEmpty { "—" } to (card.fromCode ?: "Departs") },
        (card.arrives ?: card.toCode)?.let { card.arrives.orEmpty().ifEmpty { "—" } to (card.toCode ?: "Arrives") },
        (card.terminal ?: card.gate)?.let { (card.terminal?.let { t -> "Terminal $t" } ?: "—") to (card.gate?.let { g -> "Gate $g" } ?: "") }
    )

    fun icon(card: TypedCard): ImageVector? = when (card) {
        is TypedCard.Flight -> LumoIcons.flight
        is TypedCard.Trip, is TypedCard.ScheduleConflict -> LumoIcons.calendar
        is TypedCard.Ride, is TypedCard.RideCompare -> LumoIcons.ride
        is TypedCard.ProductGrid, is TypedCard.ProductSheet, is TypedCard.Bill -> LumoIcons.payment
        is TypedCard.Restaurant -> LumoIcons.food
        is TypedCard.Package -> LumoIcons.packageBox
        is TypedCard.Done -> LumoIcons.check
    }
}

private fun Modifier.followOnLongPress(text: String): Modifier =
    if (text.isBlank()) this else pointerInput(text) { detectTapGestures(onLongPress = { LumoBus.publish("ask.follow", "text" to text.take(120)) }) }

@Composable
private fun Header(card: TypedCard) {
    val (title, sub) = when (card) {
        is TypedCard.Flight -> card.fromLine to card.toLine
        is TypedCard.Trip -> card.title to card.dayLine
        is TypedCard.ScheduleConflict -> "Calendar conflicts" to card.overlap
        is TypedCard.Ride -> (card.source.ifBlank { "Ride" }) to null
        is TypedCard.ProductGrid -> card.title to null
        is TypedCard.ProductSheet -> card.item.title to listOfNotNull(card.item.store).joinToString().ifBlank { null }
        is TypedCard.Restaurant -> card.name to listOfNotNull(card.cuisine, card.distance).joinToString(" · ").ifBlank { null }
        is TypedCard.Package -> card.title to listOfNotNull(card.steps.getOrNull(card.current), card.carrier, card.detail).joinToString(" · ").ifBlank { null }
        is TypedCard.Bill -> card.title to card.due
        is TypedCard.RideCompare -> card.header to listOfNotNull(card.footer, card.note).joinToString("\n").ifBlank { null }
        is TypedCard.Done -> card.title to card.detail
    }
    Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(LumoSpace.small)) {
        TypedCardViews.icon(card)?.let { Icon(it, contentDescription = null, Modifier.padding(top = LumoSpace.tight).size(LumoSpace.iconRow), tint = LumoPalette.Label2) }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(LumoSpace.tight)) {
            Text(title, style = LumoType.headline, color = LumoPalette.Label, maxLines = 2, overflow = TextOverflow.Ellipsis)
            sub?.takeIf(String::isNotBlank)?.let { Text(it, style = LumoType.subhead, color = LumoPalette.Label2) }
        }
        if (card is TypedCard.Flight) card.flightNo?.let { Text(it, style = LumoType.footnote, color = LumoPalette.Label2) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Rows(card: TypedCard) {
    val context = LocalContext.current
    when (card) {
        is TypedCard.Flight -> {
            val cols = TypedCardViews.flightColumns(card)
            if (cols.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(LumoSpace.inset), verticalArrangement = Arrangement.spacedBy(LumoSpace.small)) {
                cols.forEach { (big, small) -> LumoComponents.Stat(big, small) }
            }
            card.leaveBy?.let { LumoComponents.StatusPhrase(LumoIcons.ride, listOf(it)) }
        }
        is TypedCard.Trip -> ScheduleRows(card.rows)
        is TypedCard.ScheduleConflict -> ScheduleRows(card.rows)
        is TypedCard.Ride -> {
            LumoComponents.ListRow(card.pickup, subtitle = "Pickup", horizontalPadding = LumoSpace.tight, divider = true)
            LumoComponents.ListRow(card.drop, subtitle = "Drop-off", horizontalPadding = LumoSpace.tight)
            card.leaveBy?.let { LumoComponents.StatusPhrase(LumoIcons.timer, listOf(it)) }
        }
        is TypedCard.ProductGrid -> card.items.forEachIndexed { index, item ->
            val cta = item.ctas.firstOrNull()?.takeIf(TypedCardViews::actionable)
            LumoComponents.ListRow(
                item.title, Modifier.followOnLongPress(item.follow),
                subtitle = listOfNotNull(item.price, item.store).joinToString(" · ").ifBlank { null },
                trailing = cta?.let { { LumoComponents.PillButton(it.label.replace("Open in ", ""), PillVariant.Secondary, { CardActions.run(context, it) }) } },
                divider = index < card.items.lastIndex, horizontalPadding = LumoSpace.tight
            )
        }
        is TypedCard.ProductSheet -> card.item.price?.let { LumoComponents.Stat(it, "Price") }
        is TypedCard.Restaurant -> listOfNotNull(card.deal, card.address).forEach { Text(it, style = LumoType.subhead, color = LumoPalette.Label2) }
        is TypedCard.Package -> if (card.steps.isNotEmpty()) {
            LumoComponents.ProgressLine((card.current + 1f) / card.steps.size)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(LumoSpace.small)) {
                card.steps.forEachIndexed { index, step ->
                    Text(step, style = LumoType.footnote.copy(fontWeight = if (index == card.current) FontWeight.SemiBold else null),
                        color = if (index <= card.current) LumoPalette.Label else LumoPalette.Label3)
                }
            }
        }
        is TypedCard.RideCompare -> {
            if (card.route == null) PlaceField(card)
            card.rows.forEachIndexed { index, row -> RideRow(row, divider = index < card.rows.lastIndex) }
            Disclosure("Where fares come from", card.about)
        }
        is TypedCard.Bill, is TypedCard.Done -> Unit
    }
}

@Composable
private fun ScheduleRows(rows: List<TypedCard.TripRow>) = rows.forEachIndexed { index, row ->
    LumoComponents.ListRow(
        row.title, Modifier.followOnLongPress(row.title), subtitle = row.detail.ifBlank { null }, trailingValue = row.time,
        divider = index < rows.lastIndex, horizontalPadding = LumoSpace.tight
    )
}

/** A ride card redraws when its place changes or a live fare arrives ("ride.changed", RideCompare/RideQuotes). */
@Composable
private fun liveRides(card: TypedCard): TypedCard {
    val rides = (card as? TypedCard.RideCompare)?.takeIf { it.route == null } ?: return card
    val context = LocalContext.current
    var current by remember(rides) { mutableStateOf<TypedCard>(rides) }
    LaunchedEffect(rides) {
        LumoBus.events.filter { it.type == "ride.changed" || it.type == "recipes.changed" }.conflate().collect {
            withContext(Dispatchers.IO) { RideCompare.forAsk(context.applicationContext, rides.query) }?.let { current = it }
            delay(1_000)
        }
    }
    return current
}

/** The resolved place, changeable in place: the user's words replace this card's place until they change it again. */
@Composable
private fun PlaceField(card: TypedCard.RideCompare) {
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    var text by remember(card.place) { mutableStateOf(card.place) }
    fun submit() {
        val words = text.trim().ifEmpty { return }
        focus.clearFocus()
        RideCompare.retarget(context.applicationContext, card.query, words)
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(LumoSpace.compact)) {
        LumoTextFields.BasicTextField(
            value = text, onValueChange = { text = it.take(80) },
            modifier = Modifier.weight(1f).background(LumoPalette.Group, RoundedCornerShape(50)).padding(horizontal = 14.dp, vertical = 10.dp)
                .semantics { contentDescription = "Destination" },
            textStyle = LumoType.subhead.copy(color = LumoPalette.Label), singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go), keyboardActions = KeyboardActions(onAny = { submit() })
        )
        LumoComponents.PillButton("Change", PillVariant.Secondary, { submit() })
    }
}

/** One ride app: its live fare and where it came from, or "Sign in to see fares" with Sign in; and Book. */
@Composable
private fun RideRow(row: TypedCard.RideRow, divider: Boolean) {
    val context = LocalContext.current
    LumoComponents.ListRow(
        if (row.cheapest) "${row.app} · Cheapest" else row.app,
        subtitle = listOfNotNull(listOfNotNull(row.fare, row.detail).joinToString(" · "), row.also).joinToString("\n"),
        trailing = {
            Row(horizontalArrangement = Arrangement.spacedBy(LumoSpace.tight)) {
                row.signIn?.let { LumoComponents.PillButton(it.label, PillVariant.Secondary, { CardActions.run(context, it) }) }
                LumoComponents.PillButton("Open", PillVariant.Secondary, { CardActions.run(context, row.book) })
            }
        },
        divider = divider, horizontalPadding = LumoSpace.tight
    )
}

@Composable
private fun Disclosure(label: String, body: String) {
    var open by remember(body) { mutableStateOf(false) }
    LumoComponents.ListRow(label, onClick = { open = !open }, chevron = !open, horizontalPadding = LumoSpace.tight)
    if (open) Text(body, Modifier.padding(horizontal = LumoSpace.tight), style = LumoType.footnote, color = LumoPalette.Label2)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CtaRow(ctas: List<CardCta>) {
    val context = LocalContext.current
    FlowRow(horizontalArrangement = Arrangement.spacedBy(LumoSpace.compact), verticalArrangement = Arrangement.spacedBy(LumoSpace.compact)) {
        ctas.forEach { cta ->
            LumoComponents.PillButton(cta.label, if (cta.primary) PillVariant.Primary else PillVariant.Secondary, { CardActions.run(context, cta) })
        }
    }
}
