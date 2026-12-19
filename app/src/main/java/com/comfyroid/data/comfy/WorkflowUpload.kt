package com.comfyroid.data.comfy

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import com.comfyroid.data.Server
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okio.BufferedSink

private val uploadClient by lazy {
    OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .followRedirects(false)
        .retryOnConnectionFailure(false)
        .build()
}

internal class UploadTooLarge : IOException()

internal suspend fun uploadWorkflowFile(
    resolver: ContentResolver,
    uri: Uri,
    server: Server,
    mediaType: String,
    onProgress: (Int) -> Unit,
): String = withContext(Dispatchers.IO) {
    require(uri.scheme == ContentResolver.SCHEME_CONTENT)
    val mime = resolver.getType(uri)?.toMediaTypeOrNull()
    require(mime == null || mime.type == mediaType || mime.toString() == "application/octet-stream")
    var name = ""
    var size = -1L
    val columns = arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
    resolver.query(uri, columns, null, null, null)?.use { cursor ->
        if (cursor.moveToFirst()) {
            val display = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            val length = cursor.getColumnIndex(OpenableColumns.SIZE)
            if (display >= 0) name = cursor.getString(display).orEmpty()
            if (length >= 0 && !cursor.isNull(length)) size = cursor.getLong(length).coerceAtLeast(-1)
        }
    }
    require(size != 0L)
    name = name.substringAfterLast('/').substringAfterLast('\\')
        .replace(Regex("""[\p{Cntrl}<>:"|?*]"""), "_").trim(' ', '.').ifBlank { mediaType }
    if ('.' !in name) {
        val extension = MimeTypeMap.getSingleton().getExtensionFromMimeType(mime?.toString())
        require(!extension.isNullOrBlank())
        name += ".$extension"
    }

    // ComfyUI uses the same multipart field for audio, video and images.
    val file = object : RequestBody() {
        override fun contentType() = mime
        override fun contentLength() = size
        override fun isOneShot() = true

        override fun writeTo(sink: BufferedSink) {
            val stream = resolver.openInputStream(uri) ?: throw IOException("Cannot open document")
            stream.use {
                val buffer = ByteArray(64 * 1024)
                var sent = 0L
                var previous = -1
                while (true) {
                    val read = it.read(buffer)
                    if (read < 0) break
                    sink.write(buffer, 0, read)
                    sent += read
                    if (size > 0) {
                        val percent = (sent * 100 / size).toInt().coerceAtMost(100)
                        if (percent != previous) onProgress(percent)
                        previous = percent
                    }
                }
                if (sent == 0L) throw IOException("Empty document")
            }
        }
    }
    val body = MultipartBody.Builder().setType(MultipartBody.FORM)
        .addFormDataPart("type", "input")
        .addFormDataPart("overwrite", "false")
        .addFormDataPart("image", name, file)
        .build()
    val request = Request.Builder().url("${server.baseUrl}/upload/image").post(body).build()
    // Execute on IO, with cancellation wired to the socket even during a blocking write.
    suspendCancellableCoroutine<String> { continuation ->
        val call = uploadClient.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        continuation.resumeWith(runCatching {
            call.execute().use {
                if (it.code == 413) throw UploadTooLarge()
                if (!it.isSuccessful) throw IOException("HTTP ${it.code}")
                uploadedPath(it.body.string())
            }
        })
    }
}

// Duplicate uploads may be renamed by the server, so use the returned path verbatim.
private fun uploadedPath(response: String): String {
    val json = Json.parseToJsonElement(response).jsonObject
    fun field(key: String) = (json[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
    require(field("type") == "input")
    val name = requireNotNull(field("name"))
    require('/' !in name)
    val folder = field("subfolder").orEmpty().replace('\\', '/')
    val path = if (folder.isEmpty()) name else "$folder/$name"
    require(path.split('/').all { it.isNotBlank() && it != "." && it != ".." && '\\' !in it && ':' !in it })
    return path
}
