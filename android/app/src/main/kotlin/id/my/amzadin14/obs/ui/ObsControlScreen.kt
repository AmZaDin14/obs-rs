package id.my.amzadin14.obs.ui

import android.content.res.Configuration
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Lightbulb
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.ViewWeek
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SecondaryTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import id.my.amzadin14.obs.data.AppSettings
import id.my.amzadin14.obs.data.Host
import id.my.amzadin14.obs.data.PreviewFrames
import id.my.amzadin14.obs.ui.theme.LocalBroadcastColors
import id.my.amzadin14.obs.ui.theme.ObsControlTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import uniffi.obs_core.ConnectionStatus
import uniffi.obs_core.ObsAudioMeter
import uniffi.obs_core.ObsMediaAction
import uniffi.obs_core.ObsScene
import uniffi.obs_core.ObsSceneItem
import uniffi.obs_core.ObsSceneItemKind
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

@Immutable
data class ObsDeckActions(
    val onSelectHost: (Host) -> Unit = {},
    val onSaveAndConnectHost: (Host) -> Unit = {},
    val onDeleteHost: (Host) -> Unit = {},
    val onDisconnect: () -> Unit = {},
    val onSelectScene: (String) -> Unit = {},
    val onToggleStudioMode: (Boolean) -> Unit = {},
    val onTriggerTake: () -> Unit = {},
    val onSelectTransition: (String) -> Unit = {},
    val onSetSceneItemEnabled: (sceneName: String, itemId: Long, enabled: Boolean) -> Unit = { _, _, _ -> },
    val onTriggerMediaAction: (inputName: String, action: ObsMediaAction) -> Unit = { _, _ -> },
    val onSetInputMuted: (inputName: String, muted: Boolean) -> Unit = { _, _ -> },
    val onSetInputVolume: (inputName: String, faderPos: Float) -> Unit = { _, _ -> },
    val onFinishInputVolumeDrag: (inputName: String) -> Unit = {},
    val onSetAudioMetersEnabled: (Boolean) -> Unit = {},
    val onParseObswsUri: (String) -> Result<ObsWsUri> = { Result.failure(IllegalStateException()) },
    val onSetPreviewPolling: (enabled: Boolean, intervalMs: Int, width: Int, height: Int) -> Unit = { _, _, _, _ -> },
    val onToggleKeepAwake: () -> Unit = {},
    val onUpdateSettings: ((AppSettings) -> AppSettings) -> Unit = {},
    val onSelectSceneCollection: (String) -> Unit = {},
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ObsControlScreen(
    state: ObsStateSnapshot,
    audioMetersFlow: StateFlow<Map<String, ObsAudioMeter>>,
    hosts: List<Host>,
    activeHostId: String?,
    actions: ObsDeckActions = ObsDeckActions(),
    initialTab: DeckTab = DeckTab.Scenes,
    modifier: Modifier = Modifier,
    previewFrames: PreviewFrames = PreviewFrames(),
    initialPreviewExpanded: Boolean = true,
    settings: AppSettings = AppSettings(),
    keepAwakeActive: Boolean = false,
) {
    var selectedTab by rememberSaveable { mutableStateOf(initialTab) }
    var showHostsSheet by rememberSaveable { mutableStateOf(false) }
    var showHostForm by rememberSaveable { mutableStateOf(false) }
    var editingHostId by rememberSaveable { mutableStateOf<String?>(null) }
    var showQrScanner by rememberSaveable { mutableStateOf(false) }
    var showSettingsSheet by rememberSaveable { mutableStateOf(false) }
    var previewExpanded by rememberSaveable { mutableStateOf(initialPreviewExpanded) }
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

    val shouldPollPreview = isConnected && previewExpanded && isForeground
    LaunchedEffect(shouldPollPreview, settings.previewFps, settings.previewResolution) {
        actions.onSetPreviewPolling(
            shouldPollPreview,
            settings.previewFps.intervalMs,
            settings.previewResolution.width,
            settings.previewResolution.height,
        )
    }

    LaunchedEffect(selectedTab, isForeground, state.status) {
        val active = selectedTab == DeckTab.Mixer &&
            isForeground &&
            state.status == ConnectionStatus.CONNECTED
        actions.onSetAudioMetersEnabled(active)
    }

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val isTwoPane = maxWidth >= 600.dp || maxHeight < 480.dp
        val adaptiveGutter = if (maxWidth >= 840.dp) 24.dp else 16.dp

        Scaffold(
            modifier = Modifier.fillMaxSize(),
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
                        IconButton(
                            onClick = actions.onToggleKeepAwake,
                            modifier = Modifier.semantics {
                                role = Role.Switch
                                toggleableState = if (keepAwakeActive) {
                                    ToggleableState.On
                                } else {
                                    ToggleableState.Off
                                }
                                contentDescription = if (keepAwakeActive) {
                                    "Keep screen awake: On"
                                } else {
                                    "Keep screen awake: Off"
                                }
                            },
                        ) {
                            Icon(
                                imageVector = if (keepAwakeActive) {
                                    Icons.Rounded.Lightbulb
                                } else {
                                    Icons.Rounded.Bedtime
                                },
                                contentDescription = null,
                                tint = if (keepAwakeActive) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            )
                        }
                        IconButton(
                            onClick = { showSettingsSheet = true },
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Settings,
                                contentDescription = "Settings",
                            )
                        }
                        if (isConnected) {
                            StudioModeToggleChip(
                                enabled = state.studioModeEnabled,
                                onToggle = { actions.onToggleStudioMode(!state.studioModeEnabled) },
                                modifier = Modifier.padding(end = 6.dp),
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
                if (!isTwoPane) {
                    Column {
                        StickySlideBar(
                            state = state,
                            onTriggerMediaAction = actions.onTriggerMediaAction,
                        )
                        if (isConnected && state.studioModeEnabled) {
                            StudioModeTakeBar(
                                previewScene = state.previewScene,
                                transitions = state.transitions,
                                currentTransition = state.currentTransition,
                                onTriggerTake = actions.onTriggerTake,
                                onSelectTransition = actions.onSelectTransition,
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
                }
            },
        ) { innerPadding ->
            if (isTwoPane && isConnected) {
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                        .padding(horizontal = adaptiveGutter),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Column(
                        modifier = Modifier
                            .weight(0.42f)
                            .fillMaxHeight()
                            .verticalScroll(rememberScrollState())
                            .padding(vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        LivePreviewCard(
                            studioModeEnabled = state.studioModeEnabled,
                            programSceneName = state.programScene,
                            previewSceneName = state.previewScene,
                            previewFrames = previewFrames,
                            fpsLabel = settings.previewFps.label,
                            expanded = previewExpanded,
                            onToggleExpanded = { previewExpanded = !previewExpanded },
                        )
                        if (state.studioModeEnabled) {
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                tonalElevation = 2.dp,
                            ) {
                                StudioModeTakeBar(
                                    previewScene = state.previewScene,
                                    transitions = state.transitions,
                                    currentTransition = state.currentTransition,
                                    onTriggerTake = actions.onTriggerTake,
                                    onSelectTransition = actions.onSelectTransition,
                                )
                            }
                        }
                    }
                    Column(
                        modifier = Modifier
                            .weight(0.58f)
                            .fillMaxHeight(),
                    ) {
                        SecondaryTabRow(selectedTabIndex = selectedTab.ordinal) {
                            DeckTab.entries.forEach { tab ->
                                Tab(
                                    selected = selectedTab == tab,
                                    onClick = { selectedTab = tab },
                                    text = { Text(tab.label, maxLines = 1) },
                                    icon = {
                                        Icon(
                                            imageVector = tab.icon,
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    },
                                )
                            }
                        }
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth(),
                        ) {
                            DeckTabContent(
                                selectedTab = selectedTab,
                                state = state,
                                audioMetersFlow = audioMetersFlow,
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
                                actions = actions,
                            )
                        }
                        StickySlideBar(
                            state = state,
                            onTriggerMediaAction = actions.onTriggerMediaAction,
                        )
                    }
                }
            } else {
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
                            fpsLabel = settings.previewFps.label,
                            expanded = previewExpanded,
                            onToggleExpanded = { previewExpanded = !previewExpanded },
                            modifier = Modifier.padding(horizontal = adaptiveGutter, vertical = 8.dp),
                        )
                    }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                    ) {
                        DeckTabContent(
                            selectedTab = selectedTab,
                            state = state,
                            audioMetersFlow = audioMetersFlow,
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
                            actions = actions,
                        )
                    }
                }
            }
        }
    }

    if (showSettingsSheet) {
        SettingsSheet(
            isConnected = isConnected,
            sceneCollections = state.sceneCollections,
            currentSceneCollection = state.currentSceneCollection,
            settings = settings,
            onSelectSceneCollection = actions.onSelectSceneCollection,
            onUpdateSettings = actions.onUpdateSettings,
            onDismiss = { showSettingsSheet = false },
        )
    }

    if (showHostsSheet) {
        SavedHostsSheet(
            hosts = hosts,
            activeHostId = activeHostId,
            status = state.status,
            onDismiss = { showHostsSheet = false },
            onSelectHost = { host ->
                showHostsSheet = false
                actions.onSelectHost(host)
            },
            onEditHost = { host ->
                showHostsSheet = false
                editingHostId = host.id
                showHostForm = true
            },
            onDeleteHost = actions.onDeleteHost,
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
                actions.onDisconnect()
            },
        )
    }

    if (showHostForm) {
        HostFormDialog(
            initialHost = editingHost,
            onDismiss = { showHostForm = false },
            onSaveAndConnect = { host ->
                showHostForm = false
                actions.onSaveAndConnectHost(host)
            },
        )
    }

    if (showQrScanner) {
        QrScannerDialog(
            onDismiss = { showQrScanner = false },
            onParseUri = actions.onParseObswsUri,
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
                actions.onSaveAndConnectHost(host)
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
private fun DeckTabContent(
    selectedTab: DeckTab,
    state: ObsStateSnapshot,
    audioMetersFlow: StateFlow<Map<String, ObsAudioMeter>>,
    hasSavedHosts: Boolean,
    onOpenHosts: () -> Unit,
    onScanQr: () -> Unit,
    onAddHost: () -> Unit,
    onUpdateActiveHost: () -> Unit,
    actions: ObsDeckActions,
) {
    when (selectedTab) {
        DeckTab.Scenes -> ScenesPane(
            state = state,
            hasSavedHosts = hasSavedHosts,
            onOpenHosts = onOpenHosts,
            onScanQr = onScanQr,
            onAddHost = onAddHost,
            onUpdateActiveHost = onUpdateActiveHost,
            onDisconnect = actions.onDisconnect,
            onSelectScene = actions.onSelectScene,
        )
        DeckTab.Sources -> SourcesPane(
            state = state,
            onOpenConnect = onOpenHosts,
            onSetSceneItemEnabled = actions.onSetSceneItemEnabled,
            onTriggerMediaAction = actions.onTriggerMediaAction,
            hasSavedHosts = hasSavedHosts,
            onScanQr = onScanQr,
            onAddHost = onAddHost,
            onUpdateActiveHost = onUpdateActiveHost,
            onDisconnect = actions.onDisconnect,
        )
        DeckTab.Mixer -> AudioMixerPane(
            state = state,
            audioMetersFlow = audioMetersFlow,
            onOpenConnect = onOpenHosts,
            onSetInputMuted = actions.onSetInputMuted,
            onSetInputVolume = actions.onSetInputVolume,
            onFinishInputVolumeDrag = actions.onFinishInputVolumeDrag,
            hasSavedHosts = hasSavedHosts,
            onScanQr = onScanQr,
            onAddHost = onAddHost,
            onUpdateActiveHost = onUpdateActiveHost,
            onDisconnect = actions.onDisconnect,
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
            .minimumInteractiveComponentSize()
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
            .minimumInteractiveComponentSize()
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

internal val previewScenes = listOf(
    ObsScene(name = "Main Camera", index = 0u),
    ObsScene(name = "Presentation Slides", index = 1u),
    ObsScene(name = "Stage Wide", index = 2u),
    ObsScene(name = "Break Loop", index = 3u),
)

internal val previewSceneItems = listOf(
    ObsSceneItem(
        id = 1L,
        index = 0u,
        sourceName = "Slide Deck",
        kind = ObsSceneItemKind.INPUT,
        inputKind = "window_capture",
        enabled = true,
        children = emptyList(),
    ),
    ObsSceneItem(
        id = 2L,
        index = 1u,
        sourceName = "Lower Thirds",
        kind = ObsSceneItemKind.GROUP,
        inputKind = null,
        enabled = true,
        children = listOf(
            ObsSceneItem(
                id = 101L,
                index = 0u,
                sourceName = "Speaker Name",
                kind = ObsSceneItemKind.INPUT,
                inputKind = "text_ft2_source_v2",
                enabled = true,
                children = emptyList(),
            ),
            ObsSceneItem(
                id = 102L,
                index = 1u,
                sourceName = "Event Logo",
                kind = ObsSceneItemKind.INPUT,
                inputKind = "image_source",
                enabled = false,
                children = emptyList(),
            ),
        ),
    ),
    ObsSceneItem(
        id = 3L,
        index = 2u,
        sourceName = "Camera PiP",
        kind = ObsSceneItemKind.SCENE,
        inputKind = null,
        enabled = false,
        children = emptyList(),
    ),
    ObsSceneItem(
        id = 4L,
        index = 3u,
        sourceName = "Sponsors Overlay",
        kind = ObsSceneItemKind.GROUP,
        inputKind = null,
        enabled = false,
        children = listOf(
            ObsSceneItem(
                id = 103L,
                index = 0u,
                sourceName = "Sponsor Banner",
                kind = ObsSceneItemKind.INPUT,
                inputKind = "image_source",
                enabled = true,
                children = emptyList(),
            ),
        ),
    ),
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
                activeEditScene = "Presentation Slides",
                sceneItems = previewSceneItems,
                audioInputs = emptyList(),
                sceneCollections = listOf("Main Event", "Backup Deck"),
                currentSceneCollection = "Main Event",
                programSlideshowInputs = emptyList(),
                previewSlideshowInputs = emptyList(),
            ),
            audioMetersFlow = MutableStateFlow(emptyMap()),
            hosts = listOf(previewHost),
            activeHostId = previewHost.id,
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
                activeEditScene = "Main Camera",
                sceneItems = previewSceneItems,
                audioInputs = emptyList(),
                sceneCollections = listOf("Main Event", "Backup Deck"),
                currentSceneCollection = "Main Event",
                programSlideshowInputs = emptyList(),
                previewSlideshowInputs = emptyList(),
            ),
            audioMetersFlow = MutableStateFlow(emptyMap()),
            hosts = listOf(previewHost),
            activeHostId = previewHost.id,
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
                activeEditScene = "Main Camera",
                sceneItems = previewSceneItems,
                audioInputs = emptyList(),
                sceneCollections = listOf("Main Event", "Backup Deck"),
                currentSceneCollection = "Main Event",
                programSlideshowInputs = emptyList(),
                previewSlideshowInputs = emptyList(),
            ),
            audioMetersFlow = MutableStateFlow(emptyMap()),
            hosts = listOf(previewHost),
            activeHostId = previewHost.id,
            initialPreviewExpanded = false,
        )
    }
}

@Preview(name = "Sources Studio Light", showBackground = true)
@Preview(name = "Sources Studio Dark", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun SourcesStudioModePreview() {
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
                activeEditScene = "Main Camera",
                sceneItems = previewSceneItems,
                audioInputs = emptyList(),
                sceneCollections = listOf("Main Event", "Backup Deck"),
                currentSceneCollection = "Main Event",
                programSlideshowInputs = emptyList(),
                previewSlideshowInputs = emptyList(),
            ),
            audioMetersFlow = MutableStateFlow(emptyMap()),
            hosts = listOf(previewHost),
            activeHostId = previewHost.id,
            initialTab = DeckTab.Sources,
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
                activeEditScene = null,
                sceneItems = emptyList(),
                audioInputs = emptyList(),
                sceneCollections = listOf("Main Event", "Backup Deck"),
                currentSceneCollection = "Main Event",
                programSlideshowInputs = emptyList(),
                previewSlideshowInputs = emptyList(),
            ),
            audioMetersFlow = MutableStateFlow(emptyMap()),
            hosts = emptyList(),
            activeHostId = null,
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
                activeEditScene = null,
                sceneItems = emptyList(),
                audioInputs = emptyList(),
                sceneCollections = listOf("Main Event", "Backup Deck"),
                currentSceneCollection = "Main Event",
                programSlideshowInputs = emptyList(),
                previewSlideshowInputs = emptyList(),
            ),
            audioMetersFlow = MutableStateFlow(emptyMap()),
            hosts = listOf(previewHost),
            activeHostId = previewHost.id,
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
                activeEditScene = null,
                sceneItems = emptyList(),
                audioInputs = emptyList(),
                sceneCollections = listOf("Main Event", "Backup Deck"),
                currentSceneCollection = "Main Event",
                programSlideshowInputs = emptyList(),
                previewSlideshowInputs = emptyList(),
            ),
            audioMetersFlow = MutableStateFlow(emptyMap()),
            hosts = listOf(previewHost),
            activeHostId = previewHost.id,
        )
    }
}

@Preview(
    name = "Landscape 2-Pane Light",
    showBackground = true,
    widthDp = 840,
    heightDp = 412,
)
@Preview(
    name = "Landscape 2-Pane Dark",
    showBackground = true,
    widthDp = 840,
    heightDp = 412,
    uiMode = Configuration.UI_MODE_NIGHT_YES,
)
@Composable
private fun LandscapeTwoPanePreview() {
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
                activeEditScene = "Main Camera",
                sceneItems = previewSceneItems,
                audioInputs = emptyList(),
                sceneCollections = listOf("Main Event", "Backup Deck"),
                currentSceneCollection = "Main Event",
                programSlideshowInputs = emptyList(),
                previewSlideshowInputs = emptyList(),
            ),
            audioMetersFlow = MutableStateFlow(emptyMap()),
            hosts = listOf(previewHost),
            activeHostId = previewHost.id,
            keepAwakeActive = true,
        )
    }
}

@Preview(name = "Studio Mode Large Font", showBackground = true, fontScale = 1.3f)
@Composable
private fun StudioModeLargeFontPreview() {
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
                activeEditScene = "Main Camera",
                sceneItems = previewSceneItems,
                audioInputs = emptyList(),
                sceneCollections = listOf("Main Event", "Backup Deck"),
                currentSceneCollection = "Main Event",
                programSlideshowInputs = emptyList(),
                previewSlideshowInputs = emptyList(),
            ),
            audioMetersFlow = MutableStateFlow(emptyMap()),
            hosts = listOf(previewHost),
            activeHostId = previewHost.id,
            keepAwakeActive = true,
        )
    }
}
