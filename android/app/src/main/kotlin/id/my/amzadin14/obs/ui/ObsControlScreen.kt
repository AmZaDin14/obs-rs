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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.ViewWeek
import androidx.compose.material.icons.rounded.Warning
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import id.my.amzadin14.obs.data.Host
import id.my.amzadin14.obs.ui.theme.LocalBroadcastColors
import id.my.amzadin14.obs.ui.theme.ObsControlTheme
import uniffi.obs_core.ConnectionStatus
import uniffi.obs_core.ObsScene
import uniffi.obs_core.ObsStateSnapshot
import uniffi.obs_core.ObsWsUri
import java.util.UUID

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
    hosts: List<Host>,
    activeHostId: String?,
    onSelectHost: (Host) -> Unit,
    onSaveAndConnectHost: (Host) -> Unit,
    onDeleteHost: (Host) -> Unit,
    onDisconnect: () -> Unit,
    onSelectScene: (String) -> Unit,
    onToggleStudioMode: (Boolean) -> Unit,
    onTriggerTake: () -> Unit,
    onSelectTransition: (String) -> Unit,
    onSetInputMuted: (inputName: String, muted: Boolean) -> Unit,
    onSetInputVolume: (inputName: String, faderPos: Float) -> Unit,
    onFinishInputVolumeDrag: (inputName: String) -> Unit,
    onSetAudioMetersEnabled: (Boolean) -> Unit,
    onParseObswsUri: (String) -> Result<ObsWsUri>,
    modifier: Modifier = Modifier,
) {
    var selectedTab by rememberSaveable { mutableStateOf(DeckTab.Scenes) }
    var showHostsSheet by rememberSaveable { mutableStateOf(false) }
    var showHostForm by rememberSaveable { mutableStateOf(false) }
    var editingHostId by rememberSaveable { mutableStateOf<String?>(null) }
    var showQrScanner by rememberSaveable { mutableStateOf(false) }
    val isConnected = state.status == ConnectionStatus.CONNECTED

    val activeHost = remember(hosts, activeHostId) {
        hosts.firstOrNull { it.id == activeHostId }
    }
    val editingHost = remember(hosts, editingHostId) {
        editingHostId?.let { id -> hosts.firstOrNull { it.id == id } }
    }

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
                                text = activeHost?.name?.let { "$it · ws://${state.hostDisplay}" }
                                    ?: "ws://${state.hostDisplay}",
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
                        onClick = { showHostsSheet = true },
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
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            when (selectedTab) {
                DeckTab.Scenes -> ScenesPane(
                    state = state,
                    hasSavedHosts = hosts.isNotEmpty(),
                    onOpenHosts = { showHostsSheet = true },
                    onScanQr = { showQrScanner = true },
                    onAddHost = {
                        editingHostId = null
                        showHostForm = true
                    },
                    onUpdateActiveHost = {
                        editingHostId = activeHost?.id
                        showHostForm = true
                    },
                    onDisconnect = onDisconnect,
                    onSelectScene = onSelectScene,
                )
                DeckTab.Sources -> PlaceholderPane(
                    title = "Sources",
                    subtitle = "Scene Item toggles will appear here.",
                )
                DeckTab.Mixer -> AudioMixerPane(
                    state = state,
                    audioMetersFlow = audioMetersFlow,
                    onOpenConnect = { showHostsSheet = true },
                    onSetInputMuted = onSetInputMuted,
                    onSetInputVolume = onSetInputVolume,
                    onFinishInputVolumeDrag = onFinishInputVolumeDrag,
                )
            }
        }
    }

    if (showHostsSheet) {
        SavedHostsSheet(
            hosts = hosts,
            activeHostId = activeHostId,
            status = state.status,
            onDismiss = { showHostsSheet = false },
            onSelectHost = { host ->
                showHostsSheet = false
                onSelectHost(host)
            },
            onEditHost = { host ->
                showHostsSheet = false
                editingHostId = host.id
                showHostForm = true
            },
            onDeleteHost = onDeleteHost,
            onAddHost = {
                showHostsSheet = false
                editingHostId = null
                showHostForm = true
            },
            onScanQr = {
                showHostsSheet = false
                showQrScanner = true
            },
            onDisconnect = {
                showHostsSheet = false
                onDisconnect()
            },
        )
    }

    if (showHostForm) {
        HostFormDialog(
            initialHost = editingHost,
            onDismiss = { showHostForm = false },
            onSaveAndConnect = { host ->
                showHostForm = false
                onSaveAndConnectHost(host)
            },
        )
    }

    if (showQrScanner) {
        QrScannerDialog(
            onDismiss = { showQrScanner = false },
            onParseUri = onParseObswsUri,
            onUriScanned = { uri ->
                showQrScanner = false
                val existing = hosts.firstOrNull {
                    it.address.equals(uri.host, ignoreCase = true) && it.port == uri.port.toInt()
                }
                val host = Host(
                    id = existing?.id ?: UUID.randomUUID().toString(),
                    name = existing?.name ?: uri.host,
                    address = uri.host,
                    port = uri.port.toInt(),
                    password = uri.password ?: existing?.password,
                    autoConnect = existing?.autoConnect ?: hosts.isEmpty(),
                )
                onSaveAndConnectHost(host)
            },
            onFallbackManual = {
                showQrScanner = false
                editingHostId = null
                showHostForm = true
            },
        )
    }
}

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

@Composable
internal fun ConnectionEmptyState(
    state: ObsStateSnapshot,
    onOpenHosts: () -> Unit,
    hasSavedHosts: Boolean = false,
    onScanQr: () -> Unit = onOpenHosts,
    onAddHost: () -> Unit = onOpenHosts,
    onUpdateActiveHost: () -> Unit = onOpenHosts,
    onDisconnect: () -> Unit = {},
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
                    textAlign = TextAlign.Center,
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = if (state.status == ConnectionStatus.RECONNECTING) {
                        "Retrying automatically with exponential backoff."
                    } else {
                        "Opening plain ws:// session."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                Spacer(modifier = Modifier.height(20.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedButton(
                        onClick = onOpenHosts,
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                    ) {
                        Text("Switch Host")
                    }
                    TextButton(
                        onClick = onDisconnect,
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                    ) {
                        Text("Cancel")
                    }
                }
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
                    text = state.errorMessage ?: "Auto-reconnect paused. Update the Host password or re-scan the OBS QR code.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                Spacer(modifier = Modifier.height(20.dp))
                Button(
                    onClick = onUpdateActiveHost,
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                ) {
                    Text("Update Host Password")
                }
                Spacer(modifier = Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedButton(
                        onClick = onScanQr,
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.QrCodeScanner,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Re-scan QR")
                    }
                    if (hasSavedHosts) {
                        TextButton(
                            onClick = onOpenHosts,
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                        ) {
                            Text("Switch Host")
                        }
                    }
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
                    text = if (hasSavedHosts) "Not Connected to OBS Studio" else "Welcome to OBS Control",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Center,
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = state.errorMessage ?: if (hasSavedHosts) {
                        "Choose a saved Host or scan an obsws:// QR code."
                    } else {
                        "Scan OBS Studio's QR code or add a Host manually over plain ws://."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                Spacer(modifier = Modifier.height(24.dp))
                if (hasSavedHosts) {
                    Button(
                        onClick = onOpenHosts,
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Link,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Saved Hosts")
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                    OutlinedButton(
                        onClick = onScanQr,
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.QrCodeScanner,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Scan OBS QR Code")
                    }
                } else {
                    Button(
                        onClick = onScanQr,
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.QrCodeScanner,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Scan OBS QR Code")
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                    OutlinedButton(
                        onClick = onAddHost,
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Add,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Add Host Manually")
                    }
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

private val previewScenes = listOf(
    ObsScene(name = "Main Camera", index = 0u),
    ObsScene(name = "Presentation Slides", index = 1u),
    ObsScene(name = "Stage Wide", index = 2u),
    ObsScene(name = "Break Loop", index = 3u),
)

private val previewHost = Host(
    id = "lan",
    name = "Desktop LAN",
    address = "192.168.1.50",
    port = 4455,
    autoConnect = true,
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
            hosts = listOf(previewHost),
            activeHostId = previewHost.id,
            onSelectHost = {},
            onSaveAndConnectHost = {},
            onDeleteHost = {},
            onDisconnect = {},
            onSelectScene = {},
            onToggleStudioMode = {},
            onTriggerTake = {},
            onSelectTransition = {},
            onSetInputMuted = { _, _ -> },
            onSetInputVolume = { _, _ -> },
            onFinishInputVolumeDrag = {},
            onSetAudioMetersEnabled = {},
            onParseObswsUri = { Result.failure(IllegalStateException()) },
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
            hosts = listOf(previewHost),
            activeHostId = previewHost.id,
            onSelectHost = {},
            onSaveAndConnectHost = {},
            onDeleteHost = {},
            onDisconnect = {},
            onSelectScene = {},
            onToggleStudioMode = {},
            onTriggerTake = {},
            onSelectTransition = {},
            onSetInputMuted = { _, _ -> },
            onSetInputVolume = { _, _ -> },
            onFinishInputVolumeDrag = {},
            onSetAudioMetersEnabled = {},
            onParseObswsUri = { Result.failure(IllegalStateException()) },
        )
    }
}

@Preview(name = "Empty State Light", showBackground = true)
@Preview(name = "Empty State Dark", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun EmptyStatePreview() {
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
            hosts = emptyList(),
            activeHostId = null,
            onSelectHost = {},
            onSaveAndConnectHost = {},
            onDeleteHost = {},
            onDisconnect = {},
            onSelectScene = {},
            onToggleStudioMode = {},
            onTriggerTake = {},
            onSelectTransition = {},
            onSetInputMuted = { _, _ -> },
            onSetInputVolume = { _, _ -> },
            onFinishInputVolumeDrag = {},
            onSetAudioMetersEnabled = {},
            onParseObswsUri = { Result.failure(IllegalStateException()) },
        )
    }
}

@Preview(name = "Reconnecting Light", showBackground = true)
@Preview(name = "Reconnecting Dark", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun ReconnectingPreview() {
    ObsControlTheme(dynamicColor = false) {
        ObsControlScreen(
            state = ObsStateSnapshot(
                status = ConnectionStatus.RECONNECTING,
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
            hosts = listOf(previewHost),
            activeHostId = previewHost.id,
            onSelectHost = {},
            onSaveAndConnectHost = {},
            onDeleteHost = {},
            onDisconnect = {},
            onSelectScene = {},
            onToggleStudioMode = {},
            onTriggerTake = {},
            onSelectTransition = {},
            onSetInputMuted = { _, _ -> },
            onSetInputVolume = { _, _ -> },
            onFinishInputVolumeDrag = {},
            onSetAudioMetersEnabled = {},
            onParseObswsUri = { Result.failure(IllegalStateException()) },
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
            hosts = listOf(previewHost),
            activeHostId = previewHost.id,
            onSelectHost = {},
            onSaveAndConnectHost = {},
            onDeleteHost = {},
            onDisconnect = {},
            onSelectScene = {},
            onToggleStudioMode = {},
            onTriggerTake = {},
            onSelectTransition = {},
            onSetInputMuted = { _, _ -> },
            onSetInputVolume = { _, _ -> },
            onFinishInputVolumeDrag = {},
            onSetAudioMetersEnabled = {},
            onParseObswsUri = { Result.failure(IllegalStateException()) },
        )
    }
}
