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
import com.comfyroid.data.comfy.AssetListing
import com.comfyroid.data.comfy.AssetTab
import com.comfyroid.data.comfy.ComfyApi
import com.comfyroid.data.comfy.ComfyEvent
import com.comfyroid.data.comfy.ComfyImage
import com.comfyroid.data.comfy.HistoryEntry
import com.comfyroid.data.comfy.ImageEdits
import com.comfyroid.data.comfy.QueueSnapshot
import com.comfyroid.data.comfy.downloadImage
import com.comfyroid.data.WorkflowChanged
import com.comfyroid.data.comfy.writeImage
import com.comfyroid.data.readWorkflowFile
import com.comfyroid.data.writeWorkflowFile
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
    val error: String? = null,
    val items: List<String> = emptyList(),
    val appFlows: List<AppWorkflow> = emptyList(),
    val appTab: Boolean = true,
    val addedId: String? = null,
    val updatingFlows: Boolean = false,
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
    val assetRevision: Long = 0,
    val error: String? = null,
    val queue: QueueSnapshot? = null,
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
                _uiState.update { it.copy(progress = null, assetRevision = it.assetRevision + 1) }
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

    internal suspend fun assets(tab: AssetTab) = api.assets.list(server, tab)

    internal suspend fun transferAsset(image: ComfyImage) = mutateAssets { imageEdits.transfer(image) }

    internal suspend fun deleteAllAssets(listing: AssetListing) = mutateAssets { imageEdits.deleteAll(listing) }

    private suspend fun mutateAssets(action: suspend () -> Unit) = viewModelScope.async {
        loadMutex.withLock {
            try {
                action()
            } finally {
                // A failed batch may have removed some files, or the list may be stale.
                _uiState.update { it.copy(assetRevision = it.assetRevision + 1) }
            }
        }
    }.await()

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

    fun imageNote(image: ComfyImage): String = imageEdits.note(image)

    suspend fun editImage(entry: HistoryEntry, image: ComfyImage, newName: String?, note: String) =
        mutateAssets {
            require(image in entry.images)
            if (newName != image.filename) imageEdits.edit(image, newName)
            imageEdits.updateNote(image, newName, note)
        }

    internal var draft by mutableStateOf<FlowDraft?>(null)
        private set
    internal var selection by mutableStateOf<Set<String>?>(null)
    internal var moveOrigin by mutableStateOf<String?>(null)
    internal var folder by mutableStateOf("")
        private set

    fun showAppTab(enabled: Boolean) {
        if (_uiState.value.workflows.appTab == enabled && selection == null) return
        selection = null
        moveOrigin = null
        _uiState.update { it.copy(workflows = it.workflows.copy(appTab = enabled, addedId = null, libraryError = false)) }
    }

    fun enterFolder(path: String) {
        if (moveOrigin == null) selection = null
        folder = path
        fetchDirectory()
    }

    fun cancelMove() {
        val origin = moveOrigin ?: return
        moveOrigin = null
        enterFolder(origin)
    }

    fun libraryBack(): Boolean {
        when {
            _uiState.value.workflows.updatingFlows -> return true
            draft != null -> draft = null
            selection != null && moveOrigin == null -> selection = null
            folder.isNotEmpty() -> enterFolder(folder.substringBeforeLast('/', ""))
            moveOrigin != null -> cancelMove()
            else -> return false
        }
        return true
    }

    internal fun importServerFlow(path: String) = updateFlows {
        library.add(server, path)
        _uiState.update { it.copy(workflows = it.workflows.copy(appTab = true, addedId = path)) }
        fetchDirectory()
    }

    internal fun consumeAdded(id: String) {
        _uiState.update { if (it.workflows.addedId == id) it.copy(workflows = it.workflows.copy(addedId = null)) else it }
    }

    internal fun editLayout(path: String, fromRun: Boolean = false) = updateFlows(failure = R.string.flow_failed) {
        val source = library.read(server, path)
        val run = WorkflowRun(server, api, viewModelScope, source)
        run.prepareForm()
        if (fromRun && _uiState.value.workflows.selectedAppId != path) return@updateFlows
        if (run.incompleteForm) {
            _uiState.update { it.copy(workflows = it.workflows.copy(fileNotice = R.string.form_unavailable)) }
        } else {
            draft = FlowDraft(run, path)
        }
    }

    internal fun saveDraft(editor: FlowDraft) = updateFlows(failure = R.string.flow_failed) {
        val source = editor.session.document
        library.save(server, editor.path, source, editor.layout().copy(name = editor.name.trim()))
        if (_uiState.value.workflows.selectedAppId == editor.path) openWorkflow(editor.path, editor.path)
        draft = null
        showAppTab(true)
        fetchDirectory()
    }

    fun createFolder(name: String) = updateFlows {
        api.createWorkflowFolder(server, folder.child(name))
        fetchDirectory()
    }

    fun manageSelection(delete: Boolean = false, rename: String? = null) = updateFlows {
        val state = _uiState.value.workflows
        val ids = selection.orEmpty()
        try {
            for (id in ids) {
                require(id.substringBeforeLast('/', "") == (moveOrigin ?: folder))
                when {
                    delete && state.appTab -> library.remove(server, id)
                    delete -> api.deleteWorkflow(server, id)
                    else -> {
                        val file = rename?.let { it.removeSuffix(".json") + ".json" } ?: id.substringAfterLast('/')
                        api.moveWorkflow(server, id, folder.child(file))
                    }
                }
                if (id == state.selectedPath) dismissWorkflow()
            }
        } finally {
            moveOrigin = null
            selection = null
            fetchDirectory()
        }
    }

    fun importFile(resolver: ContentResolver, uri: Uri) = updateFlows(
        success = R.string.flow_imported, failure = R.string.flow_import_failed,
    ) {
        val (name, document) = readWorkflowFile(resolver, uri)
        val path = folder.child(name)
        library.importFile(server, path, document)
        _uiState.update { it.copy(workflows = it.workflows.copy(addedId = path)) }
        fetchDirectory()
    }

    fun exportFile(resolver: ContentResolver, id: String, uri: Uri) = updateFlows(
        success = R.string.flow_exported, failure = R.string.flow_export_failed,
    ) {
        writeWorkflowFile(resolver, uri, library.read(server, id).json)
    }

    fun clearFileNotice() {
        _uiState.update { it.copy(workflows = it.workflows.copy(fileNotice = null)) }
    }

    private fun updateFlows(
        success: Int? = null,
        failure: Int? = null,
        action: suspend () -> Unit,
    ) {
        if (_uiState.value.workflows.updatingFlows) return
        _uiState.update {
            it.copy(workflows = it.workflows.copy(
                updatingFlows = true, libraryError = false,
            ))
        }
        viewModelScope.launch {
            try {
                action()
                _uiState.update {
                    it.copy(workflows = it.workflows.copy(
                        fileNotice = success ?: it.workflows.fileNotice, updatingFlows = false,
                    ))
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                val notice = if (error is WorkflowChanged) R.string.flow_changed else failure
                _uiState.update {
                    it.copy(workflows = it.workflows.copy(
                        updatingFlows = false, libraryError = notice == null, fileNotice = notice,
                    ))
                }
            }
        }
    }

    fun loadWorkflows() = fetchDirectory()

    private var directoryJob: Job? = null

    private fun fetchDirectory() {
        directoryJob?.cancel()
        val path = folder
        directoryJob = viewModelScope.launch {
            _uiState.update { it.copy(workflows = it.workflows.copy(
                isLoading = true, items = emptyList(), appFlows = emptyList(), error = null, libraryError = false,
            )) }
            try {
                val items = api.workflows(server, path)
                ensureActive()
                _uiState.update { it.copy(workflows = it.workflows.copy(items = items)) }
                val flows = library.list(server, items)
                ensureActive()
                _uiState.update { it.copy(workflows = it.workflows.copy(isLoading = false, appFlows = flows)) }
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
            _uiState.update {
                it.copy(
                    isLoading = false,
                    error = null,
                    queue = queue,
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
