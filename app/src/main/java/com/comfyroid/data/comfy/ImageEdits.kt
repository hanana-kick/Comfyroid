package com.comfyroid.data.comfy

import android.content.Context
import com.comfyroid.data.Server
import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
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

    private fun noteKey(image: ComfyImage): String =
        Json.encodeToString(listOf(server.id, server.baseUrl, image.type, image.subfolder, image.filename))

    fun note(image: ComfyImage): String =
        edits.getString(noteKey(image), null).orEmpty()

    fun updateNote(image: ComfyImage, newName: String?, note: String) {
        val editor = edits.edit().remove(noteKey(image))
        if (newName != null && note.isNotBlank()) {
            editor.putString(noteKey(image.copy(filename = newName)), note)
        }
        editor.apply()
    }

    internal suspend fun transfer(image: ComfyImage) = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            put("filename", image.filename)
            put("subfolder", image.subfolder)
            put("type", image.type)
            put("version", image.storageVersion ?: throw UnsupportedOperationException())
            put("action", if (image.type == "archive") "restore" else "archive")
        }
        val reply = Json.parseToJsonElement(post("/comfyroid/transfer", body)).jsonObject
        if (reply["success"] != JsonPrimitive(true)) throw IOException("Transfer failed")
        val file = reply.getValue("file").jsonObject
        val target = image.copy(type = (file.getValue("type") as JsonPrimitive).content,
            subfolder = (file.getValue("subfolder") as JsonPrimitive).content)
        val note = note(image)
        edits.edit().remove(noteKey(image)).putString(noteKey(target), note).apply()
    }

    internal suspend fun deleteAll(listing: AssetListing) = withContext(Dispatchers.IO) {
        require(listing.tab != AssetTab.Archive && listing.canRemove && listing.files.isNotEmpty())
        val body = buildJsonObject {
            put("type", listing.tab.type)
            put("count", listing.files.size)
            put("snapshot", listing.snapshot ?: throw UnsupportedOperationException())
            put("confirm", "delete-all")
        }
        val reply = Json.parseToJsonElement(post("/comfyroid/delete-all", body)).jsonObject
        if (reply["success"] != JsonPrimitive(true) || reply["deleted"] != JsonPrimitive(listing.files.size)) {
            throw IOException("Incomplete deletion")
        }
        val editor = edits.edit()
        listing.files.forEach { editor.remove(noteKey(it.images.single())) }
        editor.apply()
    }

    suspend fun edit(image: ComfyImage, newName: String?) = withContext(Dispatchers.IO) {
        val version = image.storageVersion ?: throw UnsupportedOperationException()
        val body = buildJsonObject {
            put("filename", image.filename)
            put("subfolder", image.subfolder)
            put("type", image.type)
            put("version", version)
            if (newName == null) put("delete", true) else put("new_name", newName)
        }
        val reply = Json.parseToJsonElement(post("/comfyroid/asset", body)).jsonObject
        if (reply["success"] != JsonPrimitive(true)) throw IOException("File operation failed")
    }

    private fun post(path: String, json: JsonObject): String {
        val request = Request.Builder().url(server.baseUrl + path)
            .post(json.toString().toRequestBody("application/json".toMediaType()))
            .build()
        return editClient.newCall(request).execute().use {
            when {
                it.code == 409 -> throw FileAlreadyExistsException(path)
                it.code in listOf(403, 404, 405) -> throw UnsupportedOperationException()
                it.code != 200 -> throw IOException("HTTP " + it.code)
                else -> it.body.string().trim()
            }
        }
    }
}
