package com.sudhansh6.lumo

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.Locale

/** The spoken names, saved IDs and displayed sections share one vocabulary. */
internal object HomeLayout {
    private val names = mapOf(
        UiHomeSectionId.GENERATED to listOf("For you", "Lumo noticed", "generated"),
        UiHomeSectionId.NEEDS_YOU to listOf("Needs you"),
        UiHomeSectionId.RECENT_UPDATES to listOf("Recent updates"),
        UiHomeSectionId.COMING_UP to listOf("Coming up", "calendar"),
        UiHomeSectionId.FOCUS to listOf("Focus", "focuses"),
        UiHomeSectionId.RECENT_NOTES to listOf("Recent pages", "recent notes"),
        UiHomeSectionId.PINNED_SHORTCUTS to listOf("Pinned shortcuts", "shortcuts"),
        UiHomeSectionId.QUICK_CAPTURE to listOf("Quick capture"),
        UiHomeSectionId.READING to listOf("Reading")
    )
    val defaults = UiHomeSectionId.entries.map { UiHomeSection(it, it !in setOf(UiHomeSectionId.READING, UiHomeSectionId.QUICK_CAPTURE)) }

    fun label(id: UiHomeSectionId) = names.getValue(id).first()
    fun label(destination: UiDestination) = destination.name.lowercase(Locale.ROOT).replace('_', ' ').replaceFirstChar(Char::uppercaseChar)

    /** Expand the old composite section in place. Reading and capture didn't render in v1; keep Home quiet. */
    fun migrateV1(config: UiConfig): UiConfig = config.copy(homeSections = config.homeSections.flatMap { section ->
        when (section.id) {
            UiHomeSectionId.GENERATED -> listOf(section) + listOf(UiHomeSectionId.NEEDS_YOU, UiHomeSectionId.RECENT_UPDATES,
                UiHomeSectionId.COMING_UP, UiHomeSectionId.FOCUS).filter { id -> config.homeSections.none { it.id == id } }
                .map { UiHomeSection(it, section.visible) }
            UiHomeSectionId.READING, UiHomeSectionId.QUICK_CAPTURE -> listOf(section.copy(visible = false))
            else -> listOf(section)
        }
    })

}
