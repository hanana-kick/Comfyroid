package com.comfyroid.data.comfy

import android.net.Uri
import com.comfyroid.data.Server
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener

internal data class QueueReceipt(val promptId: String, val failedNode: String?)

class ComfyApi(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build(),
) {
    internal val assets = AssetLibrary(client, ::nodeSchema)
    private val json = Json { ignoreUnknownKeys = true }
    private val webSocketClient = client.newBuilder()
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build()
    private val workflowClient = client.newBuilder()
        .followRedirects(false)
        .retryOnConnectionFailure(false)
        .build()

    /**
     * Streams events from ComfyUI's /ws endpoint. Collecting it opens the socket;
     * cancelling the collection closes it.
     */
    fun events(server: Server, clientId: String): Flow<ComfyEvent> = callbackFlow {
        val url = server.baseUrl.replaceFirst("http", "ws") +
            "/ws?clientId=" + Uri.encode(clientId)
        val listener = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                trySend(ComfyEvent(type = "socket_open"))
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                parseEvent(text)?.let { trySend(it) }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                close(t)
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                // Complete a server-initiated close so onClosed can end this collection.
                webSocket.close(1000, null)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                close()
            }
        }
        val socket = webSocketClient.newWebSocket(Request.Builder().url(url).build(), listener)
        awaitClose { socket.cancel() }
    }

    suspend fun queue(server: Server): QueueSnapshot = withContext(Dispatchers.IO) {
        val root = json.parseToJsonElement(get("${server.baseUrl}/queue")).jsonObjectOrNull()
            ?: throw IOException("Unexpected /queue response")
        QueueSnapshot(
            running = root["queue_running"].asQueueEntries(),
            pending = root["queue_pending"].asQueueEntries(),
        )
    }

    suspend fun history(server: Server, maxItems: Int = 30): List<HistoryEntry> =
        withContext(Dispatchers.IO) {
            val root = json.parseToJsonElement(get("${server.baseUrl}/history?max_items=$maxItems"))
                .jsonObjectOrNull() ?: throw IOException("Unexpected /history response")
            root.mapNotNull { (promptId, element) ->
                (element as? JsonObject)?.let { parseHistoryEntry(promptId, it) }
            }.reversed()
        }

    // Directory paths end in '/' so even empty folders can be listed.
    internal suspend fun workflows(server: Server, folder: String): List<String> = withContext(Dispatchers.IO) {
        val prefix = if (folder.isEmpty()) "" else "$folder/"
        val url = "${server.baseUrl}/v2/userdata".toHttpUrl().newBuilder()
            .addQueryParameter("path", "workflows/$folder".trimEnd('/')).build()
        val entries = try {
            json.parseToJsonElement(get(url.toString())) as? JsonArray
        } catch (_: IOException) {
            null
        }
        if (entries != null) {
            entries.mapNotNull {
                val item = it as? JsonObject ?: return@mapNotNull null
                val name = item["name"]?.stringOrNull() ?: return@mapNotNull null
                // Some v2 servers return all descendants, with only the basename in name.
                val full = item["path"].stringOrNull()?.trimEnd('/')
                if (full != null && full != "workflows/$prefix$name" && full != prefix + name && full != name) {
                    return@mapNotNull null
                }
                when {
                    item["type"]?.stringOrNull() == "directory" -> "$prefix$name/"
                    name.endsWith(".json", true) -> prefix + name
                    else -> null
                }
            }.sorted()
        } else {
            val root = json.parseToJsonElement(get("${server.baseUrl}/userdata?dir=workflows&recurse=true"))
                as? JsonArray ?: throw IOException("Unexpected /userdata response")
            root.mapNotNull {
                val path = it.stringOrNull()?.takeIf { p -> p.startsWith(prefix) } ?: return@mapNotNull null
                val rest = path.removePrefix(prefix)
                if ('/' in rest) prefix + rest.substringBefore('/') + "/" else path.takeIf { p -> p.endsWith(".json", true) }
            }.distinct().sorted()
        }
    }

    internal suspend fun createWorkflowFolder(server: Server, path: String) {
        // ComfyUI creates parent directories on upload. Keep a non-workflow marker for empty folders.
        changeFile(Request.Builder().url(workflowUrl(server, "$path/comfyroid.folder") + "?overwrite=false")
            .post("".toRequestBody()))
    }

    internal suspend fun moveWorkflow(server: Server, path: String, target: String) {
        require(path.endsWith(".json", true) && target.endsWith(".json", true))
        val dest = workflowUrl(server, target).substringAfterLast('/')
        changeFile(Request.Builder().url(workflowUrl(server, path) + "/move/$dest?overwrite=false")
            .post("".toRequestBody()))
    }

    internal suspend fun deleteWorkflow(server: Server, path: String) {
        require(path.endsWith(".json", true))
        changeFile(Request.Builder().url(workflowUrl(server, path)).delete())
    }

    private suspend fun changeFile(builder: Request.Builder) = withContext(Dispatchers.IO) {
        client.newCall(builder.build()).execute().use {
            if (it.code !in listOf(200, 201, 204)) throw IOException("HTTP ${it.code}")
        }
    }

    internal suspend fun nodeSchema(server: Server, classType: String): JsonObject =
        withContext(Dispatchers.IO) {
            require(classType.isNotBlank() && classType != "." && classType != "..")
            val url = server.baseUrl.toHttpUrl().newBuilder()
                .addPathSegment("object_info")
                .addPathSegment(classType)
                .build()
            val root = try {
                json.parseToJsonElement(get(url.toString())) as? JsonObject
            } catch (error: IOException) {
                val status = error.message?.takeIf { it.startsWith("HTTP ") } ?: throw error
                throw WorkflowPromptException("", "$classType · $status")
            } ?: throw IOException("Unexpected node schema")
            root[classType] as? JsonObject ?: JsonObject(emptyMap())
        }

    internal suspend fun workflowLayout(server: Server, path: String) = withContext(Dispatchers.IO) {
        val file = json.parseToJsonElement(get(workflowUrl(server, path))) as? JsonObject
        file?.appFlowLayout()
    }

    suspend fun workflowDocument(server: Server, path: String): WorkflowDocument =
        withContext(Dispatchers.IO) {
            val root = json.parseToJsonElement(get(workflowUrl(server, path))).jsonObjectOrNull()
                ?: throw IOException("Unexpected workflow response")
            WorkflowDocument(root.toWorkflowGraph(), root)
        }

    internal suspend fun storeWorkflow(server: Server, path: String, json: JsonObject, overwrite: Boolean) {
        require(path.endsWith(".json", true))
        withContext(Dispatchers.IO) {
            val request = Request.Builder().url(workflowUrl(server, path) + "?overwrite=$overwrite")
                .post(json.toString().toRequestBody("application/json".toMediaType())).build()
            workflowClient.newCall(request).execute().use {
                if (!it.isSuccessful) throw IOException("HTTP ${it.code}")
            }
        }
        if (workflowDocument(server, path).json != json) throw IOException("Workflow verification failed")
    }

    // Running a workflow only submits a snapshot.
    internal suspend fun enqueue(
        server: Server,
        clientId: String,
        prompt: JsonObject,
        workflow: JsonObject,
    ): QueueReceipt = withContext(Dispatchers.IO) {
        val payload = buildJsonObject {
            put("client_id", clientId)
            put("prompt", prompt)
            put("extra_data", buildJsonObject {
                put("extra_pnginfo", buildJsonObject { put("workflow", workflow) })
            })
        }
        val request = Request.Builder()
            .url("${server.baseUrl}/prompt")
            .post(payload.toString().toRequestBody("application/json".toMediaType()))
            .build()
        // Retrying a POST after a lost response could enqueue the same job twice.
        workflowClient.newCall(request).execute().use { response ->
            val body = response.body.string()
            val result = runCatching { json.parseToJsonElement(body) as? JsonObject }.getOrNull()
            val problem = (result?.get("node_errors") as? JsonObject)?.entries?.firstOrNull()
            val nodeError = ((problem?.value as? JsonObject)?.get("errors") as? JsonArray)
                ?.firstOrNull() as? JsonObject
            val generalError = result?.get("error")
            val error = nodeError ?: generalError as? JsonObject
            val detail = listOfNotNull(error?.get("message").stringOrNull(), error?.get("details").stringOrNull())
                .filter { it.isNotBlank() }.distinct().joinToString(" · ").take(300)
            if (!response.isSuccessful || (generalError != null && generalError !is JsonNull)) {
                throw WorkflowPromptException(
                    problem?.key.orEmpty(),
                    detail.ifBlank { generalError.stringOrNull()?.take(300) ?: "HTTP ${response.code}" },
                )
            }
            val id = result?.get("prompt_id").stringOrNull()?.takeIf { it.isNotBlank() }
                ?: throw IOException("Missing queue receipt")
            QueueReceipt(id, problem?.key)
        }
    }

    private fun workflowUrl(server: Server, path: String): String {
        // /userdata paths are relative to the workflows directory and sent as one encoded segment.
        require('?' !in server.baseUrl && '#' !in server.baseUrl)
        require(path.split('/').all { it.isNotBlank() && it != "." && it != ".." } &&
            !Regex("""[\\:\p{Cntrl}]|%[0-9a-fA-F]{2}""").containsMatchIn(path)
        ) { "Invalid workflow path" }
        val encoded = URLEncoder.encode("workflows/$path", Charsets.UTF_8.name()).replace("+", "%20")
        return server.baseUrl.trimEnd('/') + "/userdata/$encoded"
    }

    private fun parseEvent(text: String): ComfyEvent? {
        val root = runCatching { json.parseToJsonElement(text) }.getOrNull() as? JsonObject
            ?: return null
        val type = root["type"].stringOrNull() ?: return null
        val data = root["data"] as? JsonObject
        val status = data?.get("status") as? JsonObject
        val execInfo = status?.get("exec_info") as? JsonObject
        return ComfyEvent(
            type = type,
            promptId = data?.get("prompt_id").stringOrNull(),
            node = data?.get("node").stringOrNull(),
            value = data?.get("value").intOrNull(),
            max = data?.get("max").intOrNull(),
            queueRemaining = execInfo?.get("queue_remaining").intOrNull(),
        )
    }

    private fun get(url: String): String {
        val request = Request.Builder().url(url).get().build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("HTTP ${response.code} ${response.message}")
            }
            return response.body.string()
        }
    }

    private fun JsonElement?.asQueueEntries(): List<QueueEntry> =
        (this as? JsonArray)?.mapNotNull(::parseQueueEntry).orEmpty()

    private fun parseQueueEntry(element: JsonElement): QueueEntry? = when (element) {
        is JsonArray -> {
            val promptId = element.getOrNull(1).stringOrNull() ?: return null
            QueueEntry(
                number = element.getOrNull(0).longOrNull(),
                promptId = promptId,
                graph = (element.getOrNull(2) as? JsonObject).toPromptGraph(),
            )
        }

        is JsonObject -> {
            val promptId = element["prompt_id"].stringOrNull() ?: return null
            QueueEntry(
                number = element["number"].longOrNull(),
                promptId = promptId,
                graph = (element["prompt"] as? JsonObject).toPromptGraph(),
            )
        }

        else -> null
    }

    private fun parseHistoryEntry(promptId: String, entry: JsonObject): HistoryEntry {
        val status = entry["status"] as? JsonObject
        val statusStr = status?.get("status_str").stringOrNull()
        val completed = status?.get("completed").booleanOrNull() ?: (statusStr == "success")
        val promptGraph = when (val prompt = entry["prompt"]) {
            is JsonArray -> (prompt.getOrNull(2) as? JsonObject).toPromptGraph()
            is JsonObject -> prompt.toPromptGraph()
            else -> WorkflowGraph()
        }
        val images = (entry["outputs"] as? JsonObject).orEmpty().values.flatMap { node ->
            (node as? JsonObject).orEmpty().values.flatMap { output ->
                (output as? JsonArray).orEmpty().mapNotNull(::parseImage)
            }
        }.distinct()
        val createdAt = (status?.get("messages") as? JsonArray)
            ?.firstNotNullOfOrNull { message ->
                val parts = message as? JsonArray ?: return@firstNotNullOfOrNull null
                val data = parts.getOrNull(1) as? JsonObject ?: return@firstNotNullOfOrNull null
                if (parts.getOrNull(0).stringOrNull() == "execution_start") {
                    data["timestamp"].longOrNull()
                } else {
                    null
                }
            }
        return HistoryEntry(
            promptId = promptId,
            completed = completed,
            status = statusStr,
            images = images,
            graph = promptGraph,
            createdAt = createdAt,
        )
    }

    private fun parseImage(element: JsonElement): ComfyImage? {
        val obj = element as? JsonObject ?: return null
        val filename = obj["filename"].stringOrNull() ?: return null
        return ComfyImage(
            filename = filename,
            subfolder = obj["subfolder"].stringOrNull().orEmpty(),
            type = obj["type"].stringOrNull() ?: "output",
        )
    }
}

private fun JsonObject?.toPromptGraph(): WorkflowGraph {
    if (this == null) return WorkflowGraph()
    val nodes = mutableListOf<GraphNode>()
    val links = mutableListOf<GraphLink>()

    forEach { (nodeId, element) ->
        val node = element as? JsonObject ?: return@forEach
        val classType = node["class_type"].stringOrNull() ?: "Unknown"
        val inputs = mutableListOf<GraphInput>()
        (node["inputs"] as? JsonObject)?.entries?.forEachIndexed { index, (name, value) ->
            when {
                value is JsonArray -> {
                    // API links are [string node ID, integer slot]. Other arrays are literals.
                    val sourceId = (value.getOrNull(0) as? JsonPrimitive)
                        ?.takeIf { it.isString }?.content
                    val sourceSlot = (value.getOrNull(1) as? JsonPrimitive)
                        ?.takeUnless { it.isString }.intOrNull()
                    if (value.size == 2 && sourceId != null && sourceId != nodeId &&
                        this[sourceId] is JsonObject && sourceSlot != null && sourceSlot >= 0
                    ) {
                        links += GraphLink(
                            fromNodeId = sourceId,
                            fromSlot = sourceSlot,
                            toNodeId = nodeId,
                            toSlot = index,
                        )
                        inputs += GraphInput(
                            name = name,
                            linkedNodeId = sourceId,
                            linkedSlot = sourceSlot,
                        )
                    } else {
                        inputs += GraphInput(name = name, value = value.toString())
                    }
                }

                value is JsonPrimitive && value !is JsonNull -> {
                    inputs += GraphInput(name = name, value = value.content, kind = value.scalarKind())
                }

                else -> inputs += GraphInput(name = name)
            }
        }
        nodes += GraphNode(
            id = nodeId,
            classType = classType,
            inputs = inputs,
            title = (node["_meta"] as? JsonObject)?.get("title").stringOrNull()?.takeIf { it.isNotBlank() },
        )
    }

    return WorkflowGraph(
        nodes = nodes.sortedBy { it.id.toLongOrNull() ?: Long.MAX_VALUE },
        links = links,
    )
}

internal fun JsonObject.toWorkflowGraph(): WorkflowGraph {
    val subgraphs = ((this["definitions"] as? JsonObject)?.get("subgraphs") as? JsonArray)
        .orEmpty().filterIsInstance<JsonObject>().associateBy { it["id"].stringOrNull() }
    val linksById = mutableMapOf<String, GraphLink>()
    (this["links"] as? JsonArray).orEmpty().forEach { element ->
        fun field(index: Int, key: String): JsonElement? = when (element) {
            is JsonArray -> element.getOrNull(index)
            is JsonObject -> element[key]
            else -> null
        }
        val id = field(0, "id").stringOrNull() ?: return@forEach
        linksById[id] = GraphLink(
            fromNodeId = field(1, "origin_id").stringOrNull() ?: return@forEach,
            fromSlot = field(2, "origin_slot").intOrNull() ?: 0,
            toNodeId = field(3, "target_id").stringOrNull() ?: return@forEach,
            toSlot = field(4, "target_slot").intOrNull() ?: 0,
        )
    }

    val linksByTarget = linksById.values.associateBy { it.toNodeId to it.toSlot }
    val nodes = (this["nodes"] as? JsonArray).orEmpty().mapNotNull { element ->
        val node = element as? JsonObject ?: return@mapNotNull null
        val id = node["id"].stringOrNull() ?: return@mapNotNull null
        val classType = node["type"].stringOrNull() ?: "Unknown"
        val position = node["pos"] as? JsonArray
        val size = node["size"] as? JsonArray
        val widgetValues = (node["widgets_values"] as? JsonArray).orEmpty()
        val sockets = (node["inputs"] as? JsonArray).orEmpty()
        val indices = widgetIndices(classType, sockets, widgetValues, subgraphs[classType])
        val inputs = sockets.mapIndexedNotNull { slot, inputElement ->
            val input = inputElement as? JsonObject ?: return@mapIndexedNotNull null
            val name = input["name"].stringOrNull() ?: return@mapIndexedNotNull null
            val type = input["type"].stringOrNull()
            val link = input["link"].stringOrNull()?.let { linksById[it] } ?: linksByTarget[id to slot]
            val connected = link != null || (input["link"] ?: JsonNull) !is JsonNull
            val widgetIndex = indices[slot]
            val value = widgetIndex?.let { widgetValues[it] }
            GraphInput(
                name = name,
                type = type,
                value = if (connected) null else value?.let { it.stringOrNull() ?: it.toString() },
                linkedNodeId = link?.fromNodeId,
                linkedSlot = link?.fromSlot,
                widgetIndex = widgetIndex,
                label = input["label"].stringOrNull()?.takeIf { it.isNotBlank() },
                kind = if (connected) null else value.scalarKind(type),
            )
        }

        GraphNode(
            id = id,
            classType = classType,
            inputs = inputs,
            x = position?.getOrNull(0).floatOrNull(),
            y = position?.getOrNull(1).floatOrNull(),
            width = size?.getOrNull(0).floatOrNull(),
            height = size?.getOrNull(1).floatOrNull(),
            title = node["title"].stringOrNull()?.takeIf { it.isNotBlank() },
            hasUnmappedWidgets = widgetValues.isNotEmpty() && indices.isEmpty(),
        )
    }

    return WorkflowGraph(nodes = nodes, links = linksById.values.toList())
}

internal fun ComfyImage.assetPath(original: Boolean = false): String = when {
    !original && extension == "song" -> "/comfyroid/song"
    type == "archive" -> "/comfyroid/archive"
    else -> "/view"
}

fun imageUrl(server: Server, image: ComfyImage, original: Boolean = false): String =
    if (image.assetId != null && (original || image.extension != "song")) "${server.baseUrl}/api/assets/${Uri.encode(image.assetId)}/content"
    else Uri.parse(server.baseUrl + image.assetPath(original))
        .buildUpon()
        .appendQueryParameter("filename", image.filename)
        .appendQueryParameter("subfolder", image.subfolder)
        .appendQueryParameter("type", image.type)
        .build()
        .toString()

private fun JsonElement.jsonObjectOrNull(): JsonObject? = this as? JsonObject

private fun JsonElement?.stringOrNull(): String? = (this as? JsonPrimitive)?.contentOrNull

private fun JsonElement?.longOrNull(): Long? = (this as? JsonPrimitive)?.contentOrNull?.toLongOrNull()

private fun JsonElement?.intOrNull(): Int? = (this as? JsonPrimitive)?.contentOrNull?.toIntOrNull()

private fun JsonElement?.floatOrNull(): Float? =
    (this as? JsonPrimitive)?.contentOrNull?.toFloatOrNull()

private fun JsonElement?.booleanOrNull(): Boolean? =
    (this as? JsonPrimitive)?.contentOrNull?.toBooleanStrictOrNull()
