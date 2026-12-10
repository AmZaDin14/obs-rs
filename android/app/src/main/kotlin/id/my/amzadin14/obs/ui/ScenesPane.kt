package id.my.amzadin14.obs.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import id.my.amzadin14.obs.data.PreviewFrames
import id.my.amzadin14.obs.ui.theme.LocalBroadcastColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import uniffi.obs_core.ConnectionStatus
import uniffi.obs_core.ObsScene
import uniffi.obs_core.ObsStateSnapshot

@Composable
internal fun ScenesPane(
    state: ObsStateSnapshot,
    previewFrames: PreviewFrames = PreviewFrames(),
    sceneThumbnails: Map<String, ByteArray> = emptyMap(),
    livePreviewActive: Boolean = false,
    hasSavedHosts: Boolean,
    onOpenHosts: () -> Unit,
    onScanQr: () -> Unit,
    onAddHost: () -> Unit,
    onUpdateActiveHost: () -> Unit,
    onDisconnect: () -> Unit,
    onSelectScene: (String) -> Unit,
) {
    if (state.status != ConnectionStatus.CONNECTED) {
        ConnectionEmptyState(
            state = state,
            hasSavedHosts = hasSavedHosts,
            onOpenHosts = onOpenHosts,
            onScanQr = onScanQr,
            onAddHost = onAddHost,
            onUpdateActiveHost = onUpdateActiveHost,
            onDisconnect = onDisconnect,
        )
        return
    }

    if (state.scenes.isEmpty()) {
        PlaceholderPane(
            title = "No Scenes Found",
            subtitle = "Add scenes in OBS Studio to switch them from here.",
        )
        return
    }

    LazyVerticalGrid(
        columns = GridCells.Fixed(2),
        contentPadding = PaddingValues(16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        items(state.scenes, key = { it.name }) { scene ->
            val isProgram = scene.name == state.programScene
            val isPreview = state.studioModeEnabled && scene.name == state.previewScene
            val thumbnailBytes = resolveSceneTileThumbnailBytes(
                sceneName = scene.name,
                state = state,
                previewFrames = previewFrames,
                sceneThumbnails = sceneThumbnails,
                livePreviewActive = livePreviewActive,
            )
            SceneTile(
                scene = scene,
                thumbnailBytes = thumbnailBytes,
                isProgram = isProgram,
                isPreview = isPreview,
                onClick = { onSelectScene(scene.name) },
            )
        }
    }
}

@Composable
private fun SceneTile(
    scene: ObsScene,
    thumbnailBytes: ByteArray?,
    isProgram: Boolean,
    isPreview: Boolean,
    onClick: () -> Unit,
) {
    val broadcast = LocalBroadcastColors.current
    val containerColor: Color
    val contentColor: Color
    val border: BorderStroke

    when {
        isProgram && isPreview -> {
            containerColor = broadcast.programRed
            contentColor = broadcast.onProgramRed
            border = BorderStroke(3.dp, broadcast.previewGreen)
        }
        isProgram -> {
            containerColor = broadcast.programRed
            contentColor = broadcast.onProgramRed
            border = BorderStroke(2.dp, broadcast.programRed)
        }
        isPreview -> {
            containerColor = broadcast.previewGreen
            contentColor = broadcast.onPreviewGreen
            border = BorderStroke(2.dp, broadcast.previewGreen)
        }
        else -> {
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
            contentColor = MaterialTheme.colorScheme.onSurface
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
        }
    }

    val bitmap by produceState<ImageBitmap?>(initialValue = null, key1 = thumbnailBytes) {
        value = if (thumbnailBytes == null) {
            null
        } else {
            withContext(Dispatchers.Default) {
                decodeJpegBitmap(thumbnailBytes)
            } ?: value
        }
    }

    Card(
        onClick = onClick,
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(
            containerColor = containerColor,
            contentColor = contentColor,
        ),
        border = border,
        modifier = Modifier
            .fillMaxWidth()
            .semantics {
                selected = isProgram || isPreview
                contentDescription = when {
                    isProgram && isPreview -> "Program and Preview Scene ${scene.name}"
                    isProgram -> "Program Scene ${scene.name}"
                    isPreview -> "Preview Scene ${scene.name}"
                    else -> "Scene ${scene.name}"
                }
            },
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f)
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest),
            ) {
                val decoded = bitmap
                if (decoded != null) {
                    Image(
                        bitmap = decoded,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Icon(
                        imageVector = Icons.Rounded.Videocam,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .align(Alignment.Center)
                            .size(24.dp),
                    )
                }

                if (isProgram || isPreview) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(6.dp),
                    ) {
                        if (isProgram) {
                            SceneStatusBadge(
                                label = "PROGRAM",
                                containerColor = broadcast.programRed,
                                contentColor = broadcast.onProgramRed,
                            )
                        }
                        if (isPreview) {
                            SceneStatusBadge(
                                label = "PREVIEW",
                                containerColor = broadcast.previewGreen,
                                contentColor = broadcast.onPreviewGreen,
                            )
                        }
                    }
                }
            }

            Text(
                text = scene.name,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = if (isProgram || isPreview) FontWeight.Bold else FontWeight.Medium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 8.dp),
            )
        }
    }
}

@Composable
private fun SceneStatusBadge(
    label: String,
    containerColor: Color,
    contentColor: Color,
) {
    Surface(
        color = containerColor,
        contentColor = contentColor,
        shape = RoundedCornerShape(4.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}
