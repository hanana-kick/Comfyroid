package com.comfyroid.ui.server

import com.comfyroid.data.comfy.AppFlowField
import com.comfyroid.data.comfy.AppFlowLayout
import com.comfyroid.data.comfy.AppFlowSection
import com.comfyroid.data.comfy.GraphNode

internal data class FormSection(val title: String, val fields: List<FormField>)

internal data class FormField(val node: GraphNode, val index: Int, val label: String? = null, val defaultValue: String? = null) {
    val input get() = node.inputs[index]
    val address get() = node.id to input.name
}

// A layout may reorder or relabel editable inputs. It cannot add parameters,
// change a widget's type, or remove newly introduced fields from the form.
internal fun WorkflowRun.automaticSections(): List<FormSection> = formNodes.mapNotNull { node ->
        val fields = node.inputs.mapIndexedNotNull { index, input ->
            if (canEdit(node, input)) FormField(node, index) else null
        }
        if (fields.isEmpty()) null else FormSection(groupName(node), fields)
    }.sortedByDescending { group ->
        group.fields.any { spec(it.node, it.input)?.upload != null }
    }

internal fun WorkflowRun.formSections(): List<FormSection> {
    val automatic = automaticSections()
    val layout = embeddedLayout ?: return automatic
    val available = automatic.flatMap { it.fields }.groupBy { it.address }
    val assigned = mutableSetOf<Pair<String, String>>()
    for (ref in layout.hidden) {
        val key = ref.nodeId to ref.input
        if (available[key]?.size == 1) assigned.add(key)
    }
    return buildList {
        for (section in layout.sections) {
            if (section.title.isBlank()) continue
            val fields = section.fields.mapNotNull { reference ->
                val address = reference.nodeId to reference.input
                val field = available[address]?.singleOrNull() ?: return@mapNotNull null
                if (!assigned.add(address)) return@mapNotNull null
                field.copy(label = reference.label?.takeIf { it.isNotBlank() }, defaultValue = reference.defaultValue)
            }
            if (fields.isNotEmpty()) add(FormSection(section.title, fields))
        }
        for (section in automatic) {
            val remaining = section.fields.filterNot { it.address in assigned }
            if (remaining.isNotEmpty()) add(section.copy(fields = remaining))
        }
    }
}

internal fun WorkflowRun.currentLayout() = AppFlowLayout(
    version = 1,
    sections = formSections().map { section ->
        AppFlowSection(section.title, section.fields.map { field ->
            AppFlowField(field.node.id, field.input.name, field.label, field.defaultValue)
        })
    },
    hidden = embeddedLayout?.hidden.orEmpty(),
)

internal fun WorkflowRun.hiddenFields(): List<FormField> {
    val refs = embeddedLayout?.hidden.orEmpty().associateBy { it.nodeId to it.input }
    if (refs.isEmpty()) return emptyList()
    return automaticSections().flatMap { it.fields }.groupBy { it.address }.mapNotNull { (key, matches) ->
        val ref = refs[key] ?: return@mapNotNull null
        matches.singleOrNull()?.copy(label = ref.label, defaultValue = ref.defaultValue)
    }
}
