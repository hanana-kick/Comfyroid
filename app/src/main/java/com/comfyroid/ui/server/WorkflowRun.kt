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
import com.comfyroid.data.comfy.parseInputSpecs
import com.comfyroid.data.comfy.resolveLegacyWidgets
import com.comfyroid.data.comfy.toApiPrompt
import java.io.IOException
import java.math.BigDecimal
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject

internal class RunNotice(val message: Int, val detail: String = "", val nodeId: String? = null)

/** Overrides stay in this session. The source document is never replaced by a run. */
class WorkflowRun internal constructor(
    private val server: Server,
    private val api: ComfyApi,
    private val scope: CoroutineScope,
    initial: WorkflowDocument,
) {
    private var document by mutableStateOf(initial)
    val graph get() = document.graph
    private val changes = mutableStateMapOf<Pair<String, Int>, String>()
    private val specs = mutableStateMapOf<String, Map<String, NodeInputSpec>>()
    private val loading = mutableSetOf<String>()
    private val schemas = ConcurrentHashMap<String, JsonObject>()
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
        return (input.kind != "COMBO" && spec?.kind != "COMBO") || !spec?.choices.isNullOrEmpty()
    }

    fun change(node: GraphNode, index: Int, value: String) {
        if (submitting || !ready(node) || !canEdit(node, node.inputs[index])) return
        notice = null
        val key = node.id to index
        if (value == node.inputs[index].value) changes.remove(key) else changes[key] = value
    }

    private suspend fun schema(type: String): JsonObject =
        schemas[type] ?: api.nodeSchema(server, type).also { schemas[type] = it }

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

    fun invalidNode(): String? = changes.entries.firstOrNull { (key, value) ->
        val node = graph.nodes.first { it.id == key.first }
        val input = node.inputs[key.second]
        input.issue(value, spec(node, input)) != null
    }?.key?.first

    fun clearNotice() {
        notice = null
    }

    internal fun submit(clientId: String, onQueued: (String) -> Unit) {
        if (submitting || graph.nodes.isEmpty()) return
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
                onQueued(receipt.promptId)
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
