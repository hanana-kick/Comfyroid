package com.comfyroid.ui.server

import com.comfyroid.data.comfy.AssetKind
import com.comfyroid.data.comfy.ComfyImage
import com.comfyroid.data.comfy.HistoryEntry
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import org.junit.Assert.*
import org.junit.Test

class AssetViewerTest {
    @Test
    fun searchCombinesLocalizedTypeAndFileTermsBeforeGrouping() {
        val files = listOf("mix.OBJ", "mix.FLAC", "mix.wav", "cover.png", "mix.mp4", "notes.md")
            .map { ComfyImage(it, "", "output") }
        val history = listOf(HistoryEntry("job", true, null, files))
        fun search(q: String, kind: AssetKind? = null) = assetEntries(history, ResultGrouping.Date,
            q, kind, mapOf(AssetKind.Audio to "오디오", AssetKind.Mesh to "3D")).flatMap { it.images }
        assertEquals(files.subList(1, 3), search("오디오 MIX"))
        assertEquals(listOf(files[1]), search(".flac"))
        assertEquals(listOf(files.first()), search("3d obj", AssetKind.Mesh))
        assertEquals(emptyList<ComfyImage>(), search("mix", AssetKind.Image))
        assertEquals(listOf(files.last()), search("notes", AssetKind.Text))
    }

    @Test
    fun previewFollowsFilteredGridAndExpandsImageBatches() {
        val files = listOf("a.png", "b.jpg", "c.flac", "d.obj", "e.txt").map { ComfyImage(it, "", "output") }
        val batch = HistoryEntry("first", true, null, files.take(2))
        val track = HistoryEntry("second", true, null, files.subList(2, 3))
        val mesh = HistoryEntry("third", true, null, files.subList(3, 4))
        val pages = previewPages(listOf(mesh, batch, track))
        assertEquals(listOf(files[3], files[0], files[1], files[2]), pages.map { it.images.single() })
        assertEquals(listOf("third", "first", "first", "second"), pages.map { it.promptId })
    }

    @Test
    fun objTriangulatesQuadsAndRotatesVisibleFaces() {
        val obj = "v 0 0 0\nv 1 0 0\nv 1 1 0\nv 0 1 0\nf -4/1 -3/2 -2/3 -1/4"
        val mesh = Mesh.parse(obj.toByteArray(), "obj")
        assertEquals(2, mesh.triangleCount)
        val front = mesh.pixels(100, 0f, 0f)
        assertTrue(front.count { it != 0 } > 4000)
        assertFalse(front.contentEquals(mesh.pixels(100, 1f, 0f)))
        assertThrows(IllegalArgumentException::class.java) {
            Mesh.parse((obj + "\nf 1 2 90").toByteArray(), "obj")
        }
    }

    @Test
    fun cameraUsesFullPortraitViewportAndKeepsRotatedCorners() {
        val mesh = Mesh.parse("v -1 -1 -1\nv 1 -1 -1\nv 1 -1 1\nv -1 -1 1\nv 0 1.4 0\nf 1 2 3 4\nf 1 2 5\nf 2 3 5\nf 3 4 5\nf 4 1 5".toByteArray(), "obj")
        val camera = MeshCamera(yaw = 0.78f, pitch = -0.7f)
        val centered = mesh.pixels(120, 260, camera)
        val moved = mesh.pixels(120, 260, camera.copy(panY = 0.5f))
        assertArrayEquals(centered.copyOfRange(0, 120 * 200), moved.copyOfRange(120 * 60, moved.size))
        assertTrue(moved.drop(120 * 190).any { it != 0 })
        val close = mesh.pixels(120, 260, camera.copy(zoom = 2f))
        assertTrue(close.count { it != 0 } > centered.count { it != 0 })
        assertTrue(close.take(120 * 70).any { it != 0 } || close.takeLast(120 * 70).any { it != 0 })
    }

    @Test
    fun simpleStlAndPlyTriangles() {
        val stl = "solid\nvertex 0 0 0\nvertex 1 0 0\nvertex 0 1 0\nendsolid"
        assertEquals(1, Mesh.parse(stl.toByteArray(), "stl").triangleCount)
        val ply = """ply
            |format ascii 1.0
            |element vertex 3
            |property float x
            |property float y
            |property float z
            |element face 1
            |property list uchar int vertex_indices
            |end_header
            |0 0 0
            |1 0 0
            |0 1 0
            |3 0 1 2
        """.trimMargin()
        assertEquals(1, Mesh.parse(ply.toByteArray(), "ply").triangleCount)
    }

    @Test
    fun gltfEmbeddedAndGlbIndexedGeometry() {
        val bytes = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        for (v in listOf(0,0,0, 1,0,0, 0,1,0)) bytes.putFloat(v.toFloat())
        bytes.putShort(0).putShort(1).putShort(2)
        val data = bytes.array()
        val json = """{"asset":{"version":"2.0"},"buffers":[{"byteLength":44}],
            "bufferViews":[{"buffer":0,"byteLength":36},{"buffer":0,"byteOffset":36,"byteLength":6}],
            "accessors":[{"bufferView":0,"componentType":5126,"type":"VEC3","count":3},
            {"bufferView":1,"componentType":5123,"type":"SCALAR","count":3}],
            "meshes":[{"primitives":[{"attributes":{"POSITION":0},"indices":1}]}]}"""
        val embedded = json.replace("\"byteLength\":44",
            "\"byteLength\":44,\"uri\":\"data:application/octet-stream;base64,${Base64.getEncoder().encodeToString(data)}\"")
        val text = json.padEnd((json.length + 3) / 4 * 4).toByteArray()
        val glb = ByteBuffer.allocate(28 + text.size + data.size).order(ByteOrder.LITTLE_ENDIAN)
        glb.putInt(0x46546C67).putInt(2).putInt(glb.capacity()).putInt(text.size).putInt(0x4E4F534A)
            .put(text).putInt(data.size).putInt(0x004E4942).put(data)
        val mesh = Mesh.parse(glb.array(), "glb")
        assertEquals(1, mesh.triangleCount)
        assertArrayEquals(mesh.pixels(50, 0f, 0f), Mesh.parse(embedded.toByteArray(), "gltf").pixels(50, 0f, 0f))
    }
}
