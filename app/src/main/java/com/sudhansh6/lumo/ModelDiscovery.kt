package com.sudhansh6.lumo

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

object ModelCatalog {
    fun parseIds(body: String): List<String> {
        val root = Json.parseToJsonElement(body).jsonObject
        val models = root["data"] as? JsonArray ?: root["models"] as? JsonArray
            ?: error("The provider response has no model list")
        return models.mapNotNull { item ->
            when (item) {
                is JsonObject -> item["id"]?.jsonPrimitive?.contentOrNull
                    ?: item["name"]?.jsonPrimitive?.contentOrNull
                else -> null
            }
        }.filter(String::isNotBlank).distinct()
    }
}

object ModelDiscovery {
    suspend fun connect(baseUrl: String, apiKey: String): List<String> = withContext(Dispatchers.IO) {
        GeminiClient.discoverModels(baseUrl, apiKey)
    }
}
