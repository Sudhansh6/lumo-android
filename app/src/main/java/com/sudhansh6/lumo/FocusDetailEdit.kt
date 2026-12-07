package com.sudhansh6.lumo

internal enum class FocusField(val label: String, val limit: Int) {
    NAME("Edit name", FocusRules.MAX_TITLE), INCLUDES("Edit what it includes", 420)
}

/** An inline form submits data for the existing Focus ID. It has no route or back-stack effects. */
internal data class FocusDetailEdit(val field: FocusField, val original: String, val value: String = original) {
    fun changedValue(): String? {
        val clean = if (field == FocusField.NAME) FocusRules.clean(value) else value.trim().take(field.limit).trimEnd()
        return clean.takeIf { it != original.trim() && (field != FocusField.NAME || it.isNotBlank()) }
    }

    fun applyTo(profile: FocusProfile): FocusProfile? {
        if (field != FocusField.INCLUDES) return null
        val description = changedValue() ?: return null
        val structured = profile.editedFrom(description) ?: profile.copy(entities = emptyList(), includes = emptyList())
        return structured.copy(description = description, edited = true)
    }
}
