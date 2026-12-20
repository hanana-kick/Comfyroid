package com.comfyroid.ui.server

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.comfyroid.R
import com.comfyroid.data.Server
import com.comfyroid.data.comfy.ComfyApi
import com.comfyroid.data.comfy.GraphInput
import com.comfyroid.data.comfy.GraphNode
import com.comfyroid.data.comfy.NoWorkflowOutput
import com.comfyroid.data.comfy.NodeInputSpec
import com.comfyroid.data.comfy.WorkflowDocument
import com.comfyroid.data.comfy.WorkflowPromptException
import com.comfyroid.data.comfy.appFlowLayout
import com.comfyroid.data.comfy.parseInputSpecs
import com.comfyroid.data.comfy.resolveLegacyWidgets
import com.comfyroid.data.comfy.toApiPrompt
import com.comfyroid.data.comfy.toWorkflowGraph
import com.comfyroid.data.comfy.virtualNodes
import java.io.IOException
import java.math.BigDecimal
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal class RunNotice(val message: Int, val detail: String = "", val nodeId: String? = null)

/** Overrides stay in this session. The source document is never replaced by a run. */
class WorkflowRun internal constructor(
    internal val server: Server,
    private val api: ComfyApi,
    private val scope: CoroutineScope,
    initial: WorkflowDocument,
) {
    internal var document by mutableStateOf(initial)
        private set
    val graph get() = document.graph
    internal val embeddedLayout by lazy { initial.appFlowLayout() }
    private val initialized = mutableSetOf<Pair<String, String>>()
    private val changes = mutableStateMapOf<Pair<String, Int>, String>()
    private val specs = mutableStateMapOf<String, Map<String, NodeInputSpec>>()
    private val loading = mutableSetOf<String>()
    private val schemas = ConcurrentHashMap<String, JsonObject>()
    internal var uploading by mutableStateOf(false)
    internal var incompleteForm by mutableStateOf(false)
        private set
    private val groupNames = mutableMapOf<String, String>()
    private val skipped = mutableSetOf<String>()
    internal val formNodes get() = graph.nodes.filterNot { it.id in skipped || it.classType in virtualNodes }
    internal fun groupName(node: GraphNode) = groupNames[node.classType] ?: node.title ?: node.classType
    var submitting by mutableStateOf(false)
        private set
    internal var notice by mutableStateOf<RunNotice?>(null)
        private set

    fun value(node: GraphNode, index: Int) = changes[node.id to index] ?: node.inputs[index].value.orEmpty()
    fun changed(node: GraphNode) = changes.keys.any { it.first == node.id }
    internal fun spec(node: GraphNode, input: GraphInput) = specs[node.classType]?.get(input.name)
    fun ready(node: GraphNode) = node.classType in specs
    fun canEdit(node: GraphNode, input: GraphInput): Boolean {
        if (!input.isEditable) return false
        val spec = spec(node, input)
        return spec?.upload != null || (input.kind != "COMBO" && spec?.kind != "COMBO") || !spec?.choices.isNullOrEmpty()
    }

    fun change(node: GraphNode, index: Int, value: String) {
        if (submitting || !ready(node) || !canEdit(node, node.inputs[index])) return
        notice = null
        val key = node.id to index
        if (value == node.inputs[index].value) changes.remove(key) else changes[key] = value
    }

    private suspend fun schema(type: String): JsonObject =
        schemas[type] ?: api.nodeSchema(server, type).also { schemas[type] = it }

    // Resolve every visible widget before showing the unified form. A subgraph's UUID
    // is local to the file, so look through its input boundary for the actual widgets.
    internal suspend fun prepareForm() = coroutineScope {
        val definitions = ((document.json["definitions"] as? JsonObject)?.get("subgraphs") as? JsonArray)
            .orEmpty().filterIsInstance<JsonObject>().associateBy { (it["id"] as? JsonPrimitive)?.content }
        for (node in (document.json["nodes"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()) {
            if ((node["mode"] as? JsonPrimitive)?.content in setOf("2", "4")) {
                (node["id"] as? JsonPrimitive)?.content?.let(skipped::add)
            }
        }
        val requests = Semaphore(4)
        val targets = formNodes.filter { node -> node.hasUnmappedWidgets || node.inputs.any { it.isEditable } }
        val registered = targets.map { it.classType }.distinct()
        val ports = registered.mapNotNull { type ->
            val def = definitions[type] ?: return@mapNotNull null
            (def["name"] as? JsonPrimitive)?.content?.let { groupNames[type] = it }
            val boundary = ((def["inputNode"] as? JsonObject)?.get("id") as? JsonPrimitive)?.content
                ?: return@mapNotNull null
            val bindings = def.toWorkflowGraph().nodes.flatMap { child ->
                child.inputs.filter { it.linkedNodeId == boundary && it.linkedSlot != null }
                    .map { it.linkedSlot to (child.classType to it.name) }
            }
            type to bindings
        }.toMap()
        val types = (registered + ports.values.flatten().map { it.second.first })
            .filterNot { it in definitions || it in virtualNodes }
        val resolved = types.distinct().map { type ->
            async {
                val fields = try {
                    requests.withPermit { parseInputSpecs(schema(type)) }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
                type to fields
            }
        }.awaitAll().toMap()
        incompleteForm = resolved.values.any { it == null }
        resolved.filterValues { it == null }.keys.forEach { schemas.remove(it) }
        for (type in registered) {
            val fields = resolved[type] ?: buildMap {
                val inputs = targets.first { it.classType == type }.inputs
                for ((index, binding) in ports[type].orEmpty()) {
                    val input = inputs.getOrNull(index ?: continue) ?: continue
                    val spec = resolved[binding.first]?.get(binding.second) ?: continue
                    putIfAbsent(input.name, spec)
                }
            }
            // Preserve choices added by uploads when retrying another class or subgraph port.
            specs[type] = fields + specs[type].orEmpty()
            document = document.resolveLegacyWidgets(type, specs.getValue(type))
        }
        if (embeddedLayout != null) {
            for (field in formSections().flatMap { it.fields } + hiddenFields()) {
                val value = field.defaultValue ?: continue
                if (initialized.add(field.address)) change(field.node, field.index, value)
            }
        }
    }

    internal fun retryForm() {
        if (!incompleteForm || uploading || submitting) return
        incompleteForm = false
        scope.launch { prepareForm() }
    }

    internal suspend fun inputFiles(paths: Set<String>) = api.assets.inputFiles(server, paths)

    internal fun useUpload(node: GraphNode, index: Int, path: String) {
        val name = node.inputs[index].name
        val fields = specs[node.classType] ?: return
        val field = fields[name] ?: return
        if (field.upload == null) return
        specs[node.classType] = fields + (name to field.copy(choices = (listOf(path) + field.choices).distinct()))
        change(node, index, path)
    }

    fun inspect(node: GraphNode) {
        val type = node.classType
        if (!node.hasUnmappedWidgets && node.inputs.none { it.isEditable }) return
        if (ready(node) || !loading.add(type)) return
        scope.launch {
            val fields = try {
                parseInputSpecs(schema(type))
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                emptyMap()
            } finally {
                loading.remove(type)
            }
            specs[type] = fields
            document = document.resolveLegacyWidgets(type, fields)
        }
    }

    private fun invalidNode(): String? = formNodes.firstOrNull { node ->
        node.inputs.withIndex().any { (index, input) ->
            val spec = spec(node, input)
            val changed = changes[node.id to index]
            if (!input.isEditable || (changed == null && spec?.upload == null)) return@any false
            val value = changed ?: input.value.orEmpty()
            (spec?.upload != null && value.isBlank()) || input.issue(value, spec) != null
        }
    }?.id

    fun clearNotice() {
        notice = null
    }

    internal fun submit(clientId: String, onQueued: () -> Unit) {
        if (submitting || uploading || graph.nodes.isEmpty()) return
        invalidNode()?.let {
            notice = RunNotice(R.string.workflow_invalid, nodeId = it)
            return
        }
        submitting = true
        notice = null
        val original = document
        val overrides = changes.toMap()
        scope.launch {
            var sent = false
            try {
                val (snapshot, prompt) = withContext(Dispatchers.Default) {
                    val snapshot = original.edited(overrides)
                    snapshot to snapshot.toApiPrompt(::schema)
                }
                sent = true
                val receipt = api.enqueue(server, clientId, prompt, snapshot.json)
                notice = if (receipt.failedNode == null) {
                    RunNotice(R.string.workflow_queued)
                } else {
                    RunNotice(R.string.workflow_partial, nodeId = receipt.failedNode)
                }
                onQueued()
            } catch (error: CancellationException) {
                throw error
            } catch (_: NoWorkflowOutput) {
                notice = RunNotice(R.string.workflow_no_output)
            } catch (error: WorkflowPromptException) {
                notice = RunNotice(R.string.workflow_rejected, error.reason, error.nodeId.takeIf { it.isNotBlank() })
            } catch (_: IOException) {
                notice = RunNotice(if (sent) R.string.workflow_unconfirmed else R.string.workflow_prepare_error)
            } catch (_: Exception) {
                notice = RunNotice(R.string.workflow_prepare_error)
            } finally {
                submitting = false
            }
        }
    }
}

internal data class FieldIssue(val message: Int, val limit: BigDecimal? = null)

internal fun GraphInput.issue(text: String, spec: NodeInputSpec?): FieldIssue? {
    if (spec != null && spec.choices.isNotEmpty() && text !in spec.choices) return FieldIssue(R.string.field_choice)
    val numeric = when (kind) {
        "INT" -> text.trim().toBigIntegerOrNull()?.toBigDecimal() ?: return FieldIssue(R.string.field_integer)
        "FLOAT" -> text.trim().toBigDecimalOrNull()?.takeIf { it.toDouble().isFinite() }
            ?: return FieldIssue(R.string.field_decimal)
        else -> return null
    }
    if (spec?.min != null && numeric < spec.min) return FieldIssue(R.string.field_min, spec.min)
    if (spec?.max != null && numeric > spec.max) return FieldIssue(R.string.field_max, spec.max)
    return null
}
