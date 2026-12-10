package id.my.amzadin14.obs

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import id.my.amzadin14.obs.data.ThemeOverride
import id.my.amzadin14.obs.ui.ObsControlScreen
import id.my.amzadin14.obs.ui.ObsDeckActions
import id.my.amzadin14.obs.ui.theme.ObsControlTheme
import uniffi.obs_core.ConnectionStatus

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val app = application as ObsApplication
        val repository = app.repository
        val hostStore = app.hostStore
        val settingsStore = app.settingsStore

        setContent {
            val state by repository.state.collectAsStateWithLifecycle()
            val previewFrames by repository.previewFrames.collectAsStateWithLifecycle()
            val sceneThumbnails by repository.sceneThumbnails.collectAsStateWithLifecycle()
            val hosts by hostStore.hosts.collectAsStateWithLifecycle()
            val settings by settingsStore.settings.collectAsStateWithLifecycle()

            val darkTheme = when (settings.themeOverride) {
                ThemeOverride.SYSTEM -> isSystemInDarkTheme()
                ThemeOverride.DARK -> true
                ThemeOverride.LIGHT -> false
            }
            val isConnected = state.status == ConnectionStatus.CONNECTED
            var manualKeepAwakeOverride by rememberSaveable { mutableStateOf<Boolean?>(null) }
            LaunchedEffect(isConnected) {
                manualKeepAwakeOverride = null
            }
            val keepAwakeActive = manualKeepAwakeOverride ?: (isConnected && settings.autoKeepAwake)

            DisposableEffect(keepAwakeActive) {
                if (keepAwakeActive) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
                onDispose {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
            }

            ObsControlTheme(darkTheme = darkTheme) {
                var activeHostId by rememberSaveable { mutableStateOf<String?>(null) }
                var autoConnectTriggered by rememberSaveable { mutableStateOf(false) }

                LaunchedEffect(Unit) {
                    if (!autoConnectTriggered) {
                        autoConnectTriggered = true
                        val autoHost = hostStore.autoConnectHost()
                        if (autoHost != null && state.status == ConnectionStatus.DISCONNECTED) {
                            activeHostId = autoHost.id
                            repository.connect(autoHost.address, autoHost.port, autoHost.password)
                        }
                    }
                }
                ObsControlScreen(
                    state = state,
                    previewFrames = previewFrames,
                    sceneThumbnails = sceneThumbnails,
                    audioMetersFlow = repository.audioMeters,
                    hosts = hosts,
                    activeHostId = activeHostId,
                    settings = settings,
                    keepAwakeActive = keepAwakeActive,
                    actions = ObsDeckActions(
                        onToggleKeepAwake = { manualKeepAwakeOverride = !keepAwakeActive },
                        onUpdateSettings = settingsStore::update,
                        onSelectSceneCollection = repository::setSceneCollection,
                        onSelectHost = { host ->
                            activeHostId = host.id
                            repository.connect(host.address, host.port, host.password)
                        },
                        onSaveAndConnectHost = { host ->
                            hostStore.upsertHost(host)
                            activeHostId = host.id
                            repository.connect(host.address, host.port, host.password)
                        },
                        onDeleteHost = { host ->
                            if (activeHostId == host.id) {
                                activeHostId = null
                                repository.disconnect()
                            }
                            hostStore.deleteHost(host.id)
                        },
                        onDisconnect = {
                            activeHostId = null
                            repository.disconnect()
                        },
                        onSelectScene = { sceneName ->
                            if (state.studioModeEnabled) {
                                repository.setPreviewScene(sceneName)
                            } else {
                                repository.setProgramScene(sceneName)
                            }
                        },
                        onToggleStudioMode = repository::setStudioModeEnabled,
                        onTriggerTake = repository::triggerTake,
                        onSelectTransition = repository::setTransition,
                        onSetPreviewPolling = repository::setPreviewPolling,
                        onSetSceneThumbnailsEnabled = repository::setSceneThumbnailsEnabled,
                        onSetSceneItemEnabled = repository::setSceneItemEnabled,
                        onTriggerMediaAction = repository::triggerMediaAction,
                        onSetInputMuted = repository::setInputMuted,
                        onSetInputVolume = repository::setInputVolume,
                        onFinishInputVolumeDrag = repository::finishInputVolumeDrag,
                        onSetAudioMetersEnabled = repository::setAudioMetersEnabled,
                        onParseObswsUri = repository::parseObswsUri,
                    ),
                )
            }
        }
    }
}
