package com.comfyroid.data.comfy

import java.io.IOException
import java.math.BigDecimal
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
    val upload: String? = null,
    val variants: Map<String, Map<String, NodeInputSpec>>? = null,
    val typedOptions: List<JsonPrimitive> = emptyList(),
)

internal fun parseInputSpecs(node: JsonObject): Map<String, NodeInputSpec> {
    val input = node["input"] as? JsonObject ?: throw IOException("Missing node input schema")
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
    if (kind == "COMFY_DYNAMICCOMBO_V3") {
        val options = (getOrNull(1) as? JsonObject)?.get("options") as? JsonArray ?: return null
        val variants = options.filterIsInstance<JsonObject>().associate { option ->
            val key = (option["key"] as? JsonPrimitive)?.contentOrNull ?: return null
            val children = option["inputs"] as? JsonObject ?: return null
            key to parseInputSpecs(JsonObject(mapOf("input" to children)))
        }
        return NodeInputSpec("STRING", required, variants = variants)
    }
    when (kind) {
        "INT", "FLOAT", "STRING", "BOOLEAN", "COMBO" -> Unit
        else -> return null
    }
    val config = getOrNull(1)?.jsonObject
    fun property(key: String) = config?.get(key) as? JsonPrimitive
    if (property("forceInput")?.booleanOrNull == true) return null
    if (property("multiselect")?.booleanOrNull == true || config?.get("default") is JsonArray) return null
    val options = if (kind == "COMBO") {
        val options = type as? JsonArray ?: config?.get("options") as? JsonArray
            ?: throw IOException("Missing combo options")
        options.map { (it as? JsonPrimitive)?.takeIf { option -> option.contentOrNull != null } ?: return null }
    } else {
        emptyList()
    }
    return NodeInputSpec(
        kind = kind,
        required = required,
        // Mixed options (e.g. "auto", 8, 10) must retain JSON number types.
        choices = if (options.all { it.isString }) options.map { it.content } else emptyList(),
        typedOptions = if (options.any { !it.isString }) options else emptyList(),
        min = property("min")?.contentOrNull?.toBigDecimalOrNull(),
        max = property("max")?.contentOrNull?.toBigDecimalOrNull(),
        multiline = property("multiline")?.booleanOrNull == true,
        upload = listOf("audio", "image", "video").firstOrNull {
            property("${it}_upload")?.booleanOrNull == true
        },
    )
}
