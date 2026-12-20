package com.comfyroid.ui.server

import com.comfyroid.data.Server
import com.comfyroid.data.comfy.ComfyApi
import com.comfyroid.data.comfy.WorkflowDocument
import com.comfyroid.data.comfy.appFlowLayout
import com.comfyroid.data.comfy.toWorkflowGraph
import com.comfyroid.data.comfy.withAppFlow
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
    fun draftKeepsHiddenDefaultsAndReordersOnlyInApp() = runBlocking {
        val source = document("""
            {"nodes":[{"id":1,"type":"Song","inputs":[
              {"name":"title","type":"STRING","label":"Song title","widget":{}},
              {"name":"artist","type":"STRING","widget":{}},
              {"name":"genre","type":"STRING","widget":{}}
            ],"widgets_values":["A","B","C"]}]}
        """)
        val api = api("Song" to """{"title":["STRING"],"artist":["STRING"],"genre":["STRING"]}""")
        val run = WorkflowRun(server, api, this, source)
        run.prepareForm()
        val draft = FlowDraft(run, "song.json", null, "audio")
        val title = (draft.rows[1] as DraftRow.Input).field
        assertEquals("Song title", title.input.label)
        run.change(title.node, title.index, "Custom")
        draft.update(1, title.copy(label = "Name"), 0)
        draft.hide(1)
        draft.move(2, -1)
        draft.rows.add(DraftRow.Heading("Credits"))
        draft.update(2, (draft.rows[2] as DraftRow.Input).field, 3)
        val saved = document(source.withAppFlow(draft.layout()).toString())
        assertEquals(source.json["nodes"], saved.json["nodes"])
        val reopened = WorkflowRun(server, api, this, saved)
        reopened.prepareForm()
        assertEquals(listOf("Song", "Credits"), reopened.formSections().map { it.title })
        assertEquals(listOf("genre", "artist"), reopened.formSections().flatMap { it.fields }.map { it.input.name })
        assertEquals("Custom", reopened.value(reopened.formNodes.single(), 0))
        val edit = FlowDraft(reopened, "song.json", null, "")
        edit.restore(edit.hidden.single(), 0)
        val result = document(saved.withAppFlow(edit.layout(), replace = true).toString())
        val layout = requireNotNull(result.appFlowLayout())
        assertTrue(layout.hidden.isEmpty())
        assertEquals("Name", layout.sections.first().fields.last().label)
        assertEquals("Custom", layout.sections.first().fields.last().defaultValue)
        reopened.change(reopened.formNodes.single(), 0, "Session")
        reopened.prepareForm()
        assertEquals("Session", reopened.value(reopened.formNodes.single(), 0))
        assertEquals("A", source.graph.nodes.single().inputs.first().value)
    }

    @Test
    fun assetSelectionPreservesFolderAndOriginalLoaderOption() {
        val paths = workflowAssetPaths(listOf("None", "", "take.wav", "mix\\take.wav", "live/take.wav"))
        assertEquals(setOf("take.wav", "mix/take.wav", "live/take.wav"), paths.keys)
        assertEquals("mix\\take.wav", paths["mix/take.wav"])
    }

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
    fun promotedSeedModeDoesNotHideMultilinePortsOrShiftFollowingValues() = runBlocking {
        val doc = document("""
            {"nodes":[{"id":10,"type":"song","inputs":[
              {"name":"가사","type":"STRING","widget":{}},
              {"name":"시드 (Seed)","type":"INT","widget":{}},
              {"name":"ABC","type":"STRING","widget":{}}
            ],"widgets_values":["verse",42,"fixed",""]}],
            "definitions":{"subgraphs":[{"id":"song","inputNode":{"id":-10},"nodes":[
              {"id":101,"type":"PrimitiveStringMultiline","inputs":[{"name":"value","link":1}]},
              {"id":102,"type":"PrimitiveInt","inputs":[{"name":"value","link":2}]},
              {"id":103,"type":"PrimitiveStringMultiline","inputs":[{"name":"value","link":3}]}
            ],"links":[[1,-10,0,101,0],[2,-10,1,102,0],[3,-10,2,103,0]]}]}}
        """)
        val run = WorkflowRun(server, api(
            "PrimitiveStringMultiline" to """{"value":["STRING",{"multiline":true}]}""",
            "PrimitiveInt" to """{"value":["INT"]}""",
        ), this, doc)
        run.prepareForm()
        val fields = run.formSections().single().fields
        assertEquals(listOf(0, 1, 3), fields.map { it.input.widgetIndex })
        assertEquals(listOf("가사", "ABC"), fields.filter { run.spec(it.node, it.input)?.multiline == true }.map { it.input.name })
        val edited = doc.edited(mapOf(("10" to 2) to "X:1\nK:C"))
        assertEquals("X:1\nK:C", document(edited.json.toString()).graph.nodes.single().inputs.last().value)
        assertTrue(edited.json.toString().contains("42,\"fixed\""))
        assertTrue(document(doc.json.toString().replace("PrimitiveInt", "Unknown")).graph.editableInputs.isEmpty())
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
              {"id":30,"type":"Muted","mode":2},
              {"id":31,"type":"Note","widgets_values":["instructions"]},
              {"id":32,"type":"MarkdownNote","widgets_values":["# title"]}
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
