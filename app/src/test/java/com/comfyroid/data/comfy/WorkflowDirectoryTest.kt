package com.comfyroid.data.comfy

import com.comfyroid.data.Server
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class WorkflowDirectoryTest {
    private val server = Server("test", "Test", "http://test.invalid")
    private val calls = mutableListOf<String>()
    private fun api(reply: (String) -> String) = ComfyApi(OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        calls.add(request.method + " " + request.url.toString().removePrefix(server.baseUrl))
        val body = reply(request.url.encodedPath)
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).message("OK")
            .code(if (body == "missing") 404 else 200).body(body.toResponseBody()).build()
    }.build())

    @Test
    fun directoriesAndJsonOnly() = runBlocking {
        val api = api { """[{"name":"empty","type":"directory"},{"name":"x.json","type":"file"},{"name":"comfyroid.folder","type":"file"}]""" }
        assertEquals(listOf("audio/empty/", "audio/x.json"), api.workflows(server, "audio"))
        assertEquals(listOf("GET /v2/userdata?path=workflows%2Faudio"), calls)
    }

    @Test
    fun recursiveV2ResponseDoesNotFlattenNestedPaths() = runBlocking {
        val api = api { """[{"name":"audio","path":"workflows/audio","type":"directory"},
            {"name":"test.json","path":"workflows/audio/test.json","type":"file"}]""" }
        assertEquals(listOf("audio/"), api.workflows(server, ""))
        assertEquals(listOf("audio/test.json"), api.workflows(server, "audio"))
    }

    @Test
    fun legacyDirectoryOnlyShowsDirectChildren() = runBlocking {
        val api = api { if (it.startsWith("/v2")) "missing" else """["A/a.json","A/b/c.json","A/b/d.json","AB/e.json"]""" }
        assertEquals(listOf("A/a.json", "A/b/"), api.workflows(server, "A"))
    }

    @Test
    fun managementRoutesEncodePathsAndPreventOverwrite() = runBlocking {
        val api = api { "" }
        api.createWorkflowFolder(server, "audio/new")
        api.moveWorkflow(server, "a b.json", "audio/new/a b.json")
        api.deleteWorkflow(server, "audio/new/a b.json")
        assertEquals(listOf(
            "POST /userdata/workflows%2Faudio%2Fnew%2Fcomfyroid.folder?overwrite=false",
            "POST /userdata/workflows%2Fa%20b.json/move/workflows%2Faudio%2Fnew%2Fa%20b.json?overwrite=false",
            "DELETE /userdata/workflows%2Faudio%2Fnew%2Fa%20b.json",
        ), calls)
    }

    @Test
    fun neverDeleteOutsideWorkflowFolder() {
        val api = api { "" }
        for (path in listOf("../file.json", "x/%2e%2e/file.json", "not-a-flow.txt")) {
            assertThrows(IllegalArgumentException::class.java) { runBlocking { api.deleteWorkflow(server, path) } }
        }
        assertEquals(0, calls.size)
    }
}
