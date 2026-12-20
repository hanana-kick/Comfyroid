package com.comfyroid.ui.server

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.compose.runtime.*
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.comfyroid.ComfyroidApplication
import com.comfyroid.R
import com.comfyroid.data.AppWorkflow
import com.comfyroid.data.AppWorkflowStore
import com.comfyroid.data.Server
import com.comfyroid.data.comfy.ComfyApi
import com.comfyroid.data.comfy.ComfyEvent
import com.comfyroid.data.comfy.ComfyImage
import com.comfyroid.data.comfy.HistoryEntry
import com.comfyroid.data.comfy.ImageEdits
import com.comfyroid.data.comfy.QueueSnapshot
import com.comfyroid.data.comfy.appFlowLayout
import com.comfyroid.data.comfy.downloadImage
import com.comfyroid.data.comfy.withAppFlow
import com.comfyroid.data.comfy.withImageEdit
import com.comfyroid.data.comfy.writeImage
import com.comfyroid.data.readWorkflowFile
import com.comfyroid.data.writeWorkflowFile
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

data class WorkflowsUiState(
    val isLoading: Boolean = false,
    val folders: List<String> = emptyList(),
    val error: String? = null,
    val items: List<String> = emptyList(),
    val copies: List<AppWorkflow> = emptyList(),
    val appTab: Boolean = true,
    val addedId: String? = null,
    val updatingCopies: Boolean = false,
    val libraryError: Boolean = false,
    val fileNotice: Int? = null,
    val selectedAppId: String? = null,
    val selectedPath: String? = null,
    val session: WorkflowRun? = null,
    val isLoadingDetail: Boolean = false,
    val detailError: String? = null,
)

data class GenerationProgress(
    val promptId: String,
    val value: Int,
    val max: Int,
    val node: String?,
)

data class ServerUiState(
    val isLoading: Boolean = true,
    val loadingResults: Boolean = false,
    val assetRevision: Long = 0,
    val error: String? = null,
    val queue: QueueSnapshot? = null,
    val history: List<HistoryEntry> = emptyList(),
    val progress: GenerationProgress? = null,
    val socketConnected: Boolean = false,
    val workflows: WorkflowsUiState = WorkflowsUiState(),
)

class ServerViewModel(
    private val api: ComfyApi,
    internal val server: Server,
    private val imageEdits: ImageEdits,
    private val library: AppWorkflowStore,
) : ViewModel() {

    private val _uiState = MutableStateFlow(ServerUiState())
    val uiState: StateFlow<ServerUiState> = _uiState.asStateFlow()

    private val loadMutex = Mutex()
    private var viewingResults = false
    private val clientId = UUID.randomUUID().toString()

    /** Both loops stop when the server screen leaves the foreground. */
    suspend fun observe() = coroutineScope {
        launch { observeSocket() }
        while (isActive) {
            load()
            if (_uiState.value.socketConnected) {
                // Refresh immediately on a disconnect, even during a long polling interval.
                withTimeoutOrNull(FALLBACK_POLL_MS) { uiState.first { !it.socketConnected } }
            } else {
                delay(POLL_INTERVAL_MS)
            }
        }
    }

    private suspend fun observeSocket() {
        var retryDelay = INITIAL_RETRY_MS
        while (currentCoroutineContext().isActive) {
            try {
                api.events(server, clientId).collect(::handleEvent)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                // A failed handshake and a normal server close both need a new socket.
            } finally {
                if (_uiState.value.socketConnected) {
                    retryDelay = INITIAL_RETRY_MS
                    _uiState.update { it.copy(socketConnected = false, progress = null) }
                }
            }
            delay(retryDelay)
            retryDelay = (retryDelay * 2).coerceAtMost(POLL_INTERVAL_MS)
        }
    }

    private suspend fun handleEvent(event: ComfyEvent) {
        when (event.type) {
            "socket_open" -> {
                _uiState.update { it.copy(socketConnected = true) }
            }

            "progress" -> {
                val promptId = event.promptId ?: return
                val value = event.value ?: return
                val max = event.max ?: return
                _uiState.update {
                    it.copy(progress = GenerationProgress(promptId, value, max, event.node))
                }
            }

            "execution_start" -> {
                val promptId = event.promptId
                _uiState.update {
                    it.copy(
                        progress = promptId?.let { id -> GenerationProgress(id, 0, 0, null) },
                    )
                }
                load()
            }

            "execution_success", "execution_error" -> {
                _uiState.update { it.copy(progress = null) }
                load()
            }

            "executing" -> {
                if (event.node == null) {
                    _uiState.update { it.copy(progress = null) }
                    load()
                }
            }
        }
    }

    fun refresh() {
        viewModelScope.launch { load() }
    }

    internal suspend fun assets(imported: Boolean) = api.assets.list(server, imported)

    fun showResults(visible: Boolean) {
        viewingResults = visible
        if (visible) {
            _uiState.update { it.copy(loadingResults = true) }
            viewModelScope.launch {
                try {
                    load()
                } finally {
                    _uiState.update { it.copy(loadingResults = false) }
                }
            }
        }
    }

    // Keep an in-progress download alive when the user closes the viewer.
    fun download(context: Context, image: ComfyImage, document: Uri?, onSaved: (String?) -> Unit) {
        val app = context.applicationContext
        viewModelScope.launch {
            val name = try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    downloadImage(app, server, image)
                } else {
                    writeImage(app, server, image, requireNotNull(document))
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                null
            }
            onSaved(name)
        }
    }

    fun imageNote(prompt: String, image: ComfyImage): String = imageEdits.note(prompt, image)

    // A refresh must not race an edit. Dismissing the viewer should not cancel a
    // file operation between the remote write and its history update.
    suspend fun editImage(entry: HistoryEntry, image: ComfyImage, newName: String?, note: String): Boolean =
        viewModelScope.async {
            loadMutex.withLock {
                if (entry.standalone) {
                    require(newName == null && image in entry.images)
                    imageEdits.removeStandalone(image)
                    _uiState.update { it.copy(assetRevision = it.assetRevision + 1) }
                    return@withLock true
                }
                val current = _uiState.value.history.firstOrNull { it.promptId == entry.promptId }
                if (current == null || image !in current.images) throw IOException("Image no longer in history")
                val synced = newName == image.filename || imageEdits.edit(current, image, newName)
                imageEdits.updateNote(entry.promptId, image, newName, note)
                _uiState.update { state ->
                    state.copy(assetRevision = state.assetRevision + 1, history = state.history.mapNotNull {
                        if (it.promptId == current.promptId) it.withImageEdit(image, newName) else it
                    })
                }
                synced
            }
        }.await()

    internal var draft by mutableStateOf<FlowDraft?>(null)
        private set
    internal var selection by mutableStateOf<Set<String>?>(null)
    internal var moveOrigin by mutableStateOf<String?>(null)
    private var localFolder by mutableStateOf("")
    private var remoteFolder by mutableStateOf("")
    internal fun folderFor(local: Boolean) = if (local) localFolder else remoteFolder
    internal val folder get() = folderFor(_uiState.value.workflows.appTab)

    fun showAppTab(enabled: Boolean) {
        if (_uiState.value.workflows.appTab == enabled && selection == null) return
        selection = null
        moveOrigin = null
        _uiState.update { it.copy(workflows = it.workflows.copy(appTab = enabled, addedId = null, libraryError = false)) }
        if (!enabled) fetchDirectory()
    }

    fun enterFolder(path: String) {
        if (moveOrigin == null) selection = null
        if (_uiState.value.workflows.appTab) localFolder = path else {
            remoteFolder = path
            fetchDirectory()
        }
    }

    fun cancelMove() {
        val origin = moveOrigin ?: return
        moveOrigin = null
        enterFolder(origin)
    }

    fun libraryBack(): Boolean {
        when {
            _uiState.value.workflows.updatingCopies -> return true
            draft != null -> draft = null
            selection != null && moveOrigin == null -> selection = null
            folder.isNotEmpty() -> enterFolder(folder.substringBeforeLast('/', ""))
            moveOrigin != null -> cancelMove()
            else -> return false
        }
        return true
    }

    internal fun importServerFlow(path: String) = updateCopies {
        val saved = library.save(server, path, api.workflowDocument(server, path), localFolder)
        val copies = library.list(server)
        _uiState.update { it.copy(workflows = it.workflows.copy(appTab = true, copies = copies, addedId = saved.id)) }
    }

    internal fun consumeAdded(id: String) {
        _uiState.update { if (it.workflows.addedId == id) it.copy(workflows = it.workflows.copy(addedId = null)) else it }
    }

    internal fun editLayout(copy: AppWorkflow, fromRun: Boolean = false) = updateCopies(failure = R.string.flow_failed) {
        val source = library.read(server, copy.id)
        val run = WorkflowRun(server, api, viewModelScope, source)
        run.prepareForm()
        if (fromRun && _uiState.value.workflows.selectedAppId != copy.id) return@updateCopies
        if (run.incompleteForm) {
            _uiState.update { it.copy(workflows = it.workflows.copy(fileNotice = R.string.form_unavailable)) }
        } else {
            draft = FlowDraft(run, copy.sourcePath, copy, copy.folder)
        }
    }

    internal fun saveDraft(editor: FlowDraft) = updateCopies(failure = R.string.flow_failed) {
        val source = editor.session.document
        val updated = source.copy(json = source.withAppFlow(editor.layout(), replace = true))
        val saved = library.save(server, editor.path, updated, editor.folder, editor.name,
            editor.copy?.fromFile ?: false, editor.copy?.id)
        if (_uiState.value.workflows.selectedAppId == saved.id) openWorkflow(saved.sourcePath, saved.id)
        draft = null
        localFolder = saved.folder
        showAppTab(true)
    }

    fun createFolder(name: String) = updateCopies {
        val path = folder.child(name)
        if (_uiState.value.workflows.appTab) library.createFolder(server, path)
        else {
            api.createWorkflowFolder(server, path)
            fetchDirectory()
        }
    }

    fun manageSelection(delete: Boolean = false, rename: String? = null) = updateCopies {
        val state = _uiState.value.workflows
        val ids = selection.orEmpty()
        try {
            for (id in ids) {
                if (state.appTab) {
                    if (delete) library.remove(server, id) else library.move(server, id, folder)
                    if (delete && id == state.selectedAppId) dismissWorkflow()
                } else {
                    require(id.substringBeforeLast('/', "") == (moveOrigin ?: remoteFolder))
                    if (delete) api.deleteWorkflow(server, id) else {
                        val file = rename?.let { it.removeSuffix(".json") + ".json" } ?: id.substringAfterLast('/')
                        api.moveWorkflow(server, id, remoteFolder.child(file))
                    }
                    if (state.selectedAppId == null && id == state.selectedPath) dismissWorkflow()
                }
            }
        } finally {
            moveOrigin = null
            selection = null
            if (!state.appTab) fetchDirectory()
        }
    }

    fun importFile(resolver: ContentResolver, uri: Uri) = updateCopies(
        success = R.string.flow_imported, failure = R.string.flow_import_failed,
    ) {
        val (name, document) = readWorkflowFile(resolver, uri)
        library.save(server, name, document, localFolder, fromFile = true)
    }

    fun exportFile(resolver: ContentResolver, id: String, uri: Uri) = updateCopies(
        success = R.string.flow_exported, failure = R.string.flow_export_failed,
    ) {
        // Start from the stored snapshot, never a prompt with unsaved values from a run.
        val source = library.read(server, id)
        val json = if (source.appFlowLayout() != null) source.json else {
            val form = WorkflowRun(server, api, viewModelScope, source)
            form.prepareForm()
            source.withAppFlow(form.currentLayout())
        }
        writeWorkflowFile(resolver, uri, json)
    }

    fun clearFileNotice() {
        _uiState.update { it.copy(workflows = it.workflows.copy(fileNotice = null)) }
    }

    private fun updateCopies(
        success: Int? = null,
        failure: Int? = null,
        action: suspend () -> Unit,
    ) {
        if (_uiState.value.workflows.updatingCopies) return
        _uiState.update {
            it.copy(workflows = it.workflows.copy(
                updatingCopies = true, libraryError = false,
            ))
        }
        viewModelScope.launch {
            try {
                action()
                val copies = library.list(server)
                val folders = library.folders(server)
                _uiState.update {
                    it.copy(workflows = it.workflows.copy(
                        copies = copies,
                        fileNotice = success ?: it.workflows.fileNotice,
                        folders = folders,
                        updatingCopies = false,
                    ))
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                val remaining = runCatching { library.list(server) }.getOrNull()
                _uiState.update {
                    it.copy(workflows = it.workflows.copy(
                        copies = remaining ?: it.workflows.copies,
                        updatingCopies = false, libraryError = failure == null, fileNotice = failure,
                    ))
                }
            }
        }
    }

    fun loadWorkflows() {
        updateCopies {}
        if (!_uiState.value.workflows.appTab) fetchDirectory()
    }

    private var directoryJob: Job? = null

    private fun fetchDirectory() {
        directoryJob?.cancel()
        directoryJob = viewModelScope.launch {
            _uiState.update { it.copy(workflows = it.workflows.copy(isLoading = true, items = emptyList(), error = null)) }
            try {
                val items = api.workflows(server, remoteFolder)
                ensureActive()
                _uiState.update { it.copy(workflows = it.workflows.copy(isLoading = false, items = items)) }
            } catch (error: Exception) {
                ensureActive()
                _uiState.update { it.copy(workflows = it.workflows.copy(isLoading = false, error = error.message)) }
            }
        }
    }

    private var openingWorkflow: Job? = null

    fun openWorkflow(path: String, appId: String? = null) {
        openingWorkflow?.cancel()
        _uiState.update {
            it.copy(
                workflows = it.workflows.copy(
                    selectedPath = path,
                    selectedAppId = appId,
                    session = null,
                    isLoadingDetail = true,
                    detailError = null,
                ),
            )
        }
        openingWorkflow = viewModelScope.launch {
            try {
                val document = if (appId == null) api.workflowDocument(server, path) else library.read(server, appId)
                ensureActive()
                val session = WorkflowRun(server, api, viewModelScope, document)
                if (appId != null) session.prepareForm()
                ensureActive()
                _uiState.update {
                    it.copy(
                        workflows = it.workflows.copy(
                            isLoadingDetail = false,
                            session = session,
                        ),
                    )
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                ensureActive()
                _uiState.update {
                    it.copy(
                        workflows = it.workflows.copy(
                            isLoadingDetail = false,
                            detailError = error.message ?: error::class.simpleName,
                        ),
                    )
                }
            }
        }
    }

    fun runWorkflow() {
        _uiState.value.workflows.session?.submit(clientId, ::refresh)
    }

    fun dismissWorkflow() {
        openingWorkflow?.cancel()
        _uiState.update {
            it.copy(
                workflows = it.workflows.copy(
                    selectedPath = null,
                    selectedAppId = null,
                    session = null,
                    isLoadingDetail = false,
                    detailError = null,
                ),
            )
        }
    }

    private suspend fun load() = loadMutex.withLock {
        try {
            val queue = api.queue(server)
            // Image results can be interspersed with many text-only jobs.
            val history = imageEdits.restore(api.history(server, maxItems = if (viewingResults) 120 else 30))
            _uiState.update {
                it.copy(
                    isLoading = false,
                    error = null,
                    queue = queue,
                    history = history,
                )
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            _uiState.update {
                it.copy(
                    isLoading = false,
                    error = error.message ?: error::class.simpleName,
                )
            }
        }
    }

    companion object {
        private const val INITIAL_RETRY_MS = 1_000L
        private const val POLL_INTERVAL_MS = 4_000L
        private const val FALLBACK_POLL_MS = 15_000L

        fun factory(server: Server): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val app = this[APPLICATION_KEY] as ComfyroidApplication
                ServerViewModel(app.container.comfyApi, server, ImageEdits(app, server), app.container.workflows)
            }
        }
    }
}
