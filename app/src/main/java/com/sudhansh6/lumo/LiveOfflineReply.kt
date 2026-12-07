package com.sudhansh6.lumo

/** On-device replies. Focus details are for the screen, never a cloud tool result or spoken aloud. */
internal data class LiveOfflineReply(
    @LogContent val display: String,
    @LogContent val spoken: String,
    val card: AskCard? = null,
    val cue: LiveLocalTools.Cue.OpenFocus? = null
) {
    companion object {
        suspend fun focus(text: String, lookup: suspend (String) -> FocusModel?): LiveOfflineReply? {
            val name = FocusTool.name(text)
            val model = name?.let { lookup(it) }
            if (model == null) {
                if (!FocusTool.explicit(text)) return null // Keep normal search for ambiguous commands.
                val missing = "I couldn’t find that Focus on this phone."
                return LiveOfflineReply(missing, missing)
            }
            val focus = model.focus
            val rows = model.items.asSequence().filter { it.kind != FocusKind.PHOTO }.take(4).map { item ->
                ReadingItem(item.title.take(120), listOf(item.kind.label, item.text.take(180)).filter(String::isNotBlank).joinToString(" · "))
            }.toList()
            return LiveOfflineReply(
                FocusTool.render(model), "Your Focus is on screen.",
                AskCard(focus.title, rows).takeIf { rows.isNotEmpty() },
                LiveLocalTools.Cue.OpenFocus(focus.id, focus.title.take(80))
            )
        }

        fun search(card: AskCard?): LiveOfflineReply {
            val answer = card?.rows?.joinToString(". ") { it.title }?.take(350) ?: "I didn't find a match on this phone."
            return LiveOfflineReply(answer, answer, card)
        }
    }
}
