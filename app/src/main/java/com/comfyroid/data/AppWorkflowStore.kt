package com.comfyroid.data

import android.content.Context
import com.comfyroid.data.comfy.WorkflowDocument
import com.comfyroid.data.comfy.toWorkflowGraph
import java.io.BufferedReader
import java.io.File
import java.io.IOException
import java.io.Writer
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

@Serializable
data class AppWorkflow(
    val id: String,
    val name: String,
    val sourcePath: String,
    val fromFile: Boolean = false,
    val folder: String = "",
)

private val workflowLock = Mutex()
private val safeId = Regex("[a-zA-Z0-9_-]+")

class AppWorkflowStore(context: Context) {
    private val app = context.applicationContext

    suspend fun list(server: Server): List<AppWorkflow> = inDirectory(server.id) {
        entries().sortedWith(compareBy({ it.name.lowercase() }, { it.sourcePath }))
    }

    suspend fun folders(server: Server): List<String> = inDirectory(server.id) {
        listFiles().orEmpty().filter { it.extension == "folder" }.map { it.readText() }
    }

    suspend fun createFolder(server: Server, path: String) = inDirectory(server.id) {
        if (!isDirectory && !mkdirs()) throw IOException("Cannot create workflow directory")
        File(this, "${UUID.randomUUID()}.folder").writeText(path)
    }

    suspend fun save(
        server: Server,
        path: String,
        document: WorkflowDocument,
        folder: String,
        name: String = path.substringAfterLast('/').removeSuffix(".json"),
        fromFile: Boolean = false,
        id: String? = null,
    ): AppWorkflow = inDirectory(server.id) {
        require(document.graph.nodes.isNotEmpty()) { "Empty workflow" }
        val title = name.trim()
        require(title.isNotBlank() && title.none { it.isISOControl() })
        val taken = entries().filter { it.folder == folder && it.id != id }.map { it.name }.toSet()
        var displayName = title
        var number = 2
        while (displayName in taken) displayName = "$title (${number++})"
        val entry = AppWorkflow(id ?: UUID.randomUUID().toString(), displayName, path, fromFile, folder)
        if (!isDirectory && !mkdirs()) throw IOException("Cannot create workflow directory")
        fileFor(entry.id).writeEntry(entry) { it.write(document.json.toString()) }
        entry
    }

    suspend fun read(server: Server, id: String): WorkflowDocument = inDirectory(server.id) {
        fileFor(id).bufferedReader().use { reader ->
            reader.header(id)
            val root = Json.parseToJsonElement(reader.readText()).jsonObject
            WorkflowDocument(root.toWorkflowGraph(), root)
        }
    }

    suspend fun move(server: Server, id: String, folder: String) = inDirectory(server.id) {
        val file = fileFor(id)
        file.bufferedReader().use { reader ->
            val entry = reader.header(id)
            file.writeEntry(entry.copy(folder = folder)) { reader.copyTo(it) }
        }
    }

    suspend fun remove(server: Server, id: String) = inDirectory(server.id) {
        Files.delete(fileFor(id).toPath())
    }

    suspend fun removeAll(serverId: String) = inDirectory(serverId) {
        if (exists() && !deleteRecursively()) throw IOException("Cannot remove workflow directory")
    }

    private suspend fun <T> inDirectory(serverId: String, block: File.() -> T): T =
        withContext(Dispatchers.IO) {
            require(safeId.matches(serverId))
            workflowLock.withLock { File(app.filesDir, "app-workflows/$serverId").block() }
        }

    private fun File.fileFor(id: String): File {
        require(safeId.matches(id))
        return File(this, "$id.workflow")
    }

    // The first JSON line is the list item. Large graphs are read only when opened.
    private fun File.entries(): List<AppWorkflow> {
        if (!exists()) return emptyList()
        val files = listFiles() ?: throw IOException("Cannot list workflows")
        return files.filter { it.extension == "workflow" }.map { file ->
            file.bufferedReader().use { it.header(file.nameWithoutExtension) }
        }
    }

    private fun BufferedReader.header(id: String): AppWorkflow {
        val line = readLine() ?: throw IOException("Missing workflow header")
        val entry = Json.decodeFromString<AppWorkflow>(line)
        if (entry.id != id) throw IOException("Unexpected workflow ID")
        return entry
    }

    // Keep metadata and the complete server snapshot in one atomic replacement.
    private fun File.writeEntry(entry: AppWorkflow, writeDocument: (Writer) -> Unit) {
        val temp = File.createTempFile("import-", ".tmp", parentFile)
        try {
            temp.bufferedWriter().use { writer ->
                writer.write(Json.encodeToString(entry))
                writer.newLine()
                writeDocument(writer)
            }
            Files.move(temp.toPath(), toPath(), StandardCopyOption.ATOMIC_MOVE)
        } finally {
            temp.delete()
        }
    }
}
