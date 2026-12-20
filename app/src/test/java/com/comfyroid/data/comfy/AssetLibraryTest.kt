package com.comfyroid.data.comfy

import com.comfyroid.data.Server
import com.comfyroid.ui.server.ResultGrouping
import com.comfyroid.ui.server.assetEntries
import java.time.Instant
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AssetLibraryTest {
    private val server = Server("id", "Test", "http://test.invalid")
    private fun api(reply: (Request) -> Pair<Int, String>) = ComfyApi(OkHttpClient.Builder().addInterceptor {
        val request = it.request()
        val (status, body) = reply(request)
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).message("OK").code(status)
            .header("Last-Modified", "Fri, 18 Dec 2026 15:42:14 GMT").body(body.toResponseBody()).build()
    }.build())

    @Test
    fun songIsOneAudioAssetWithSeparatePreview() = runBlocking {
        val api = api {
            200 to """{"files":[{"filename":"mix.SONG","subfolder":"output","modified":123,"version":"v1"}]}"""
        }
        val file = api.assets.list(server, AssetTab.Archive).files.single().images.single()
        assertEquals(AssetKind.Audio, file.kind)
        assertEquals("/comfyroid/song", file.assetPath())
        assertEquals("/comfyroid/archive", file.assetPath(original = true))
        assertEquals("/view", file.copy(type = "output").assetPath(original = true))
        assertEquals("mix.SONG", file.downloadName())
        assertEquals("/comfyroid/archive", file.copy(filename = "mix.flac").assetPath())
    }

    @Test
    fun archiveRequiresExtensionAndNeverFallsBackToInputs() = runBlocking {
        val api = api {
            assertEquals("/comfyroid/assets", it.url.encodedPath)
            assertEquals("archive", it.url.queryParameter("type"))
            404 to ""
        }
        assertTrue(runCatching { api.assets.list(server, AssetTab.Archive) }.exceptionOrNull() is UnsupportedOperationException)
    }

    @Test
    fun preservesRemovalPolicyAndSnapshot() = runBlocking {
        val listing = api { 200 to """{"files":[],"snapshot":"list1","can_remove":false}""" }
            .assets.list(server, AssetTab.Imported)
        assertEquals(AssetListing(AssetTab.Imported, emptyList(), "list1", false), listing)
    }

    @Test
    fun readsPagesWithFolderAndDateAndSkipsMissing() = runBlocking {
        val api = api { request ->
            if (request.url.encodedPath == "/comfyroid/assets") return@api 404 to ""
            assertEquals("input", request.url.queryParameter("include_tags"))
            val row = when (request.url.queryParameter("offset")) {
                "0" -> """{"tags":["input","missing"],"name":"lost.png","id":"lost"}"""
                else -> """{"tags":["input"],"loader_path":"songs/test.FLAC","id":"song","created_at":"2026-12-20T02:00:00+02:00"}"""
            }
            200 to """{"total":2,"assets":[$row]}"""
        }
        val entry = api.assets.list(server, AssetTab.Imported).files.single()
        assertEquals(Instant.parse("2026-12-20T00:00:00Z").toEpochMilli(), entry.createdAt)
        assertEquals(ComfyImage("test.FLAC", "songs", "input", "song"), entry.images.single())
        assertEquals(AssetKind.Audio, entry.images.single().kind)
    }

    @Test
    fun disabledIndexUsesLoaderChoicesAndHeadDates() = runBlocking {
        val api = api { request ->
            when (request.url.encodedPath) {
                "/api/assets" -> 503 to "{}"
                "/object_info/LoadImage" -> 200 to """{"LoadImage":{"input":{"required":{"image":[["a/test.png"]]}}}}"""
                "/view" -> {
                    assertEquals("HEAD", request.method)
                    assertEquals("a", request.url.queryParameter("subfolder"))
                    200 to ""
                }
                else -> 200 to "{}"
            }
        }
        assertTrue(runCatching { api.assets.list(server, AssetTab.Generated).files }.exceptionOrNull() is UnsupportedOperationException)
        val entry = api.assets.list(server, AssetTab.Imported).files.single()
        assertEquals(Instant.parse("2026-12-18T15:42:14Z").toEpochMilli(), entry.createdAt)
        assertEquals(ComfyImage("test.png", "a", "input"), entry.images.single())
    }

    @Test
    fun readsVersionedStorageWithoutHistoryOrIndex() = runBlocking {
        val api = api { request ->
            assertEquals("/comfyroid/assets", request.url.encodedPath)
            assertEquals("output", request.url.queryParameter("type"))
            200 to """{"files":[{"filename":"a.png","subfolder":"dir","modified":123,"version":"v1"}]}"""
        }
        val rows = assetEntries(api.assets.list(server, AssetTab.Generated).files, ResultGrouping.Date)
        assertEquals(123L, rows.single().createdAt)
        assertEquals(ComfyImage("a.png", "dir", "output", storageVersion = "v1"), rows.single().images.single())
    }
}
