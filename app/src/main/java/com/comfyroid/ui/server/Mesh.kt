package com.comfyroid.ui.server

import android.graphics.Bitmap
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*
import kotlinx.serialization.json.*

private const val MAX_VERTICES = 600_000
private const val MAX_TRIANGLES = 600_000
private val whitespace = Regex("\\s+")

internal data class MeshCamera(
    val yaw: Float = 0.48f,
    val pitch: Float = -0.25f,
    val zoom: Float = 1f,
    // Pan in units of the viewport's shorter edge, independent of raster resolution.
    val panX: Float = 0f,
    val panY: Float = 0f,
)

// XYZ coordinates and triangle indices, normalized once for preview and interactive rotation.
internal class Mesh private constructor(private val points: FloatArray, private val faces: IntArray) {
    private val radius = sqrt((points.indices step 3).maxOf { i ->
        points[i] * points[i] + points[i+1] * points[i+1] + points[i+2] * points[i+2]
    })
    internal val triangleCount get() = faces.size / 3

    companion object {
        fun parse(data: ByteArray, extension: String): Mesh {
            val builder = Builder()
            when (extension) {
                "stl" -> builder.stl(data)
                "obj" -> builder.obj(data)
                "ply" -> builder.ply(data)
                "glb", "gltf" -> builder.gltf(data, extension == "glb")
                else -> error("Unsupported mesh")
            }
            return builder.finish()
        }
    }

    private class Builder {
        var vertices = FloatArray(3072)
        var indices = IntArray(3072)
        var count = 0
        var used = 0
        fun vertex(x: Float, y: Float, z: Float) {
            require(count < MAX_VERTICES && x.isFinite() && y.isFinite() && z.isFinite())
            if (count * 3 == vertices.size) vertices = vertices.copyOf(vertices.size * 2)
            vertices[count * 3] = x
            vertices[count * 3 + 1] = y
            vertices[count * 3 + 2] = z
            count++
        }
        fun face(a: Int, b: Int, c: Int) {
            require(used < MAX_TRIANGLES * 3)
            if (used == indices.size) indices = indices.copyOf(used * 2)
            indices[used++] = a
            indices[used++] = b
            indices[used++] = c
        }
        fun finish(): Mesh {
            require(count > 0 && used > 0)
            for (i in 0 until used) require(indices[i] in 0 until count)
            val low = FloatArray(3) { Float.POSITIVE_INFINITY }
            val high = FloatArray(3) { Float.NEGATIVE_INFINITY }
            for (i in 0 until count * 3) {
                val axis = i % 3
                low[axis] = min(low[axis], vertices[i])
                high[axis] = max(high[axis], vertices[i])
            }
            val extent = (0..2).maxOf { high[it] - low[it] }
            require(extent > 0 && extent.isFinite())
            for (i in 0 until count * 3) {
                val axis = i % 3
                vertices[i] = ((vertices[i] - low[axis]) - (high[axis] - low[axis]) * 0.5f) / extent
            }
            return Mesh(vertices.copyOf(count * 3), indices.copyOf(used))
        }

        fun obj(data: ByteArray) {
            data.inputStream().bufferedReader().forEachLine { line ->
                val s = line.substringBefore('#').trim()
                if (s.startsWith("v ") || s.startsWith("v\t")) {
                    val v = s.split(whitespace, limit = 5)
                    vertex(v[1].toFloat(), v[2].toFloat(), v[3].toFloat())
                } else if (s.startsWith("f ") || s.startsWith("f\t")) {
                    val v = s.split(whitespace).drop(1).map {
                        val n = it.substringBefore('/').toInt()
                        if (n < 0) count + n else n - 1
                    }
                    for (i in 2 until v.size) face(v[0], v[i-1], v[i])
                }
            }
        }

        fun stl(data: ByteArray) {
            val buf = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
            val n = if (data.size >= 84) buf.getInt(80) else -1
            if (n > 0 && 84L + 50L * n <= data.size) {
                repeat(n) { i ->
                    buf.position(96 + 50 * i)
                    repeat(3) { vertex(buf.float, buf.float, buf.float) }
                    face(count - 3, count - 2, count - 1)
                }
            } else data.inputStream().bufferedReader().forEachLine { line ->
                val v = line.trim().split(whitespace)
                if (v.first() == "vertex") {
                    vertex(v[1].toFloat(), v[2].toFloat(), v[3].toFloat())
                    if (count % 3 == 0) face(count - 3, count - 2, count - 1)
                }
            }
        }

        fun ply(data: ByteArray) {
            val header = String(data, 0, min(data.size, 65536), Charsets.ISO_8859_1)
            val start = header.indexOf('\n', header.indexOf("end_header")) + 1
            require(start > 0 && header.contains("end_header"))
            val lines = header.substring(0, start).lines()
            fun size(name: String) = lines.first { it.startsWith("element $name ") }.substringAfterLast(' ').toInt()
            val nv = size("vertex")
            val nf = size("face")
            require(nv in 1..MAX_VERTICES && nf in 1..MAX_TRIANGLES)
            val props = lines.dropWhile { !it.startsWith("element vertex ") }.drop(1).takeWhile { it.startsWith("property ") }
            val xyz = listOf("x","y","z").map { key -> props.indexOfFirst { it.endsWith(" $key") } }
            if (header.startsWith("ply") && lines.any { it.startsWith("format ascii") }) {
                data.inputStream(start, data.size - start).bufferedReader().use { reader ->
                    repeat(nv) {
                        val v = reader.readLine().trim().split(whitespace)
                        vertex(v[xyz[0]].toFloat(), v[xyz[1]].toFloat(), v[xyz[2]].toFloat())
                    }
                    repeat(nf) {
                        val v = reader.readLine().trim().split(whitespace)
                        for (i in 3..v[0].toInt()) face(v[1].toInt(), v[i-1].toInt(), v[i].toInt())
                    }
                }
            } else {
                require(lines.any { it.startsWith("format binary_little_endian") })
                val b = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
                val offsets = props.runningFold(0) { pos, p -> pos + when (p.split(' ')[1]) {
                    "float", "float32", "int", "uint" -> 4
                    "uchar", "char", "uint8" -> 1
                    "short", "ushort" -> 2
                    else -> error("PLY property")
                } }
                repeat(nv) { i ->
                    fun coord(axis: Int) = b.getFloat(start + i * offsets.last() + offsets[xyz[axis]])
                    vertex(coord(0), coord(1), coord(2))
                }
                b.position(start + nv * offsets.last())
                repeat(nf) {
                    val v = IntArray(b.get().toInt() and 255) { b.int }
                    for (i in 2 until v.size) face(v[0], v[i-1], v[i])
                }
            }
        }

        fun gltf(data: ByteArray, binary: Boolean) {
            val bytes = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
            if (binary) require(bytes.getInt(0) == 0x46546C67 && bytes.getInt(4) == 2 && bytes.getInt(16) == 0x4E4F534A)
            val length = if (binary) bytes.getInt(12) else data.size
            require(length in 1..min(data.size, 16 * 1024 * 1024))
            val root = Json.parseToJsonElement(String(data, if (binary) 20 else 0, length, Charsets.UTF_8)).jsonObject
            val buffer = if (binary) {
                bytes.position(28 + length)
                bytes.slice().order(ByteOrder.LITTLE_ENDIAN)
            } else {
                val uri = root.getValue("buffers").jsonArray.first().jsonObject.getValue("uri").jsonPrimitive.content
                require(uri.startsWith("data:") && ";base64," in uri)
                ByteBuffer.wrap(java.util.Base64.getDecoder().decode(uri.substringAfter(','))).order(ByteOrder.LITTLE_ENDIAN)
            }
            fun JsonObject.num(name: String, default: Int = 0) = this[name]?.jsonPrimitive?.int ?: default
            fun accessor(id: Int, position: Boolean): Int {
                val acc = root.getValue("accessors").jsonArray[id].jsonObject
                val view = root.getValue("bufferViews").jsonArray[acc.num("bufferView")].jsonObject
                require(view.num("buffer") == 0)
                val offset = acc.num("byteOffset") + view.num("byteOffset")
                val type = acc.num("componentType")
                val stride = view.num("byteStride", when (type) { 5121 -> 1; 5123 -> 2; 5125 -> 4; 5126 -> 12; else -> error("glTF component") })
                val length = acc.num("count")
                if (position) {
                    require(type == 5126 && acc["type"]?.jsonPrimitive?.content == "VEC3")
                    repeat(length) {
                        val p = offset + it * stride
                        vertex(buffer.getFloat(p), buffer.getFloat(p + 4), buffer.getFloat(p + 8))
                    }
                } else {
                    fun index(i: Int): Int {
                        val p = offset + i * stride
                        return when (type) {
                            5121 -> buffer.get(p).toInt() and 255
                            5123 -> buffer.getShort(p).toInt() and 65535
                            else -> buffer.getInt(p)
                        }
                    }
                    repeat(length / 3) { i -> face(index(i*3), index(i*3+1), index(i*3+2)) }
                }
                return length
            }
            for (mesh in root.getValue("meshes").jsonArray) {
                for (item in mesh.jsonObject.getValue("primitives").jsonArray) {
                    val primitive = item.jsonObject
                    if (primitive.num("mode", 4) != 4) continue
                    val base = count
                    val first = used
                    val n = accessor(primitive.getValue("attributes").jsonObject.getValue("POSITION").jsonPrimitive.int, true)
                    if ("indices" in primitive) accessor(primitive.num("indices"), false)
                    else repeat(n / 3) { face(it*3, it*3+1, it*3+2) }
                    for (i in first until used) {
                        require(indices[i] in 0 until n)
                        indices[i] += base
                    }
                }
            }
        }
    }

    internal fun pixels(size: Int, yaw: Float, pitch: Float) = pixels(size, size, MeshCamera(yaw, pitch))

    internal fun pixels(width: Int, height: Int, camera: MeshCamera): IntArray {
        val (yaw, pitch, zoom, panX, panY) = camera
        val edge = min(width, height).toFloat()
        // Fit the bounding sphere at rest. Keep the eye outside it even at maximum zoom.
        val distance = 6f * radius / zoom.coerceIn(0.4f, 5f)
        val focal = 2.78f * edge
        val centerX = width * 0.5f + panX * edge
        val centerY = height * 0.5f + panY * edge
        val rgb = IntArray(width * height)
        val depth = FloatArray(rgb.size)
        val p = FloatArray(points.size)
        val view = FloatArray(points.size)
        val c = cos(yaw)
        val s = sin(yaw)
        val cp = cos(pitch)
        val sp = sin(pitch)
        for (i in points.indices step 3) {
            val x = c * points[i] + s * points[i+2]
            val z = -s * points[i] + c * points[i+2]
            view[i] = x
            view[i+1] = sp * z - cp * points[i+1]
            view[i+2] = sp * points[i+1] + cp * z
            // Reciprocal depth interpolates linearly in screen space.
            val inverse = 1f / (distance - view[i+2])
            p[i] = centerX + x * focal * inverse
            p[i+1] = centerY + view[i+1] * focal * inverse
            p[i+2] = inverse
        }
        // Reject pathological overlapping triangles before they monopolize the preview workers.
        var budget = width.toLong() * height * 180
        for (f in faces.indices step 3) {
            val a = faces[f]*3
            val b = faces[f+1]*3
            val d = faces[f+2]*3
            val x = p[a]
            val y = p[a+1]
            val ux = p[b]-x
            val uy = p[b+1]-y
            val uz = p[b+2]-p[a+2]
            val vx = p[d]-x
            val vy = p[d+1]-y
            val vz = p[d+2]-p[a+2]
            val det = ux*vy - uy*vx
            if (abs(det) < 0.00001f) continue
            // Illuminate in camera space so translating or zooming never distorts the normal.
            val ax = view[b] - view[a]
            val ay = view[b+1] - view[a+1]
            val az = view[b+2] - view[a+2]
            val bx = view[d] - view[a]
            val by = view[d+1] - view[a+1]
            val bz = view[d+2] - view[a+2]
            val nx = ay*bz - az*by
            val ny = az*bx - ax*bz
            val nz = ax*by - ay*bx
            val light = ((-0.38f*nx - 0.65f*ny + 0.65f*nz) * sign(det) / sqrt(nx*nx+ny*ny+nz*nz)).coerceIn(-1f,1f)
            val value = (100 + 94*light).toInt()
            val color = (255 shl 24) or ((value+6) shl 16) or ((value+32) shl 8) or (value+60)
            val left = max(0, min(x, min(p[b],p[d])).toInt())
            val right = min(width-1, max(x, max(p[b],p[d])).toInt())
            val top = max(0, min(y, min(p[b+1],p[d+1])).toInt())
            val bottom = min(height-1, max(y, max(p[b+1],p[d+1])).toInt())
            if (left > right || top > bottom) continue
            budget -= (right - left + 1) * (bottom - top + 1)
            require(budget >= 0)
            for (j in top..bottom) for (i in left..right) {
                val u = ((i-x)*vy - (j-y)*vx)/det
                val v = ((j-y)*ux - (i-x)*uy)/det
                if (u < 0 || v < 0 || u+v > 1) continue
                val z = p[a+2] + u*uz + v*vz
                val index = j*width+i
                if (z > depth[index]) {
                    depth[index] = z
                    rgb[index] = color
                }
            }
        }
        return rgb
    }

    fun render(size: Int, yaw: Float, pitch: Float): Bitmap =
        render(size, size, MeshCamera(yaw, pitch))

    fun render(width: Int, height: Int, camera: MeshCamera): Bitmap =
        Bitmap.createBitmap(pixels(width, height, camera), width, height, Bitmap.Config.ARGB_8888)
}
