package com.comfyroid.data.comfy

import com.comfyroid.data.Server
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test

class ContractTest {
    private fun fixture(name: String) = Json.parseToJsonElement(
        requireNotNull(javaClass.getResourceAsStream("/$name.json")).bufferedReader().use { it.readText() }
    ).jsonObject

    @Test fun appFlow() {
        val json = fixture("workflow")
        assertEquals("Audio • Sample", json.appFlowLayout()?.name)
        assertEquals(2, json.toWorkflowGraph().nodes.size)
        assertEquals(1, json.toWorkflowGraph().links.size)
    }

    @Test fun song() {
        val row = fixture("song").mapValues { it.value.jsonPrimitive.content }
        val song = ComfyImage(row.getValue("filename"), row.getValue("subfolder"), row.getValue("type"))
        val server = Server("id", "Sample", "http://localhost:8188")
        assertEquals("http://localhost:8188/comfyroid/song?filename=A%2BB%20%231.song&subfolder=output%2F%ED%95%9C%EA%B8%80&type=archive", imageUrl(server, song))
        assertEquals("/comfyroid/archive", song.assetPath(original = true))
    }
}
