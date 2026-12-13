package com.sudhansh6.lumo

import androidx.compose.animation.AnimatedContent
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private sealed interface MindPage {
    data object Home : MindPage
    data object WorkflowRuns : MindPage
    data object UsbCompanion : MindPage
    data object Activity : MindPage
    data object Backbone : MindPage
    data object Learning : MindPage
    data object Skills : MindPage
    data object Diagnostics : MindPage
    data class Memory(val id: String) : MindPage
    data class Skill(val kind: MindSkillRow.Kind, val id: String, val suggested: Boolean, val title: String) : MindPage
    data class System(val path: String) : MindPage
}

/** What Skills reads besides [MindReadModel]: Home skills, suggested routines, site readers, the home place, learned Undo. */
private data class SkillSources(val home: List<Skill> = emptyList(), val pending: List<Skill> = emptyList(),
    val recipes: List<Pair<Recipe, String>> = emptyList(), val homePlace: String = "", val learnedUndo: Boolean = false)

/** Settings → Lumo’s mind: what it did, what it learned, and the skills it can use. */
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
            MindPage.Home -> MindHome(model, skills, onBack = onClose, open = push)
            MindPage.Backbone -> MindBackbonePage(pop)
            MindPage.Activity -> MindActivity(model, config.config.nativeNoticeWorkflows.isNotEmpty(), pop, push)
            MindPage.Learning -> MindLearning(model, sources, pop, push) { learnedUndo = it }
            MindPage.Skills -> LumoPage("Skills", onBack = pop) {
                MindSection("What Lumo can do") {
                    if (skills.isEmpty()) MindEmpty(if (model == null) "Loading…" else "No skills available.")
                    skills.forEachIndexed { i, row ->
                        if (i > 0) MindDivider()
                        MindEntryRow(row.title, row.detail, suggested = row.suggested) {
                            openSkill(row, push)
                        }
                    }
                }
            }
            MindPage.WorkflowRuns -> MindWorkflowRuns(config, pop)
            MindPage.Diagnostics -> if (BuildConfig.DEBUG) {
                LumoPage("Developer diagnostics", onBack = pop) {
                    MindSection("Test tools") {
                        MindNavRow("Pi Durable USB pilot") { push(MindPage.UsbCompanion) }
                    }
                }
            }
            MindPage.UsbCompanion -> if (BuildConfig.DEBUG) MindUsbCompanionScreen(pop)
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

private fun openSkill(row: MindSkillRow, open: (MindPage) -> Unit) =
    open(MindPage.Skill(row.kind, row.id, row.suggested, row.title))

@Composable
private fun MindHome(model: MindReadModel?, skills: List<MindSkillRow>, onBack: () -> Unit, open: (MindPage) -> Unit) {
    val waiting = MindTree.agents(model?.agents.orEmpty()).filter { it.state == MindAgentState.WAITING_FOR_YOU }
    val suggestions = skills.filter { it.suggested }
    LumoPage("Lumo's mind", onBack = onBack) {
        if (waiting.isNotEmpty() || suggestions.isNotEmpty()) MindSection("Needs your attention") {
            waiting.forEachIndexed { i, agent ->
                if (i > 0) MindDivider()
                MindInfoRow(agent.title, agent.statusSentence, mark = true)
            }
            suggestions.forEachIndexed { i, row ->
                if (i > 0 || waiting.isNotEmpty()) MindDivider()
                MindEntryRow(row.title, row.detail, suggested = true) { openSkill(row, open) }
            }
        }
        MindSection("Overview") {
            MindEntryRow("Clients and wakes", "Client activity and what woke the Mind", false) { open(MindPage.Backbone) }
            MindDivider()
            MindEntryRow("Activity", "Recent work and what changed", false) { open(MindPage.Activity) }
            MindDivider()
            MindEntryRow("Learning", if (model?.learningPaused == true) "Paused" else "Saved memories and learning controls", false) {
                open(MindPage.Learning)
            }
            MindDivider()
            MindEntryRow("Skills", "Routines, Home behavior and source readers", false) { open(MindPage.Skills) }
        }
        if (BuildConfig.DEBUG) MindSection("Developer") {
            MindNavRow("Developer diagnostics") { open(MindPage.Diagnostics) }
        }
    }
}

@Composable
private fun MindBackbonePage(onBack: () -> Unit) {
    val context = LocalContext.current
    val version by MindBackbone.changes.collectAsState()
    var rows by remember { mutableStateOf(emptyList<MindBackbone.Entry>()) }
    LaunchedEffect(context, version) { rows = withContext(Dispatchers.IO) { MindBackbone.read(context) } }
    LumoPage("Clients and wakes", onBack = onBack, subtitle = "See what reached the Mind and why it woke. This history stays on your phone.") {
        if (context.phoneLocked()) MindEmpty("Unlock to see Mind activity.")
        else {
            val clock = android.text.format.DateFormat.getTimeFormat(context)
            fun time(at: Long): String = clock.format(java.util.Date(at))
            MindSection("Clients") {
                MindBackbone.Client.entries.forEachIndexed { index, client ->
                    if (index > 0) MindDivider()
                    val latest = rows.firstOrNull { it.client == client }
                    MindInfoRow(client.label, latest?.let { "${it.status.label} · ${time(it.at)}" }
                        ?: "No recent activity recorded", mark = false)
                }
            }
            MindSection("Recent activity") {
                if (rows.isEmpty()) MindEmpty("No activity recorded yet. This view doesn’t wake the Mind.")
                rows.take(20).forEachIndexed { index, row ->
                    if (index > 0) MindDivider()
                    val reasons = row.triggers.joinToString(" + ") { it.label }
                    MindInfoRow("${row.client.label} · ${row.status.label}",
                        "$reasons · ${time(row.at)}" + if (row.replayed) " · Resumed" else "", mark = false)
                }
            }
            MindEmpty("Only recorded Mind steps are shown. Local searches and routine UI updates don’t appear here.")
        }
    }
}

@Composable
private fun MindActivity(model: MindReadModel?, workflowRuns: Boolean, onBack: () -> Unit, open: (MindPage) -> Unit) {
    val context = LocalContext.current
    val days = MindTree.activityDays(model?.files.orEmpty())
    var localWork by remember { mutableStateOf<List<Pair<MindWorkContract.Event, Long>>>(emptyList()) }
    var sourceJob by remember { mutableStateOf<MindSourceJobs.Phase?>(null) }
    LaunchedEffect(context) {
        localWork = withContext(Dispatchers.IO) { MindWork.latest(context) }
        sourceJob = withContext(Dispatchers.IO) { MindSourceJobs.latest(context) }
        LumoBus.events.collect { event ->
            if (event.type == "mind.work.updated") localWork = withContext(Dispatchers.IO) { MindWork.latest(context) }
            if (event.type == MindSourceJobs.UPDATED) sourceJob = withContext(Dispatchers.IO) { MindSourceJobs.latest(context) }
        }
    }
    var receipts by remember(days) { mutableStateOf<List<MindActivityReceipt>?>(null) }
    LaunchedEffect(model, days) {
        receipts = withContext(Dispatchers.IO) {
            if (context.phoneLocked()) emptyList() else days.flatMap { path ->
                MindTree.activityReceipts(MindRuntime.readFile(context, path).orEmpty())
            }.sortedByDescending { it.at }.take(24).takeUnless { context.phoneLocked() }.orEmpty()
        }
    }
    val workers = MindTree.agents(model?.agents.orEmpty()).filter { it.state == MindAgentState.RUNNING || it.state == MindAgentState.WAITING_FOR_YOU }
    LumoPage("Activity", onBack = onBack, subtitle = "On this phone") {
        if (workers.isNotEmpty()) MindSection("In progress") {
            workers.forEachIndexed { i, agent ->
                if (i > 0) MindDivider()
                MindInfoRow(agent.title, agent.statusSentence, mark = agent.state == MindAgentState.WAITING_FOR_YOU)
            }
        }
        sourceJob?.takeUnless { context.phoneLocked() }?.let { job ->
            MindSection("Website refresh") { MindInfoRow(job.label, "On this phone", mark = job == MindSourceJobs.Phase.BLOCKED) }
        }
        if (localWork.isNotEmpty() && !context.phoneLocked()) MindSection("On-phone work") {
            localWork.forEachIndexed { index, (event, at) ->
                if (index > 0) MindDivider()
                MindInfoRow(event.label, shortDate(at), mark = false)
            }
        }
        MindSection("Recent changes") {
            when {
                context.phoneLocked() -> MindEmpty("Unlock this phone to see activity.")
                model == null || receipts == null -> MindEmpty("Loading…")
                receipts.orEmpty().isEmpty() -> MindEmpty("No memory changes or completed skills recorded yet.")
                else -> receipts.orEmpty().forEachIndexed { i, receipt ->
                    if (i > 0) MindDivider()
                    val detail = listOfNotNull(shortDate(receipt.at.toEpochMilli()), receipt.source?.let(MindTree::sourceLabel)).joinToString(" · ")
                    MindInfoRow(receipt.action, detail, mark = false)
                }
            }
        }
        if (workflowRuns) MindSection("Workflows") {
            MindNavRow("Recent workflow runs") { open(MindPage.WorkflowRuns) }
        }
    }
}

@Composable
private fun MindLearning(model: MindReadModel?, sources: SkillSources, onBack: () -> Unit, open: (MindPage) -> Unit,
    onUndoLearned: (Boolean) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var note by remember { mutableStateOf<String?>(null) }
    LumoPage("Learning", onBack = onBack) {
        if (model?.advancedLearningEnabled == true && model.agents.isNotEmpty()) {
            MindSection("Learning controls") { MindLearningControls(model) }
            MindSection("Your instructions") {
                MindNavRow("Standing rules") { open(MindPage.System("system/rules.md")) }
                MindDivider()
                MindNavRow("Profile") { open(MindPage.System("system/profile.md")) }
            }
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

    }
}

private fun shortDate(millis: Long): String =
    java.time.format.DateTimeFormatter.ofPattern("d MMM", java.util.Locale.getDefault())
        .format(java.time.Instant.ofEpochMilli(millis).atZone(java.time.ZoneId.systemDefault()))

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
