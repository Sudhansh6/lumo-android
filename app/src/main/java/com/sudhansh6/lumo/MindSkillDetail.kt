package com.sudhansh6.lumo

import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.Composable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** Present only the effective, user-visible skill definition, never the toolbox prompt or raw reader request. */
internal data class MindSkillContent(val heading: String, val lines: List<String>)

internal object MindSkillDetail {
    fun home(skill: Skill): List<MindSkillContent> = buildList {
        add(MindSkillContent("Matches", if (skill.match.isEmpty()) listOf("No matching conditions.") else
            skill.match.mapIndexed { index, condition -> "${index + 1}. ${match(condition)}" }))
        skill.run?.let { run -> add(MindSkillContent("Routine", listOf("Schedule: ${run.schedule}", run.prompt))) }
        skill.window?.let { window ->
            val timing = buildList {
                window.routine?.let { add("Schedule: $it") }
                window.before?.let { add("Window: ${duration(it)} before and ${duration(window.after)} after ${window.anchor ?: "the event"}") }
                window.answers.forEach { (name, rule) ->
                    add(listOfNotNull(name, rule.eq?.let { "is $it" }, rule.gte?.let { "at least $it" },
                        rule.lte?.let { "at most $it" }, "minimum confidence ${(rule.confidence * 100).toInt()}%").joinToString(" · "))
                }
            }
            if (timing.isNotEmpty()) add(MindSkillContent("When it applies", timing))
        }
        if (skill.ask.isNotEmpty()) add(MindSkillContent("Classifier questions", skill.ask.flatMap { (name, question) ->
            val choices = when (val criteria = question.criteria) {
                is JsonObject -> criteria.entries.map { (key, value) -> "$key: ${(value as? JsonPrimitive)?.contentOrNull ?: "Defined in this skill"}" }
                is JsonArray -> criteria.mapIndexed { i, value -> "$i: ${(value as? JsonPrimitive)?.contentOrNull ?: "Defined in this skill"}" }
                else -> emptyList()
            }
            listOf("$name: ${question.instructions}") + choices
        }))
        val show = skill.show
        add(MindSkillContent("What it shows", buildList {
            add(if (show.section == "none") "Works behind Home; no card." else "Home section: ${MindTree.sectionLabel(show.section) ?: show.section}")
            if (show.section != "none") {
                add("Maximum age: ${duration(show.maxAge)}")
                if (show.sameLocalDay) add("Only on the item’s local day.")
                if (show.title.isNotBlank()) add("Card title: ${show.title}")
                show.detail?.takeIf(String::isNotBlank)?.let { add("Card detail: $it") }
                add("Priority: ${show.priority} · Group by ${skill.group}")
            }
            skill.into?.let { add("Focus: $it") }
            show.actions.forEach { action -> add("Action: ${action.label.ifBlank { action.tool }}") }
        }))
        if (skill.origin.isNotBlank()) add(MindSkillContent("Origin", listOf(skill.origin)))
    }

    fun reader(recipe: Recipe): List<MindSkillContent> = listOf(MindSkillContent("Reader plan", buildList {
        add(Recipes.purpose(recipe.purpose)?.label ?: "Reads this website.")
        if (recipe.inputs.isNotEmpty()) add("Inputs: ${recipe.inputs.joinToString()}")
        recipe.steps.forEachIndexed { i, step ->
            add("${i + 1}. " + when (step) {
                is RecipeStep.Load -> "Open a page on the connected website"
                is RecipeStep.Wait -> "Wait for the expected page element"
                is RecipeStep.Fetch -> "Read a same-site endpoint (${step.method})"
            })
        }
        if (recipe.extract.isNotBlank()) add("Extract structured fields from the read result.")
        if (recipe.output.isNotBlank()) add("Output format: ${recipe.output}")
        if (recipe.steps.isEmpty() && recipe.extract.isBlank()) add("No reader steps are available yet.")
    }))

    private fun match(condition: SkillMatch): String = buildList {
        condition.source?.let { add("Source: ${source(it)}") }
        condition.app?.let { add("App: $it") }
        condition.from?.let { add("Sender pattern: $it") }
        condition.title?.let { add("Title pattern: $it") }
        condition.text?.let { add("Text pattern: $it") }
        if (condition.facts.isNotEmpty()) add("Required signals: ${condition.facts.sorted().joinToString()}")
        condition.within?.let { add("Within ${duration(it)}") }
        if (condition.not.isNotEmpty()) add("Exclude ${condition.not.joinToString(" or ") { "(${match(it)})" }}")
    }.ifEmpty { listOf("Any item") }.joinToString(" · ")

    private fun source(id: String): String = when (id) {
        "notification" -> "Notifications"; "mail" -> "Email"; "calendar" -> "Calendar"; "web" -> "Website"
        "note" -> "Notes"; "device" -> "Device"; "focus" -> "Focus"; else -> id
    }

    private fun duration(seconds: Long): String = buildList {
        listOf(86400L to "day", 3600L to "hour", 60L to "minute", 1L to "second").forEach { (scale, unit) ->
            val amount = if (scale == 86400L) seconds / scale else (seconds % when (scale) {
                3600L -> 86400L; 60L -> 3600L; else -> 60L
            }) / scale
            if (amount > 0) add("$amount $unit" + if (amount == 1L) "" else "s")
        }
    }.ifEmpty { listOf("0 seconds") }.joinToString(" ")
}

@Composable
internal fun MindSkillContentSections(content: List<MindSkillContent>) {
    content.forEach { section ->
        SettingsSection(section.heading) {
            SelectionContainer {
                SettingsFootnote(section.lines.joinToString("\n\n") { ApiErrorBody.redact(it) }, LumoPalette.Label)
            }
        }
    }
}
