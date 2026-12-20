package com.comfyroid.data.comfy

import android.content.Context
import android.net.Uri
import com.comfyroid.data.Server
import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

private val editClient by lazy {
    OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .followRedirects(false)
        .retryOnConnectionFailure(false)
        .build()
}

private val unsafePart = Regex("""[\\/\p{Cntrl}<>:"|?*]|%[0-9a-fA-F]{2}""")

private fun validPart(name: String): Boolean =
    name.isNotBlank() && name == name.trim() && !name.endsWith('.') &&
        name.toByteArray().size <= 255 && !unsafePart.containsMatchIn(name)

fun isValidImageName(name: String): Boolean =
    validPart(name) && !name.startsWith('.') && name.lastIndexOf('.') > 0

private val imageExtensions = setOf("png", "jpg", "jpeg", "webp", "gif", "bmp", "avif", "heif", "heic")

// Video nodes can also return an MP4 in the "images" array.
fun ComfyImage.isImageFile(): Boolean = filename.substringAfterLast('.', "").lowercase() in imageExtensions

fun HistoryEntry.withImageEdit(image: ComfyImage, newName: String?): HistoryEntry? {
    val remaining = images.mapNotNull { item ->
        if (item != image) item else newName?.let { image.copy(filename = it) }
    }
    return if (remaining.isEmpty()) null else copy(images = remaining)
}

class ImageEdits(context: Context, private val server: Server) {
    private val edits = context.getSharedPreferences("image_edits", Context.MODE_PRIVATE)

    private fun noteKey(prompt: String, image: ComfyImage): String =
        Json.encodeToString(listOf(server.id, server.baseUrl, prompt, image.subfolder, image.filename))

    fun note(prompt: String, image: ComfyImage): String =
        edits.getString(noteKey(prompt, image), null).orEmpty()

    fun updateNote(prompt: String, image: ComfyImage, newName: String?, note: String) {
        val editor = edits.edit().remove(noteKey(prompt, image))
        if (newName != null && note.isNotBlank()) {
            editor.putString(noteKey(prompt, image.copy(filename = newName)), note)
        }
        editor.apply()
    }

    // Gallery moves files without rewriting ComfyUI's saved output descriptors.
    // Resolve each original name once, even after a chain of renames or name reuse.
    private fun key(prompt: String, folder: String): String =
        Json.encodeToString(listOf(server.id, server.baseUrl, prompt, folder))

    private fun changes(key: String): Map<String, String> =
        edits.getString(key, null)?.let { Json.decodeFromString<Map<String, String>>(it) }.orEmpty()

    suspend fun restore(history: List<HistoryEntry>): List<HistoryEntry> = withContext(Dispatchers.IO) {
        history.mapNotNull { entry ->
            val folders = mutableMapOf<String, Map<String, String>>()
            val images = entry.images.mapNotNull restoreImage@ { image ->
                if (image.type != "output") return@restoreImage image
                val aliases = folders.getOrPut(image.subfolder) { changes(key(entry.promptId, image.subfolder)) }
                when (val name = aliases[image.filename]) {
                    null -> image
                    "" -> null
                    else -> image.copy(filename = name)
                }
            }
            when {
                images == entry.images -> entry
                images.isEmpty() -> null
                else -> entry.copy(images = images)
            }
        }
    }

    suspend fun removeStandalone(image: ComfyImage) = withContext(Dispatchers.IO) {
        val id = image.assetId
        if (id != null) {
            require(id.matches(Regex("[A-Za-z0-9_-]+")))
            val request = Request.Builder().url(server.baseUrl + "/api/assets/" + id).delete().build()
            editClient.newCall(request).execute().use {
                if (!it.isSuccessful) throw IOException("HTTP " + it.code)
            }
        } else {
            if (image.type != "input" || !supportsImageManagement("input_delete")) throw UnsupportedOperationException()
            val body = buildJsonObject {
                put("type", "input")
                put("filename", image.filename)
                put("subfolder", image.subfolder)
                put("delete", true)
            }
            if (!flag(post("/comfyroid/input/delete", body), "success")) throw IOException("Delete failed")
        }
    }

    suspend fun edit(entry: HistoryEntry, image: ComfyImage, newName: String?): Boolean =
        withContext(Dispatchers.IO) {
            if (entry.promptId.isBlank() || image !in entry.images || image.type != "output" ||
                (!image.isImageFile() && newName != null) || !isValidImageName(image.filename) ||
                (image.subfolder.isNotEmpty() && !image.subfolder.split('/').all(::validPart))
            ) throw IOException("Invalid output image")
            if (newName != null) {
                if (!isValidImageName(newName) ||
                    newName.substringAfterLast('.') != image.filename.substringAfterLast('.')
                ) throw IOException("Invalid image name or extension")
                if (newName == image.filename) return@withContext true
            }

            if (supportsImageManagement(if (image.isImageFile()) "image_management" else "asset_management")) {
                val body = buildJsonObject {
                    put("prompt_id", entry.promptId)
                    put("image", buildJsonObject {
                        put("filename", image.filename)
                        put("subfolder", image.subfolder)
                        put("type", image.type)
                    })
                    put("new_name", JsonPrimitive(newName))
                }
                if (!flag(post("/comfyroid/image", body), "success")) throw IOException("Image edit failed")
                return@withContext true
            }

            if (!image.isImageFile()) throw UnsupportedOperationException()
            val key = key(entry.promptId, image.subfolder)
            val aliases = changes(key)
            val original = aliases.entries.firstOrNull { it.value == image.filename }?.key ?: image.filename
            val onlyImages = checkHistory(entry.promptId, image.copy(filename = original))
            editWithGallery(image, newName)
            val updated = aliases + (original to newName.orEmpty())
            if (!edits.edit().putString(key, Json.encodeToString(updated)).commit()) {
                throw IOException("Could not save image history")
            }

            // /history deletes an entire prompt. Never discard sibling outputs.
            if (newName != null || !onlyImages || entry.images.any { it != image }) return@withContext true
            val delete = buildJsonObject {
                putJsonArray("delete") { add(JsonPrimitive(entry.promptId)) }
            }
            try {
                post("/history", delete).isBlank()
            } catch (_: IOException) {
                false
            }
        }

    private fun supportsImageManagement(capability: String): Boolean {
        val request = Request.Builder().url(server.baseUrl + "/comfyroid/capabilities").build()
        return editClient.newCall(request).execute().use {
            when (it.code) {
                200 -> flag(it.body.string(), capability)
                404, 405 -> false
                else -> throw IOException("HTTP " + it.code)
            }
        }
    }

    private fun flag(body: String, key: String): Boolean = runCatching {
        Json.parseToJsonElement(body).jsonObject[key] == JsonPrimitive(true)
    }.getOrDefault(false)

    // Verify that the selected file still belongs to this job. A whole-job deletion is
    // inappropriate if the job also contains text, audio, or other non-image outputs.
    private fun checkHistory(prompt: String, original: ComfyImage): Boolean {
        val request = Request.Builder().url(server.baseUrl + "/history/" + Uri.encode(prompt)).build()
        val outputs = editClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("Could not verify history")
            val job = Json.parseToJsonElement(response.body.string()).jsonObject[prompt]
            job?.jsonObject?.get("outputs")?.jsonObject ?: throw IOException("Job missing")
        }
        val nodes = outputs.values.map { it.jsonObject }
        val found = nodes.any { node ->
            (node["images"] as? JsonArray)?.any match@ {
                val item = it as? JsonObject ?: return@match false
                item["filename"] == JsonPrimitive(original.filename) &&
                    (item["subfolder"] ?: JsonPrimitive("")) == JsonPrimitive(original.subfolder) &&
                    (item["type"] ?: JsonPrimitive("output")) == JsonPrimitive("output")
            } == true
        }
        if (!found) throw IOException("Output has changed")
        return nodes.all { node -> node.keys.all { it == "images" || it == "animated" } }
    }

    private fun fileTag(url: String): String? {
        val request = Request.Builder().url(url).head().build()
        return editClient.newCall(request).execute().use {
            when (it.code) {
                404 -> null
                200 -> it.header("ETag") ?: throw IOException("Missing file identifier")
                else -> throw IOException("HTTP " + it.code)
            }
        }
    }

    private fun editWithGallery(image: ComfyImage, newName: String?) {
        val folder = if (image.subfolder.isEmpty()) "" else image.subfolder + "/"
        fun galleryUrl(name: String) = server.baseUrl + "/static_gallery/" + Uri.encode(folder + name, "/")

        // Gallery can be pointed at a different folder by another client.
        val tag = fileTag(imageUrl(server, image)) ?: throw IOException("Missing output")
        val galleryTag = fileTag(galleryUrl(image.filename)) ?: throw UnsupportedOperationException()
        if (tag != galleryTag) throw IOException("Gallery is not serving this output")
        if (newName == null) {
            val path = "/static_gallery/" + folder + image.filename
            val body = buildJsonObject { put("image_path", path) }
            if (post("/Gallery/delete", body) != "Image deleted: $path") {
                throw IOException("Gallery did not confirm deletion")
            }
        } else {
            if (fileTag(imageUrl(server, image.copy(filename = newName))) != null ||
                fileTag(galleryUrl(newName)) != null
            ) {
                throw FileAlreadyExistsException(newName)
            }
            val source = "./" + folder + image.filename
            val target = "./" + folder + newName
            val body = buildJsonObject {
                put("source_path", source)
                put("target_path", target)
            }
            if (post("/Gallery/move", body) != "Image moved from $source to $target") {
                throw IOException("Gallery did not confirm rename")
            }
        }
    }

    private fun post(path: String, json: JsonObject): String {
        val request = Request.Builder().url(server.baseUrl + path)
            .post(json.toString().toRequestBody("application/json".toMediaType()))
            .build()
        return editClient.newCall(request).execute().use {
            when {
                it.code == 409 -> throw FileAlreadyExistsException(path)
                it.code in listOf(404, 405) && path != "/history" -> throw UnsupportedOperationException()
                it.code != 200 -> throw IOException("HTTP " + it.code)
                else -> it.body.string().trim()
            }
        }
    }
}
