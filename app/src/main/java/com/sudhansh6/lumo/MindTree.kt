package com.sudhansh6.lumo

import java.time.Instant

/** One row of Lumo's mind → Skills. [kind] picks the editor; [suggested] gets the lilac dot and sorts first. */
internal data class MindSkillRow(val kind: Kind, val id: String, val title: String, val detail: String, val suggested: Boolean) {
    enum class Kind { HOME, LEARNED, RECIPE }
}

/** A local receipt contains the time and action kind, never memory text or skill inputs. */
internal data class MindActivityReceipt(val at: Instant, val action: String, val source: MindSource?)

/** Display helpers for Settings → Lumo’s mind over [MindReadModel]. */
internal object MindTree {
    private val dayFile = Regex("""episodes/\d{4}-\d{2}-\d{2}\.md""")

    fun activityDays(files: List<MindFile>): List<String> = files.asSequence()
        .filter { !it.isDirectory && dayFile.matches(it.relativePath) }
        .map { it.relativePath }.distinct().sortedDescending().take(7).toList()

    fun activityReceipts(text: String): List<MindActivityReceipt> = text.lineSequence().mapNotNull { line ->
        if (!line.startsWith("- ")) return@mapNotNull null
        val fields = line.removePrefix("- ").split(" | ")
        if (fields.size != 5 || fields[1] != "action" || fields[4] != "completed") return@mapNotNull null
        val at = runCatching { Instant.parse(fields[0]) }.getOrNull() ?: return@mapNotNull null
        val action = when (fields[2]) {
            "memory_added" -> "Memory added"
            "memory_updated" -> "Memory updated"
            "memory_forgotten" -> "Memory forgotten"
            "skill_run" -> "Skill completed"
            else -> return@mapNotNull null
        }
        val source = MindSource.entries.firstOrNull { it.name == fields[3] }
        if (source == null && (fields[3] != "NONE" || fields[2] != "skill_run")) return@mapNotNull null
        MindActivityReceipt(at, action, source)
    }.toList()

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
