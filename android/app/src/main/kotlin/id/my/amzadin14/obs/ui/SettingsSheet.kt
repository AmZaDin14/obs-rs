package id.my.amzadin14.obs.ui

import android.content.res.Configuration
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import id.my.amzadin14.obs.data.AppSettings
import id.my.amzadin14.obs.data.PreviewFps
import id.my.amzadin14.obs.data.PreviewResolution
import id.my.amzadin14.obs.data.ThemeOverride
import id.my.amzadin14.obs.ui.theme.ObsControlTheme

@Immutable
data class StudioModeSettingState(
    val checked: Boolean,
    val enabled: Boolean,
    val helperText: String,
)

fun resolveStudioModeSettingState(
    isConnected: Boolean,
    studioModeEnabled: Boolean,
): StudioModeSettingState = StudioModeSettingState(
    checked = isConnected && studioModeEnabled,
    enabled = isConnected,
    helperText = if (isConnected) {
        "Stage Preview Scene before TAKE"
    } else {
        "Connect to OBS Studio to toggle Studio Mode."
    },
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsSheet(
    isConnected: Boolean,
    studioModeEnabled: Boolean,
    sceneCollections: List<String>,
    currentSceneCollection: String?,
    settings: AppSettings,
    onToggleStudioMode: (Boolean) -> Unit,
    onSelectSceneCollection: (String) -> Unit,
    onUpdateSettings: ((AppSettings) -> AppSettings) -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        SettingsSheetContent(
            isConnected = isConnected,
            studioModeEnabled = studioModeEnabled,
            sceneCollections = sceneCollections,
            currentSceneCollection = currentSceneCollection,
            settings = settings,
            onToggleStudioMode = onToggleStudioMode,
            onSelectSceneCollection = onSelectSceneCollection,
            onUpdateSettings = onUpdateSettings,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsSheetContent(
    isConnected: Boolean,
    studioModeEnabled: Boolean,
    sceneCollections: List<String>,
    currentSceneCollection: String?,
    settings: AppSettings,
    onToggleStudioMode: (Boolean) -> Unit,
    onSelectSceneCollection: (String) -> Unit,
    onUpdateSettings: ((AppSettings) -> AppSettings) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp)
            .padding(bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            text = "Settings",
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold,
        )

        SectionLabel("Scene Collection")
        if (!isConnected) {
            Text(
                text = "Connect to OBS Studio to switch Scene Collections.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else if (sceneCollections.isEmpty()) {
            Text(
                text = "No Scene Collections reported.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                sceneCollections.forEach { name ->
                    val isSelected = name == currentSceneCollection
                    FilterChip(
                        selected = isSelected,
                        onClick = { if (!isSelected) onSelectSceneCollection(name) },
                        label = { Text(name) },
                        leadingIcon = if (isSelected) {
                            {
                                Icon(
                                    imageVector = Icons.Rounded.Check,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        } else {
                            null
                        },
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .semantics { selected = isSelected },
                    )
                }
            }
        }

        HorizontalDivider()

        val studioModeState = resolveStudioModeSettingState(
            isConnected = isConnected,
            studioModeEnabled = studioModeEnabled,
        )
        SectionLabel("Studio Mode")
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 48.dp)
                .clickable(enabled = studioModeState.enabled) {
                    onToggleStudioMode(!studioModeState.checked)
                }
                .padding(vertical = 4.dp)
                .semantics(mergeDescendants = true) {
                    role = Role.Switch
                    toggleableState = if (studioModeState.checked) {
                        ToggleableState.On
                    } else {
                        ToggleableState.Off
                    }
                },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 12.dp),
            ) {
                Text(
                    text = "Studio Mode",
                    style = MaterialTheme.typography.bodyLarge,
                    color = if (studioModeState.enabled) {
                        MaterialTheme.colorScheme.onSurface
                    } else {
                        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                    },
                )
                Text(
                    text = studioModeState.helperText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(
                checked = studioModeState.checked,
                onCheckedChange = null,
                enabled = studioModeState.enabled,
            )
        }

        HorizontalDivider()

        SectionLabel("Live Preview")
        Text(
            text = "Refresh Rate",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            PreviewFps.entries.forEach { fps ->
                val isSelected = settings.previewFps == fps
                FilterChip(
                    selected = isSelected,
                    onClick = { onUpdateSettings { it.copy(previewFps = fps) } },
                    label = { Text(fps.label) },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .semantics { selected = isSelected },
                )
            }
        }

        Text(
            text = "Resolution",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            PreviewResolution.entries.forEach { res ->
                val isSelected = settings.previewResolution == res
                FilterChip(
                    selected = isSelected,
                    onClick = { onUpdateSettings { it.copy(previewResolution = res) } },
                    label = { Text(res.label) },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .semantics { selected = isSelected },
                )
            }
        }

        HorizontalDivider()

        SectionLabel("Display & Power")
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 48.dp)
                .clickable {
                    onUpdateSettings { it.copy(autoKeepAwake = !it.autoKeepAwake) }
                }
                .padding(vertical = 4.dp)
                .semantics(mergeDescendants = true) {
                    role = Role.Switch
                    toggleableState = if (settings.autoKeepAwake) {
                        ToggleableState.On
                    } else {
                        ToggleableState.Off
                    }
                },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 12.dp),
            ) {
                Text(
                    text = "Auto Keep-Awake",
                    style = MaterialTheme.typography.bodyLarge,
                )
                Text(
                    text = "Keep screen on automatically while connected",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(
                checked = settings.autoKeepAwake,
                onCheckedChange = null,
            )
        }

        Text(
            text = "Theme",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ThemeOverride.entries.forEach { mode ->
                val isSelected = settings.themeOverride == mode
                FilterChip(
                    selected = isSelected,
                    onClick = { onUpdateSettings { it.copy(themeOverride = mode) } },
                    label = { Text(mode.label) },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .semantics { selected = isSelected },
                )
            }
        }

        Spacer(modifier = Modifier.height(4.dp))
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.primary,
    )
}

@Preview(name = "Settings Sheet Light", showBackground = true)
@Preview(name = "Settings Sheet Dark", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Preview(name = "Settings Sheet Large Font", showBackground = true, fontScale = 1.3f)
@Composable
private fun SettingsSheetPreview() {
    ObsControlTheme(dynamicColor = false) {
        Surface {
            SettingsSheetContent(
                isConnected = true,
                studioModeEnabled = true,
                sceneCollections = listOf("Main Event", "Backup Deck", "Rehearsal"),
                currentSceneCollection = "Main Event",
                settings = AppSettings(),
                onToggleStudioMode = {},
                onSelectSceneCollection = {},
                onUpdateSettings = {},
            )
        }
    }
}

@Preview(name = "Settings Sheet Disconnected Light", showBackground = true)
@Preview(name = "Settings Sheet Disconnected Dark", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun SettingsSheetDisconnectedPreview() {
    ObsControlTheme(dynamicColor = false) {
        Surface {
            SettingsSheetContent(
                isConnected = false,
                studioModeEnabled = false,
                sceneCollections = emptyList(),
                currentSceneCollection = null,
                settings = AppSettings(),
                onToggleStudioMode = {},
                onSelectSceneCollection = {},
                onUpdateSettings = {},
            )
        }
    }
}
