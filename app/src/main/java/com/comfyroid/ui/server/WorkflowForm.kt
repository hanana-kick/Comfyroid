package com.comfyroid.ui.server

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.comfyroid.R
import com.comfyroid.ui.navigationBarsContentPadding

@Composable
internal fun WorkflowForm(session: WorkflowRun) {
    val groups = session.formNodes.mapNotNull { node ->
        val indices = node.inputs.indices.filter { session.canEdit(node, node.inputs[it]) }
        if (indices.isEmpty()) null else node to indices
    }.sortedByDescending { (node, indices) ->
        indices.any { session.spec(node, node.inputs[it])?.upload != null }
    }
    if (session.incompleteForm) {
        ErrorCard(stringResource(R.string.form_unavailable), session::retryForm)
    }
    if (groups.isEmpty()) {
        EmptyMessage(stringResource(R.string.inputs_empty), stringResource(R.string.form_defaults))
        return
    }

    // Keep the file pickers mounted even when their controls are scrolled out of view.
    val surface = MaterialTheme.colorScheme.surface
    Column(
        modifier = Modifier.fillMaxSize().imePadding().drawWithContent {
            drawContent()
            val fadeStart = (size.height - 122.dp.toPx()).coerceAtLeast(0f)
            drawRect(
                brush = Brush.verticalGradient(listOf(surface.copy(alpha = 0f), surface), startY = fadeStart, endY = size.height),
                topLeft = Offset(0f, fadeStart),
            )
        }.verticalScroll(rememberScrollState())
            .padding(navigationBarsContentPadding(top = 8.dp, bottom = 112.dp)),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        for ((node, indices) in groups) key(node.id) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                shape = MaterialTheme.shapes.extraLarge,
            ) {
                Column(
                    Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        text = session.groupName(node),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    for (index in indices) key(index) {
                        val input = node.inputs[index]
                        WorkflowInput(node, index, session, fieldLabel(input.name), form = true)
                    }
                }
            }
        }
    }
}

@Composable
private fun fieldLabel(name: String): String = when (name) {
    "audio" -> stringResource(R.string.form_audio)
    "image" -> stringResource(R.string.form_image)
    "video" -> stringResource(R.string.form_video)
    "language_override" -> stringResource(R.string.form_language)
    "module_workflow" -> stringResource(R.string.form_module)
    "output_root" -> stringResource(R.string.form_output)
    "comment" -> stringResource(R.string.form_comment)
    "save_stems" -> stringResource(R.string.form_stems)
    "save_raw" -> stringResource(R.string.form_save_raw)
    else -> name.replace('_', ' ')
}
