package com.comfyroid.ui.server

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.os.Build
import android.util.LruCache
import com.comfyroid.data.comfy.AssetKind
import com.comfyroid.data.comfy.ComfyImage
import com.comfyroid.data.comfy.extension
import com.comfyroid.data.comfy.kind
import java.io.ByteArrayOutputStream
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.max
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.HttpUrl.Companion.toHttpUrl

internal data class Preview(
    val bitmap: Bitmap? = null,
    val peaks: FloatArray? = null,
    val text: String? = null,
    val truncated: Boolean = false,
    val mesh: Mesh? = null,
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
)

internal object AssetPreview {
    private val client = OkHttpClient()
    private val slots = Semaphore(2)
    private val cache = object : LruCache<String, Preview>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Preview) = (value.bitmap?.allocationByteCount ?: 0) + 8192
    }

    suspend fun load(file: ComfyImage, url: String, stamp: Long?, full: Boolean): Preview {
        val key = "$url#$stamp"
        if (!full || file.kind == AssetKind.Audio || file.kind == AssetKind.Video) cache.get(key)?.let { return it }
        return withContext(Dispatchers.IO) {
            slots.withPermit {
                val result = when (file.kind) {
                    AssetKind.Audio -> audio(url)
                    AssetKind.Video -> Preview(bitmap = videoFrame(url))
                    AssetKind.Text -> {
                        val limit = if (full) 2 * 1024 * 1024 else 2048
                        val bytes = read(url, limit + 1)
                        Preview(text = String(bytes, 0, minOf(bytes.size, limit), Charsets.UTF_8).removePrefix("\uFEFF"),
                            truncated = bytes.size > limit)
                    }
                    AssetKind.Mesh -> {
                        val max = 32 * 1024 * 1024
                        val data = read(url, max + 1)
                        require(data.size <= max)
                        val mesh = Mesh.parse(data, file.extension)
                        if (full) Preview(mesh = mesh) else Preview(bitmap = mesh.render(360, 0.48f, -0.25f))
                    }
                    else -> error("Unsupported type")
                }
                if (!full || file.kind == AssetKind.Audio) cache.put(key, result)
                result
            }
        }
    }

    suspend fun lyrics(url: String): String = withContext(Dispatchers.IO) {
        val endpoint = url.toHttpUrl().newBuilder().addPathSegment("lyrics").build()
        val request = Request.Builder().url(endpoint).build()
        client.newCall(request).execute().use { response ->
            check(response.isSuccessful && response.body.contentType()?.subtype == "plain")
            val source = response.body.source()
            check(!source.request(256 * 1024L + 1))
            source.readUtf8().trim()
        }
    }

    private suspend fun read(url: String, limit: Int): ByteArray {
        val request = Request.Builder().url(url).header("Range", "bytes=0-${limit - 1}").build()
        return client.newCall(request).execute().use { response ->
            check(response.isSuccessful)
            val input = response.body.byteStream()
            val bytes = ByteArrayOutputStream()
            val chunk = ByteArray(16384)
            while (bytes.size() < limit) {
                currentCoroutineContext().ensureActive()
                val count = input.read(chunk, 0, minOf(chunk.size, limit - bytes.size()))
                if (count < 0) break
                bytes.write(chunk, 0, count)
            }
            bytes.toByteArray()
        }
    }

    private suspend fun audio(url: String): Preview {
        val reader = MediaMetadataRetriever()
        val tags = try {
            reader.setDataSource(url, emptyMap())
            Preview(
                bitmap = reader.embeddedPicture?.let { bytes ->
                    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true; inSampleSize = 1 }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
                    options.inJustDecodeBounds = false
                    while (max(options.outWidth, options.outHeight) / options.inSampleSize > 1024) {
                        options.inSampleSize *= 2
                    }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
                },
                title = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE),
                artist = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST),
                album = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM),
            )
        } catch (_: Exception) {
            Preview()
        } finally {
            reader.release()
        }
        currentCoroutineContext().ensureActive()
        return if (tags.bitmap != null) tags else tags.copy(peaks = waveform(url))
    }

    private fun videoFrame(url: String): Bitmap {
        val reader = MediaMetadataRetriever()
        try {
            reader.setDataSource(url, emptyMap())
            val time = (reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0) * 100
            val option = MediaMetadataRetriever.OPTION_CLOSEST_SYNC
            return requireNotNull(if (Build.VERSION.SDK_INT >= 27) reader.getScaledFrameAtTime(time, option, 512, 512)
                else reader.getFrameAtTime(time, option))
        } finally {
            reader.release()
        }
    }

    // Decode a short excerpt so opening a grid never requires decoding every song in full.
    private suspend fun waveform(url: String): FloatArray {
        val extractor = MediaExtractor()
        var decoder: MediaCodec? = null
        try {
            extractor.setDataSource(url, emptyMap())
            val track = (0 until extractor.trackCount).first {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            }
            extractor.selectTrack(track)
            val format = extractor.getTrackFormat(track)
            val mime = requireNotNull(format.getString(MediaFormat.KEY_MIME))
            val rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            val channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            val duration = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else 0L
            val samples = (if (duration > 0) minOf(12_000_000L, duration) else 12_000_000L) * rate * channels / 1_000_000
            val peaks = FloatArray(96)
            var index = 0L
            fun consume(buffer: java.nio.ByteBuffer) {
                val pcm = buffer.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                while (pcm.hasRemaining() && index < samples) {
                    val bucket = (index++ * peaks.size / samples).toInt()
                    peaks[bucket] = max(peaks[bucket], abs(pcm.get().toInt()) / 32768f)
                }
            }
            if (mime == "audio/raw") {
                val raw = java.nio.ByteBuffer.allocateDirect(256 * 1024)
                while (index < samples) {
                    currentCoroutineContext().ensureActive()
                    raw.clear()
                    val size = extractor.readSampleData(raw, 0)
                    if (size < 0) break
                    raw.limit(size)
                    consume(raw)
                    if (!extractor.advance()) break
                }
            } else {
                val codec = MediaCodec.createDecoderByType(mime)
                decoder = codec
                codec.configure(format, null, null, 0)
                codec.start()
                val info = MediaCodec.BufferInfo()
                var eof = false
                var stalls = 0
                while (index < samples && stalls < 200) {
                    currentCoroutineContext().ensureActive()
                    val slot = if (eof) -1 else codec.dequeueInputBuffer(5000)
                    if (slot >= 0) {
                        val size = extractor.readSampleData(requireNotNull(codec.getInputBuffer(slot)), 0)
                        eof = size < 0
                        codec.queueInputBuffer(slot, 0, max(0, size), max(0L, extractor.sampleTime),
                            if (eof) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                        if (!eof) extractor.advance()
                    }
                    val out = codec.dequeueOutputBuffer(info, 5000)
                    if (out >= 0) {
                        if (info.size > 0) consume(requireNotNull(codec.getOutputBuffer(out)))
                        codec.releaseOutputBuffer(out, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                        stalls = 0
                    } else if (slot < 0) stalls++
                }
            }
            check(index > 0)
            val peak = peaks.maxOrNull()?.coerceAtLeast(0.001f) ?: 1f
            return FloatArray(peaks.size) { peaks[it] / peak }
        } finally {
            decoder?.release()
            extractor.release()
        }
    }
}
