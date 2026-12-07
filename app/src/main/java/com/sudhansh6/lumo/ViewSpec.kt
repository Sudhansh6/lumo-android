package com.sudhansh6.lumo

import kotlinx.serialization.Serializable
import java.util.Locale

/** Shared Ask/Live reading rows. Home composition is owned only by SkillEngine + HomeFloor. */
@Serializable
data class ReadingItem(val title: String = "", val source: String = "", val uri: String = "")

/** Fixed native/HTML action boundary; never accepts arbitrary intent schemes. */
object HomeSpecRules {
    private val uriSchemes = setOf("https", "geo", "tel", "mailto", "content")
    fun isSafeUri(value: String): Boolean = value.isNotBlank() && runCatching {
        java.net.URI(value).scheme?.lowercase(Locale.ROOT) in uriSchemes
    }.getOrDefault(false)
}
