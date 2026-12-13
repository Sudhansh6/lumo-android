package com.sudhansh6.lumo

import java.time.ZonedDateTime

/**
 * Renders Home — the local sections ([LocalHome], no model) — and Ask's cards into v2 GenUI markup
 * (assets/genui/components.css). Output is trusted: every string is escaped here and every URI is checked
 * ([HomeSpecRules.isSafeUri]). Relative times are filled and ticked by shell.html from `data-at`.
 *
 * Home draws the skill projection: ≤ 4 Needs you, ≤ 1 Now, Apps for now, then optional sections under More and
 * links (Recent pages, "N more in Notification Center"). A cloud-composed view (now/threads/offers/reading) is not
 * drawn here: it repeated Inbox content and read typed meaning out of notifications without B·2's understanding step.
 */
/** How the page refers to a catalog cue: an opaque [token] the bridge resolves, and the app's real icon (data URI or ""). */
data class CueRef(val token: String, val icon: String = "")
data class HomeShortcutLink(val id: String, val title: String, val primary: Boolean = false)

/** Immutable scoped inputs, already fingerprinted. HomeLoad owns fragment reuse and DOM updates. */
data class HomeSection(val id: String, val fingerprint: String, val more: Boolean = false, val render: () -> String)

internal object HomeRenderer {
    const val EMPTY_LINE = "Nothing new right now."
    private const val ADD_FOCUS = "<button class=\"plain add-focus\" data-action=\"focus.add\">Add a focus</button>"

    fun render(
        now: ZonedDateTime, local: LocalHome = LocalHome(), layout: List<UiHomeSection> = HomeLayout.defaults,
        shortcuts: List<HomeShortcutLink> = emptyList(), reading: List<TimelineRow> = emptyList(),
        extras: HomeExtras = HomeExtras(), cueRef: (MomentAction.AppCue) -> CueRef = { CueRef("") },
        appIcon: (String) -> String = { "" },
    ): String = assemble(sections(now, local, layout, shortcuts, reading, extras, cueRef, appIcon))

    /** Ask's one card: a typed card when there is one, else the same section/group/reading-row markup as Home. */
    fun card(card: AskCard): String = buildString {
        append("<section class=\"page\" data-page-id=\"card\">")
        card.typed?.let { append(typed(it)) } ?: section(card.header.ifEmpty { null }, card.rows.map { readingRow(it) }, textRows = true)
        append("</section>")
    }

    /**
     * inputs(scope, now) -> ordered descriptors. Fingerprints contain only each section's actual
     * projected inputs; elapsed wall time alone is not a render dependency. Time-window membership
     * is resolved by HomeFloor, routine status by HomeRoutines. No source reads or cache live here.
     */
    fun sections(
        now: ZonedDateTime, local: LocalHome = LocalHome(), layout: List<UiHomeSection> = HomeLayout.defaults,
        shortcuts: List<HomeShortcutLink> = emptyList(), reading: List<TimelineRow> = emptyList(),
        extras: HomeExtras = HomeExtras(), cueRef: (MomentAction.AppCue) -> CueRef = { CueRef("") },
        appIcon: (String) -> String = { "" },
    ): List<HomeSection> = buildList {
        val visible = layout.filter { it.visible }.map { it.id }.toSet()
        fun part(id: String, more: Boolean = false, enabled: Boolean = true, inputs: Any? = null, render: StringBuilder.() -> Unit) {
            val fingerprint = WebHash.short(listOf(local.collectionId, id, enabled, if (enabled) inputs else null).toString())
            add(HomeSection(id, fingerprint, more) { if (enabled) buildString(render) else "" })
        }
        fun rows(section: String) = local.skills.filter { it.skill.show.section == section }
        // Always show Home and the add button, even before anyone has created a Focus.
        val tabbed = FocusTabs.ordered(local.focuses, local.collectionId, FocusCard::id, FocusCard::pinned)
        part("tabs", inputs = listOf(tabbed, local.collectionId, local.collectionTitle)) {
            append(focusTabs(tabbed, local.collectionId, local.collectionTitle))
        }
        // The Focus's own gathered items: skills only add to a scope, they never decide what belongs in it.
        if (local.collectionId == FocusStore.LEGACY_WORK_ID) part("work-notes") {
            section("Work notes", listOf("<button class=\"row\" data-action=\"notes.work\">${glyph("note")}${text("Saved Notion page", "Read-only copy on this device")}</button>"))
        }
        if (local.collectionId != null) part("in-focus", inputs = listOf(local.focusItems, local.focusStatus, local.focusCoverage)) {
            append(focusItems(local.focusItems, local.focusStatus, now.zone, local.focusCoverage))
        }
        fun rowInputs(rows: List<SkillHit>) = rows.map { hit ->
            listOf(CardActions.skillToken(hit), local.apps[hit.item.app], local.homeSet.takeIf { hit.skill.show.actions.any { it.tool == "ride" && it.to == "home" } },
                local.rides[CardActions.skillToken(hit)], now.zone.id.takeIf { hit.item.source == "calendar" })
        }
        val needs = rows("needs")
        part("needs", enabled = UiHomeSectionId.NEEDS_YOU in visible, inputs = listOf(rowInputs(needs), local.moreNeeds)) {
            // A Focus page leads with its own items; the calm line belongs to all of Home only.
            if (needs.isEmpty()) { if (local.collectionId == null && rows("arriving").isEmpty() && rows("todo").isEmpty()) append("<div class=\"section needs-calm\"><p>Nothing needs you</p></div>") }
            else section("Needs you", needs.map { skillRow(it, local, now.zone, appIcon) }, menus = true, id = "needs")
            if (local.moreNeeds > 0) append("<button class=\"plain section-foot more-nc\" data-action=\"nc.open\">${local.moreNeeds} more</button>")
        }
        val current = rows("now")
        part("now", enabled = UiHomeSectionId.GENERATED in visible, inputs = rowInputs(current)) { section("Now", current.map { skillRow(it, local, now.zone, appIcon) }, menus = true) }
        // Orders like the demo: today's deliveries, then returns still to drop off. Both are part of what needs you.
        for ((id, title) in listOf("arriving" to "Arriving today", "todo" to "To do")) {
            val items = rows(id)
            part(id, enabled = UiHomeSectionId.NEEDS_YOU in visible, inputs = rowInputs(items)) { section(title, items.map { skillRow(it, local, now.zone, appIcon) }, menus = true) }
        }
        // Prebind native cue metadata once: reusing an HTML fragment must not lose its action tokens.
        val refs = extras.appsNow.associateWith(cueRef)
        // Home's app guesses are general, like its routines: a Focus shows only its own items.
        part("apps", enabled = local.collectionId == null, inputs = listOf(extras.appsNow, refs)) {
            if (extras.appsNow.isNotEmpty()) append("<div class=\"section apps-now\"><h2 class=\"section-header\">Apps for now</h2>${cueStrip(extras.appsNow) { refs.getValue(it) }}</div>")
        }
        part("setup", more = true, inputs = extras.setup) {
            section("Set up Home", extras.setup.map { "<button class=\"row\" data-action=\"home.setup\" data-id=\"${attr(it.id)}\">${glyph(if (it.id == "calendar") "event" else "mail")}${text(it.title, it.detail)}</button>" })
        }
        for ((id, title, setting) in listOf(Triple("coming", "Coming up", UiHomeSectionId.COMING_UP), Triple("updates", "Updates", UiHomeSectionId.RECENT_UPDATES))) {
            val items = rows(id)
            // Sections with content stay on Home; only setup, tools and empty extras fold under More.
            part(id, enabled = setting in visible, inputs = rowInputs(items)) { section(title, items.map { skillRow(it, local, now.zone, appIcon) }, menus = true) }
        }
        // Pinned focuses are tabs; only unpinned ones (or the first "Add a focus") still need a place here.
        part("focus", enabled = UiHomeSectionId.FOCUS in visible && local.collectionId == null, inputs = local.focuses) {
            val unpinned = local.focuses.filterNot { it.pinned }
            if (unpinned.isNotEmpty()) append(focusRow(unpinned, add = tabbed.isEmpty()))
            else if (local.focuses.isEmpty()) append("<div class=\"section section-heading\">$ADD_FOCUS</div>")
        }
        part("pages", enabled = UiHomeSectionId.RECENT_NOTES in visible, inputs = local.pages) { if (local.pages.isNotEmpty()) append(pageChips(local.pages)) }
        fun shortcutRows(pins: List<HomeShortcutLink>) = pins.map {
            "<button class=\"row\" data-action=\"home.shortcut\" data-id=\"${attr(it.id)}\">${glyph("link")}${text(it.title, "")}</button>"
        }
        val showShortcuts = local.collectionId == null && UiHomeSectionId.PINNED_SHORTCUTS in visible
        part("pinned", enabled = showShortcuts, inputs = shortcuts.filter { it.primary }) {
            section("Pinned", shortcutRows(shortcuts.filter { it.primary }))
        }
        part("shortcuts", more = true, enabled = showShortcuts, inputs = shortcuts.filterNot { it.primary }) {
            section("Shortcuts", shortcutRows(shortcuts.filterNot { it.primary }))
        }
        part("reading", more = true, enabled = UiHomeSectionId.READING in visible, inputs = reading) {
            section("Reading", reading.filter { HomeSpecRules.isSafeUri(it.uri) }.map { "<button class=\"row\"${target(it.uri, "")}>${glyph("link")}${text(it.title, "")}</button>" })
        }
        part("routines", more = true, enabled = local.collectionId == null, inputs = extras.routines) { section("Routines", extras.routines.map { "<button class=\"row\" data-action=\"routine.ask\" data-id=\"${attr(it.id)}\">${glyph("schedule")}${text(it.label, listOf(it.status, it.origin).filter(String::isNotBlank).joinToString(" · "))}</button>" }) }
        part("capture", more = true, enabled = UiHomeSectionId.QUICK_CAPTURE in visible) {
            section("Capture", listOf("<button class=\"row\" data-action=\"home.capture\">${glyph("note")}${text("Write in Notes", "")}</button>"))
        }
    }

    /** Stateless assembly loop. The caller may resolve unchanged fingerprints to an old fragment. */
    fun assemble(sections: List<HomeSection>, fragment: (HomeSection) -> String = { it.render() }): String = buildString {
        append("<section class=\"page\" data-page-id=\"home\">")
        sections.firstOrNull { it.id == "tabs" }?.let { append(fragment(it)) }
        append("<div class=\"focus-swipe-track\">")
        append(body(sections, fragment))
        append("</div></section>")
    }

    /** Same renderer for a live tab and its inert, pre-rendered swipe neighbor. */
    private fun body(sections: List<HomeSection>, fragment: (HomeSection) -> String = { it.render() }): String = buildString {
        val more = StringBuilder()
        for (section in sections) {
            if (section.id == "tabs") continue
            val html = fragment(section)
            if (section.more) more.append(html) else append(html)
        }
        if (more.isNotEmpty()) append("<details class=\"how\"><summary>More${glyph("chevron")}</summary><div class=\"how-body\">$more</div></details>")
    }

    fun neighbor(id: String?, sections: List<HomeSection>): String =
        "<template data-focus-neighbor=\"${attr(id.orEmpty())}\">${body(sections)}</template>"

    /**
     * One Home row (P11, P17): app icon · who/what · a one-line gist · the one action that does the thing. Everything
     * else (other actions, Not now, Ask) sits in the row's ⋯ menu, which a hold also opens. A gist never repeats the title.
     */
    private fun skillRow(hit: SkillHit, home: LocalHome, zone: java.time.ZoneId, appIcon: (String) -> String): String = buildString {
        val item = hit.item
        val token = CardActions.skillToken(hit)
        val code = "code" in item.facts
        val count = hit.items.size
        val person = "person" in item.facts || item.source == "mail"
        val sender = displaySender(item.from)
        val app = home.apps[item.app]
        // A skill-wide group ("group": "skill") gathers different senders, so it is titled by the skill and lists who.
        val skillGroup = count > 1 && hit.skill.group == "skill"
        val senders = hit.items.map { displaySender(it.from).ifBlank { it.title } }.filter(String::isNotBlank).distinct()
        val who = when {
            skillGroup -> "${hit.skill.show.title.ifBlank { hit.skill.label }} · $count"
            count > 1 -> "${if (person && sender.isNotBlank()) sender else app ?: item.title} · $count"
            hit.skill.show.title.isNotBlank() -> hit.skill.show.title
            person && sender.isNotBlank() -> sender
            // A mail notification's title can be the bare sender address; show its brand instead.
            else -> item.title.trim().let { if (BARE_ADDRESS.matches(it)) displaySender(it) else it }.ifBlank { app ?: hit.skill.label }
        }
        val order = if (hit.skill.id in setOf("orders", "returns")) TypedCardRules.orderGist("${item.title}\n${item.text}") else null
        val authored = SkillEngine.displayDetail(item, hit.skill)
        val gist = when {
            code -> "Open its source to view it"
            skillGroup -> senders.joinToString(", ")
            authored.isNotBlank() -> authored
            order != null -> order
            item.source == "calendar" -> java.time.Instant.ofEpochMilli(item.at).atZone(zone)
                .format(java.time.format.DateTimeFormatter.ofPattern(if ("all-day" in item.facts) "EEE '· all day'" else "EEE HH:mm")) + item.place.takeIf(String::isNotBlank)?.let { " · $it" }.orEmpty()
            // The whole message: two lines show until the row is tapped open (R5).
            else -> listOf(item.title.trim().lineSequence().firstOrNull().orEmpty(), item.text.trim())
                .firstOrNull { it.isNotBlank() && !it.equals(who, true) && !it.equals(sender, true) && !it.equals(app, true) && !BARE_ADDRESS.matches(it) }.orEmpty()
        }
        val icon = when { item.source == "calendar" -> "event"; "arrival" in item.facts || "trip" in item.facts -> "flight"
            "person" in item.facts -> "person"; item.source == "mail" || "mail" in item.facts -> "mail"; else -> "project" }
        val actions = hit.skill.show.actions.withIndex().filter { (_, action) ->
            !(action.tool == "directions" && (action.to.isBlank() || action.to == "home" && !home.homeSet)) &&
                !(action.tool in setOf("ride", "directions") && (action.to == "{place}" && item.place.isBlank() || action.to == "{origin}" && item.origin.isBlank())) &&
                (action.tool != "reply" || !code && "reply" in item.facts)
        }
        // A group stands for several posts, so its one action opens the app rather than answering only the first.
        val primary = (if (count > 1) actions.firstOrNull { it.value.tool == "open" } else null)
            ?: actions.firstOrNull { it.value.tool == "reply" && "reply" in item.facts } ?: actions.firstOrNull()
        fun label(action: SkillAction): String = when {
            action.tool == "ride" && action.to == "home" && !home.homeSet -> "Set home"
            action.tool == "widget" -> "Review widget"
            action.label.isNotBlank() -> action.label
            else -> action.tool.replaceFirstChar { it.titlecase() }
        }
        fun menuItem(label: String, action: String, id: String) =
            "<button role=\"menuitem\" data-action=\"${attr(action)}\" data-id=\"${attr(id)}\">${e(label)}</button>"
        val leading = (if (item.source == "notification") appIcon(item.app) else "").takeIf { it.startsWith("data:image/png;base64,") }
            ?.let { "<img class=\"row-icon\" alt=\"\" src=\"${attr(it)}\">" } ?: glyph(icon)
        // The title keeps at least ~60% of the row: a short action (Reply, Open, Ride) sits on the right; a longer one
        // ("Ride home", "Set home") moves to its own line under the gist.
        val action = primary?.let { cta(CardCta(label(it.value), action = "skill.action", id = "$token:${it.index}", primary = true)) }
        val stacked = primary != null && label(primary.value).length > SHORT_ACTION
        append("<article data-skill=\"${attr(token)}\"><div class=\"row need\">$leading")
        append("<span class=\"row-text\"><span class=\"row-title\">${e(who.take(100))}</span>")
        if (gist.isNotEmpty()) append("<span class=\"row-sub\">${e(gist.take(1200))}</span>")
        if (stacked) append("<span class=\"need-action\">$action</span>")
        append("</span>")
        if (!stacked) action?.let(::append)
        append("<details class=\"row-more\"><summary aria-label=\"More options\">⋯</summary><div class=\"row-menu\" role=\"menu\">")
        actions.filter { it != primary }.forEach { (index, action) -> append(menuItem(label(action), "skill.action", "$token:$index")) }
        if (!code) append(menuItem("Ask about this", "skill.ask", token))
        append(menuItem("Not now", "skill.dismiss", token))
        append("</div></details></div>")
        home.rides[token]?.let { append(typed(it)) }
        append("</article>")
    }

    /** Home · each pinned Focus · +. The open tab is filled; a dot marks a Focus with something new; ⋯ edits the open Focus. */
    internal fun focusTabs(focuses: List<FocusCard>, active: String?, activeTitle: String?): String = buildString {
        append("<div class=\"section tabs-row\"><nav class=\"tabs\" role=\"tablist\" data-focus-row=\"tabs\">")
        val current = active?.takeIf { id -> focuses.any { it.id == id } }
        append("<button class=\"tab${if (current == null) " on" else ""}\" role=\"tab\" aria-selected=\"${current == null}\" data-action=\"focus.exit\">Home</button>")
        for (f in focuses) {
            val on = f.id == active
            append("<button class=\"tab${if (on) " on" else ""}\" role=\"tab\" aria-selected=\"$on\" data-action=\"focus.open\" data-id=\"${attr(f.id)}\">${e(f.title.take(40))}")
            if (f.dot && !on) append("<i class=\"tab-dot\" aria-label=\"New\"></i>")
            append("</button>")
        }
        append("</nav><button class=\"tab-add\" type=\"button\" data-action=\"focus.add\" aria-label=\"Add a focus\"><svg width=\"22\" height=\"22\" viewBox=\"0 0 24 24\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" aria-hidden=\"true\" focusable=\"false\"><path d=\"M12 5v14M5 12h14\"/></svg></button>")
        if (active != null && focuses.any { it.id == active }) append("<button class=\"focus-options tab-more\" data-action=\"focus.options\" data-id=\"${attr(active)}\" aria-label=\"${attr(activeTitle.orEmpty())} options\" aria-haspopup=\"dialog\">⋯</button>")
        append("</div>")
    }

    /** Grouped like a trip folder: bookings first, then plans, to-dos, notes, messages, files. Taps open the source, else Search. */
    internal fun focusItems(items: List<FocusItem>, status: String?, zone: java.time.ZoneId, coverage: String? = null): String = buildString {
        if (items.isEmpty() || status != null) {
            section("In this focus", listOf("<div class=\"row\">${glyph("project")}${text(status ?: "No related items found", coverage.orEmpty())}</div>"))
        }
        if (items.isEmpty()) return@buildString
        val day = java.time.format.DateTimeFormatter.ofPattern("EEE, MMM d")
        val clock = java.time.format.DateTimeFormatter.ofPattern("EEE, MMM d · h:mm a")
        // One row per thing: a stay's check-in and check-out (same title, days apart) read as one range.
        val until = HashMap<FocusItem, Long>()
        val merged = items.groupBy { it.kind to it.title.trim().lowercase() }.values.map { same ->
            val first = same.minBy { it.start ?: Long.MAX_VALUE }
            val last = same.mapNotNull { it.start }.maxOrNull()
            if (first.start != null && last != null && last - first.start in 1..14 * 86_400_000L) until[first] = last
            first
        }
        fun sub(item: FocusItem) = listOfNotNull(
            item.kind.label.takeIf { item.kind.booking },
            item.start?.let { s -> java.time.Instant.ofEpochMilli(s).atZone(zone).format(clock) +
                until[item]?.let { " – " + java.time.Instant.ofEpochMilli(it).atZone(zone).format(day) }.orEmpty() } ?: item.day?.format(day),
            item.text.lineSequence().firstOrNull { it.isNotBlank() }?.trim()?.take(90)?.takeIf { item.start == null && item.day == null },
        ).joinToString(" · ")
        fun open(item: FocusItem): String {
            val uri = item.target.replaceFirst(Regex("^lumo-page:"), "lumo://page/")
            return if (uri.startsWith("lumo://page/") || HomeSpecRules.isSafeUri(uri)) target(uri, "") else target("", item.title)
        }
        val icons = mapOf(FocusKind.FLIGHT to "flight", FocusKind.STAY to "hotel", FocusKind.CAR to "car", FocusKind.RESERVATION to "ticket",
            FocusKind.PLAN to "event", FocusKind.TODO to "schedule", FocusKind.PAGE to "note", FocusKind.NOTE to "note",
            FocusKind.MESSAGE to "mail", FocusKind.FILE to "link", FocusKind.PHOTO to "link")
        // Chats asked inside this Focus are their own group, newest first (they carry no date to sort by).
        val chat = { i: FocusItem -> i.source == "ask" }
        val groups = listOf("Bookings" to { i: FocusItem -> i.kind.booking }, "Plans" to { i: FocusItem -> i.kind == FocusKind.PLAN },
            "To-dos" to { i: FocusItem -> i.kind == FocusKind.TODO }, "Chats" to chat,
            "Notes" to { i: FocusItem -> !chat(i) && (i.kind == FocusKind.PAGE || i.kind == FocusKind.NOTE) },
            "Messages" to { i: FocusItem -> i.kind == FocusKind.MESSAGE }, "Files" to { i: FocusItem -> i.kind == FocusKind.FILE || i.kind == FocusKind.PHOTO })
        for ((title, member) in groups) {
            val rows = merged.filter(member).sortedWith(compareBy<FocusItem> { it.start ?: Long.MAX_VALUE }.thenByDescending { it.score }).take(6)
            if (rows.isNotEmpty()) section(title, rows.map { "<button class=\"row\"${open(it)}>${glyph(icons.getValue(it.kind))}${text(it.title, sub(it))}</button>" })
        }
    }

    private fun focusRow(focuses: List<FocusCard>, add: Boolean = true) = buildString {
        append("<div class=\"section\" data-focus-section><div class=\"section-heading\"><h2 class=\"section-header\">Focus</h2>${if (add) ADD_FOCUS else ""}</div>")
        fun cards(rows: List<FocusCard>, key: String) {
            if (rows.isEmpty()) return
            append("<div class=\"focus-row\" data-focus-row=\"$key\">")
            rows.forEach { f ->
                val id = attr(f.id)
                append("<div class=\"focus\" data-focus=\"$id\">")
                append("<div class=\"focus-top\"><button class=\"focus-open\" data-action=\"focus.open\" data-id=\"$id\">${glyph(f.glyph)}<span class=\"focus-title\">${e(f.title)}</span></button>")
                append("<button class=\"focus-options\" data-action=\"focus.options\" data-id=\"$id\" aria-label=\"Focus options for ${attr(f.title)}\" aria-haspopup=\"dialog\">⋯</button></div>")
                f.line.takeIf(String::isNotBlank)?.let { append("<span class=\"focus-line\">${e(it)}</span>") }
                f.includes?.takeIf(String::isNotBlank)?.let { append("<span class=\"focus-line\">Includes: ${e(it)}</span>") }
                f.liveChip?.let { append("<span class=\"focus-live\">${e(it)}</span>") }
                append("</div>")
            }
            append("</div>")
        }
        cards(focuses.filter { it.pinned }, "pinned")
        val unpinned = focuses.filterNot { it.pinned }
        if (unpinned.isNotEmpty()) {
            append("<details class=\"how\" data-focus-unpinned><summary>Unpinned focuses</summary>")
            cards(unpinned, "unpinned")
            append("</details>")
        }
        append("</div>")
    }

    /** Recent pages as chips: the page's emoji (else a page glyph) + stored title; a tap opens the page in Notes. */
    private fun pageChips(pages: List<PageChip>) = buildString {
        val title = if (pages.any { it.activeChat }) "Pick up where you left off" else "Recent pages"
        append("<div class=\"section\"><h2 class=\"section-header\">${e(title)}</h2><div class=\"page-chips\">")
        pages.forEach {
            val icon = it.emoji?.let { emoji -> "<span class=\"page-emoji\" aria-hidden=\"true\">${e(emoji)}</span>" } ?: glyph("note")
            if (it.activeChat) append("<button class=\"page-chip\" data-action=\"agent.resume\">${glyph("project")}<span>${e(it.title)}</span></button>")
            else append("<button class=\"page-chip\" data-action=\"page.open\" data-id=\"${attr(it.id)}\">$icon<span>${e(it.title)}</span></button>")
        }
        append("</div></div>")
    }

    private fun StringBuilder.section(header: String?, rows: List<String>, textRows: Boolean = false, foot: String? = null, menus: Boolean = false, id: String? = null) {
        if (rows.isEmpty()) return
        append(if (id == null) "<div class=\"section\">" else "<div class=\"section\" data-section=\"$id\">")
        header?.let { append("<h2 class=\"section-header\">${e(it)}</h2>") }
        append(when { textRows -> "<div class=\"group text-rows\">"; menus -> "<div class=\"group row-menus\">"; else -> "<div class=\"group\">" })
        rows.forEach { append(it) }
        append("</div>")
        foot?.let { append("<p class=\"footnote section-foot\">${e(it)}</p>") }
        append("</div>")
    }

    /** The row's catalog cues (P11 in-place): app icon + verb label; the section heading gives the reason. Tap-only; the bridge resolves the token. */
    private fun cueStrip(cues: List<MomentAction.AppCue>, cueRef: (MomentAction.AppCue) -> CueRef): String {
        if (cues.isEmpty()) return ""
        return buildString {
            append("<div class=\"cue-strip\">")
            cues.forEach { cue ->
                val ref = cueRef(cue)
                val icon = if (ref.icon.startsWith("data:image/png;base64,")) "<img class=\"cue-icon\" alt=\"\" src=\"${attr(ref.icon)}\">" else ""
                append("<button class=\"cue\" data-action=\"cue.open\" data-id=\"${attr(ref.token)}\">$icon<span>${e(cue.label)}</span></button>")
            }
            append("</div>")
        }
    }

    /**
     * Typed cards: a ticket plus its next action in one object (glass fill, 22 radius, dark pills, no
     * borders). Absent fields aren't drawn. Every item carries `data-follow` so a long-press asks about
     * it in place (Brain's Anything to Anything); buttons are links or bridge actions, tap-only.
     */
    fun typed(card: TypedCard): String = typed(card, null)

    private fun typed(card: TypedCard, chargeNote: String?): String = buildString {
        append("<div class=\"tc\">")
        if (card.source.isNotBlank()) append("<p class=\"tc-src\">${e(card.source)}</p>")
        chargeNote?.let { append("<p class=\"tc-src\">${e(it)}</p>") }
        when (card) {
            is TypedCard.Flight -> {
                append("<div class=\"tc-card\"${follow("the flight ${card.fromLine} ${card.toLine}")}>")
                append("<div class=\"tc-hero\"><span class=\"glyph g-flight\"></span><p class=\"tc-route\"><span>${e(card.fromLine)}</span><span>${e(card.toLine)}</span></p>")
                card.flightNo?.let { append("<span class=\"tc-no\">${e(it)}</span>") }
                append("</div>")
                card.day?.let { append("<div class=\"tc-cols\"><div class=\"tc-col\"><b>${e(it)}</b><span>Flight date</span></div></div>") }
                val cols = listOfNotNull(
                    (card.departs ?: card.fromCode)?.let { card.departs.orEmpty() to (card.fromCode ?: "Departs") },
                    (card.arrives ?: card.toCode)?.let { card.arrives.orEmpty() to (card.toCode ?: "Arrives") },
                    (card.terminal ?: card.gate)?.let { (card.terminal?.let { t -> "Terminal $t" } ?: "") to (card.gate?.let { g -> "Gate $g" } ?: "") }
                )
                if (cols.isNotEmpty()) {
                    append("<div class=\"tc-cols\">")
                    cols.forEach { (big, small) -> append("<div class=\"tc-col\"><b>${e(big.ifEmpty { "—" })}</b><span>${e(small)}</span></div>") }
                    append("</div>")
                }
                card.open?.let { append("<div class=\"tc-actions-row\">${cta(it)}</div>") }
                card.airportRides?.let { rides ->
                    append("<div class=\"tc-body\"><p class=\"tc-title\">${e(rides.header)}</p>")
                    card.leaveBy?.let { append("<p class=\"tc-sub\">${e(it)}</p>") }
                    rides.note?.let { append("<p class=\"tc-sub\">${e(it)}</p>") }
                    append("</div>")
                    appendRideOptions(rides)
                }
                append("</div>")
                if (card.airportRides == null && (card.ride != null || card.leaveBy != null)) {
                    append("<div class=\"tc-strip\"><span class=\"tc-map\"></span><span class=\"tc-pin\"></span><span class=\"tc-actions\">")
                    card.ride?.let { append(cta(it)) }
                    card.leaveBy?.let { append("<span class=\"tc-chip\">${e(it)}</span>") }
                    append("</span></div>")
                }
            }
            is TypedCard.Trip -> appendSchedule(card.title, card.dayLine, card.rows)
            is TypedCard.ScheduleConflict -> appendSchedule("Calendar conflicts", card.overlap, card.rows, card.review)
            is TypedCard.Ride -> {
                append("<div class=\"tc-card\"${follow("a ride to ${card.drop}")}>")
                // H: which plan the ride is for ("For Dinner at 20:00"), above the legs.
                card.source.takeIf(String::isNotBlank)?.let { append("<p class=\"tc-sub tc-for\">${e(it)}</p>") }
                append("<div class=\"tc-body tc-legs\">")
                append("<div class=\"tc-leg\"><span class=\"tc-dot from\"></span><span><span class=\"tc-leg-label\">Pickup</span><b>${e(card.pickup)}</b></span></div>")
                append("<div class=\"tc-leg\"><span class=\"tc-dot to\"></span><span><span class=\"tc-leg-label\">Drop-off</span><b>${e(card.drop)}</b></span></div>")
                append("</div>")
                append("<div class=\"tc-actions-row\">")
                card.ctas.forEach { append(cta(it)) }
                card.leaveBy?.let { append("<span class=\"tc-chip\">${e(it)}</span>") }
                append("</div></div>")
            }
            is TypedCard.ProductGrid -> {
                append("<div class=\"tc-grid\">")
                card.items.forEach { item ->
                    append("<div class=\"tc-card tc-product\"${follow(item.follow)}><div class=\"tc-thumb\"><span class=\"glyph g-purchase\"></span></div><div class=\"tc-pbody\"><p class=\"tc-ptitle\">${e(item.title)}</p>")
                    item.price?.let { append("<p class=\"tc-price\">${e(it)}</p>") }
                    item.store?.let { append("<p class=\"tc-store\">${e(it)}</p>") }
                    item.ctas.firstOrNull()?.let { append(cta(it.copy(label = it.label.replace("Open in ", "")))) }
                    append("</div></div>")
                }
                append("</div>")
            }
            is TypedCard.ProductSheet -> {
                val item = card.item
                append("<div class=\"tc-card\"${follow(item.follow)}><div class=\"tc-thumb big\"><span class=\"glyph g-purchase\"></span></div><div class=\"tc-body\"><p class=\"tc-title\">${e(item.title)}</p>")
                item.price?.let { append("<p class=\"tc-price big\">${e(it)}</p>") }
                item.store?.let { append("<p class=\"tc-sub\">${e(it)}</p>") }
                append("</div><div class=\"tc-actions-row\">")
                item.ctas.forEach { append(cta(it)) }
                append("</div></div>")
            }
            is TypedCard.Restaurant -> {
                append("<div class=\"tc-card\"${follow(card.name)}><div class=\"tc-body tc-place\"><span class=\"glyph g-food\"></span><span><p class=\"tc-title\">${e(card.name)}</p>")
                val meta = listOfNotNull(card.cuisine, card.distance).joinToString(" · ")
                if (meta.isNotBlank()) append("<p class=\"tc-sub\">${e(meta)}</p>")
                card.deal?.let { append("<p class=\"tc-sub\">${e(it)}</p>") }
                card.address?.let { append("<p class=\"tc-sub\">${e(it)}</p>") }
                append("</span></div><div class=\"tc-actions-row\">")
                card.ctas.forEach { append(cta(it)) }
                append("</div></div>")
            }
            is TypedCard.Package -> {
                append("<div class=\"tc-card\"${follow(card.title)}><div class=\"tc-body tc-place\"><span class=\"glyph g-delivery\"></span><span><p class=\"tc-title\">${e(card.title)}</p>")
                append("<p class=\"tc-sub\">${e(listOfNotNull(card.steps.getOrNull(card.current), card.carrier, card.detail).joinToString(" · "))}</p></span></div>")
                if (card.steps.isNotEmpty()) append("<div class=\"tc-steps\">")
                card.steps.forEachIndexed { index, step ->
                    val state = when { index < card.current -> "done"; index == card.current -> "now"; else -> "" }
                    append("<div class=\"tc-step $state\"><span class=\"tc-bar\"></span><span class=\"tc-step-label\">${e(step)}</span></div>")
                }
                if (card.steps.isNotEmpty()) append("</div>")
                if (card.ctas.isNotEmpty()) {
                    append("<div class=\"tc-actions-row\">")
                    card.ctas.forEach { append(cta(it)) }
                    append("</div>")
                }
                append("</div>")
            }
            is TypedCard.Bill -> {
                append("<div class=\"tc-card\"${follow("my bills")}><div class=\"tc-body\"><p class=\"tc-title\">${e(card.title)}</p><p class=\"tc-sub\">${e(card.due)}</p></div>")
                append("<div class=\"tc-actions-row\">${cta(card.open)}</div></div>")
            }
            is TypedCard.RideCompare -> {
                append("<div class=\"tc-card tc-rides\"${follow(card.header)}><div class=\"tc-body tc-place\"><span class=\"glyph g-car\"></span><span><p class=\"tc-title\">${e(card.header)}</p>")
                card.footer?.let { append("<p class=\"tc-sub\">${e(it)}</p>") }
                card.note?.let { append("<p class=\"tc-sub\">${e(it)}</p>") }
                append("</span></div>")
                appendRideOptions(card)
                append("</div>")
            }
            is TypedCard.Done -> {
                append("<div class=\"tc-card tc-done\"><span class=\"tc-check\"></span><p class=\"tc-title\">${e(card.title)}</p>")
                card.detail?.let { append("<p class=\"tc-sub\">${e(it)}</p>") }
                append(cta(card.pill.copy(primary = true), wide = true))
                append("</div>")
            }
        }
        append("</div>")
    }

    private fun StringBuilder.appendRideOptions(card: TypedCard.RideCompare) {
        // The place, changeable inline: shell.html posts "ride.retarget" with the card's query and the new words.
        append("<form class=\"tc-ride-to\" data-ride=\"${attr(card.query)}\"><input name=\"to\" value=\"${attr(card.place)}\" ")
        append("aria-label=\"Destination\" autocomplete=\"off\" enterkeyhint=\"go\" maxlength=\"80\"><button class=\"pill soft\" type=\"submit\">Change</button></form>")
        append("<div class=\"tc-ride-rows\">")
        card.rows.forEach { row ->
            append("<div class=\"tc-ride\"><div class=\"tc-ride-text\"><p class=\"tc-ride-app\">${e(row.app)}")
            if (row.cheapest) append(" <span class=\"tc-chip small\">Cheapest</span>")
            append("</p><p class=\"tc-ride-fare\">${e(listOfNotNull(row.fare, row.detail).joinToString(" · "))}</p>")
            row.also?.let { append("<p class=\"tc-ride-also\">${e(it)}</p>") }
            append("</div>")
            append("<div class=\"tc-ride-actions\">")
            row.signIn?.let { append(cta(it, wide = false)) }
            append(cta(row.book, wide = false))
            append("</div></div>")
        }
        append("</div>")
        card.primary?.let { append("<div class=\"tc-actions-row\">${cta(it, wide = true)}</div>") }
        append("<details class=\"tc-info tc-about\"><summary>Where fares come from</summary><p>${e(card.about)}</p></details>")
    }

    private fun StringBuilder.appendSchedule(title: String, summary: String, rows: List<TypedCard.TripRow>, review: CardCta? = null) {
        append("<div class=\"tc-card\"${follow(title)}><div class=\"tc-trip-hero\"><p class=\"tc-trip-title\">${e(title)}</p><p class=\"tc-sub\">${e(summary)}</p></div>")
        if (rows.isNotEmpty()) {
            append("<div class=\"tc-rows\">")
            rows.forEach { row ->
                append("<div class=\"tc-row\"${follow(row.title)}><span class=\"tc-row-time\">${e(row.time)}</span><span class=\"tc-row-text\"><b>${e(row.title)}</b>")
                if (row.detail.isNotBlank()) append("<span>${e(row.detail)}</span>")
                append("</span></div>")
            }
            append("</div>")
        }
        if (review != null) append("<div class=\"tc-actions-row\">${cta(review)}</div>")
        append("</div>")
    }

    private fun follow(subject: String) = " data-follow=\"${attr(subject.take(120))}\""

    /** A link the installed app opens (`data-uri`, validated by the bridge) or an in-Lumo bridge action. */
    private fun cta(cta: CardCta, wide: Boolean = false): String {
        val cls = buildString { append(if (cta.primary) "pill" else "pill soft"); if (wide) append(" wide") }
        val target = when {
            cta.uri.isNotBlank() && HomeSpecRules.isSafeUri(cta.uri) -> "data-uri=\"${attr(cta.uri)}\""
            cta.action.isNotBlank() -> "data-action=\"${attr(cta.action)}\" data-id=\"${attr(cta.id)}\""
            else -> return ""
        }
        return "<button class=\"$cls\" $target>${e(cta.label)}</button>"
    }

    private fun readingRow(item: ReadingItem) = "<button class=\"row\"${target(item.uri, "")}>${text(item.title, item.source)}</button>"

    /**
     * A2's LumoComponents.StatusPhrase in GenUI: one status icon, then short phrases separated by "·" (subhead, label2),
     * each on one line. [icon] "" omits the icon (inside a card that already leads with one).
     */
    private fun statusPhrase(icon: String, phrases: List<String>): String = buildString {
        val shown = phrases.map(String::trim).filter(String::isNotEmpty)
        if (shown.isEmpty()) return@buildString
        append("<div class=\"status-phrase\">")
        if (icon.isNotEmpty()) append(glyph(icon))
        append("<p class=\"sp-phrases\">")
        shown.forEach { append("<span class=\"sp-item\">${e(it)}</span>") }
        append("</p></div>")
    }

    /** A2's LumoComponents.Stat in GenUI: one tabular title1 value over a footnote caption. */
    private fun stat(value: String, caption: String) =
        "<p class=\"stat\"><b class=\"stat-value\">${e(value)}</b><span class=\"stat-caption\">${e(caption)}</span></p>"

    private fun glyph(name: String) = if (name.isEmpty()) "<span class=\"glyph none\"></span>" else "<span class=\"glyph g-$name\"></span>"

    /** Longest action label that stays beside a row's title; anything longer goes under the gist. */
    private const val SHORT_ACTION = 6

    private fun text(title: String, sub: String) = "<span class=\"row-text\"><span class=\"row-title\">${e(title)}</span>" +
        (if (sub.isNotEmpty()) "<span class=\"row-sub\">${e(sub)}</span>" else "") + "</span>"

    private fun time(at: String) = "<time data-at=\"${attr(at)}\"></time>"

    private fun target(uri: String, search: String) = when {
        uri.isNotEmpty() -> " data-uri=\"${attr(uri)}\""
        search.isNotEmpty() -> " data-search=\"${attr(search)}\""
        else -> ""
    }



    private fun e(value: String) = value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
    private fun attr(value: String) = e(value).replace("\"", "&quot;").replace("'", "&#39;")
}

private val BARE_ADDRESS = Regex("^[^\\s@<>]+@[^\\s@<>]+\\.[^\\s@<>]+$")

/** "Ann Lee <ann@x.com>" → "Ann Lee"; a bare address ("return@amazon.com") → its brand ("Amazon"), never a raw address. */
internal fun displaySender(from: String): String {
    val name = from.substringBefore('<').trim().trim('"').trim()
    if (name.isNotBlank() && '@' !in name) return name
    val address = (if ('<' in from) from.substringAfter('<').substringBefore('>') else name).trim()
    if ('@' !in address) return name
    val labels = address.substringAfter('@').lowercase().split('.').filter(String::isNotBlank)
    val brand = labels.dropLast(1).lastOrNull { it !in setOf("co", "com", "mail", "email", "e", "info", "news", "notifications") } ?: labels.firstOrNull()
    return brand?.replaceFirstChar { it.titlecase() } ?: name
}
