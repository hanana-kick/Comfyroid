package com.comfyroid.data.comfy

data class GraphInput(
    val name: String,
    val type: String? = null,
    val value: String? = null,
    val linkedNodeId: String? = null,
    val linkedSlot: Int? = null,
    val widgetIndex: Int? = null,
    val kind: String? = null,
    val label: String? = null,
) {
    val isEditable: Boolean get() = linkedNodeId == null && kind != null
}

data class GraphNode(
    val id: String,
    val classType: String,
    val inputs: List<GraphInput> = emptyList(),
    val x: Float? = null,
    val y: Float? = null,
    val width: Float? = null,
    val height: Float? = null,
    val title: String? = null,
    val hasUnmappedWidgets: Boolean = false,
)

data class GraphLink(
    val fromNodeId: String,
    val fromSlot: Int,
    val toNodeId: String,
    val toSlot: Int,
)

data class WorkflowGraph(
    val nodes: List<GraphNode> = emptyList(),
    val links: List<GraphLink> = emptyList(),
) {
    val editableInputs: List<Pair<GraphNode, GraphInput>>
        get() = nodes.flatMap { node ->
            node.inputs.filter { it.isEditable }.map { node to it }
        }

    val modelName: String?
        get() = nodes.firstNotNullOfOrNull { node ->
            node.inputs.firstOrNull {
                it.name in ModelInputNames && !it.value.isNullOrBlank()
            }?.value
        }

    private companion object {
        val ModelInputNames = setOf("ckpt_name", "unet_name", "model_name", "base_model")
    }
}
