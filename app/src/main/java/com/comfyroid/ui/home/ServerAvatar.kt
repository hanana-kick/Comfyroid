package com.comfyroid.ui.home

import android.content.Context
import android.graphics.Bitmap
import android.media.ThumbnailUtils
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.imageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.size.Scale
import coil3.toBitmap
import com.comfyroid.R
import com.comfyroid.data.Server
import com.comfyroid.data.serverThumbnail
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

private enum class Preset(val key: String, val label: Int) {
    Home("home", R.string.avatar_home),
    Server("server", R.string.avatar_server),
    Cloud("cloud", R.string.avatar_cloud),
    Private("private", R.string.avatar_private),
    Star("star", R.string.avatar_star),
}

@Composable
private fun Preset.PresetIcon(modifier: Modifier, description: String? = null) {
    when (this) {
        Preset.Home -> Icon(Icons.Filled.Home, description, modifier)
        Preset.Server -> Icon(painterResource(R.drawable.ic_server), description, modifier)
        Preset.Cloud -> Icon(painterResource(R.drawable.ic_avatar_cloud), description, modifier)
        Preset.Private -> Icon(Icons.Filled.Lock, description, modifier)
        Preset.Star -> Icon(Icons.Filled.Star, description, modifier)
    }
}

@Composable
fun ServerAvatar(server: Server, modifier: Modifier = Modifier) {
    AvatarPreview(server.name, server.avatar, null, modifier)
}

@Composable
private fun AvatarPreview(name: String, avatar: String?, photo: Uri?, modifier: Modifier) {
    val context = LocalContext.current
    val image = photo ?: remember(avatar) { context.serverThumbnail(avatar) }
    val preset = Preset.entries.firstOrNull { it.key == avatar }
    var failed by remember(image) { mutableStateOf(false) }
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        modifier = modifier.size(52.dp),
    ) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            when {
                image != null && !failed -> AsyncImage(
                    model = image,
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop,
                    onError = { failed = true },
                )
                preset != null -> preset.PresetIcon(Modifier.fillMaxSize(0.54f))
                name.isBlank() -> Preset.Server.PresetIcon(Modifier.fillMaxSize(0.54f))
                else -> Text(
                    text = name.take(name.offsetByCodePoints(0, 1)).uppercase(),
                    style = MaterialTheme.typography.titleLarge,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
internal fun ServerAvatarChooser(
    name: String,
    avatar: String?,
    photo: Uri?,
    enabled: Boolean,
    onChoose: (String?) -> Unit,
    onPickPhoto: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AvatarPreview(name, avatar, photo, Modifier.size(56.dp))
            TextButton(enabled = enabled, onClick = onPickPhoto) {
                Text(stringResource(R.string.avatar_pick_photo))
            }
            if (avatar != null || photo != null) {
                TextButton(enabled = enabled, onClick = { onChoose(null) }) {
                    Text(stringResource(R.string.avatar_default))
                }
            }
        }
        FlowRow(
            modifier = Modifier.fillMaxWidth().selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            for (preset in Preset.entries) {
                val selected = photo == null && preset.key == avatar
                Surface(
                    selected = selected,
                    enabled = enabled,
                    onClick = { onChoose(preset.key) },
                    shape = CircleShape,
                    modifier = Modifier.size(48.dp),
                    color = if (selected) colors.primaryContainer else colors.surfaceContainerHighest,
                    contentColor = if (selected) colors.onPrimaryContainer else colors.onSurfaceVariant,
                    border = if (selected) BorderStroke(2.dp, colors.primary) else null,
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        preset.PresetIcon(Modifier.size(24.dp), stringResource(preset.label))
                    }
                }
            }
        }
    }
}

// Only a cropped copy is retained. The photo picker grant can expire after this edit.
internal suspend fun Context.importServerPhoto(uri: Uri): String {
    val size = 224
    val request = ImageRequest.Builder(this)
        .data(uri)
        .size(size)
        .scale(Scale.FILL)
        .allowHardware(false)
        .build()
    val result = imageLoader.execute(request) as? SuccessResult ?: throw IOException("Invalid image")
    val target = requireNotNull(serverThumbnail("server-${UUID.randomUUID()}.png"))
    try {
        withContext(Dispatchers.IO) {
            val thumbnail = ThumbnailUtils.extractThumbnail(result.image.toBitmap(), size, size)
            target.outputStream().use { stream ->
                if (!thumbnail.compress(Bitmap.CompressFormat.PNG, 100, stream)) {
                    throw IOException("Could not write thumbnail")
                }
            }
        }
        return target.name
    } catch (failure: Exception) {
        withContext(Dispatchers.IO + NonCancellable) { target.delete() }
        throw failure
    }
}
