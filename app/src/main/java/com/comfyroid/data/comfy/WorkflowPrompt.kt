package com.comfyroid.data.comfy

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

internal class NoWorkflowOutput : IllegalArgumentException("No enabled output nodes")

internal class WorkflowPromptException(val nodeId: String, val reason: String) :
    IllegalArgumentException(if (nodeId.isBlank()) reason else "#$nodeId $reason")

private const val MUTED = 2
private const val BYPASSED = 4
internal val virtualNodes = setOf("Reroute", "PrimitiveNode", "Note", "MarkdownNote")

// A workflow contains editor state as well as executable nodes. Only send dependencies
// of enabled outputs, using the server's definition of each class to identify inputs.
internal suspend fun WorkflowDocument.toApiPrompt(
    loadSchema: suspend (String) -> JsonObject,
): JsonObject = coroutineScope {
    val nodes = promptNodes()
    val requests = Semaphore(4)
    val schemas = nodes.values.filter { it.enabled && it.node.classType !in virtualNodes }
        .map { it.node.classType }.distinct().map { type ->
            async { type to requests.withPermit { loadSchema(type) } }
        }.awaitAll().toMap()
    val pending = ArrayDeque<Pair<String, Boolean>>()
    for ((id, item) in nodes) {
        if (item.enabled && (schemas[item.node.classType]?.get("output_node") as? JsonPrimitive)?.booleanOrNull == true) {
            pending.addLast(id to false)
        }
    }
    if (pending.isEmpty()) throw NoWorkflowOutput()

    // Iterative depth-first traversal keeps deep graphs off the call stack.
    val active = mutableSetOf<String>()
    val result = mutableMapOf<String, JsonElement>()
    val specs = mutableMapOf<String, Map<String, NodeInputSpec>>()
    while (pending.isNotEmpty()) {
        val (id, leaving) = pending.removeLast()
        if (leaving) {
            active.remove(id)
            continue
        }
        val item = nodes.getValue(id)
        if (id in active) item.fail("Circular connection")
        if (id in result) continue
        active.add(id)
        pending.addLast(id to true)

        val type = item.node.classType
        val schema = schemas[type]?.takeIf { it["input"] is JsonObject } ?: item.fail("Unknown node type")
        val fields = specs.getOrPut(type) { parseInputSpecs(schema) }
        val inputs = item.bindInputs(schema, fields) { socket ->
            resolveSource(socket, nodes, schemas) { dependency -> pending.addLast(dependency to false) }
        }
        result[id] = buildJsonObject {
            put("class_type", type)
            put("inputs", inputs)
            put("_meta", buildJsonObject { put("title", item.node.title ?: type) })
        }
    }
    JsonObject(result)
}

internal class PromptNode(
    val node: GraphNode,
    private val record: JsonObject,
    val ports: Map<Int, GraphInput>? = null,
) {
    fun bridge(id: String, inputs: Map<Int, GraphInput>) = PromptNode(node.copy(id = id), record, inputs)

    val mode = (record["mode"] as? JsonPrimitive)?.intOrNull ?: 0
    val enabled get() = ports == null && mode != MUTED && mode != BYPASSED
    val values = (record["widgets_values"] as? JsonArray).orEmpty()
    private val sockets = (record["inputs"] as? JsonArray).orEmpty()

    fun fail(reason: String): Nothing = throw WorkflowPromptException(node.id, "${node.classType} · $reason")

    fun bindInputs(
        schema: JsonObject,
        specs: Map<String, NodeInputSpec>,
        source: (GraphInput) -> JsonElement?,
    ): JsonObject {
        val definition = schema["input"] as JsonObject
        val required = (definition["required"] as? JsonObject).orEmpty()
        val inputs = required + (definition["optional"] as? JsonObject).orEmpty()
        val mapped = node.resolveLegacyWidgets(record, specs)
        val result = mutableMapOf<String, JsonElement>()
        for ((index, socket) in mapped.inputs.withIndex()) {
            val name = socket.name
            val base = name.substringBefore('.')
            val type = (inputs[base] as? JsonArray)?.firstOrNull() as? JsonPrimitive
            // V3 nested widgets use paths such as sampling_mode.temperature.
            val dynamic = type?.content in setOf("COMFY_DYNAMICCOMBO_V3", "COMFY_AUTOGROW_V3")
            val link = (sockets.getOrNull(index) as? JsonObject)?.get("link")
            if (link != null && link != JsonNull && socket.linkedNodeId == null) fail("Broken link · $name")
            if (name !in inputs && !dynamic) {
                // The editor also serializes controls for uploads and the next seed.
                if (socket.linkedNodeId != null) fail("Unknown input · $name")
                continue
            }
            val value = when {
                socket.linkedNodeId != null -> source(socket) ?: continue
                socket.widgetIndex != null -> values.getOrNull(socket.widgetIndex) ?: fail("Missing value · $name")
                mapped.hasUnmappedWidgets && name in specs -> fail("Ambiguous widget · $name")
                else -> continue
            }
            if (value is JsonPrimitive && value != JsonNull) {
                val spec = specs[name]
                if (spec != null) {
                    if (spec.typedOptions.isNotEmpty()) {
                        if (value !in spec.typedOptions) fail("Invalid option · $name")
                    } else if (value.scalarKind(spec.kind) == null) fail("Unexpected type · $name")
                }
            } else if (value !is JsonArray || socket.linkedNodeId == null) {
                fail("Unsupported value · $name")
            }
            if (result.put(name, value) != null) fail("Duplicate input · $name")
        }
        // The ImageCompare slider is a socketless UI control with no stored value.
        // ComfyUI still requires its key on the API node.
        val compare = required["compare_view"] as? JsonArray
        if (node.classType == "ImageCompare" && compare?.firstOrNull() == JsonPrimitive("IMAGECOMPARE") &&
            (compare.getOrNull(1) as? JsonObject)?.get("socketless") == JsonPrimitive(true)
        ) result.putIfAbsent("compare_view", JsonNull)
        for ((name, descriptor) in required) {
            if (name in result) continue
            val autogrow = (descriptor as? JsonArray)?.firstOrNull() == JsonPrimitive("COMFY_AUTOGROW_V3")
            if (!autogrow || result.keys.none { it.startsWith("$name.") }) fail("Missing input · $name")
        }
        if (mapped.hasUnmappedWidgets && specs.keys.any { it !in result }) fail("Unmatched widget values")
        return JsonObject(result)
    }
}

// Reroutes and bypassed nodes have no API entry. Follow the appropriate input
// until a real server output or a primitive literal is found.
private fun resolveSource(
    input: GraphInput,
    nodes: Map<String, PromptNode>,
    schemas: Map<String, JsonObject>,
    enqueue: (String) -> Unit,
): JsonElement? {
    val visited = mutableSetOf<Pair<String, Int>>()
    var socket = input
    while (true) {
        val id = socket.linkedNodeId ?: return null
        val parent = nodes[id] ?: throw WorkflowPromptException(id, "Missing source node")
        val slot = socket.linkedSlot ?: parent.fail("Missing output slot")
        if (!visited.add(id to slot)) parent.fail("Circular connection")
        val node = parent.node
        when {
            parent.mode == MUTED -> return null
            parent.ports != null -> {
                socket = parent.ports[slot] ?: parent.fail("Unresolved port · $slot")
                if (socket.linkedNodeId == null) {
                    val index = socket.widgetIndex ?: return null
                    return parent.values.getOrNull(index) as? JsonPrimitive ?: parent.fail("Missing port value")
                }
            }
            node.classType == "Reroute" -> socket = node.inputs.singleOrNull() ?: parent.fail("Invalid reroute")
            parent.mode == BYPASSED -> {
                val types = input.type.orEmpty().split(',')
                val connected = node.inputs.filter { candidate ->
                    candidate.linkedNodeId != null && candidate.type.orEmpty().split(',').any {
                        it in types || it == "*" || "*" in types
                    }
                }
                socket = node.inputs.getOrNull(slot)?.takeIf { it in connected }
                    ?: connected.singleOrNull() ?: parent.fail("Ambiguous bypass · ${input.name}")
            }
            node.classType == "PrimitiveNode" -> {
                return parent.values.firstOrNull() as? JsonPrimitive ?: parent.fail("Missing primitive value")
            }
            else -> {
                val outputs = schemas[node.classType]?.get("output") as? JsonArray
                if (slot < 0 || (outputs != null && slot !in outputs.indices)) parent.fail("Invalid output · $slot")
                enqueue(id)
                return buildJsonArray {
                    add(JsonPrimitive(id))
                    add(JsonPrimitive(slot))
                }
            }
        }
    }
}
