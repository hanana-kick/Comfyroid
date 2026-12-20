package com.comfyroid.data.comfy

data class ComfyImage(
    val filename: String,
    val subfolder: String,
    val type: String,
    val assetId: String? = null,
    val storageVersion: String? = null,
)

data class QueueEntry(
    val number: Long?,
    val promptId: String,
    val graph: WorkflowGraph = WorkflowGraph(),
) {
    val nodeCount: Int get() = graph.nodes.size
}

data class QueueSnapshot(
    val running: List<QueueEntry> = emptyList(),
    val pending: List<QueueEntry> = emptyList(),
)

data class HistoryEntry(
    val promptId: String,
    val completed: Boolean,
    val status: String?,
    val images: List<ComfyImage>,
    val graph: WorkflowGraph = WorkflowGraph(),
    val createdAt: Long? = null,
    val standalone: Boolean = false,
) {
    val nodeCount: Int get() = graph.nodes.size
}

data class ComfyEvent(
    val type: String,
    val promptId: String? = null,
    val node: String? = null,
    val value: Int? = null,
    val max: Int? = null,
    val queueRemaining: Int? = null,
)
