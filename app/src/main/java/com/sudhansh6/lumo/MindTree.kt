package com.sudhansh6.lumo

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/** One row of Lumo's mind → Skills. [kind] picks the editor; [suggested] gets the lilac dot and sorts first. */
internal data class MindSkillRow(val kind: Kind, val id: String, val title: String, val detail: String, val suggested: Boolean) {
    enum class Kind { HOME, LEARNED, RECIPE }
}

/** Display helpers for Settings → Lumo's mind over C·2's [MindReadModel]. Pure, so they're unit-tested on the JVM. */
internal object MindTree {
    fun depth(file: MindFile): Int = file.relativePath.count { it == '/' }
    fun name(file: MindFile): String = file.relativePath.substringAfterLast('/')

    /** Rows visible when only [expanded] folders are open; a closed folder hides everything beneath it. */
    fun visible(files: List<MindFile>, expanded: Set<String>): List<MindFile> {
        val out = mutableListOf<MindFile>()
        var hiddenBelow = Int.MAX_VALUE
        for (file in files) {
            val depth = depth(file)
            if (depth > hiddenBelow) continue
            hiddenBelow = Int.MAX_VALUE
            out += file
            if (file.isDirectory && file.relativePath !in expanded) hiddenBelow = depth
        }
        return out
    }

    fun size(bytes: Long): String = when {
        bytes < 1024 -> "$bytes B"
        bytes < 1024 * 1024 -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
        else -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
    }

    const val EPISODES_DESCRIPTION = "A local log of requested memory changes and successful skill runs. It saves the event and time, not what was remembered or what a skill did."
    const val SKILL_FILES_DESCRIPTION = "The Skills list includes built-in and Agent-authored skills. This folder only holds files for learned routines saved on this phone."

    fun fileMeta(file: MindFile, all: List<MindFile>): String {
        if (!file.isDirectory) return size(file.sizeBytes)
        val children = all.filter { it.relativePath.substringBeforeLast('/', "") == file.relativePath }
        return when (file.relativePath) {
            "skills" -> {
                val count = children.count { it.isDirectory }
                if (count == 0) "No learned files" else if (count == 1) "1 local folder" else "$count local folders"
            }
            "episodes" -> {
                val count = children.count { !it.isDirectory && it.relativePath.endsWith(".md") }
                if (count == 0) "No activity yet" else if (count == 1) "1 day" else "$count days"
            }
            else -> if (children.size == 1) "1 item" else "${children.size} items"
        }
    }

    fun episodeBody(text: String, zone: ZoneId = ZoneId.systemDefault()): String {
        val formatter = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withZone(zone)
        val entries = text.lineSequence().mapNotNull { line ->
            if (!line.startsWith("- ")) return@mapNotNull null
            val fields = line.removePrefix("- ").split(" | ")
            if (fields.size != 5 || fields[1] != "action" || fields[4] != "completed") return@mapNotNull null
            val time = runCatching { Instant.parse(fields[0]) }.getOrNull() ?: return@mapNotNull null
            val action = when (fields[2]) {
                "memory_added" -> "Memory added"
                "memory_updated" -> "Memory updated"
                "memory_forgotten" -> "Memory forgotten"
                "skill_run" -> "Skill completed"
                else -> return@mapNotNull null
            }
            val source = MindSource.entries.firstOrNull { it.name == fields[3] }?.let(::sourceLabel)
            "- ${formatter.format(time)} · $action" + (source?.let { " · $it" } ?: "")
        }.joinToString("\n")
        return if (entries.isBlank()) "No recorded activity on this day." else "$EPISODES_DESCRIPTION\n\n$entries"
    }

    /** Markdown body without a leading `---` front-matter block. */
    fun body(text: String): String {
        if (!text.startsWith("---")) return text
        val end = text.indexOf("\n---", 3).takeIf { it > 0 } ?: return text
        val next = text.indexOf('\n', end + 1)
        return if (next < 0) "" else text.substring(next + 1)
    }

    /** Hand-backs first, then the fixed role order. */
    fun agents(agents: List<MindAgent>): List<MindAgent> =
        agents.sortedWith(compareBy({ it.state != MindAgentState.WAITING_FOR_YOU }, { it.role.ordinal }))

    private val sections = mapOf("needs" to "Needs you", "now" to "Now", "arriving" to "Arriving today", "todo" to "To do", "coming" to "Coming up", "updates" to "Updates")
    fun sectionLabel(section: String): String? = sections[section]

    /**
     * What Lumo does, as one list: Home skills (built-ins with saved edits), routines the agent suggested,
     * learned step sequences and site readers ([recipes] carry their site's name). Suggestions first; otherwise source order.
     */
    fun skills(home: List<Skill>, pending: List<Skill>, learned: List<MindSkill>, recipes: List<Pair<Recipe, String>>): List<MindSkillRow> = (
        pending.map { MindSkillRow(MindSkillRow.Kind.HOME, it.id, it.label, "Suggested routine · tap to review", suggested = true) } +
        home.map { skill ->
            val shows = sectionLabel(skill.show.section)?.let { "Shows in $it" } ?: "Works behind Home"
            MindSkillRow(MindSkillRow.Kind.HOME, skill.id, skill.label, if (skill.enabled) shows else "Off", suggested = false)
        } +
        learned.map { skill ->
            val steps = skill.steps.joinToString(" then ") { it.replaceFirstChar(Char::lowercaseChar) }
            val state = when (skill.status) {
                MindSkillStatus.SUGGESTED -> "tap to review"
                MindSkillStatus.DISABLED -> "off"
                MindSkillStatus.CONFIRMED -> when (skill.successCount) { 0 -> "not run yet"; 1 -> "ran once"; else -> "ran ${skill.successCount} times" }
            }
            MindSkillRow(MindSkillRow.Kind.LEARNED, skill.id, skill.title, (if (steps.isEmpty()) "Learned" else "Learned: $steps") + " · $state",
                suggested = skill.status == MindSkillStatus.SUGGESTED)
        } +
        recipes.map { (recipe, site) ->
            val reads = Recipes.purpose(recipe.purpose)?.label?.replaceFirstChar(Char::lowercaseChar) ?: "this site"
            val state = when (recipe.status) {
                RecipeStatus.READY -> "Ready"; RecipeStatus.STALE -> "Needs a fix"; RecipeStatus.FIXING -> "Fixing"; RecipeStatus.FAILED -> "Not working"
            }
            MindSkillRow(MindSkillRow.Kind.RECIPE, recipe.id, site, "Reads $reads · $state", suggested = false)
        }
    ).sortedBy { !it.suggested }

    fun sourceLabel(source: MindSource): String = when (source) {
        MindSource.NOTIFICATION -> "Notifications"
        MindSource.CALENDAR -> "Calendar"
        MindSource.NOTE -> "Notes"
        MindSource.ASK -> "Agent"
        MindSource.IMPORT -> "Imports"
        MindSource.CONTROLS -> "Control Center"
        MindSource.LEARNED -> "Learned cues"
    }
}
