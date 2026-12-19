package com.comfyroid.ui.server

import com.comfyroid.data.Server
import com.comfyroid.data.comfy.ComfyApi
import com.comfyroid.data.comfy.WorkflowDocument
import com.comfyroid.data.comfy.toWorkflowGraph
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkflowFormTest {
    private fun document(json: String): WorkflowDocument {
        val root = Json.parseToJsonElement(json).jsonObject
        return WorkflowDocument(root.toWorkflowGraph(), root)
    }

    private fun api(vararg definitions: Pair<String, String>): ComfyApi {
        val schemas = definitions.toMap()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val type = request.url.pathSegments.last()
            val fields = schemas.getValue(type)
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).message("OK").code(200)
                .body("""{"$type":{"input":{"required":$fields}}}""".toResponseBody()).build()
        }.build()
        return ComfyApi(client)
    }

    private val server = Server("test", "Test", "http://test.invalid")

    @Test
    fun uploadedAudioIsSelectableEvenWhenItWasNotInTheServerList() = runBlocking {
        val document = document("""
            {"nodes":[{"id":1,"type":"LoadAudio","inputs":[
              {"name":"audio","type":"COMBO","widget":{}},
              {"name":"audioUI","type":"AUDIO_UI","widget":{}}
            ],"widgets_values":["original.flac",""]}]}
        """)
        val api = api("LoadAudio" to """{"audio":["COMBO",{"options":["original.flac"],"audio_upload":true}]}""")
        val session = WorkflowRun(server, api, this, document)
        session.prepareForm()
        val node = session.formNodes.single()
        val audio = node.inputs.first()
        assertEquals("audio", session.spec(node, audio)?.upload)
        assertFalse(session.canEdit(node, node.inputs.last()))
        val path = "audio/Take (1).wav"
        session.useUpload(node, 0, path)
        assertEquals(path, session.value(node, 0))
        assertEquals(listOf(path, "original.flac"), session.spec(node, audio)?.choices)
        assertNull(audio.issue(path, session.spec(node, audio)))
        assertEquals("original.flac", document.graph.nodes.single().inputs.first().value)
    }

    @Test
    fun formUsesSubgraphInputMetadataAndHidesLinkedOrMutedControls() = runBlocking {
        val document = document("""
            {"nodes":[
              {"id":10,"type":"metadata","inputs":[{"name":"ABC","type":"STRING","widget":{}}],"widgets_values":[""]},
              {"id":20,"type":"Align","inputs":[
                {"name":"abc","type":"STRING","widget":{},"link":1},
                {"name":"language","type":"COMBO","widget":{}}
              ],"widgets_values":["","auto"]},
              {"id":30,"type":"Muted","mode":2}
            ],"links":[[1,10,0,20,0]],"definitions":{"subgraphs":[{
              "id":"metadata","name":"Song","inputNode":{"id":-10},
              "nodes":[{"id":101,"type":"PrimitiveStringMultiline",
                "inputs":[{"name":"value","type":"STRING","widget":{},"link":2}]}],
              "links":[{"id":2,"origin_id":-10,"origin_slot":0,"target_id":101,"target_slot":0}]
            }]}}
        """)
        val api = api(
            "PrimitiveStringMultiline" to """{"value":["STRING",{"multiline":true}]}""",
            "Align" to """{"abc":["STRING"],"language":[["auto","ko"],{}]}""",
        )
        val session = WorkflowRun(server, api, this, document)
        session.prepareForm()
        assertFalse(session.incompleteForm)
        assertEquals(2, session.formNodes.size)
        val (metadata, align) = session.formNodes
        assertEquals("Song", session.groupName(metadata))
        assertTrue(session.spec(metadata, metadata.inputs.single())!!.multiline)
        assertFalse(session.canEdit(align, align.inputs.first()))
        assertEquals(listOf("auto", "ko"), session.spec(align, align.inputs.last())?.choices)
        session.change(align, 1, "ko")
        assertEquals("ko", session.value(align, 1))
    }
}
