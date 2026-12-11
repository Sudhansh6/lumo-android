package com.sudhansh6.lumo

import android.content.Context

/** Search and Ask use the same confirmed collection and revalidate its live source evidence. */
internal object FocusSearch {
    suspend fun items(context: Context, id: String, expected: Focus? = null): List<FocusItem> {
        if (!FocusRuntime.unlocked(context)) return emptyList()
        val model = FocusRuntime.models.value[id] ?: return emptyList()
        if (expected != null && model.focus != expected) return emptyList()
        val store = PhoneAskEvidenceStore(context)
        return model.items.filter { item ->
            item.citation == null || FocusLocalEvidence.resolve(store, model.focus.title, item.citation) != null
        }
    }

    /** Some Focus items use a different ID from the canonical row in the shared search index. */
    fun indexIds(items: List<FocusItem>): Set<String> = buildSet {
        for (item in items) {
            add(item.id)
            item.citation?.item?.hit?.id?.let { add(it) }
        }
    }
}
