package com.sudhansh6.lumo

import java.util.Locale

/** A bounded projection of one Focus into the existing declarative skill engine. No workflow lives here. */
internal object FocusSkillEvidence {
    private const val PREFIX = "focus-row:"
    fun items(model: FocusModel?): List<Item> = if (model == null || model.gathering || model.unavailable) emptyList()
        else model.items.asSequence().filterNot { it.done }.take(160).map { row ->
            val timedSource = row.source in setOf("calendar", "device")
            val start = row.departure ?: row.start.takeIf { timedSource }
            val end = row.end.takeIf { timedSource }
            Item("$PREFIX${row.id}", "focus", title = row.title, text = row.text, at = start ?: model.focus.createdAt,
                start = start, end = end, facts = setOf("kind.${row.kind.name.lowercase(Locale.ROOT)}") +
                    if (start != null) setOf("has_start") else emptySet(),
                scope = model.focus.id, scopeTitle = model.focus.title)
        }.toList()

    fun rowId(item: Item): String? = item.id.removePrefix(PREFIX).takeIf { item.source == "focus" && item.id.startsWith(PREFIX) }
}
