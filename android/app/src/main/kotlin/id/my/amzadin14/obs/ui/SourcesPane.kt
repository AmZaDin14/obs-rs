package id.my.amzadin14.obs.ui

import android.content.res.Configuration
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.Widgets
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import id.my.amzadin14.obs.ui.theme.LocalBroadcastColors
import id.my.amzadin14.obs.ui.theme.ObsControlTheme
import uniffi.obs_core.ConnectionStatus
import uniffi.obs_core.ObsMediaAction
import uniffi.obs_core.ObsSceneItem
import uniffi.obs_core.ObsSceneItemKind
import uniffi.obs_core.ObsStateSnapshot

internal fun isSlideShowInputKind(inputKind: String?): Boolean =
    inputKind == "slideshow" || inputKind == "slideshow_v2"

@Composable
internal fun SourcesPane(
    state: ObsStateSnapshot,
    onOpenConnect: () -> Unit,
    onSetSceneItemEnabled: (sceneName: String, itemId: Long, enabled: Boolean) -> Unit,
    onTriggerMediaAction: (inputName: String, action: ObsMediaAction) -> Unit = { _, _ -> },
    hasSavedHosts: Boolean = false,
    onScanQr: () -> Unit = onOpenConnect,
    onAddHost: () -> Unit = onOpenConnect,
    onUpdateActiveHost: () -> Unit = onOpenConnect,
    onDisconnect: () -> Unit = {},
    initialExpandedGroupIds: Set<Long> = emptySet(),
) {
    if (state.status != ConnectionStatus.CONNECTED) {
        ConnectionEmptyState(
            state = state,
            onOpenHosts = onOpenConnect,
            hasSavedHosts = hasSavedHosts,
            onScanQr = onScanQr,
            onAddHost = onAddHost,
            onUpdateActiveHost = onUpdateActiveHost,
            onDisconnect = onDisconnect,
        )
        return
    }

    val targetScene = state.activeEditScene
        ?: if (state.studioModeEnabled) state.previewScene ?: state.programScene else state.programScene

    if (targetScene == null) {
        PlaceholderPane(
            title = "No Scene Selected",
            subtitle = "Select a Scene in OBS Studio to control its Scene Items.",
        )
        return
    }

    val expandedGroups = remember {
        mutableStateMapOf<Long, Boolean>().apply {
            initialExpandedGroupIds.forEach { put(it, true) }
        }
    }
    var pendingRestartInputName by remember { mutableStateOf<String?>(null) }

    pendingRestartInputName?.let { inputName ->
        AlertDialog(
            onDismissRequest = { pendingRestartInputName = null },
            title = { Text("Restart Slide Show?") },
            text = { Text("Restart \"$inputName\" back to slide 1?") },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingRestartInputName = null
                        onTriggerMediaAction(inputName, ObsMediaAction.RESTART)
                    },
                ) {
                    Text("Restart")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingRestartInputName = null }) {
                    Text("Cancel")
                }
            },
        )
    }

    Column(modifier = Modifier.fillMaxSize()) {
        TargetSceneHeader(
            sceneName = targetScene,
            isStudioMode = state.studioModeEnabled,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
        )

        if (state.sceneItems.isEmpty()) {
            PlaceholderPane(
                title = "No Scene Items",
                subtitle = "$targetScene has no sources yet.",
            )
        } else {
            LazyColumn(
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                items(state.sceneItems, key = { it.id }) { item ->
                    val isGroup = item.kind == ObsSceneItemKind.GROUP
                    val isExpanded = isGroup && (expandedGroups[item.id] == true)
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        SceneItemRow(
                            item = item,
                            isChild = false,
                            isExpanded = isExpanded,
                            onToggleExpand = if (isGroup) {
                                { expandedGroups[item.id] = !isExpanded }
                            } else {
                                null
                            },
                            onToggleVisibility = {
                                onSetSceneItemEnabled(targetScene, item.id, !item.enabled)
                            },
                            onTriggerMediaAction = { action ->
                                if (action == ObsMediaAction.RESTART) {
                                    pendingRestartInputName = item.sourceName
                                } else {
                                    onTriggerMediaAction(item.sourceName, action)
                                }
                            },
                        )
                        if (isExpanded) {
                            Column(
                                modifier = Modifier.padding(start = 24.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                item.children.forEach { child ->
                                    SceneItemRow(
                                        item = child,
                                        isChild = true,
                                        isExpanded = false,
                                        onToggleExpand = null,
                                        onToggleVisibility = {
                                            // Child Scene Items inside an OBS Group target the parent group name.
                                            onSetSceneItemEnabled(item.sourceName, child.id, !child.enabled)
                                        },
                                        onTriggerMediaAction = { action ->
                                            if (action == ObsMediaAction.RESTART) {
                                                pendingRestartInputName = child.sourceName
                                            } else {
                                                onTriggerMediaAction(child.sourceName, action)
                                            }
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TargetSceneHeader(
    sceneName: String,
    isStudioMode: Boolean,
    modifier: Modifier = Modifier,
) {
    val broadcast = LocalBroadcastColors.current
    val badgeColor = if (isStudioMode) broadcast.previewGreen else broadcast.programRed
    val onBadgeColor = if (isStudioMode) broadcast.onPreviewGreen else broadcast.onProgramRed
    val badgeLabel = if (isStudioMode) "PREVIEW SCENE" else "PROGRAM SCENE"
    val helperText = if (isStudioMode) "Editing staged Preview Scene" else "Live on output"

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, badgeColor.copy(alpha = 0.6f)),
        modifier = modifier.semantics(mergeDescendants = true) {
            contentDescription = "Editing $badgeLabel: $sceneName"
        },
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Surface(
                color = badgeColor,
                contentColor = onBadgeColor,
                shape = RoundedCornerShape(6.dp),
            ) {
                Text(
                    text = badgeLabel,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = sceneName,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = helperText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun SceneItemRow(
    item: ObsSceneItem,
    isChild: Boolean,
    isExpanded: Boolean,
    onToggleExpand: (() -> Unit)?,
    onToggleVisibility: () -> Unit,
    onTriggerMediaAction: (ObsMediaAction) -> Unit,
) {
    val isSlideShow = item.kind == ObsSceneItemKind.INPUT && isSlideShowInputKind(item.inputKind)
    val kindIcon = when (item.kind) {
        ObsSceneItemKind.GROUP -> Icons.Rounded.Folder
        ObsSceneItemKind.SCENE -> Icons.Rounded.Layers
        ObsSceneItemKind.INPUT -> Icons.Rounded.Widgets
    }
    val subtitle = when (item.kind) {
        ObsSceneItemKind.GROUP -> {
            val count = item.children.size
            "$count ${if (count == 1) "item" else "items"}"
        }
        ObsSceneItemKind.SCENE -> "Nested Scene"
        ObsSceneItemKind.INPUT -> item.inputKind ?: "Source"
    }

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (isChild) {
            MaterialTheme.colorScheme.surfaceContainerLow
        } else {
            MaterialTheme.colorScheme.surfaceContainer
        },
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 56.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 6.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (onToggleExpand != null) {
                    IconButton(
                        onClick = onToggleExpand,
                        modifier = Modifier
                            .size(48.dp)
                            .semantics {
                                contentDescription = if (isExpanded) {
                                    "Collapse group ${item.sourceName}"
                                } else {
                                    "Expand group ${item.sourceName}"
                                }
                            },
                    ) {
                        Icon(
                            imageVector = if (isExpanded) Icons.Rounded.ExpandMore else Icons.Rounded.ChevronRight,
                            contentDescription = null,
                        )
                    }
                } else {
                    Box(
                        modifier = Modifier.size(if (isChild) 36.dp else 48.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = kindIcon,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }

                if (onToggleExpand != null) {
                    Icon(
                        imageVector = kindIcon,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                }

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .alpha(if (item.enabled) 1f else 0.6f),
                ) {
                    Text(
                        text = item.sourceName,
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = if (item.enabled) "$subtitle • Visible" else "$subtitle • Hidden",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                VisibilityToggleButton(
                    sourceName = item.sourceName,
                    enabled = item.enabled,
                    onClick = onToggleVisibility,
                )
            }

            if (isSlideShow) {
                SlideShowInlineControls(
                    sourceName = item.sourceName,
                    onTriggerMediaAction = onTriggerMediaAction,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 44.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                )
            }
        }
    }
}

@Composable
private fun SlideShowInlineControls(
    sourceName: String,
    onTriggerMediaAction: (ObsMediaAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FilledTonalIconButton(
            onClick = { onTriggerMediaAction(ObsMediaAction.PREVIOUS) },
            modifier = Modifier
                .size(48.dp)
                .semantics { contentDescription = "Previous slide for $sourceName" },
        ) {
            Icon(imageVector = Icons.Rounded.SkipPrevious, contentDescription = null)
        }
        FilledTonalIconButton(
            onClick = { onTriggerMediaAction(ObsMediaAction.NEXT) },
            modifier = Modifier
                .size(48.dp)
                .semantics { contentDescription = "Next slide for $sourceName" },
        ) {
            Icon(imageVector = Icons.Rounded.SkipNext, contentDescription = null)
        }
        IconButton(
            onClick = { onTriggerMediaAction(ObsMediaAction.RESTART) },
            modifier = Modifier
                .size(48.dp)
                .semantics { contentDescription = "Restart slide show $sourceName" },
        ) {
            Icon(imageVector = Icons.Rounded.RestartAlt, contentDescription = null)
        }
    }
}

@Composable
private fun VisibilityToggleButton(
    sourceName: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    IconButton(
        onClick = onClick,
        colors = IconButtonDefaults.iconButtonColors(
            containerColor = if (enabled) {
                MaterialTheme.colorScheme.primaryContainer
            } else {
                MaterialTheme.colorScheme.surfaceVariant
            },
            contentColor = if (enabled) {
                MaterialTheme.colorScheme.onPrimaryContainer
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
        ),
        modifier = Modifier
            .size(48.dp)
            .semantics {
                role = Role.Switch
                toggleableState = if (enabled) ToggleableState.On else ToggleableState.Off
                stateDescription = if (enabled) "Visible" else "Hidden"
                contentDescription = if (enabled) {
                    "Hide $sourceName"
                } else {
                    "Show $sourceName"
                }
            },
    ) {
        Icon(
            imageVector = if (enabled) Icons.Rounded.Visibility else Icons.Rounded.VisibilityOff,
            contentDescription = null,
        )
    }
}

@Preview(name = "Sources Normal Light", showBackground = true)
@Preview(name = "Sources Normal Dark", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun SourcesNormalModePreview() {
    ObsControlTheme(dynamicColor = false) {
        Surface {
            SourcesPane(
                state = ObsStateSnapshot(
                    status = ConnectionStatus.CONNECTED,
                    hostDisplay = "192.168.1.50:4455",
                    errorMessage = null,
                    scenes = previewScenes,
                    programScene = "Presentation Slides",
                    previewScene = null,
                    studioModeEnabled = false,
                    transitions = listOf("Cut", "Fade"),
                    currentTransition = "Fade",
                    activeEditScene = "Presentation Slides",
                    sceneItems = previewSceneItems,
                    audioInputs = emptyList(),
                    sceneCollections = listOf("Main Event", "Backup Deck"),
                    currentSceneCollection = "Main Event",
                ),
                onOpenConnect = {},
                onSetSceneItemEnabled = { _, _, _ -> },
                initialExpandedGroupIds = setOf(2L),
            )
        }
    }
}
