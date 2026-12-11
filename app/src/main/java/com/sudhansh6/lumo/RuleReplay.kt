package com.sudhansh6.lumo

import java.time.ZonedDateTime

/** Read-only comparison on the same inputs and clock the configured Home rules actually use. */
internal object RuleReplay {
    fun focus(
        current: List<Skill>, candidate: List<Skill>, model: FocusModel?, now: ZonedDateTime,
        decisions: Map<String, Decision>, installed: (String) -> Boolean = { true },
    ): List<ReadingItem> {
        if (current == candidate || model == null || model.gathering || model.unavailable) return emptyList()
        val evidence = FocusSkillEvidence.items(model)
        if (evidence.isEmpty()) return listOf(ReadingItem("Rule replay", "No matching records available to test in this Focus yet."))
        data class Card(val title: String, val detail: String, val actions: List<SkillAction>)
        fun visible(skills: List<Skill>): Map<Pair<String, String>, Card> = HomeFloor.compose(
            emptyList(), skills, now, decisions = decisions, collectionId = model.focus.id,
            collectionTitle = model.focus.title, installed = installed, focusEvidence = evidence,
        ).skills.associate { (it.skill.id to it.item.id) to Card(it.skill.show.title.ifBlank { it.skill.label },
            SkillEngine.displayDetail(it.item, it.skill), it.skill.show.actions) }
        val before = visible(current)
        val after = visible(candidate)
        return buildList {
            (after.keys - before.keys).take(2).forEach { add(ReadingItem(after.getValue(it).title, "Would appear on matching Focus evidence now")) }
            (before.keys - after.keys).take(2).forEach { add(ReadingItem(before.getValue(it).title, "Would no longer appear now")) }
            if (isEmpty()) {
                val changed = after.keys.intersect(before.keys).filter { before[it] != after[it] }
                changed.take(2).forEach { key ->
                    val old = before.getValue(key)
                    val new = after.getValue(key)
                    add(ReadingItem(new.title, if (new.title != old.title) "Would replace " + old.title else "Would update this card"))
                }
            }
            if (isEmpty()) add(ReadingItem("Rule replay", "No visible changes on current Focus records at this time."))
        }.take(3)
    }
}
