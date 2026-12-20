package com.comfyroid.ui.server

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateDp
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.rememberTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import com.comfyroid.data.comfy.ComfyImage
import com.comfyroid.data.comfy.AssetListing
import com.comfyroid.data.comfy.AssetTab
import com.comfyroid.data.comfy.AssetKind
import com.comfyroid.data.comfy.extension
import com.comfyroid.data.comfy.kind
import androidx.compose.material3.FloatingToolbarDefaults
import androidx.compose.material3.HorizontalFloatingToolbar
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.geometry.toRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import coil3.compose.AsyncImage
import com.comfyroid.R
import com.comfyroid.data.Server
import com.comfyroid.data.comfy.HistoryEntry
import com.comfyroid.data.comfy.QueueEntry
import com.comfyroid.data.comfy.imageUrl
import com.comfyroid.data.comfy.isImageFile
import com.comfyroid.ui.home.ServerAvatar
import com.comfyroid.ui.navigationBarsContentPadding
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import kotlinx.coroutines.delay

private val RunButtonSize = 56.dp
private val ToolbarGap = 12.dp

private enum class ServerSection {
    Nodes,
    Workflows,
    Results,
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ServerScreen(
    server: Server,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val viewModel: ServerViewModel = viewModel(
        key = "server:${server.id}:${server.baseUrl}",
        factory = ServerViewModel.factory(server),
    )
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    var section by rememberSaveable { mutableStateOf(ServerSection.Nodes) }
    val nodeState = rememberSaveableStateHolder()
    var showQueueSheet by rememberSaveable { mutableStateOf(false) }
    var viewer by remember(server) { mutableStateOf<ViewerSelection?>(null) }

    val transition = updateTransition(section, label = "Server section")
    val expansion by transition.animateFloat(
        transitionSpec = {
            if (targetState == ServerSection.Nodes) {
                tween(240, delayMillis = 45, easing = FastOutSlowInEasing)
            } else {
                tween(260, easing = FastOutSlowInEasing)
            }
        },
        label = "Toolbar expansion",
    ) { if (it == ServerSection.Nodes) 0f else 1f }
    val appearance by transition.animateFloat(
        transitionSpec = {
            if (targetState == ServerSection.Nodes) {
                tween(130)
            } else {
                // Give the expanding edge time to reach the title before it becomes legible.
                tween(200, delayMillis = 135, easing = FastOutSlowInEasing)
            }
        },
        label = "Section content",
    ) { if (it == ServerSection.Nodes) 0f else 1f }

    // Keep the outgoing list (including its scroll position) until the toolbar has closed.
    val destination = if (section == ServerSection.Nodes) transition.currentState else section
    val showNodes = section == ServerSection.Nodes || transition.currentState == ServerSection.Nodes
    var screenCoordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var toolbarBounds by remember { mutableStateOf(Rect.Zero) }

    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(lifecycleOwner, viewModel) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            viewModel.observe()
        }
    }
    LaunchedEffect(section, viewModel) {
        if (section == ServerSection.Workflows) viewModel.loadWorkflows()
    }

    val openWorkflows = {
        viewModel.showAppTab(true)
        section = ServerSection.Workflows
    }
    val selectedWorkflowPath = state.workflows.selectedPath
    val selectedAppId = state.workflows.selectedAppId
    val session = state.workflows.session
    // Finish closing the list at its original toolbar position before making room for Play.
    val playable = session?.graph?.nodes?.isNotEmpty() == true
    val runVisible = remember { MutableTransitionState(playable) }
    if (transition.currentState == ServerSection.Nodes && !state.workflows.isLoadingDetail) {
        runVisible.targetState = playable
    }
    val controls = rememberTransition(runVisible, label = "Workflow controls")
    val toolbarOffset by controls.animateDp(
        transitionSpec = { if (targetState) tween(300) else tween(240, delayMillis = 40) },
        label = "Center toolbar",
    ) { visible -> if (visible) 0.dp else (RunButtonSize + ToolbarGap) / 2 }

    val appTitle = selectedAppId?.let { session?.embeddedLayout?.name?.takeIf(String::isNotBlank) }
    val editor = viewModel.draft?.takeIf { destination == ServerSection.Nodes }
    if (destination == ServerSection.Nodes) {
        val context = androidx.compose.ui.platform.LocalContext.current
        state.workflows.fileNotice?.let { message ->
            LaunchedEffect(message) {
                android.widget.Toast.makeText(context, message, android.widget.Toast.LENGTH_LONG).show()
                viewModel.clearFileNotice()
            }
        }
    }
    val focus = LocalFocusManager.current
    fun navigateBack() {
        when {
            editor != null -> viewModel.libraryBack()
            destination == ServerSection.Workflows && viewModel.libraryBack() -> Unit
            destination != ServerSection.Nodes -> section = ServerSection.Nodes
            selectedWorkflowPath != null -> viewModel.dismissWorkflow()
            else -> onBack()
        }
    }

    BackHandler(enabled = destination != ServerSection.Nodes || selectedWorkflowPath != null) {
        navigateBack()
    }

    val queueCount = state.queue?.let { it.running.size + it.pending.size } ?: 0
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface)
            .onPlaced { screenCoordinates = it },
    ) {
        if (showNodes) {
            ServerPage(
                connected = state.socketConnected,
                // Move the whole server page without shifting the toolbar's reveal origin.
                modifier = Modifier.graphicsLayer {
                    val scale = 1f - 0.035f * expansion
                    scaleX = scale
                    scaleY = scale
                    translationY = 16.dp.toPx() * expansion
                },
                onBack = ::navigateBack,
                title = {
                    if (editor != null) Text(stringResource(R.string.layout_editor))
                    else ServerTitle(server, appTitle ?: selectedWorkflowPath?.substringAfterLast('/')?.removeSuffix(".json"))
                },
                actions = {
                    if (selectedAppId != null && session != null && editor == null) {
                        IconButton(
                            enabled = !state.workflows.updatingFlows && !session.submitting && !session.uploading,
                            onClick = { viewModel.editLayout(selectedAppId, fromRun = true) },
                        ) {
                            if (state.workflows.updatingFlows) LoadingIndicator(Modifier.size(24.dp))
                            else Icon(Icons.Filled.Edit, stringResource(R.string.flow_edit))
                        }
                    }
                },
                error = state.error,
                onRetry = viewModel::refresh,
            ) {
                if (editor != null) {
                    FlowEditor(editor, state.workflows.updatingFlows) { viewModel.saveDraft(editor) }
                } else nodeState.SaveableStateProvider(ServerSection.Nodes) {
                    NodesContent(
                        workflows = state.workflows,
                        onSelectWorkflow = openWorkflows,
                        onRetryWorkflow = { selectedWorkflowPath?.let { viewModel.openWorkflow(it, selectedAppId) } },
                    )
                }
            }
        }

        if (destination != ServerSection.Nodes) {
            val workflows = destination == ServerSection.Workflows
            SectionReveal(
                toolbarBounds = { toolbarBounds },
                expansion = { expansion },
            ) {
                ServerPage(
                    connected = state.socketConnected,
                    onBack = ::navigateBack,
                    title = {
                        Text(
                            text = stringResource(if (!workflows) R.string.results else if (viewModel.draft != null) R.string.layout_editor else R.string.workflows),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    error = if (workflows) null else state.error,
                    onRetry = viewModel::refresh,
                    appearance = { appearance },
                    loading = !workflows && state.isLoading,
                ) {
                    if (workflows) {
                        WorkflowLibrary(
                            state = state.workflows,
                            vm = viewModel,
                            onOpen = { path, appId ->
                                if (path != selectedWorkflowPath || appId != null || selectedAppId != null || state.workflows.detailError != null) {
                                    nodeState.removeState(ServerSection.Nodes)
                                    viewModel.openWorkflow(path, appId)
                                }
                                section = ServerSection.Nodes
                            },
                        )
                    } else {
                        ResultsContent(state, server, viewModel) { viewer = it }
                    }
                }
            }
        }

        if (showNodes && editor == null) {
            Column(
                modifier = Modifier.align(Alignment.BottomCenter)
                    .windowInsetsPadding(WindowInsets.navigationBars)
                    .padding(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (session != null && section == ServerSection.Nodes) RunFeedback(session)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(ToolbarGap),
                ) {
                    HorizontalFloatingToolbar(
                        expanded = true,
                        modifier = Modifier
                            .offset { IntOffset(toolbarOffset.roundToPx(), 0) }
                            .onPlaced { toolbar ->
                                screenCoordinates?.let { screen ->
                                    toolbarBounds = screen.localBoundingBoxOf(toolbar, clipBounds = false)
                                }
                            }
                            .graphicsLayer { alpha = (1f - expansion * 6f).coerceAtLeast(0f) },
                        colors = FloatingToolbarDefaults.vibrantFloatingToolbarColors(),
                    ) {
                        IconButton(onClick = openWorkflows) {
                            Icon(
                                painter = painterResource(R.drawable.ic_workflow),
                                contentDescription = stringResource(R.string.workflows),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        IconButton(onClick = { section = ServerSection.Results }) {
                            Icon(
                                painter = painterResource(R.drawable.ic_gallery),
                                contentDescription = stringResource(R.string.results),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Box(
                            modifier = Modifier.graphicsLayer {
                                val scale = (1f - expansion * 6f).coerceAtLeast(0f)
                                scaleX = scale
                                scaleY = scale
                            },
                        ) {
                            IconButton(onClick = { showQueueSheet = true }) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_queue),
                                    contentDescription = stringResource(R.string.queue),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            // Let longer counts grow inward, outside the icon button's circular clip.
                            if (queueCount > 0) {
                                Badge(Modifier.align(Alignment.TopEnd).padding(top = 1.dp, end = 1.dp)) {
                                    Text(queueCount.toString())
                                }
                            }
                        }
                    }
                    // A fixed center lets Play grow in place while the toolbar slides away.
                    Box(Modifier.size(RunButtonSize), contentAlignment = Alignment.Center) {
                        controls.AnimatedVisibility(
                            visible = { it },
                            enter = scaleIn(
                                animationSpec = tween(240, delayMillis = 60),
                                transformOrigin = TransformOrigin.Center,
                            ) + fadeIn(tween(110, delayMillis = 60)),
                            exit = scaleOut(
                                animationSpec = tween(190),
                                transformOrigin = TransformOrigin.Center,
                            ) + fadeOut(tween(110, delayMillis = 70)),
                        ) {
                            RunButton(session, expansion = { expansion }) {
                                focus.clearFocus()
                                viewModel.runWorkflow()
                            }
                        }
                    }
                }
            }
        }

        if (transition.currentState != section) {
            // Neither the clipped page nor the controls behind it should accept a tap.
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .pointerInput(Unit) {
                        awaitPointerEventScope {
                            while (true) awaitPointerEvent().changes.forEach { it.consume() }
                        }
                    },
            )
        }

        viewer?.let { selection ->
            ResultViewer(selection, server, viewModel, onDismiss = { viewer = null })
        }
    }

    if (showQueueSheet) {
        QueueSheet(state = state, onDismiss = { showQueueSheet = false })
    }
}

@Composable
private fun ServerTitle(server: Server, subtitle: String?) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        ServerAvatar(server, Modifier.size(38.dp))
        Column {
            Text(
                text = server.name,
                style = MaterialTheme.typography.titleLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun RunButton(session: WorkflowRun?, expansion: () -> Float, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        enabled = session != null && !session.submitting && !session.uploading,
        shape = MaterialTheme.shapes.large,
        color = scheme.primary,
        contentColor = scheme.onPrimary,
        shadowElevation = 4.dp,
        modifier = Modifier.size(RunButtonSize).graphicsLayer {
            val scale = (1f - expansion() * 5f).coerceAtLeast(0f)
            scaleX = scale
            scaleY = scale
            alpha = scale
        },
    ) {
        Box(contentAlignment = Alignment.Center) {
            if (session?.submitting == true) {
                LoadingIndicator(modifier = Modifier.size(32.dp), color = scheme.onPrimary)
            } else {
                Icon(
                    imageVector = Icons.Filled.PlayArrow,
                    contentDescription = stringResource(R.string.workflow_run),
                    modifier = Modifier.size(32.dp),
                )
            }
        }
    }
}

@Composable
private fun RunFeedback(session: WorkflowRun) {
    val notice = session.notice ?: return
    if (notice.message == R.string.workflow_queued) {
        LaunchedEffect(notice) {
            delay(2000)
            session.clearNotice()
        }
        Surface(
            modifier = Modifier.padding(bottom = 12.dp).semantics { liveRegion = LiveRegionMode.Polite },
            color = MaterialTheme.colorScheme.inverseSurface,
            contentColor = MaterialTheme.colorScheme.inverseOnSurface,
            shape = CircleShape,
        ) {
            Text(
                text = stringResource(notice.message),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp),
            )
        }
    } else {
        AlertDialog(
            onDismissRequest = session::clearNotice,
            title = { Text(stringResource(notice.message)) },
            text = {
                val detail = listOfNotNull(notice.nodeId?.let { "#$it" }, notice.detail.takeIf { it.isNotBlank() })
                if (detail.isNotEmpty()) Text(detail.joinToString(" · "))
            },
            confirmButton = {
                TextButton(onClick = session::clearNotice) { Text(stringResource(R.string.close)) }
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ServerPage(
    connected: Boolean,
    onBack: () -> Unit,
    title: @Composable () -> Unit,
    error: String?,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
    appearance: () -> Float = { 1f },
    loading: Boolean = false,
    actions: @Composable () -> Unit = {},
    content: @Composable () -> Unit,
) {
    val motionScheme = MaterialTheme.motionScheme
    val effectsSpec = motionScheme.defaultEffectsSpec<Float>()
    // Late data can enter on its own without restarting the app bar.
    val dataAppearance by animateFloatAsState(
        targetValue = if (loading) 0f else 1f,
        animationSpec = tween(180),
        label = "Loaded section",
    )

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = Color.Transparent,
        contentWindowInsets = WindowInsets(0),
        topBar = {
            TopAppBar(
                modifier = Modifier.sectionEntrance(appearance),
                title = title,
                actions = { ConnectionStatus(connected); actions() },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.back),
                        )
                    }
                },
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .padding(innerPadding)
                .fillMaxSize()
                .sectionEntrance {
                    if (loading) appearance() else minOf(appearance(), dataAppearance)
                },
        ) {
            AnimatedContent(
                targetState = error,
                transitionSpec = {
                    (fadeIn(effectsSpec) + expandVertically(motionScheme.defaultSpatialSpec<IntSize>())) togetherWith
                        (fadeOut(effectsSpec) + shrinkVertically(motionScheme.defaultSpatialSpec<IntSize>()))
                },
                label = "error",
            ) { message ->
                if (message != null) ErrorCard(message = message, onRetry = onRetry)
            }

            if (loading) LoadingState() else content()
        }
    }
}

private fun Modifier.sectionEntrance(progress: () -> Float) = graphicsLayer {
    alpha = progress()
    translationY = 24.dp.toPx() * (1f - alpha)
}

@Composable
private fun SectionReveal(
    toolbarBounds: () -> Rect,
    expansion: () -> Float,
    content: @Composable () -> Unit,
) {
    val toolbarColor = MaterialTheme.colorScheme.primaryContainer
    val surfaceColor = MaterialTheme.colorScheme.surface

    // The app bar and body share a single clip in full-screen coordinates.
    Box(
        modifier = Modifier
            .fillMaxSize()
            .drawWithCache {
                val path = Path()
                onDrawWithContent {
                    val fraction = expansion()
                    if (fraction == 1f) {
                        drawRect(surfaceColor)
                        drawContent()
                    } else {
                        // Fade the nodes before the moving edge crosses the section heading.
                        drawRect(surfaceColor, alpha = (fraction * fraction / 0.8f).coerceAtMost(1f))
                        val start = toolbarBounds()
                        val bounds = lerp(start, size.toRect(), fraction)
                        val radius = CornerRadius(start.height / 2f * (1f - fraction))
                        path.reset()
                        path.addRoundRect(RoundRect(bounds, radius))
                        clipPath(path) {
                            drawRect(lerp(toolbarColor, surfaceColor, fraction * fraction))
                            this@onDrawWithContent.drawContent()
                        }
                    }
                }
            },
    ) {
        content()
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun QueueSheet(state: ServerUiState, onDismiss: () -> Unit) {
    val sheetState = rememberBottomSheetState(initialValue = SheetValue.Hidden)
    val queue = state.queue
    val hasItems = queue != null && (queue.running.isNotEmpty() || queue.pending.isNotEmpty())

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .then(if (hasItems) Modifier.heightIn(max = 560.dp) else Modifier)
                .padding(bottom = 24.dp),
        ) {
            Text(
                text = stringResource(R.string.queue),
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.padding(horizontal = 24.dp),
            )
            Spacer(Modifier.height(8.dp))
            when {
                hasItems -> QueueContent(
                    state = state,
                    contentPadding = PaddingValues(horizontal = 24.dp, vertical = 8.dp),
                )

                queue != null -> Column(
                    modifier = Modifier.padding(horizontal = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = stringResource(R.string.queue_empty_title),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        text = stringResource(R.string.queue_empty_body),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                state.error != null -> Text(
                    text = state.error,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(horizontal = 24.dp),
                )

                else -> Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(24.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    LoadingIndicator()
                }
            }
        }
    }
}

@Composable
private fun NodesContent(
    workflows: WorkflowsUiState,
    onSelectWorkflow: () -> Unit,
    onRetryWorkflow: () -> Unit,
) {
    val workflowPath = workflows.selectedPath
    val session = workflows.session
    when {
        workflowPath == null -> WorkflowPrompt(onSelectWorkflow)
        workflows.isLoadingDetail -> LoadingState()
        workflows.detailError != null -> ErrorCard(
            message = workflows.detailError,
            onRetry = onRetryWorkflow,
        )
        session == null || session.graph.nodes.isEmpty() -> EmptyMessage(
            title = stringResource(R.string.nodes_empty_title),
            body = stringResource(R.string.nodes_empty_body),
        )
        else -> key(workflowPath, workflows.selectedAppId) {
            if (workflows.selectedAppId == null) {
                NodeFlow(session = session, modifier = Modifier.fillMaxSize())
            } else {
                WorkflowForm(session)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun WorkflowPrompt(onSelectWorkflow: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(navigationBarsContentPadding(bottom = 96.dp))
            .verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            painter = painterResource(R.drawable.ic_workflow),
            contentDescription = null,
            tint = colors.onPrimaryContainer,
            modifier = Modifier
                .size(104.dp)
                .background(colors.primaryContainer, MaterialShapes.Cookie9Sided.toShape())
                .padding(28.dp),
        )
        Spacer(Modifier.height(20.dp))
        Text(
            text = stringResource(R.string.select_workflow_title),
            style = MaterialTheme.typography.headlineSmall,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = stringResource(R.string.select_workflow_body),
            style = MaterialTheme.typography.bodyMedium,
            color = colors.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(20.dp))
        Button(onClick = onSelectWorkflow) {
            Text(stringResource(R.string.open_workflow_list))
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun QueueContent(
    state: ServerUiState,
    contentPadding: PaddingValues = navigationBarsContentPadding(bottom = 96.dp),
) {
    val queue = state.queue
    if (queue == null) {
        if (state.error == null && !state.isLoading) {
            EmptyMessage(
                title = stringResource(R.string.queue_empty_title),
                body = stringResource(R.string.queue_empty_body),
            )
        }
        return
    }
    if (queue.running.isEmpty() && queue.pending.isEmpty()) {
        EmptyMessage(
            title = stringResource(R.string.queue_empty_title),
            body = stringResource(R.string.queue_empty_body),
        )
        return
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = contentPadding,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (queue.running.isNotEmpty()) {
            item { SectionHeader(stringResource(R.string.running_count, queue.running.size)) }
            items(queue.running, key = { "running-${it.promptId}" }) { entry ->
                RunningCard(
                    entry = entry,
                    progress = state.progress?.takeIf { it.promptId == entry.promptId },
                    modifier = Modifier.animateItem(),
                )
            }
        }
        if (queue.pending.isNotEmpty()) {
            item { SectionHeader(stringResource(R.string.pending_count, queue.pending.size)) }
            itemsIndexed(queue.pending, key = { _, entry -> "pending-${entry.promptId}" }) { index, entry ->
                PendingCard(position = index + 1, entry = entry, modifier = Modifier.animateItem())
            }
        }
    }
}

@Composable
private fun SectionHeader(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleMedium,
        modifier = Modifier.padding(top = 4.dp),
    )
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun RunningCard(
    entry: QueueEntry,
    progress: GenerationProgress?,
    modifier: Modifier = Modifier,
) {
    ElevatedCard(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            QueueEntryHeader(entry)
            if (progress != null && progress.max > 0) {
                val fraction = (progress.value.toFloat() / progress.max).coerceIn(0f, 1f)
                LinearWavyProgressIndicator(
                    progress = { fraction },
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = progress.node?.let { stringResource(R.string.node_id_short, it) }.orEmpty(),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = "${progress.value} / ${progress.max}  ${(fraction * 100).toInt()}%",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                LinearWavyProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun PendingCard(position: Int, entry: QueueEntry, modifier: Modifier = Modifier) {
    OutlinedCard(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = position.toString(),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.width(32.dp),
            )
            QueueEntryHeader(entry, modifier = Modifier.weight(1f))
        }
    }
}

@Composable
private fun QueueEntryHeader(entry: QueueEntry, modifier: Modifier = Modifier) {
    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(
                text = entry.number?.let { stringResource(R.string.prompt_number, it) }
                    ?: stringResource(R.string.queue),
                style = MaterialTheme.typography.titleSmall,
            )
            Text(
                text = stringResource(R.string.prompt_id, entry.promptId.take(8)),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text(
            text = pluralStringResource(R.plurals.nodes_count, entry.nodeCount, entry.nodeCount),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ResultsContent(
    state: ServerUiState,
    server: Server,
    viewModel: ServerViewModel,
    onOpen: (ViewerSelection) -> Unit,
) {
    var tab by rememberSaveable { mutableStateOf(AssetTab.Generated) }
    var retry by remember { mutableStateOf(0) }
    var listing by remember(tab) { mutableStateOf<AssetListing?>(null) }
    var failure by remember(tab) { mutableStateOf<Int?>(null) }
    var pending by remember { mutableStateOf<AssetListing?>(null) }
    LaunchedEffect(tab, retry, state.assetRevision) {
        failure = null
        try {
            listing = viewModel.assets(tab)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: UnsupportedOperationException) {
            failure = R.string.image_edit_unsupported
        } catch (_: Exception) {
            failure = R.string.assets_failed
        }
    }
    PrimaryTabRow(selectedTabIndex = tab.ordinal) {
        AssetTab.entries.forEach { option ->
            Tab(tab == option, { tab = option }, text = { Text(stringResource(option.title())) })
        }
    }
    pending?.let { target ->
        ClearAssetsDialog(target, server.name, { pending = null }) { viewModel.deleteAllAssets(target) }
    }
    val current = listing
    val clear: (() -> Unit)? = if (current != null && current.files.isNotEmpty() &&
        tab != AssetTab.Archive && failure == null) ({ pending = current }) else null
    AssetBrowser(server, current?.files, tab, failure, { retry++ }, clear = clear) { file, source, pages ->
        onOpen(ViewerSelection(pages, file, source))
    }
}

@Composable
internal fun AssetBrowser(
    server: Server,
    files: List<HistoryEntry>?,
    tab: AssetTab,
    failure: Int?,
    retry: () -> Unit,
    selectedPath: String? = null,
    clear: (() -> Unit)? = null,
    onOpen: (ComfyImage, ResultThumbnail, List<HistoryEntry>) -> Unit,
) {
    var grouping by rememberSaveable(tab) { mutableStateOf(ResultGrouping.Date) }
    val unknown = stringResource(R.string.unknown)
    val types = AssetKind.entries.associateWith { stringResource(it.title()) }
    var query by rememberSaveable(tab) { mutableStateOf("") }
    var kind by rememberSaveable(tab) { mutableStateOf<AssetKind?>(null) }
    val results = remember(files, grouping, query, kind, types) {
        assetEntries(files.orEmpty(), grouping, query, kind, types)
    }
    val groups = remember(results, grouping, unknown, types) {
        buildResultGroups(results, grouping, unknown, types)
    }
    val pages = remember(groups, selectedPath) {
        if (selectedPath == null) previewPages(groups.flatMap { it.entries }) else emptyList()
    }
    Column(Modifier.fillMaxSize()) {
        AssetFilters(query, { query = it }, kind, { kind = it }, grouping, { grouping = it }, clear)
        failure?.let { ErrorCard(stringResource(it), retry, stringResource(R.string.results)) }
        if (results.isEmpty()) {
            if (failure == null) {
                if (files == null) LoadingState()
                else if (kind != null || query.isNotBlank()) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(stringResource(R.string.asset_no_match))
                    }
                } else EmptyMessage(
                    stringResource(when (tab) {
                        AssetTab.Generated -> R.string.results_empty_title
                        AssetTab.Imported -> R.string.imports_empty
                        AssetTab.Archive -> R.string.archive_empty
                    }),
                    stringResource(when (tab) {
                        AssetTab.Generated -> R.string.results_empty_body
                        AssetTab.Imported -> R.string.imports_help
                        AssetTab.Archive -> R.string.archive_help
                    }),
                )
            }
            return@Column
        }

        key(tab, grouping, query, kind) {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 140.dp),
                modifier = Modifier.fillMaxSize(),
                contentPadding = navigationBarsContentPadding(bottom = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                groups.forEach { group ->
                    item(span = { GridItemSpan(maxLineSpan) }, key = "header-${group.key}") {
                        Text(
                            text = group.title,
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 8.dp),
                        )
                    }
                    items(group.entries, key = { it.promptId + ":" + group.key + ":" + it.images.first().toString() }) { entry ->
                        val file = entry.images.first()
                        val tile: @Composable (Modifier) -> Unit = { modifier ->
                            ResultTile(
                                entry = entry,
                                server = server,
                                onOpen = { source -> onOpen(file, source, pages) },
                                modifier = modifier,
                            )
                        }
                        if (selectedPath == null) tile(Modifier.animateItem())
                        else SelectableAssetTile(file, selectedPath, Modifier.animateItem(), tile)
                    }
                }
            }
        }
    }
}

@Composable
private fun ResultTile(
    entry: HistoryEntry,
    server: Server,
    onOpen: (ResultThumbnail) -> Unit,
    modifier: Modifier = Modifier,
) {
    val image = entry.images.first()
    val thumbnail = remember(entry.promptId) { ResultThumbnail() }
    if (!image.isImageFile()) {
        AssetTile(image, imageUrl(server, image), entry.createdAt, modifier) { onOpen(thumbnail) }
        return
    }
    Card(
        onClick = { onOpen(thumbnail) },
        modifier = modifier.graphicsLayer { alpha = if (thumbnail.hidden) 0f else 1f },
        shape = MaterialTheme.shapes.medium,
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f),
        ) {
            AsyncImage(
                model = imageUrl(server, image),
                contentDescription = image.filename,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize().onPlaced { thumbnail.coordinates = it },
                onSuccess = { thumbnail.painter = it.painter },
            )
            if (entry.images.size > 1) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.inverseSurface,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(8.dp),
                ) {
                    Text(
                        text = "+${entry.images.size - 1}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.inverseOnSurface,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
            }
        }
    }
}

internal enum class ResultGrouping(val label: Int) {
    Date(R.string.group_by_date), Extension(R.string.group_extension), Type(R.string.group_type)
}

internal fun AssetKind.title() = when (this) {
    AssetKind.Image -> R.string.asset_image
    AssetKind.Audio -> R.string.asset_audio
    AssetKind.Video -> R.string.asset_video
    AssetKind.Mesh -> R.string.asset_mesh
    AssetKind.Text -> R.string.asset_text
    AssetKind.Other -> R.string.asset_other
}

// Retain the image pager for each job, but never put files with different group keys in one tile.
internal fun assetEntries(
    indexed: List<HistoryEntry>, grouping: ResultGrouping,
    query: String = "", kind: AssetKind? = null, types: Map<AssetKind, String> = emptyMap(),
): List<HistoryEntry> {
    val terms = query.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
    val seen = mutableSetOf<Triple<String, String, String>>()
    fun matches(file: ComfyImage): Boolean {
        if (terms.isEmpty()) return true
        val value = "${file.subfolder}/${file.filename} ${file.kind} ${types[file.kind].orEmpty()}".lowercase()
        return terms.all { it in value }
    }
    return indexed.flatMap { job ->
        job.images.filter { file ->
            (kind == null || kind == file.kind) &&
                matches(file) &&
                seen.add(Triple(file.type, file.subfolder, file.filename))
        }
            .groupBy { file ->
                when {
                    !file.isImageFile() -> file
                    grouping == ResultGrouping.Extension -> file.extension
                    else -> AssetKind.Image
                }
            }.values.map { job.copy(images = it) }
    }.sortedByDescending { it.createdAt }
}

private data class ResultGroup(
    val key: String,
    val title: String,
    val entries: List<HistoryEntry>,
)

private fun buildResultGroups(
    assets: List<HistoryEntry>,
    grouping: ResultGrouping,
    unknown: String,
    types: Map<AssetKind, String>,
): List<ResultGroup> = when (grouping) {
    ResultGrouping.Date -> assets
        .groupBy { entry ->
            entry.createdAt?.let {
                Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()).toLocalDate()
            }
        }
        .entries
        .sortedByDescending { it.key ?: LocalDate.MIN }
        .map { (date, entries) ->
            ResultGroup(
                key = date?.toString() ?: "unknown",
                title = date?.format(
                    DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
                        .withLocale(Locale.getDefault()),
                ) ?: unknown,
                entries = entries,
            )
        }

    else -> assets
        .groupBy {
            val file = it.images.first()
            when (grouping) {
                ResultGrouping.Type -> types.getValue(file.kind)
                else -> file.extension.uppercase().ifEmpty { unknown }
            }
        }
        .entries
        .sortedBy { it.key.lowercase() }
        .map { (model, entries) -> ResultGroup(key = model, title = model, entries = entries) }
}

@Composable
internal fun ErrorCard(
    message: String,
    onRetry: () -> Unit,
    title: String = stringResource(R.string.connection_error),
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.errorContainer,
        ),
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Filled.Warning,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onErrorContainer,
            )
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                )
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            TextButton(onClick = onRetry) {
                Text(stringResource(R.string.retry))
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun LoadingState() {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        LoadingIndicator()
    }
}

@Composable
internal fun EmptyMessage(title: String, body: String) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.headlineSmall,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = body,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}
