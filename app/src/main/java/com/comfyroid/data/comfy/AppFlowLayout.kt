package com.comfyroid.data.comfy

import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement

// This namespace belongs to Comfyroid. Leave ComfyUI's linearData and linearMode alone.
@Serializable
internal data class AppFlowLayout(val version: Int, val sections: List<AppFlowSection>, val hidden: List<AppFlowField> = emptyList())

@Serializable
internal data class AppFlowSection(val title: String, val fields: List<AppFlowField>)

@Serializable
internal data class AppFlowField(val nodeId: String, val input: String, val label: String? = null, val defaultValue: String? = null)

private val layoutJson = Json { ignoreUnknownKeys = true }

internal fun WorkflowDocument.appFlowLayout(): AppFlowLayout? {
    val extra = json["extra"] as? JsonObject ?: return null
    val layout = (extra["comfyroid"] as? JsonObject)?.get("appFlow") ?: return null
    return try {
        layoutJson.decodeFromJsonElement<AppFlowLayout>(layout).takeIf { it.version == 1 }
    } catch (_: SerializationException) {
        null
    }
}

// Return a new workflow file without touching the graph, editor state, or session overrides.
internal fun WorkflowDocument.withAppFlow(layout: AppFlowLayout, replace: Boolean = false): JsonObject {
    fun JsonObject.optionalObject(key: String): JsonObject {
        val value = this[key]
        if (value == null || value == JsonNull) return JsonObject(emptyMap())
        return requireNotNull(value as? JsonObject) { "Cannot replace existing $key metadata" }
    }
    val extra = json.optionalObject("extra")
    val namespace = extra.optionalObject("comfyroid")
    if ("appFlow" in namespace) {
        // Never downgrade a newer layout or discard extension fields on re-export.
        requireNotNull(appFlowLayout()) { "Unsupported app flow layout" }
        if (!replace) return json
    }
    val existing = namespace.optionalObject("appFlow") - "hidden"
    val updated = JsonObject(existing + (layoutJson.encodeToJsonElement(layout) as JsonObject))
    val extended = JsonObject(namespace + ("appFlow" to updated))
    return JsonObject(json + ("extra" to JsonObject(extra + ("comfyroid" to extended))))
}
