package com.comfyroid.ui.server

import com.comfyroid.data.Server
import com.comfyroid.data.comfy.AppFlowField
import com.comfyroid.data.comfy.AppFlowLayout
import com.comfyroid.data.comfy.AppFlowSection
import com.comfyroid.data.comfy.ComfyApi
import com.comfyroid.data.comfy.WorkflowDocument
import com.comfyroid.data.comfy.appFlowLayout
import com.comfyroid.data.comfy.toApiPrompt
import com.comfyroid.data.comfy.toWorkflowGraph
import com.comfyroid.data.comfy.withAppFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class AppFlowLayoutTest {
    private val root = Json.parseToJsonElement("""
        {"version":0.4,"nodes":[
          {"id":1,"type":"Text","inputs":[{"name":"value","type":"STRING","widget":{}}],"widgets_values":["A"]},
          {"id":2,"type":"Output","inputs":[
            {"name":"source","type":"STRING","link":1},
            {"name":"title","type":"STRING","widget":{}},
            {"name":"notes","type":"STRING","widget":{}}
          ],"widgets_values":["B","C"]}
        ],"links":[[1,1,0,2,0,"STRING"]],
        "extra":{"linearMode":false,"linearData":{"inputs":[[1,"value"]]},"comfyroid":{"other":42}}}
    """).jsonObject

    private fun document(data: JsonObject) = WorkflowDocument(data.toWorkflowGraph(), data)
    private val layout = AppFlowLayout(1, listOf(
        AppFlowSection("Song", listOf(
            AppFlowField("2", "title", "Name"),
            AppFlowField("2", "title", "Duplicate"),
            AppFlowField("2", "source"),
            AppFlowField("99", "stale"),
            AppFlowField("1", "value"),
        )),
    ))

    @Test
    fun layoutReordersAcrossNodesWithoutHidingOtherControls() = runBlocking {
        val copy = document(root).withAppFlow(layout)
        val session = WorkflowRun(Server("a", "Test", "http://test.invalid"), ComfyApi(), this, document(copy))
        val groups = session.formSections()
        assertEquals(listOf("Song", "Output"), groups.map { it.title })
        assertEquals(listOf("2" to "title", "1" to "value"), groups.first().fields.map { it.address })
        assertEquals("Name", groups.first().fields.first().label)
        assertEquals("2" to "notes", groups.last().fields.single().address)
        assertEquals(3, session.currentLayout().sections.sumOf { it.fields.size })
    }

    @Test
    fun exportOnlyAddsLayoutAndLeavesExecutionIdentical() = runBlocking {
        val source = document(root)
        val output = source.withAppFlow(layout)
        val copy = document(Json.parseToJsonElement(output.toString()).jsonObject)
        assertNull(source.appFlowLayout())
        assertEquals(layout, copy.appFlowLayout())
        assertEquals(output, copy.withAppFlow(AppFlowLayout(1, emptyList())))
        val namespace = output.getValue("extra").jsonObject.getValue("comfyroid").jsonObject
        val extra = output.getValue("extra").jsonObject + ("comfyroid" to JsonObject(namespace - "appFlow"))
        assertEquals(root, JsonObject(output + ("extra" to JsonObject(extra))))
        val schemas = Json.parseToJsonElement("""
            {"Text":{"input":{"required":{"value":["STRING"]}},"output":["STRING"]},
             "Output":{"input":{"required":{"source":["STRING"],"title":["STRING"],"notes":["STRING"]}},"output_node":true}}
        """).jsonObject
        val lookup: suspend (String) -> JsonObject = { schemas.getValue(it).jsonObject }
        assertEquals(source.toApiPrompt(lookup), copy.toApiPrompt(lookup))
        // Graph input zero is the link. Widget zero belongs to graph input one.
        val edits = mapOf(("2" to 1) to "D")
        assertEquals(source.edited(edits).toApiPrompt(lookup), copy.edited(edits).toApiPrompt(lookup))
    }

    @Test
    fun unknownAndMalformedLayoutsFallBackWithoutBeingReplaced() {
        for (value in listOf("""{"version":2,"sections":[]}""", """{"version":1,"sections":false}""", "null")) {
            val extra = Json.parseToJsonElement("""{"comfyroid":{"appFlow":$value}}""")
            val source = document(JsonObject(root + ("extra" to extra)))
            assertNull(source.appFlowLayout())
            assertThrows(IllegalArgumentException::class.java) { source.withAppFlow(layout) }
        }
    }
}
