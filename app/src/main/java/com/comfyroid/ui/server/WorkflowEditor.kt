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
import com.comfyroid.data.comfy.NodeInputSpec
import com.comfyroid.data.comfy.WorkflowDocument
import com.comfyroid.data.comfy.resolveLegacyWidgets
import java.math.BigDecimal
import java.util.ConcurrentModificationException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** A draft belongs to one saved file. Queue polling cannot replace its input values. */
class WorkflowEditor internal constructor(
    private val server: Server,
    private val path: String,
    private val api: ComfyApi,
    private val scope: CoroutineScope,
    initial: WorkflowDocument,
) {
    private var document by mutableStateOf(initial)
    val graph get() = document.graph
    private val changes = mutableStateMapOf<Pair<String, Int>, String>()
    private val specs = mutableStateMapOf<String, Map<String, NodeInputSpec>>()
    private val loading = mutableSetOf<String>()
    val dirty get() = changes.isNotEmpty()
    var saving by mutableStateOf(false)
        private set
    var notice by mutableStateOf<Int?>(null)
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
        if (saving || !ready(node) || !canEdit(node, node.inputs[index])) return
        notice = null
        val key = node.id to index
        if (value == node.inputs[index].value) changes.remove(key) else changes[key] = value
    }

    fun inspect(node: GraphNode) {
        val type = node.classType
        if (!node.hasUnmappedWidgets && node.inputs.none { it.isEditable }) return
        if (ready(node) || !loading.add(type)) return
        scope.launch {
            val fields = try {
                api.inputSpecs(server, type)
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

    fun clearSavedNotice() {
        if (notice == R.string.workflow_saved) notice = null
    }

    fun save() {
        if (!dirty || saving) return
        if (invalidNode() != null) {
            notice = R.string.workflow_invalid
            return
        }
        saving = true
        notice = null
        scope.launch {
            try {
                val saved = api.saveWorkflow(server, path, document, changes.toMap())
                document = specs.entries.fold(saved) { doc, (type, fields) -> doc.resolveLegacyWidgets(type, fields) }
                changes.clear()
                notice = R.string.workflow_saved
            } catch (error: CancellationException) {
                throw error
            } catch (_: ConcurrentModificationException) {
                notice = R.string.workflow_conflict
            } catch (_: Exception) {
                notice = R.string.workflow_save_error
            } finally {
                saving = false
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
