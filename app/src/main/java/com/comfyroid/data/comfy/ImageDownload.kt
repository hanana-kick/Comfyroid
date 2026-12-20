package com.comfyroid.data.comfy

import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import androidx.annotation.RequiresApi
import com.comfyroid.data.Server
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.ResponseBody

private val downloadClient by lazy {
    OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()
}

fun ComfyImage.downloadName(): String = filename
    .substringAfterLast('/').substringAfterLast('\\')
    .replace(Regex("""[\p{Cntrl}<>:"|?*]"""), "_")
    .trim(' ', '.')
    .ifBlank { "image" }

fun ComfyImage.downloadMimeType(): String = MimeTypeMap.getSingleton()
    .getMimeTypeFromExtension(downloadName().substringAfterLast('.', "").lowercase())
    ?: if (isImageFile()) "image/*" else "application/octet-stream"

@RequiresApi(Build.VERSION_CODES.Q)
suspend fun downloadImage(context: Context, server: Server, image: ComfyImage): String =
    withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        val name = image.downloadName()
        val uri = withOriginalImage(server, image) { body, mime ->
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Comfyroid")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            // A fresh row lets MediaStore resolve duplicate names without replacing a file.
            val target = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IOException("Could not create download")
            try {
                resolver.copyImage(body, target)
                val publish = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
                if (resolver.update(target, publish, null, null) != 1) {
                    throw IOException("Could not publish download")
                }
                target
            } catch (error: Exception) {
                runCatching { resolver.delete(target, null, null) }
                throw error
            }
        }
        resolver.displayName(uri) ?: name
    }

/** For a new document returned by ACTION_CREATE_DOCUMENT on Android 8 and 9. */
suspend fun writeImage(context: Context, server: Server, image: ComfyImage, uri: Uri): String =
    withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        try {
            withOriginalImage(server, image) { body, _ -> resolver.copyImage(body, uri) }
        } catch (error: Exception) {
            runCatching { DocumentsContract.deleteDocument(resolver, uri) }
            throw error
        }
        resolver.displayName(uri) ?: image.downloadName()
    }

private suspend fun <T> withOriginalImage(
    server: Server,
    image: ComfyImage,
    save: suspend (ResponseBody, String) -> T,
): T {
    val request = Request.Builder().url(imageUrl(server, image, original = true)).build()
    downloadClient.newCall(request).execute().use { response ->
        if (response.code != 200) throw IOException("HTTP " + response.code)
        if (!image.isImageFile()) {
            currentCoroutineContext().ensureActive()
            return save(response.body, image.downloadMimeType())
        }
        // Inspect only the header. This also recognizes images served as application/octet-stream.
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        response.body.source().peek().inputStream().use { BitmapFactory.decodeStream(it, null, bounds) }
        val mime = bounds.outMimeType
        if (mime == null || !mime.startsWith("image/") || bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            throw IOException("Invalid image response")
        }
        currentCoroutineContext().ensureActive()
        return save(response.body, mime)
    }
}

private suspend fun ContentResolver.copyImage(body: ResponseBody, uri: Uri) {
    val input = body.byteStream()
    val output = openOutputStream(uri) ?: throw IOException("Could not open download")
    output.use {
        val buffer = ByteArray(32 * 1024)
        while (true) {
            currentCoroutineContext().ensureActive()
            val count = input.read(buffer)
            if (count < 0) break
            it.write(buffer, 0, count)
        }
    }
    currentCoroutineContext().ensureActive()
}

private fun ContentResolver.displayName(uri: Uri): String? = runCatching {
    query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
        if (it.moveToFirst()) it.getString(0) else null
    }
}.getOrNull()
