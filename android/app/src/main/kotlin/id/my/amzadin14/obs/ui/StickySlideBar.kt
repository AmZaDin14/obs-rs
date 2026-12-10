package id.my.amzadin14.obs.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import id.my.amzadin14.obs.ui.theme.LocalBroadcastColors
import uniffi.obs_core.ObsMediaAction
import uniffi.obs_core.ObsStateSnapshot

@Composable
internal fun RestartSlideShowDialog(
    inputName: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Restart Slide Show?") },
        text = { Text("Restart \"$inputName\" back to slide 1?") },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text("Restart")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        },
    )
}

@Composable
internal fun StickySlideBar(
    state: ObsStateSnapshot,
    onTriggerMediaAction: (inputName: String, action: ObsMediaAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    var selectedInputName by rememberSaveable { mutableStateOf<String?>(null) }
    val target = resolveStickySlideBarTarget(state, selectedInputName) ?: return

    var showSelectorMenu by remember { mutableStateOf(false) }
    var pendingRestartInputName by remember { mutableStateOf<String?>(null) }

    pendingRestartInputName?.let { inputName ->
        RestartSlideShowDialog(
            inputName = inputName,
            onConfirm = {
                pendingRestartInputName = null
                onTriggerMediaAction(inputName, ObsMediaAction.RESTART)
            },
            onDismiss = { pendingRestartInputName = null },
        )
    }

    val broadcast = LocalBroadcastColors.current

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        tonalElevation = 2.dp,
        modifier = modifier.fillMaxWidth(),
    ) {
        Column {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (target.inputs.size > 1) {
                    Box(modifier = Modifier.weight(1f)) {
                        FilterChip(
                            selected = true,
                            onClick = { showSelectorMenu = true },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Rounded.PhotoLibrary,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                )
                            },
                            label = {
                                Text(
                                    text = target.selectedInput,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                            trailingIcon = {
                                Icon(
                                    imageVector = Icons.Rounded.ArrowDropDown,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                            },
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .semantics {
                                    contentDescription = "Select Slide Show: ${target.selectedInput}"
                                },
                        )
                        DropdownMenu(
                            expanded = showSelectorMenu,
                            onDismissRequest = { showSelectorMenu = false },
                        ) {
                            target.inputs.forEach { inputName ->
                                DropdownMenuItem(
                                    text = { Text(inputName) },
                                    onClick = {
                                        selectedInputName = inputName
                                        showSelectorMenu = false
                                    },
                                )
                            }
                        }
                    }
                } else {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.PhotoLibrary,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = target.selectedInput,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                    }
                }

                if (target.source == SlideShowTargetSource.Preview) {
                    Surface(
                        color = broadcast.previewGreen,
                        contentColor = broadcast.onPreviewGreen,
                        shape = RoundedCornerShape(6.dp),
                    ) {
                        Text(
                            text = "PVW",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                }

                SlideShowTransportButtons(
                    sourceName = target.selectedInput,
                    onPrevious = {
                        onTriggerMediaAction(target.selectedInput, ObsMediaAction.PREVIOUS)
                    },
                    onNext = {
                        onTriggerMediaAction(target.selectedInput, ObsMediaAction.NEXT)
                    },
                    onRestartRequest = { pendingRestartInputName = target.selectedInput },
                )
            }
        }
    }
}

@Composable
internal fun SlideShowTransportButtons(
    sourceName: String,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onRestartRequest: () -> Unit,
    modifier: Modifier = Modifier,
    horizontalArrangement: Arrangement.Horizontal = Arrangement.spacedBy(8.dp),
) {
    Row(
        modifier = modifier,
        horizontalArrangement = horizontalArrangement,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FilledTonalIconButton(
            onClick = onPrevious,
            modifier = Modifier
                .size(48.dp)
                .semantics {
                    contentDescription = "Previous slide for $sourceName"
                },
        ) {
            Icon(imageVector = Icons.Rounded.SkipPrevious, contentDescription = null)
        }
        FilledTonalIconButton(
            onClick = onNext,
            modifier = Modifier
                .size(48.dp)
                .semantics {
                    contentDescription = "Next slide for $sourceName"
                },
        ) {
            Icon(imageVector = Icons.Rounded.SkipNext, contentDescription = null)
        }
        IconButton(
            onClick = onRestartRequest,
            modifier = Modifier
                .size(48.dp)
                .semantics {
                    contentDescription = "Restart slide show $sourceName"
                },
        ) {
            Icon(imageVector = Icons.Rounded.RestartAlt, contentDescription = null)
        }
    }
}
