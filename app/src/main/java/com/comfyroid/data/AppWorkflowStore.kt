package com.comfyroid.data

import com.comfyroid.data.comfy.AppFlowLayout
import com.comfyroid.data.comfy.ComfyApi
import com.comfyroid.data.comfy.WorkflowDocument
import com.comfyroid.data.comfy.appFlowLayout
import com.comfyroid.data.comfy.withAppFlow
import com.comfyroid.data.comfy.withoutAppFlow
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.JsonObject

data class AppWorkflow(val sourcePath: String, val name: String) {
    val id get() = sourcePath
}

internal class WorkflowChanged : IOException()

class AppWorkflowStore(private val api: ComfyApi) {
    // The server directory only provides filenames. Inspect files in bounded batches.
    internal suspend fun list(server: Server, paths: List<String>): List<AppWorkflow> = coroutineScope {
        paths.filterNot { it.endsWith('/') }.chunked(4).flatMap { batch ->
            batch.map { path ->
                async {
                    try {
                        val layout = api.workflowLayout(server, path) ?: return@async null
                        val name = layout.name?.takeIf { it.isNotBlank() }
                            ?: path.substringAfterLast('/').removeSuffix(".json")
                        AppWorkflow(path, name)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: IllegalArgumentException) {
                        // A malformed or unrelated JSON document is not an app flow.
                        null
                    }
                }
            }.awaitAll().filterNotNull()
        }
    }

    internal suspend fun add(server: Server, path: String) {
        val source = api.workflowDocument(server, path)
        require(source.graph.nodes.isNotEmpty())
        if (source.appFlowLayout() != null) return
        // An empty layout inherits all editable fields, including fields added later.
        val updated = source.withAppFlow(AppFlowLayout(1, emptyList()))
        replace(server, path, source, updated)
    }

    internal suspend fun importFile(server: Server, path: String, source: WorkflowDocument) {
        api.storeWorkflow(server, path, source.withAppFlow(AppFlowLayout(1, emptyList())), overwrite = false)
    }

    internal suspend fun read(server: Server, path: String): WorkflowDocument =
        api.workflowDocument(server, path).also { if (it.appFlowLayout() == null) throw WorkflowChanged() }

    internal suspend fun save(server: Server, path: String, source: WorkflowDocument, layout: AppFlowLayout) {
        requireNotNull(source.appFlowLayout())
        replace(server, path, source, source.withAppFlow(layout, replace = true))
    }

    internal suspend fun remove(server: Server, path: String) {
        val source = read(server, path)
        replace(server, path, source, source.withoutAppFlow())
    }

    private suspend fun replace(
        server: Server,
        path: String,
        source: WorkflowDocument,
        updated: JsonObject,
    ) {
        // ComfyUI's userdata API has no atomic compare-and-set. Check immediately before writing.
        if (api.workflowDocument(server, path).json != source.json) throw WorkflowChanged()
        api.storeWorkflow(server, path, updated, overwrite = true)
    }
}
