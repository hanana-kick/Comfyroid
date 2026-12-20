package com.comfyroid.data

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import com.comfyroid.data.comfy.WorkflowDocument
import com.comfyroid.data.comfy.toWorkflowGraph
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import okio.buffer
import okio.source

private const val MAX_WORKFLOW_BYTES = 8L * 1024 * 1024

internal suspend fun readWorkflowFile(
    resolver: ContentResolver,
    uri: Uri,
): Pair<String, WorkflowDocument> = withContext(Dispatchers.IO) {
    require(uri.scheme == ContentResolver.SCHEME_CONTENT)
    val displayName = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
        val index = it.getColumnIndex(OpenableColumns.DISPLAY_NAME)
        if (index >= 0 && it.moveToFirst()) it.getString(index) else null
    }
    val name = displayName.orEmpty().substringAfterLast('/').substringAfterLast('\\')
        .replace(Regex("""[\p{Cc}\p{Cf}<>:"|?*]"""), "_")
        .trim().replace(Regex("(?i)\\.json$"), "").trim(' ', '.').ifBlank { "workflow" }

    // A document provider may report an unknown size. Bound the actual stream before parsing.
    val input = resolver.openInputStream(uri) ?: throw IOException("Cannot open workflow")
    val root = input.source().buffer().use { source ->
        require(!source.request(MAX_WORKFLOW_BYTES + 1)) { "Workflow exceeds 8 MiB" }
        Json.parseToJsonElement(source.readUtf8().removePrefix("\uFEFF")).jsonObject
    }
    val nodes = root["nodes"] as? JsonArray
    require(!nodes.isNullOrEmpty()) { "Expected a ComfyUI workflow with nodes" }
    val ids = mutableSetOf<String>()
    for (node in nodes) {
        require(node is JsonObject)
        val type = node["type"] as? JsonPrimitive
        val id = node["id"] as? JsonPrimitive
        require(type != null && type.isString && type.content.isNotBlank())
        require(id != null && (id.isString || id.content.toLongOrNull() != null))
        require(id.content.isNotBlank() && ids.add(id.content)) { "Invalid or duplicate workflow node ID" }
    }
    "$name.json" to WorkflowDocument(root.toWorkflowGraph(), root)
}

internal suspend fun writeWorkflowFile(
    resolver: ContentResolver,
    uri: Uri,
    json: JsonObject,
) = withContext(Dispatchers.IO) {
    require(uri.scheme == ContentResolver.SCHEME_CONTENT)
    val output = resolver.openOutputStream(uri, "wt") ?: throw IOException("Cannot create workflow")
    output.bufferedWriter(Charsets.UTF_8).use { it.write(json.toString()) }
}
