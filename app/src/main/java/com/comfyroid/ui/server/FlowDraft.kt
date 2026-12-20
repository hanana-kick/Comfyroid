package com.comfyroid.ui.server

import androidx.compose.runtime.*
import com.comfyroid.data.AppWorkflow
import com.comfyroid.data.comfy.AppFlowField
import com.comfyroid.data.comfy.AppFlowLayout
import com.comfyroid.data.comfy.AppFlowSection

internal sealed interface DraftRow {
    data class Heading(val title: String) : DraftRow
    data class Input(val field: FormField) : DraftRow
}

internal class FlowDraft(
    val session: WorkflowRun,
    val path: String,
    val copy: AppWorkflow?,
    val folder: String,
) {
    var name by mutableStateOf(copy?.name ?: path.substringAfterLast('/').removeSuffix(".json"))
    val rows = mutableStateListOf<DraftRow>()
    var restoreSection = 0
    val hidden = mutableStateListOf<FormField>()

    init {
        for (section in session.formSections()) {
            rows.add(DraftRow.Heading(section.title))
            rows.addAll(section.fields.map { DraftRow.Input(it) })
        }
        hidden.addAll(session.hiddenFields())
    }

    fun move(index: Int, delta: Int) {
        val dest = index + delta
        if (dest in 1..rows.lastIndex && index > 0) rows.add(dest, rows.removeAt(index))
    }

    fun hide(index: Int) {
        restoreSection = (0 until index).last { rows[it] is DraftRow.Heading }
        hidden.add((rows.removeAt(index) as DraftRow.Input).field)
    }

    fun restore(field: FormField, section: Int) {
        if (!hidden.remove(field)) return
        insert(field, section)
    }

    private fun insert(field: FormField, section: Int) {
        if (rows.isEmpty()) rows.add(DraftRow.Heading(session.groupName(field.node)))
        val next = (section + 1 until rows.size).firstOrNull { rows[it] is DraftRow.Heading }
        rows.add(next ?: rows.size, DraftRow.Input(field))
    }

    fun update(index: Int, field: FormField, section: Int) {
        if ((0 until index).last { rows[it] is DraftRow.Heading } == section) {
            rows[index] = DraftRow.Input(field)
        } else {
            rows.removeAt(index)
            insert(field, if (section > index) section - 1 else section)
        }
    }

    fun layout(): AppFlowLayout {
        fun reference(field: FormField): AppFlowField {
            val value = session.value(field.node, field.index)
            return AppFlowField(field.node.id, field.input.name, field.label, value.takeUnless { it == field.input.value })
        }
        val groups = mutableListOf<AppFlowSection>()
        var fields = mutableListOf<AppFlowField>()
        for (row in rows) when (row) {
            is DraftRow.Heading -> {
                fields = mutableListOf()
                groups.add(AppFlowSection(row.title, fields))
            }
            is DraftRow.Input -> fields.add(reference(row.field))
        }
        return AppFlowLayout(1, groups.filter { it.fields.isNotEmpty() }, hidden.map(::reference))
    }
}
