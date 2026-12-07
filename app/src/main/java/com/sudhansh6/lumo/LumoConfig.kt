package com.sudhansh6.lumo

import android.content.Context

data class LumoConfig(
    val baseUrl: String,
    val apiKey: String,
    val model: String,
    val transcribeModel: String? = null,
    val settings: AiSettings = AiSettings(),
)

object LumoConfigStore {
    fun read(context: Context): LumoConfig? {
        val settings = SettingsStore.read(context)
        if (settings.baseUrl.isBlank() || settings.model.isBlank()) return null
        return LumoConfig(settings.baseUrl, settings.apiKey.trim(), settings.model, settings.transcribeModel, settings)
    }

    fun importExternal(context: Context) {
        SettingsStore.read(context)
    }
}
