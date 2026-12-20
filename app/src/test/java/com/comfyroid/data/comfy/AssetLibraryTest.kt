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
    fun readsPagesWithFolderAndDateAndSkipsMissing() = runBlocking {
        val api = api { request ->
            assertEquals("input", request.url.queryParameter("include_tags"))
            val row = when (request.url.queryParameter("offset")) {
                "0" -> """{"tags":["input","missing"],"name":"lost.png","id":"lost"}"""
                else -> """{"tags":["input"],"loader_path":"songs/test.FLAC","id":"song","created_at":"2026-12-20T02:00:00+02:00"}"""
            }
            200 to """{"total":2,"assets":[$row]}"""
        }
        val entry = api.assets.list(server, true).single()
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
        assertTrue(api.assets.list(server, false).isEmpty())
        val entry = api.assets.list(server, true).single()
        assertEquals(Instant.parse("2026-12-18T15:42:14Z").toEpochMilli(), entry.createdAt)
        assertEquals(ComfyImage("test.png", "a", "input"), entry.images.single())
    }

    @Test
    fun mixedOutputsSplitByExtensionWithoutDuplicatingHistory() = runBlocking {
        val api = api { 200 to """{"job":{"outputs":{"1":{"images":[{"filename":"a.png"},{"filename":"b.JPG"}]},
            "2":{"audio":[{"filename":"sound.wav"}],"videos":[{"filename":"movie.mp4"}]}}}}""" }
        val jobs = api.history(server)
        val indexed = listOf(HistoryEntry("asset", true, null,
            listOf(ComfyImage("a.png", "", "output", "id")), standalone = true))
        val byType = assetEntries(jobs, indexed, ResultGrouping.Type)
        assertEquals(listOf(AssetKind.Image, AssetKind.Audio, AssetKind.Video), byType.map { it.images.first().kind })
        assertEquals(2, byType.first().images.size)
        assertEquals(4, assetEntries(jobs, indexed, ResultGrouping.Extension).size)
    }
}
