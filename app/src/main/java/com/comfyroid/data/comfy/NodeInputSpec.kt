package com.comfyroid.data.comfy

import java.io.IOException
import java.math.BigDecimal
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject

internal data class NodeInputSpec(
    val kind: String,
    val required: Boolean,
    val choices: List<String> = emptyList(),
    val min: BigDecimal? = null,
    val max: BigDecimal? = null,
    val multiline: Boolean = false,
)

internal fun parseInputSpecs(body: String, classType: String): Map<String, NodeInputSpec> {
    val node = Json.parseToJsonElement(body).jsonObject[classType] as? JsonObject
    val input = node?.get("input") as? JsonObject ?: throw IOException("Missing node input schema")
    val order = node["input_order"] as? JsonObject
    return buildMap {
        for (group in listOf("required", "optional")) {
            val fields = input[group]?.jsonObject ?: continue
            val names = (order?.get(group) as? JsonArray)?.map {
                (it as? JsonPrimitive)?.contentOrNull ?: throw IOException("Invalid input order")
            } ?: fields.keys.toList()
            if (names.size != fields.size || names.toSet() != fields.keys) throw IOException("Inconsistent input order")
            for (name in names) {
                val field = fields[name] as? JsonArray ?: throw IOException("Invalid input descriptor")
                field.toInputSpec(required = group == "required")?.let { put(name, it) }
            }
        }
    }
}

private fun JsonArray.toInputSpec(required: Boolean): NodeInputSpec? {
    // Legacy combos use the list itself as the type. Newer nodes use COMBO with options.
    val type = firstOrNull() ?: throw IOException("Missing input type")
    val kind = when (type) {
        is JsonArray -> "COMBO"
        is JsonPrimitive -> type.contentOrNull ?: throw IOException("Missing input type")
        else -> return null
    }
    when (kind) {
        "INT", "FLOAT", "STRING", "BOOLEAN", "COMBO" -> Unit
        else -> return null
    }
    val config = getOrNull(1)?.jsonObject
    fun property(key: String) = config?.get(key) as? JsonPrimitive
    if (property("forceInput")?.booleanOrNull == true) return null
    if (property("multiselect")?.booleanOrNull == true || config?.get("default") is JsonArray) return null
    val choices = if (kind == "COMBO") {
        val options = type as? JsonArray ?: config?.get("options") as? JsonArray
            ?: throw IOException("Missing combo options")
        options.map { (it as? JsonPrimitive)?.contentOrNull ?: return null }
    } else {
        emptyList()
    }
    return NodeInputSpec(
        kind = kind,
        required = required,
        choices = choices,
        min = property("min")?.contentOrNull?.toBigDecimalOrNull(),
        max = property("max")?.contentOrNull?.toBigDecimalOrNull(),
        multiline = property("multiline")?.booleanOrNull == true,
    )
}
