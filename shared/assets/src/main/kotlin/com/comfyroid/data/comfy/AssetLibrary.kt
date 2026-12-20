package com.comfyroid.data.comfy

import com.comfyroid.data.Server
import java.io.IOException
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request

private val imageExtensions = setOf("png", "jpg", "jpeg", "webp", "gif", "bmp", "avif", "heif", "heic")

// Video nodes can also return an MP4 in the "images" array.
fun ComfyImage.isImageFile(): Boolean = filename.substringAfterLast('.', "").lowercase() in imageExtensions

enum class AssetKind { Image, Audio, Video, Mesh, Text, Other }

val ComfyImage.extension get() = filename.substringAfterLast('.', "").lowercase()
val ComfyImage.kind get() = when {
    isImageFile() -> AssetKind.Image
    extension in setOf("song", "flac", "mp3", "wav", "ogg", "opus", "aac", "m4a", "aiff", "wma") -> AssetKind.Audio
    extension in setOf("mp4", "webm", "mkv", "mov", "avi", "m4v", "mpeg", "mpg") -> AssetKind.Video
    extension in setOf("obj", "stl", "glb", "gltf", "ply") -> AssetKind.Mesh
    extension in setOf("txt", "json", "csv", "lrc", "srt", "vtt", "md", "log", "yaml", "yml", "xml", "html", "ass", "abc", "tsv") -> AssetKind.Text
    else -> AssetKind.Other
}

val fileLoaderInputs = listOf(
    "LoadImage" to "image", "LoadImageMask" to "image", "LoadAudio" to "audio",
    "LoadVideo" to "file", "Load3D" to "model_file", "LoadText" to "file",
)

enum class AssetTab(val type: String) { Generated("output"), Imported("input"), Archive("archive") }

data class AssetListing(
    val tab: AssetTab,
    val files: List<HistoryEntry>,
    val snapshot: String? = null,
    val canRemove: Boolean = true,
)

class AssetLibrary(
    private val client: OkHttpClient,
    private val schema: suspend (Server, String) -> JsonObject,
) {
    suspend fun list(server: Server, tab: AssetTab): AssetListing = withContext(Dispatchers.IO) {
        storage(server, tab)?.let { return@withContext it }
        if (tab == AssetTab.Archive) throw UnsupportedOperationException()
        val files = indexed(server, tab.type) ?: if (tab == AssetTab.Imported) inputs(server)
            else throw UnsupportedOperationException()
        AssetListing(tab, files)
    }

    private fun storage(server: Server, tab: AssetTab): AssetListing? {
        val type = tab.type
        val url = server.baseUrl.trimEnd('/') + "/comfyroid/assets?type=$type"
        return client.newCall(Request.Builder().url(url).build()).execute().use {
            if (it.code in listOf(404, 405)) return null
            if (tab == AssetTab.Archive && it.code == 400) throw UnsupportedOperationException()
            if (!it.isSuccessful) throw IOException("HTTP ${it.code}")
            val body = it.body.string()
            if (!body.trimStart().startsWith("{")) return null
            val response = Json.parseToJsonElement(body).jsonObject
            val files = response["files"] as? JsonArray ?: return null
            val entries = files.map { item ->
                val row = item.jsonObject
                val folder = row.getValue("subfolder").jsonPrimitive.content
                val name = row.getValue("filename").jsonPrimitive.content
                val path = if (folder.isEmpty()) name else "$folder/$name"
                entry(path, type, row.getValue("modified").jsonPrimitive.long,
                    version = row.getValue("version").jsonPrimitive.content)
            }
            AssetListing(tab, entries, response["snapshot"]?.jsonPrimitive?.contentOrNull,
                response["can_remove"]?.jsonPrimitive?.booleanOrNull ?: true)
        }
    }

    private fun indexed(server: Server, type: String): List<HistoryEntry>? {
        val items = linkedMapOf<String, HistoryEntry>()
        var offset = 0
        while (true) {
            val url = server.baseUrl.trimEnd('/') + "/api/assets?include_tags=$type&limit=200&offset=$offset"
            val page = client.newCall(Request.Builder().url(url).build()).execute().use {
                if (it.code in listOf(404, 405, 503)) return null
                if (!it.isSuccessful) throw IOException("HTTP ${it.code}")
                val body = it.body.string()
                if (!body.trimStart().startsWith("{")) return null
                Json.parseToJsonElement(body).jsonObject
            }
            val rows = page["assets"] as? JsonArray ?: return null
            if (rows.isEmpty()) break
            for (item in rows.filterIsInstance<JsonObject>()) {
                fun value(key: String) = (item[key] as? JsonPrimitive)?.contentOrNull
                val tags = (item["tags"] as? JsonArray).orEmpty().map { it.jsonPrimitive.content }
                if (type !in tags || "missing" in tags) continue
                val id = value("id")?.takeIf { it.isNotBlank() && it != "." && it != ".." } ?: continue
                val path = value("loader_path") ?: value("name") ?: continue
                val date = value("created_at")?.let {
                    runCatching { OffsetDateTime.parse(it).toInstant() }.getOrNull()
                        ?: runCatching { LocalDateTime.parse(it).toInstant(ZoneOffset.UTC) }.getOrNull()
                }
                items[id] = entry(path, type, date?.toEpochMilli(), id)
            }
            offset += rows.size
            if (offset >= (page["total"]?.jsonPrimitive?.intOrNull ?: offset)) break
        }
        return items.values.toList()
    }

    // Older servers and servers with --disable-assets still expose loader choices.
    private suspend fun inputs(server: Server): List<HistoryEntry> {
        val paths = sortedSetOf<String>()
        var available = false
        for ((loader, key) in fileLoaderInputs) {
            try {
                val definition = schema(server, loader)
                val spec = parseInputSpecs(definition)[key] ?: continue
                available = true
                paths += spec.choices.filter { it.isNotBlank() && !it.equals("none", ignoreCase = true) }.map { it.replace('\\', '/') }
            } catch (e: CancellationException) {
                throw e
            } catch (_: IOException) {
                // Some installations only register the image loader.
            } catch (_: WorkflowPromptException) {
                continue
            }
        }
        if (!available) throw IOException("No input loaders")
        return inputFiles(server, paths)
    }

    suspend fun inputFiles(server: Server, paths: Collection<String>): List<HistoryEntry> {
        val results = mutableListOf<HistoryEntry>()
        for (batch in paths.chunked(4)) {
            results += withContext(Dispatchers.IO) {
                batch.map { path -> async {
                    val url = server.baseUrl.toHttpUrl().newBuilder().addPathSegment("view")
                        .addQueryParameter("type", "input")
                        .addQueryParameter("filename", path.substringAfterLast('/'))
                        .addQueryParameter("subfolder", path.substringBeforeLast('/', "")).build()
                    val modified = try {
                        client.newCall(Request.Builder().url(url).head().build()).execute().use {
                            if (it.isSuccessful) it.headers.getDate("Last-Modified")?.time else null
                        }
                    } catch (_: IOException) { null }
                    entry(path, "input", modified)
                } }.awaitAll()
            }
        }
        return results.sortedByDescending { it.createdAt }
    }

    private fun entry(path: String, type: String, timestamp: Long?, id: String? = null, version: String? = null): HistoryEntry {
        val file = ComfyImage(path.substringAfterLast('/'), path.substringBeforeLast('/', ""), type, id, version)
        return HistoryEntry("asset:$type:${id ?: path}", true, null, listOf(file), createdAt = timestamp, standalone = true)
    }
}
