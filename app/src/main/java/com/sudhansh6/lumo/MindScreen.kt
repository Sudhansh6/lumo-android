package com.sudhansh6.lumo

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private sealed interface MindPage {
    data object Home : MindPage
    data object WorkflowRuns : MindPage
    data object UsbCompanion : MindPage
    /** A file under files/mind (a bundled doc or SKILL.md), read on open. */
    data class Doc(val title: String, val path: String) : MindPage
    data class Memory(val id: String) : MindPage
    data class Skill(val kind: MindSkillRow.Kind, val id: String, val suggested: Boolean, val title: String) : MindPage
    data class System(val path: String) : MindPage
}

/** What Skills reads besides [MindReadModel]: Home skills, suggested routines, site readers, the home place, learned Undo. */
private data class SkillSources(val home: List<Skill> = emptyList(), val pending: List<Skill> = emptyList(),
    val recipes: List<Pair<Recipe, String>> = emptyList(), val homePlace: String = "", val learnedUndo: Boolean = false)

/** Settings → Lumo's mind: Memories (what Lumo knows), Skills (what Lumo does), and Files (including the bundled docs). */
@Composable
fun MindScreen(onClose: () -> Unit) {
    val context = LocalContext.current
    val model by remember { MindRuntime.observe(context) }.collectAsState(initial = null)
    val store = remember { UiConfigStore.shared(context.filesDir) }
    val config by store.state.collectAsState()
    var builtins by remember { mutableStateOf(emptyList<Skill>()) }
    var pending by remember { mutableStateOf(emptyList<Skill>()) }
    var learnedUndo by remember { mutableStateOf(false) }
    var recipes by remember { mutableStateOf(emptyList<Pair<Recipe, String>>()) }
    LaunchedEffect(config.revision) { withContext(Dispatchers.IO) {
        store.load(); builtins = UiConfigStore.builtins(context)
        val state = MemoryStore.skillState(context)
        pending = state.pending; learnedUndo = state.undoMemories.isNotEmpty() || state.undoCollections.isNotEmpty()
    } }
    LaunchedEffect(Unit) {
        suspend fun load() { recipes = withContext(Dispatchers.IO) {
            RecipeRunner.book(context).all().sortedBy { it.site }.map { it to RecipeLabels.site(it, WebSites.forUrl(context, it.site).name) }
        } }
        load()
        LumoBus.events.collect { if (it.type == "recipes.changed") load() }
    }
    val sources = SkillSources(UiConfigStore.merge(builtins, config.config.skills), pending, recipes, config.config.homePlace, learnedUndo)
    val skills = MindTree.skills(sources.home, sources.pending, model?.skills.orEmpty(), sources.recipes)
    var stack by remember { mutableStateOf(listOf<MindPage>(MindPage.Home)) }
    val push: (MindPage) -> Unit = { stack = stack + it }
    val pop: () -> Unit = { stack = stack.dropLast(1) }
    val density = LocalDensity.current
    AnimatedContent(
        targetState = stack.last(),
        transitionSpec = { GestureMotion.revealIn(density) togetherWith GestureMotion.revealOut() },
        label = "mind"
    ) { page ->
        when (page) {
            MindPage.Home -> MindHome(model, sources, skills, onBack = onClose, open = push,
                onUndoLearned = { learnedUndo = it }, workflowRuns = config.config.nativeNoticeWorkflows.isNotEmpty())
            MindPage.WorkflowRuns -> MindWorkflowRuns(config, pop)
            MindPage.UsbCompanion -> MindUsbCompanionScreen(pop)
            is MindPage.Doc -> MindDoc(page.title, onBack = pop) {
                val content = MindRuntime.readFile(context, page.path)
                if (page.path.startsWith("episodes/")) {
                    if (content == null) "This activity log is unavailable." else MindTree.episodeBody(content)
                } else MindTree.body(content.orEmpty())
            }
            is MindPage.Memory -> model?.memories?.firstOrNull { it.id == page.id }.let { memory ->
                LumoPage(memory?.title.orEmpty(), onBack = pop) { memory?.let { MindMemoryEditor(it, pop) } }
            }
            is MindPage.Skill -> LumoPage(page.title, onBack = pop) {
                val id = page.id
                if (context.phoneLocked()) MindEmpty("Unlock this phone to read this skill.")
                else when (page.kind) {
                    MindSkillRow.Kind.HOME -> {
                        val pendingSkill = sources.pending.firstOrNull { it.id == id }.takeIf { page.suggested }
                        val current = pendingSkill ?: sources.home.firstOrNull { it.id == id }
                        if (current == null) MindEmpty("This skill is no longer available.")
                        else HomeSkillEditor(current, pendingSkill != null, onApplied = { pending = pending.filterNot { it.id == id } })
                    }
                    MindSkillRow.Kind.LEARNED -> {
                        val current = model?.skills?.firstOrNull { it.id == id }
                        if (current == null) MindEmpty("This learned routine is no longer available.")
                        else MindSkillEditor(current, pop)
                    }
                    MindSkillRow.Kind.RECIPE -> {
                        val current = sources.recipes.firstOrNull { it.first.id == id }
                        if (current == null) MindEmpty("This website reader is no longer available.")
                        else RecipeEditor(current.first, pop)
                    }
                }
            }
            is MindPage.System -> LumoPage(if (page.path.endsWith("profile.md")) "Profile" else "Standing rules", onBack = pop) {
                if (model?.agents?.isNotEmpty() == true) MindSystemEditor(page.path)
            }
        }
    }
}

@Composable
private fun MindWorkflowRuns(config: UiConfigSnapshot, onBack: () -> Unit) {
    val context = LocalContext.current
    var rows by remember(config.revision) { mutableStateOf<List<Pair<String, WorkflowReceipts.Receipt>>?>(null) }
    LaunchedEffect(config.revision) {
        rows = withContext(Dispatchers.IO) {
            if (context.phoneLocked()) return@withContext emptyList()
            val scopeLabels = config.config.nativeNoticeWorkflows.mapNotNull { (pkg, rule) ->
                if (NativeNoticeWorkflowDevice.installation(context, pkg) != rule.installedAt) null
                else {
                    val label = runCatching { context.packageManager.getApplicationLabel(context.packageManager.getApplicationInfo(pkg, 0)).toString() }
                        .getOrDefault("Native notifications")
                    NativeNoticeWorkflowDevice.receiptScope(pkg, rule) to label
                }
            }.toMap()
            WorkflowReceipts.recent(context.filesDir, scopeLabels.keys, System.currentTimeMillis()).map { (scope, row) ->
                scopeLabels.getValue(scope) to row
            }.take(16).takeUnless { context.phoneLocked() }.orEmpty()
        }
    }
    LumoPage("Workflow runs", onBack, subtitle = "On this phone · last 3 days · no message content") {
        when {
            context.phoneLocked() -> MindEmpty("Unlock this phone to see workflow runs.")
            rows == null -> MindEmpty("Loading…")
            rows.orEmpty().isEmpty() -> MindEmpty("No recent runs. Open Home or inspect an enabled workflow in Agent.")
            else -> MindSection("Home, Chat and the Mind") {
                rows.orEmpty().forEachIndexed { index, (label, run) ->
                    if (index > 0) MindDivider()
                    val origin = when (run.origin) {
                        WorkflowReceipts.Origin.HOME_EVALUATION -> "Home"
                        WorkflowReceipts.Origin.AGENT_INSPECTION -> "Chat inspection"
                        WorkflowReceipts.Origin.MIND_BACKGROUND -> "Mind background check"
                    }
                    val whenText = java.time.format.DateTimeFormatter.ofPattern("MMM d, HH:mm")
                        .format(java.time.Instant.ofEpochMilli(run.minute * 60_000L).atZone(java.time.ZoneId.systemDefault()))
                    MindInfoRow(label, "$origin · $whenText · Configuration ${run.configRevision}", mark = false)
                    val detail = when (run.state) {
                        WorkflowReceipts.State.EVALUATED -> with(run.metrics) {
                            "$eligible of $active eligible · $replyControls reply controls"
                        }
                        WorkflowReceipts.State.UNAVAILABLE -> "No verified active notification snapshot"
                        WorkflowReceipts.State.SOURCE_CHANGED -> "Source installation changed"
                        WorkflowReceipts.State.OVER_LIMIT -> "Too many posts for a verified bounded run"
                    }
                    MindInfoRow(detail, with(run.metrics) {
                        "$stale stale · $unknownTime unknown time · $ambiguous ambiguous or repeated"
                    }, mark = false)
                    MindInfoRow("${run.snapshotMs} ms snapshot · ${run.evaluationMs} ms evaluation", "Local evaluation · No model calls", mark = false)
                }
            }
        }
    }
}

@Composable
private fun MindHome(model: MindReadModel?, sources: SkillSources, skills: List<MindSkillRow>, onBack: () -> Unit, open: (MindPage) -> Unit,
    onUndoLearned: (Boolean) -> Unit, workflowRuns: Boolean) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var expanded by remember { mutableStateOf(setOf<String>()) }
    var note by remember { mutableStateOf<String?>(null) }
    val files = model?.files.orEmpty()
    val line = model?.let { if (it.learningPaused) "Learning is paused" else summary(it.memories.size, skills.size) }
    LumoPage("Lumo's mind", onBack = onBack, subtitle = line) {
        if (model?.advancedLearningEnabled == true && model.agents.isNotEmpty()) {
            MindSection("Learning") { MindLearningControls(model) }
        }

        val agents = MindTree.agents(model?.agents.orEmpty())
        if (agents.isNotEmpty()) MindSection("Working for you") {
            agents.forEachIndexed { i, agent ->
                if (i > 0) MindDivider()
                MindInfoRow(agent.title, agent.statusSentence, mark = agent.state == MindAgentState.WAITING_FOR_YOU)
            }
        }

        MindNavRow("Pi Durable companion") { open(MindPage.UsbCompanion) }

        if (workflowRuns) MindSection("Workflows") {
            MindNavRow("Recent workflow runs") { open(MindPage.WorkflowRuns) }
        }

        MindSection("Memories") {
            val memories = model?.memories.orEmpty()
            if (memories.isEmpty()) {
                if (model == null) MindEmpty("Loading…") else MindEmpty(when {
                    model.learningPaused -> "No saved memories. Learning is paused."
                    model.pendingCount > 0 -> "No saved memories yet. Choose Review memories now above."
                    else -> "No saved memories. In Agent, try “Remember that I prefer tea for breakfast.”"
                })
            }
            memories.forEachIndexed { i, memory ->
                if (i > 0) MindDivider()
                val detail = listOfNotNull("From ${MindTree.sourceLabel(memory.source)}", memory.expiresAtMillis?.let { "until ${shortDate(it)}" }).joinToString(" · ")
                MindEntryRow(memory.title, detail, suggested = memory.status == MindMemoryStatus.SUGGESTED) {
                    open(MindPage.Memory(memory.id))
                }
            }
            MindDivider()
            MindEntryRow("Home place", sources.homePlace.ifBlank { "Not set" }, suggested = false) { HomeEditor.open(HomeEdit.HomePlace(sources.homePlace)) }
            if (sources.learnedUndo) {
                MindDivider()
                MindNavRow("Undo learned changes") { scope.launch {
                    val kept = !BrainRunner.undoLearned(context)
                    onUndoLearned(kept)
                    note = if (kept) "Changes you edited later were kept." else null
                } }
            }
        }
        note?.let { Text(it, style = LumoType.footnote, color = LumoPalette.Label2) }

        MindSection("Skills") {
            if (skills.isEmpty()) MindEmpty(if (model == null) "Loading…" else "No skills available.")
            skills.forEachIndexed { i, row ->
                if (i > 0) MindDivider()
                MindEntryRow(row.title, row.detail, suggested = row.suggested) { open(MindPage.Skill(row.kind, row.id, row.suggested, row.title)) }
            }
        }

        MindSection("Files") {
            val rows = MindTree.visible(files, expanded)
            if (rows.isEmpty()) MindEmpty(if (model == null) "Loading…" else "No files yet")
            rows.forEachIndexed { i, file ->
                if (i > 0) MindDivider()
                MindFileRow(file, MindTree.fileMeta(file, files), open = file.relativePath in expanded) {
                    if (file.isDirectory) expanded = if (file.relativePath in expanded) expanded - file.relativePath else expanded + file.relativePath
                    else if (file.relativePath in setOf("system/profile.md", "system/rules.md")) open(MindPage.System(file.relativePath))
                    else if (file.relativePath.endsWith(".md")) open(MindPage.Doc(MindTree.name(file), file.relativePath))
                }
                if (file.isDirectory && file.relativePath in expanded) {
                    when (file.relativePath) {
                        "skills" -> MindEmpty(MindTree.SKILL_FILES_DESCRIPTION)
                        "episodes" -> MindEmpty(MindTree.EPISODES_DESCRIPTION)
                    }
                }
            }
        }
    }
}

private fun shortDate(millis: Long): String =
    java.time.format.DateTimeFormatter.ofPattern("d MMM", java.util.Locale.getDefault())
        .format(java.time.Instant.ofEpochMilli(millis).atZone(java.time.ZoneId.systemDefault()))

/** Read-only Markdown: headings, bullets, to-dos, quotes, bold, and code/table lines in monospace. [load] runs on IO. */
@Composable
private fun MindDoc(title: String, onBack: () -> Unit, load: suspend () -> String) {
    var lines by remember(title) { mutableStateOf<List<String>?>(null) }
    LaunchedEffect(title) { lines = withContext(Dispatchers.IO) { load().lines() } }
    LumoPage(title, onBack = onBack, scroll = false) {
        LazyColumn(Modifier.weight(1f), contentPadding = pageBottomPadding(), verticalArrangement = Arrangement.spacedBy(LumoSpace.tight)) {
            val current = lines
            when {
                current == null -> item { Text("Loading…", style = LumoType.subhead, color = LumoPalette.Label2) }
                current.all { it.isBlank() } -> item { Text("This file is empty.", style = LumoType.subhead, color = LumoPalette.Label2) }
                else -> {
                    val fenced = fencedLines(current)
                    items(current.indices.toList()) { i -> MarkdownRow(current[i], fenced[i]) }
                }
            }
        }
    }
}

private fun fencedLines(lines: List<String>): BooleanArray {
    val out = BooleanArray(lines.size)
    var inFence = false
    lines.forEachIndexed { i, line ->
        val fence = line.trimStart().startsWith("```")
        out[i] = inFence || fence
        if (fence) inFence = !inFence
    }
    return out
}

@Composable
private fun MarkdownRow(raw: String, fenced: Boolean) {
    val trimmed = raw.trimStart()
    when {
        fenced || trimmed.startsWith("|") -> {
            if (!trimmed.startsWith("```")) Text(raw, style = LumoType.footnote.copy(fontFamily = FontFamily.Monospace), color = LumoPalette.Label2, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        raw.isBlank() -> Spacer(Modifier.heightIn(min = LumoSpace.compact))
        trimmed.startsWith("#") -> {
            val level = trimmed.takeWhile { it == '#' }.length
            val style = when (level) { 1 -> LumoType.title2; 2 -> LumoType.headline; else -> LumoType.subhead.copy(fontWeight = FontWeight.SemiBold) }
            Text(inline(trimmed.drop(level).trim()), style = style, color = LumoPalette.Label, modifier = Modifier.padding(top = LumoSpace.small))
        }
        else -> {
            val line = MarkdownParser.parseLine(raw)
            // MarkdownParser reads "- [x] " as a bullet whose content starts with "[x] ".
            val done = line.kind == MarkdownBlockKind.BULLET && line.content.startsWith("[x] ", ignoreCase = true)
            val prefix = when {
                done -> "☑  "
                line.kind == MarkdownBlockKind.BULLET -> "•  "
                line.kind == MarkdownBlockKind.TODO -> "☐  "
                else -> ""
            }
            val indent = (raw.length - trimmed.length) / 2
            val color = if (line.kind == MarkdownBlockKind.QUOTE) LumoPalette.Label2 else LumoPalette.Label
            Text(inline(prefix + if (done) line.content.drop(4) else line.content), style = LumoType.body, color = color, modifier = Modifier.padding(start = LumoSpace.inset * indent))
        }
    }
}

/** **bold** and `code`; markers are dropped. */
private fun inline(text: String) = buildAnnotatedString {
    var i = 0
    while (i < text.length) {
        when {
            text.startsWith("**", i) && text.indexOf("**", i + 2) > i + 2 -> {
                val end = text.indexOf("**", i + 2)
                withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(text.substring(i + 2, end)) }
                i = end + 2
            }
            text[i] == '`' && text.indexOf('`', i + 1) > i + 1 -> {
                val end = text.indexOf('`', i + 1)
                withStyle(SpanStyle(fontFamily = FontFamily.Monospace, color = LumoPalette.Label2)) { append(text.substring(i + 1, end)) }
                i = end + 1
            }
            else -> append(text[i++])
        }
    }
}

private fun summary(memories: Int, skills: Int): String {
    fun count(n: Int, one: String, many: String) = "$n ${if (n == 1) one else many}"
    return "${count(memories, "memory", "memories")} · ${count(skills, "skill", "skills")}"
}

@Composable
private fun MindSection(title: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(LumoSpace.headerToGroup)) {
        Text(title, style = LumoType.sectionHeader, color = LumoPalette.Label3)
        Surface(shape = RoundedCornerShape(LumoRadii.insetGroup), color = LumoPalette.Group, modifier = Modifier.fillMaxWidth()) {
            Column { content() }
        }
    }
}

@Composable
private fun MindDivider() = HorizontalDivider(Modifier.padding(start = LumoSpace.inset), thickness = LumoSpace.hairline, color = LumoPalette.Separator)

@Composable
private fun MindEmpty(text: String) {
    Box(Modifier.fillMaxWidth().heightIn(min = LumoSpace.rowHeight).padding(horizontal = LumoSpace.inset), contentAlignment = Alignment.CenterStart) {
        Text(text, style = LumoType.body, color = LumoPalette.Label2)
    }
}

/** Title + one detail line; a lilac P10 dot marks an unconfirmed (suggested) entry. */
@Composable
private fun MindEntryRow(title: String, detail: String, suggested: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = LumoSpace.appRowHeight).clickable(onClick = onClick).padding(horizontal = LumoSpace.inset, vertical = LumoSpace.compact),
        verticalAlignment = Alignment.CenterVertically
    ) {
        MindTitleAndDetail(title, detail, suggested, Modifier.weight(1f))
        Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = LumoPalette.Label3, modifier = Modifier.size(LumoSpace.iconRow))
    }
}

/** A helper's title + its one live status sentence (Muse goal rows); a hand-back gets the lilac dot. */
@Composable
private fun MindInfoRow(title: String, detail: String, mark: Boolean) {
    Row(Modifier.fillMaxWidth().heightIn(min = LumoSpace.appRowHeight).padding(horizontal = LumoSpace.inset, vertical = LumoSpace.compact), verticalAlignment = Alignment.CenterVertically) {
        MindTitleAndDetail(title, detail, mark, Modifier.weight(1f))
    }
}

@Composable
private fun MindTitleAndDetail(title: String, detail: String, mark: Boolean, modifier: Modifier) {
    Column(modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = LumoType.body, color = LumoPalette.Label, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
            if (mark) {
                Spacer(Modifier.width(LumoSpace.compact))
                Box(Modifier.size(LumoSpace.inferenceDot).background(LumoPalette.Lilac, CircleShape))
            }
        }
        if (detail.isNotEmpty()) Text(detail, style = LumoType.footnote, color = LumoPalette.Label2, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun MindNavRow(title: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = LumoSpace.rowHeight).clickable(onClick = onClick).padding(horizontal = LumoSpace.inset, vertical = LumoSpace.small),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(title, style = LumoType.body, color = LumoPalette.Label, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = LumoPalette.Label3, modifier = Modifier.size(LumoSpace.iconRow))
    }
}

/** Folder rows toggle open/closed (chevron turns 90°); file rows open the viewer. Indent 16 dp per level. */
@Composable
private fun MindFileRow(node: MindFile, meta: String, open: Boolean, onClick: () -> Unit) {
    val depth = MindTree.depth(node)
    val turn by animateFloatAsState(if (open) 90f else 0f, GestureMotion.reveal(), label = "folder")
    Row(
        Modifier.fillMaxWidth().heightIn(min = LumoSpace.rowHeight).clickable(onClick = onClick)
            .padding(start = LumoSpace.inset + LumoSpace.inset * depth, end = LumoSpace.inset, top = LumoSpace.compact, bottom = LumoSpace.compact),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(LumoSpace.small)
    ) {
        Icon(
            if (node.isDirectory) Icons.Rounded.Folder else Icons.Rounded.Description,
            contentDescription = null,
            tint = if (node.isDirectory) LumoPalette.Tint else LumoPalette.Label2,
            modifier = Modifier.size(LumoSpace.iconRow)
        )
        Text(MindTree.name(node), style = LumoType.body, color = LumoPalette.Label, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        Text(meta, style = LumoType.footnote, color = LumoPalette.Label2)
        if (node.isDirectory) Icon(Icons.Rounded.ChevronRight, contentDescription = if (open) "Collapse" else "Expand", tint = LumoPalette.Label3, modifier = Modifier.size(LumoSpace.iconRow).rotate(turn))
    }
}
