package id.my.amzadin14.obs.ui

import android.content.res.Configuration
import android.graphics.BitmapFactory
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material.icons.rounded.ViewWeek
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import uniffi.obs_core.ObsAudioMeter
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import id.my.amzadin14.obs.data.PreviewFrames
import id.my.amzadin14.obs.ui.theme.LocalBroadcastColors
import id.my.amzadin14.obs.ui.theme.ObsControlTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import uniffi.obs_core.ConnectionStatus
import uniffi.obs_core.ObsPreviewFrame
import uniffi.obs_core.ObsScene
import uniffi.obs_core.ObsStateSnapshot

enum class DeckTab(
    val label: String,
    val icon: ImageVector,
) {
    Scenes("Scenes", Icons.Rounded.GridView),
    Sources("Sources", Icons.Rounded.Layers),
    Mixer("Mixer", Icons.Rounded.Tune),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ObsControlScreen(
    state: ObsStateSnapshot,
    audioMetersFlow: StateFlow<Map<String, ObsAudioMeter>>,
    onConnect: (host: String, port: Int, password: String?) -> Unit,
    onDisconnect: () -> Unit,
    onSelectScene: (String) -> Unit,
    onToggleStudioMode: (Boolean) -> Unit,
    onTriggerTake: () -> Unit,
    onSelectTransition: (String) -> Unit,
    onSetInputMuted: (inputName: String, muted: Boolean) -> Unit,
    onSetInputVolume: (inputName: String, faderPos: Float) -> Unit,
    onFinishInputVolumeDrag: (inputName: String) -> Unit,
    onSetAudioMetersEnabled: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    previewFrames: PreviewFrames = PreviewFrames(),
    onSetPreviewPolling: (enabled: Boolean, intervalMs: Int, width: Int, height: Int) -> Unit = { _, _, _, _ -> },
    initialPreviewExpanded: Boolean = true,
) {
    var selectedTab by rememberSaveable { mutableStateOf(DeckTab.Scenes) }
    var showConnectDialog by rememberSaveable { mutableStateOf(false) }
    var previewExpanded by rememberSaveable { mutableStateOf(initialPreviewExpanded) }
    val isConnected = state.status == ConnectionStatus.CONNECTED

    val lifecycleOwner = LocalLifecycleOwner.current
    var isForeground by remember {
        mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
    }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> isForeground = true
                Lifecycle.Event.ON_STOP -> isForeground = false
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val shouldPollPreview = isConnected && previewExpanded && isForeground
    LaunchedEffect(shouldPollPreview) {
        onSetPreviewPolling(shouldPollPreview, 1000, 640, 360)
    }

    LaunchedEffect(selectedTab, isForeground, state.status) {
        val active = selectedTab == DeckTab.Mixer &&
            isForeground &&
            state.status == ConnectionStatus.CONNECTED
        onSetAudioMetersEnabled(active)
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = "OBS Control",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (state.hostDisplay != null) {
                            Text(
                                text = "ws://${state.hostDisplay}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                },
                actions = {
                    if (isConnected) {
                        StudioModeToggleChip(
                            enabled = state.studioModeEnabled,
                            onToggle = { onToggleStudioMode(!state.studioModeEnabled) },
                            modifier = Modifier.padding(end = 8.dp),
                        )
                    }
                    ConnectionStatusPill(
                        status = state.status,
                        onClick = { showConnectDialog = true },
                        modifier = Modifier.padding(end = 12.dp),
                    )
                },
            )
        },
        bottomBar = {
            Column {
                if (isConnected && state.studioModeEnabled) {
                    StudioModeTakeBar(
                        previewScene = state.previewScene,
                        transitions = state.transitions,
                        currentTransition = state.currentTransition,
                        onTriggerTake = onTriggerTake,
                        onSelectTransition = onSelectTransition,
                    )
                }
                NavigationBar {
                    DeckTab.entries.forEach { tab ->
                        NavigationBarItem(
                            selected = selectedTab == tab,
                            onClick = { selectedTab = tab },
                            icon = {
                                Icon(
                                    imageVector = tab.icon,
                                    contentDescription = tab.label,
                                )
                            },
                            label = { Text(tab.label) },
                        )
                    }
                }
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            if (isConnected) {
                LivePreviewCard(
                    studioModeEnabled = state.studioModeEnabled,
                    programSceneName = state.programScene,
                    previewSceneName = state.previewScene,
                    previewFrames = previewFrames,
                    expanded = previewExpanded,
                    onToggleExpanded = { previewExpanded = !previewExpanded },
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
            ) {
                when (selectedTab) {
                    DeckTab.Scenes -> ScenesPane(
                        state = state,
                        onOpenConnect = { showConnectDialog = true },
                        onSelectScene = onSelectScene,
                    )
                    DeckTab.Sources -> PlaceholderPane(
                        title = "Sources",
                        subtitle = "Scene Item toggles will appear here.",
                    )
                    DeckTab.Mixer -> AudioMixerPane(
                        state = state,
                        audioMetersFlow = audioMetersFlow,
                        onOpenConnect = { showConnectDialog = true },
                        onSetInputMuted = onSetInputMuted,
                        onSetInputVolume = onSetInputVolume,
                        onFinishInputVolumeDrag = onFinishInputVolumeDrag,
                    )
                }
            }
        }
    }

    if (showConnectDialog) {
        ConnectHostDialog(
            isConnected = state.status == ConnectionStatus.CONNECTED,
            onDismiss = { showConnectDialog = false },
            onConnect = { host, port, password ->
                showConnectDialog = false
                onConnect(host, port, password)
            },
            onDisconnect = {
                showConnectDialog = false
                onDisconnect()
            },
        )
    }
}

@Composable
private fun LivePreviewCard(
    studioModeEnabled: Boolean,
    programSceneName: String?,
    previewSceneName: String?,
    previewFrames: PreviewFrames,
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val broadcast = LocalBroadcastColors.current
    Card(
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        ),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .clickable(onClick = onToggleExpanded)
                    .padding(horizontal = 14.dp, vertical = 10.dp)
                    .semantics {
                        contentDescription = if (expanded) {
                            "Collapse Live Preview"
                        } else {
                            "Expand Live Preview"
                        }
                    },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "Live Preview",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                    if (expanded) {
                        Text(
                            text = "1 fps",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else if (programSceneName != null) {
                        Text(
                            text = "• $programSceneName",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Icon(
                    imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            AnimatedVisibility(visible = expanded) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 10.dp, end = 10.dp, bottom = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (studioModeEnabled) {
                        PreviewFeedTile(
                            badgeText = "PREVIEW",
                            badgeColor = broadcast.previewGreen,
                            onBadgeColor = broadcast.onPreviewGreen,
                            sceneName = previewSceneName,
                            frame = previewFrames.previewFrame,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    PreviewFeedTile(
                        badgeText = "PROGRAM",
                        badgeColor = broadcast.programRed,
                        onBadgeColor = broadcast.onProgramRed,
                        sceneName = programSceneName,
                        frame = previewFrames.programFrame,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

@Composable
private fun PreviewFeedTile(
    badgeText: String,
    badgeColor: Color,
    onBadgeColor: Color,
    sceneName: String?,
    frame: ObsPreviewFrame?,
    modifier: Modifier = Modifier,
) {
    val jpegBytes = frame?.jpegBytes
    val bitmap by produceState<ImageBitmap?>(initialValue = null, key1 = jpegBytes) {
        value = if (jpegBytes == null) {
            null
        } else {
            withContext(Dispatchers.Default) {
                decodeJpegBitmap(jpegBytes)
            } ?: value
        }
    }

    val shape = RoundedCornerShape(10.dp)
    Box(
        modifier = modifier
            .aspectRatio(16f / 9f)
            .clip(shape)
            .background(Color(0xFF111215))
            .border(1.dp, badgeColor.copy(alpha = 0.7f), shape)
            .semantics(mergeDescendants = true) {
                contentDescription = "$badgeText: ${sceneName ?: "None"}"
            },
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
            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Videocam,
                    contentDescription = null,
                    tint = Color(0xFF8E9199),
                    modifier = Modifier.size(20.dp),
                )
                Text(
                    text = "Waiting for frame…",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color(0xFF8E9199),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        Surface(
            color = badgeColor,
            contentColor = onBadgeColor,
            shape = RoundedCornerShape(6.dp),
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(6.dp),
        ) {
            Text(
                text = badgeText,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            )
        }

        if (sceneName != null) {
            Surface(
                color = Color.Black.copy(alpha = 0.72f),
                contentColor = Color.White,
                shape = RoundedCornerShape(6.dp),
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(6.dp),
            ) {
                Text(
                    text = sceneName,
                    style = MaterialTheme.typography.labelSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }
        }
    }
}

private fun decodeJpegBitmap(bytes: ByteArray): ImageBitmap? =
    runCatching {
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
    }.getOrNull()

@Composable
private fun StudioModeToggleChip(
    enabled: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val broadcast = LocalBroadcastColors.current
    FilterChip(
        selected = enabled,
        onClick = onToggle,
        label = {
            Text(
                text = "Studio",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
            )
        },
        leadingIcon = {
            Icon(
                imageVector = Icons.Rounded.ViewWeek,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
            )
        },
        colors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = broadcast.previewGreen,
            selectedLabelColor = broadcast.onPreviewGreen,
            selectedLeadingIconColor = broadcast.onPreviewGreen,
        ),
        modifier = modifier
            .defaultMinSize(minHeight = 36.dp)
            .semantics {
                selected = enabled
                contentDescription = if (enabled) "Studio Mode enabled" else "Studio Mode disabled"
            },
    )
}

@Composable
private fun StudioModeTakeBar(
    previewScene: String?,
    transitions: List<String>,
    currentTransition: String?,
    onTriggerTake: () -> Unit,
    onSelectTransition: (String) -> Unit,
) {
    val broadcast = LocalBroadcastColors.current
    var showTransitionMenu by rememberSaveable { mutableStateOf(false) }

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        tonalElevation = 3.dp,
    ) {
        Column {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box {
                    OutlinedButton(
                        onClick = { showTransitionMenu = true },
                        enabled = transitions.isNotEmpty(),
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                        modifier = Modifier
                            .heightIn(min = 52.dp)
                            .semantics {
                                contentDescription = "Transition: ${currentTransition ?: "None"}"
                            },
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.SwapHoriz,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = currentTransition ?: "Transition",
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(modifier = Modifier.width(2.dp))
                        Icon(
                            imageVector = Icons.Rounded.ArrowDropDown,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    DropdownMenu(
                        expanded = showTransitionMenu,
                        onDismissRequest = { showTransitionMenu = false },
                    ) {
                        transitions.forEach { transition ->
                            val isCurrent = transition == currentTransition
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = transition,
                                        fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Normal,
                                    )
                                },
                                trailingIcon = if (isCurrent) {
                                    {
                                        Icon(
                                            imageVector = Icons.Rounded.Check,
                                            contentDescription = "Selected",
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                } else {
                                    null
                                },
                                onClick = {
                                    showTransitionMenu = false
                                    onSelectTransition(transition)
                                },
                            )
                        }
                    }
                }

                Button(
                    onClick = onTriggerTake,
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = broadcast.programRed,
                        contentColor = broadcast.onProgramRed,
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 52.dp)
                        .semantics {
                            contentDescription = if (previewScene != null) {
                                "TAKE $previewScene to Program Scene"
                            } else {
                                "TAKE Preview Scene to Program Scene"
                            }
                        },
                ) {
                    Text(
                        text = "TAKE",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        }
    }
}

@Composable
private fun ConnectionStatusPill(
    status: ConnectionStatus,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val broadcast = LocalBroadcastColors.current
    val (label, containerColor, contentColor) = when (status) {
        ConnectionStatus.DISCONNECTED -> Triple(
            "Disconnected",
            MaterialTheme.colorScheme.surfaceVariant,
            MaterialTheme.colorScheme.onSurfaceVariant,
        )
        ConnectionStatus.CONNECTING -> Triple(
            "Connecting",
            broadcast.warningAmber,
            broadcast.onWarningAmber,
        )
        ConnectionStatus.CONNECTED -> Triple(
            "Connected",
            broadcast.connectedGreen,
            broadcast.onConnectedGreen,
        )
        ConnectionStatus.RECONNECTING -> Triple(
            "Reconnecting",
            broadcast.warningAmber,
            broadcast.onWarningAmber,
        )
        ConnectionStatus.AUTH_FAILED -> Triple(
            "AuthFailed",
            broadcast.programRed,
            broadcast.onProgramRed,
        )
    }

    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(50),
        color = containerColor,
        contentColor = contentColor,
        modifier = modifier
            .defaultMinSize(minHeight = 36.dp)
            .semantics { contentDescription = "Connection status: $label" },
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (status == ConnectionStatus.CONNECTING || status == ConnectionStatus.RECONNECTING) {
                CircularProgressIndicator(
                    modifier = Modifier.size(14.dp),
                    strokeWidth = 2.dp,
                    color = contentColor,
                )
            } else {
                Icon(
                    imageVector = when (status) {
                        ConnectionStatus.CONNECTED -> Icons.Rounded.Link
                        ConnectionStatus.AUTH_FAILED -> Icons.Rounded.Warning
                        else -> Icons.Rounded.LinkOff
                    },
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

@Composable
private fun ScenesPane(
    state: ObsStateSnapshot,
    onOpenConnect: () -> Unit,
    onSelectScene: (String) -> Unit,
) {
    if (state.status != ConnectionStatus.CONNECTED) {
        ConnectionEmptyState(
            state = state,
            onOpenConnect = onOpenConnect,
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

@Composable
internal fun ConnectionEmptyState(
    state: ObsStateSnapshot,
    onOpenConnect: () -> Unit,
) {
    val broadcast = LocalBroadcastColors.current
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        when (state.status) {
            ConnectionStatus.CONNECTING, ConnectionStatus.RECONNECTING -> {
                CircularProgressIndicator(modifier = Modifier.size(40.dp))
                Spacer(modifier = Modifier.height(16.dp))
                Text(
                    text = if (state.status == ConnectionStatus.CONNECTING) {
                        "Connecting to ${state.hostDisplay ?: "OBS Studio"}..."
                    } else {
                        "Reconnecting to ${state.hostDisplay ?: "OBS Studio"}..."
                    },
                    style = MaterialTheme.typography.titleMedium,
                )
            }
            ConnectionStatus.AUTH_FAILED -> {
                Icon(
                    imageVector = Icons.Rounded.Warning,
                    contentDescription = null,
                    tint = broadcast.programRed,
                    modifier = Modifier.size(44.dp),
                )
                Spacer(modifier = Modifier.height(12.dp))
                Text(
                    text = "Authentication Failed",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = state.errorMessage ?: "Check the Host password and try again.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(modifier = Modifier.height(20.dp))
                Button(
                    onClick = onOpenConnect,
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                ) {
                    Text("Update Host & Retry")
                }
            }
            else -> {
                Icon(
                    imageVector = Icons.Rounded.LinkOff,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(44.dp),
                )
                Spacer(modifier = Modifier.height(12.dp))
                Text(
                    text = "Not Connected to OBS Studio",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = state.errorMessage ?: "Connect to a plain ws:// Host on your LAN or VPN.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(modifier = Modifier.height(20.dp))
                Button(
                    onClick = onOpenConnect,
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Link,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Connect to Host")
                }
            }
        }
    }
}

@Composable
internal fun PlaceholderPane(
    title: String,
    subtitle: String,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun ConnectHostDialog(
    isConnected: Boolean,
    onDismiss: () -> Unit,
    onConnect: (host: String, port: Int, password: String?) -> Unit,
    onDisconnect: () -> Unit,
) {
    var host by rememberSaveable { mutableStateOf("192.168.1.100") }
    var portText by rememberSaveable { mutableStateOf("4455") }
    var password by rememberSaveable { mutableStateOf("") }

    val parsedPort = portText.trim().toIntOrNull()
    val isValid = host.isNotBlank() && parsedPort != null && parsedPort in 1..65535

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Connect to Host") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = host,
                    onValueChange = { host = it },
                    label = { Text("Host IP or hostname") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = portText,
                    onValueChange = { portText = it },
                    label = { Text("Port") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    isError = portText.isNotEmpty() && parsedPort == null,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text("Password (optional)") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    if (isValid && parsedPort != null) {
                        onConnect(
                            host.trim(),
                            parsedPort,
                            password.ifBlank { null },
                        )
                    }
                },
                enabled = isValid,
            ) {
                Text("Connect")
            }
        },
        dismissButton = {
            Row {
                if (isConnected) {
                    TextButton(onClick = onDisconnect) {
                        Text("Disconnect")
                    }
                }
                TextButton(onClick = onDismiss) {
                    Text("Cancel")
                }
            }
        },
    )
}

private val previewScenes = listOf(
    ObsScene(name = "Main Camera", index = 0u),
    ObsScene(name = "Presentation Slides", index = 1u),
    ObsScene(name = "Stage Wide", index = 2u),
    ObsScene(name = "Break Loop", index = 3u),
)

@Preview(name = "Normal Mode Light", showBackground = true)
@Preview(name = "Normal Mode Dark", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun ConnectedPreview() {
    ObsControlTheme(dynamicColor = false) {
        ObsControlScreen(
            state = ObsStateSnapshot(
                status = ConnectionStatus.CONNECTED,
                hostDisplay = "192.168.1.50:4455",
                errorMessage = null,
                scenes = previewScenes,
                programScene = "Presentation Slides",
                previewScene = null,
                studioModeEnabled = false,
                transitions = listOf("Cut", "Fade", "Stinger"),
                currentTransition = "Fade",
                audioInputs = emptyList(),
            ),
            audioMetersFlow = MutableStateFlow(emptyMap()),
            onConnect = { _, _, _ -> },
            onDisconnect = {},
            onSelectScene = {},
            onToggleStudioMode = {},
            onTriggerTake = {},
            onSelectTransition = {},
            onSetInputMuted = { _, _ -> },
            onSetInputVolume = { _, _ -> },
            onFinishInputVolumeDrag = {},
            onSetAudioMetersEnabled = {},
        )
    }
}

@Preview(name = "Studio Mode Light", showBackground = true)
@Preview(name = "Studio Mode Dark", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun StudioModePreview() {
    ObsControlTheme(dynamicColor = false) {
        ObsControlScreen(
            state = ObsStateSnapshot(
                status = ConnectionStatus.CONNECTED,
                hostDisplay = "192.168.1.50:4455",
                errorMessage = null,
                scenes = previewScenes,
                programScene = "Presentation Slides",
                previewScene = "Main Camera",
                studioModeEnabled = true,
                transitions = listOf("Cut", "Fade", "Stinger"),
                currentTransition = "Fade",
                audioInputs = emptyList(),
            ),
            audioMetersFlow = MutableStateFlow(emptyMap()),
            onConnect = { _, _, _ -> },
            onDisconnect = {},
            onSelectScene = {},
            onToggleStudioMode = {},
            onTriggerTake = {},
            onSelectTransition = {},
            onSetInputMuted = { _, _ -> },
            onSetInputVolume = { _, _ -> },
            onFinishInputVolumeDrag = {},
            onSetAudioMetersEnabled = {},
        )
    }
}

@Preview(name = "Collapsed Preview Light", showBackground = true)
@Preview(name = "Collapsed Preview Dark", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun CollapsedPreview() {
    ObsControlTheme(dynamicColor = false) {
        ObsControlScreen(
            state = ObsStateSnapshot(
                status = ConnectionStatus.CONNECTED,
                hostDisplay = "192.168.1.50:4455",
                errorMessage = null,
                scenes = previewScenes,
                programScene = "Presentation Slides",
                previewScene = "Main Camera",
                studioModeEnabled = true,
                transitions = listOf("Cut", "Fade", "Stinger"),
                currentTransition = "Fade",
                audioInputs = emptyList(),
            ),
            audioMetersFlow = MutableStateFlow(emptyMap()),
            onConnect = { _, _, _ -> },
            onDisconnect = {},
            onSelectScene = {},
            onToggleStudioMode = {},
            onTriggerTake = {},
            onSelectTransition = {},
            onSetInputMuted = { _, _ -> },
            onSetInputVolume = { _, _ -> },
            onFinishInputVolumeDrag = {},
            onSetAudioMetersEnabled = {},
            initialPreviewExpanded = false,
        )
    }
}

@Preview(name = "Disconnected Light", showBackground = true)
@Preview(name = "Disconnected Dark", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun DisconnectedPreview() {
    ObsControlTheme(dynamicColor = false) {
        ObsControlScreen(
            state = ObsStateSnapshot(
                status = ConnectionStatus.DISCONNECTED,
                hostDisplay = null,
                errorMessage = null,
                scenes = emptyList(),
                programScene = null,
                previewScene = null,
                studioModeEnabled = false,
                transitions = emptyList(),
                currentTransition = null,
                audioInputs = emptyList(),
            ),
            audioMetersFlow = MutableStateFlow(emptyMap()),
            onConnect = { _, _, _ -> },
            onDisconnect = {},
            onSelectScene = {},
            onToggleStudioMode = {},
            onTriggerTake = {},
            onSelectTransition = {},
            onSetInputMuted = { _, _ -> },
            onSetInputVolume = { _, _ -> },
            onFinishInputVolumeDrag = {},
            onSetAudioMetersEnabled = {},
        )
    }
}

@Preview(name = "Connecting", showBackground = true)
@Composable
private fun ConnectingPreview() {
    ObsControlTheme(dynamicColor = false) {
        ObsControlScreen(
            state = ObsStateSnapshot(
                status = ConnectionStatus.CONNECTING,
                hostDisplay = "192.168.1.50:4455",
                errorMessage = null,
                scenes = emptyList(),
                programScene = null,
                previewScene = null,
                studioModeEnabled = false,
                transitions = emptyList(),
                currentTransition = null,
                audioInputs = emptyList(),
            ),
            audioMetersFlow = MutableStateFlow(emptyMap()),
            onConnect = { _, _, _ -> },
            onDisconnect = {},
            onSelectScene = {},
            onToggleStudioMode = {},
            onTriggerTake = {},
            onSelectTransition = {},
            onSetInputMuted = { _, _ -> },
            onSetInputVolume = { _, _ -> },
            onFinishInputVolumeDrag = {},
            onSetAudioMetersEnabled = {},
        )
    }
}

@Preview(name = "AuthFailed Light", showBackground = true)
@Preview(name = "AuthFailed Dark", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun AuthFailedPreview() {
    ObsControlTheme(dynamicColor = false) {
        ObsControlScreen(
            state = ObsStateSnapshot(
                status = ConnectionStatus.AUTH_FAILED,
                hostDisplay = "192.168.1.50:4455",
                errorMessage = "Authentication failed (4009). Verify your OBS WebSocket password.",
                scenes = emptyList(),
                programScene = null,
                previewScene = null,
                studioModeEnabled = false,
                transitions = emptyList(),
                currentTransition = null,
                audioInputs = emptyList(),
            ),
            audioMetersFlow = MutableStateFlow(emptyMap()),
            onConnect = { _, _, _ -> },
            onDisconnect = {},
            onSelectScene = {},
            onToggleStudioMode = {},
            onTriggerTake = {},
            onSelectTransition = {},
            onSetInputMuted = { _, _ -> },
            onSetInputVolume = { _, _ -> },
            onFinishInputVolumeDrag = {},
            onSetAudioMetersEnabled = {},
        )
    }
}
