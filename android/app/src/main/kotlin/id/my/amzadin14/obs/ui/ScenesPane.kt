package id.my.amzadin14.obs.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import id.my.amzadin14.obs.ui.theme.LocalBroadcastColors
import uniffi.obs_core.ConnectionStatus
import uniffi.obs_core.ObsScene
import uniffi.obs_core.ObsStateSnapshot

@Composable
internal fun ScenesPane(
    state: ObsStateSnapshot,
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
            SceneTile(
                scene = scene,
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
    isProgram: Boolean,
    isPreview: Boolean,
    onClick: () -> Unit,
) {
    val broadcast = LocalBroadcastColors.current
    val containerColor: Color
    val contentColor: Color
    val border: BorderStroke?

    when {
        isProgram && isPreview -> {
            containerColor = broadcast.programRed
            contentColor = broadcast.onProgramRed
            border = BorderStroke(3.dp, broadcast.previewGreen)
        }
        isProgram -> {
            containerColor = broadcast.programRed
            contentColor = broadcast.onProgramRed
            border = null
        }
        isPreview -> {
            containerColor = broadcast.previewGreen
            contentColor = broadcast.onPreviewGreen
            border = null
        }
        else -> {
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
            contentColor = MaterialTheme.colorScheme.onSurface
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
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
            .defaultMinSize(minHeight = 76.dp)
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
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            if (isProgram || isPreview) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (isProgram) {
                        Text(
                            text = "PROGRAM",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = contentColor,
                        )
                    }
                    if (isPreview) {
                        if (isProgram) {
                            Surface(
                                color = broadcast.previewGreen,
                                contentColor = broadcast.onPreviewGreen,
                                shape = RoundedCornerShape(4.dp),
                            ) {
                                Text(
                                    text = "PREVIEW",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                                )
                            }
                        } else {
                            Text(
                                text = "PREVIEW",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = contentColor,
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.height(4.dp))
            }
            Text(
                text = scene.name,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = if (isProgram || isPreview) FontWeight.Bold else FontWeight.Medium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
