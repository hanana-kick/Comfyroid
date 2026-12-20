package com.comfyroid.data.comfy

import com.comfyroid.data.AppWorkflowStore
import com.comfyroid.data.Server
import com.comfyroid.data.WorkflowChanged
import java.io.IOException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test

class ServerAppFlowTest {
    private val server = Server("test", "Test", "http://test.invalid")
    private val path = "audio/test flow.json"
    private val original = """{"nodes":[{"id":1,"type":"PrimitiveString","widgets_values":["original"]}],
        "links":[],"extra":{"ds":{"scale":1},"comfyroid":{"other":true}}}"""
    private var stored = original
    private var writes = 0
    private var ignoreWrite = false
    private val api = ComfyApi(OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        assertEquals("/userdata/workflows%2Faudio%2Ftest%20flow.json", request.url.encodedPath)
        var status = 200
        when (request.method) {
            "GET" -> Unit
            "POST" -> {
                if (request.url.queryParameter("overwrite") == "false") status = 409
                else {
                    writes++
                    if (!ignoreWrite) stored = Buffer().apply { request.body!!.writeTo(this) }.readUtf8()
                }
            }
            else -> fail("Unexpected request: ${request.method}")
        }
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(status).message("test")
            .body(stored.toResponseBody()).build()
    }.build())
    private val library = AppWorkflowStore(api)

    @Test
    fun addEditReopenAndDetachOnlyModifyTheLayout() = runBlocking {
        val paths = listOf("audio/sub/", path)
        assertTrue(library.list(server, paths).isEmpty())
        library.add(server, path)
        library.add(server, path)
        assertEquals(1, writes)
        val layout = AppFlowLayout(1, listOf(AppFlowSection("Test",
            listOf(AppFlowField("1", "value", "Title", "Mobile")))), name = "Mobile form")
        library.save(server, path, library.read(server, path), layout)
        val otherDevice = AppWorkflowStore(api)
        assertEquals("Mobile form", otherDevice.list(server, paths).single().name)
        assertEquals(layout, otherDevice.read(server, path).appFlowLayout())
        otherDevice.remove(server, path)
        assertEquals(Json.parseToJsonElement(original), Json.parseToJsonElement(stored))
        assertTrue(library.list(server, paths).isEmpty())
    }

    @Test
    fun staleEditorAndSameNameUploadCannotOverwriteServerChanges() = runBlocking {
        library.add(server, path)
        val snapshot = library.read(server, path)
        stored = stored.replace("original", "web edit")
        assertThrows(WorkflowChanged::class.java) {
            runBlocking { library.save(server, path, snapshot, AppFlowLayout(1, emptyList())) }
        }
        assertThrows(IOException::class.java) { runBlocking { library.importFile(server, path, snapshot) } }
        assertEquals(1, writes)
        assertTrue(stored.contains("web edit"))
    }

    @Test
    fun successResponseWithoutPersistedMetadataIsRejected() {
        ignoreWrite = true
        assertThrows(IOException::class.java) { runBlocking { library.add(server, path) } }
        assertNull(Json.parseToJsonElement(stored).jsonObject.appFlowLayout())
    }
}
