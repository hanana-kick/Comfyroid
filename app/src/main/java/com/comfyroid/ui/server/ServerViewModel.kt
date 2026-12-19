package com.comfyroid.ui.server

import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.comfyroid.ComfyroidApplication
import com.comfyroid.data.Server
import com.comfyroid.data.comfy.ComfyApi
import com.comfyroid.data.comfy.ComfyEvent
import com.comfyroid.data.comfy.ComfyImage
import com.comfyroid.data.comfy.HistoryEntry
import com.comfyroid.data.comfy.ImageEdits
import com.comfyroid.data.comfy.QueueSnapshot
import com.comfyroid.data.comfy.downloadImage
import com.comfyroid.data.comfy.withImageEdit
import com.comfyroid.data.comfy.writeImage
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class WorkflowsUiState(
    val isLoading: Boolean = false,
    val loaded: Boolean = false,
    val error: String? = null,
    val items: List<String> = emptyList(),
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
    val isRefreshing: Boolean = false,
    val loadingResults: Boolean = false,
    val error: String? = null,
    val queue: QueueSnapshot? = null,
    val history: List<HistoryEntry> = emptyList(),
    val lastUpdated: Long? = null,
    val progress: GenerationProgress? = null,
    val socketConnected: Boolean = false,
    val workflows: WorkflowsUiState = WorkflowsUiState(),
    val queuedWorkflows: Map<String, String> = emptyMap(),
)

class ServerViewModel(
    private val api: ComfyApi,
    private val server: Server,
    private val imageEdits: ImageEdits,
) : ViewModel() {

    private val _uiState = MutableStateFlow(ServerUiState())
    val uiState: StateFlow<ServerUiState> = _uiState.asStateFlow()

    private val loadMutex = Mutex()
    private var viewingResults = false
    private val clientId = UUID.randomUUID().toString()

    /**
     * Observes the server until the calling coroutine is cancelled, so callers can
     * tie it to the lifecycle (e.g. repeatOnLifecycle(RESUMED)). Prefers the
     * ComfyUI websocket for live progress and falls back to polling if the
     * socket is unavailable.
     */
    suspend fun observe() {
        load()
        try {
            coroutineScope {
                launch {
                    try {
                        api.events(server, clientId).collect(::handleEvent)
                    } finally {
                        _uiState.update { it.copy(socketConnected = false) }
                    }
                }
                // The socket only reports progress and remaining count, so keep
                // refreshing the queue and history at a slower cadence.
                while (currentCoroutineContext().isActive) {
                    delay(FALLBACK_POLL_MS)
                    load()
                }
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            _uiState.update { it.copy(socketConnected = false) }
            while (currentCoroutineContext().isActive) {
                load()
                delay(POLL_INTERVAL_MS)
            }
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
                val current = _uiState.value.history.firstOrNull { it.promptId == entry.promptId }
                if (current == null || image !in current.images) throw IOException("Image no longer in history")
                val synced = newName == image.filename || imageEdits.edit(current, image, newName)
                imageEdits.updateNote(entry.promptId, image, newName, note)
                _uiState.update { state ->
                    state.copy(history = state.history.mapNotNull {
                        if (it.promptId == current.promptId) it.withImageEdit(image, newName) else it
                    })
                }
                synced
            }
        }.await()

    fun loadWorkflows(force: Boolean = false) {
        val current = _uiState.value.workflows
        if (current.isLoading || (current.loaded && !force)) return
        viewModelScope.launch {
            _uiState.update {
                it.copy(workflows = it.workflows.copy(isLoading = true, error = null))
            }
            try {
                val items = api.workflows(server)
                _uiState.update {
                    it.copy(
                        workflows = it.workflows.copy(
                            isLoading = false,
                            loaded = true,
                            items = items,
                        ),
                    )
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                _uiState.update {
                    it.copy(
                        workflows = it.workflows.copy(
                            isLoading = false,
                            loaded = true,
                            error = error.message ?: error::class.simpleName,
                        ),
                    )
                }
            }
        }
    }

    private var openingWorkflow: Job? = null

    fun openWorkflow(path: String) {
        openingWorkflow?.cancel()
        _uiState.update {
            it.copy(
                workflows = it.workflows.copy(
                    selectedPath = path,
                    session = null,
                    isLoadingDetail = true,
                    detailError = null,
                ),
            )
        }
        openingWorkflow = viewModelScope.launch {
            try {
                val document = api.workflowDocument(server, path)
                val session = WorkflowRun(server, api, viewModelScope, document)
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
        val workflows = _uiState.value.workflows
        val path = workflows.selectedPath ?: return
        workflows.session?.submit(clientId) { promptId ->
            // The queue API returns prompt IDs without the saved workflow path.
            _uiState.update { state ->
                val names = state.queuedWorkflows + (promptId to path)
                state.copy(queuedWorkflows = if (names.size > 120) names - names.keys.first() else names)
            }
            refresh()
        }
    }

    fun dismissWorkflow() {
        openingWorkflow?.cancel()
        _uiState.update {
            it.copy(
                workflows = it.workflows.copy(
                    selectedPath = null,
                    session = null,
                    isLoadingDetail = false,
                    detailError = null,
                ),
            )
        }
    }

    private suspend fun load() = loadMutex.withLock {
        _uiState.update { it.copy(isRefreshing = true) }
        try {
            val queue = api.queue(server)
            // Image results can be interspersed with many text-only jobs.
            val history = imageEdits.restore(api.history(server, maxItems = if (viewingResults) 120 else 30))
            _uiState.update {
                it.copy(
                    isLoading = false,
                    isRefreshing = false,
                    error = null,
                    queue = queue,
                    history = history,
                    lastUpdated = System.currentTimeMillis(),
                )
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            _uiState.update {
                it.copy(
                    isLoading = false,
                    isRefreshing = false,
                    error = error.message ?: error::class.simpleName,
                )
            }
        }
    }

    companion object {
        private const val POLL_INTERVAL_MS = 4_000L
        private const val FALLBACK_POLL_MS = 15_000L

        fun factory(server: Server): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val app = this[APPLICATION_KEY] as ComfyroidApplication
                ServerViewModel(app.container.comfyApi, server, ImageEdits(app, server))
            }
        }
    }
}
