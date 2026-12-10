package id.my.amzadin14.obs

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import id.my.amzadin14.obs.ui.ObsControlScreen
import id.my.amzadin14.obs.ui.theme.ObsControlTheme
import uniffi.obs_core.ConnectionStatus

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val app = application as ObsApplication
        val repository = app.repository
        val hostStore = app.hostStore

        setContent {
            ObsControlTheme {
                val state by repository.state.collectAsStateWithLifecycle()
                val previewFrames by repository.previewFrames.collectAsStateWithLifecycle()
                val hosts by hostStore.hosts.collectAsStateWithLifecycle()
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
                    audioMetersFlow = repository.audioMeters,
                    hosts = hosts,
                    activeHostId = activeHostId,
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
                    onSetSceneItemEnabled = repository::setSceneItemEnabled,
                    onSetInputMuted = repository::setInputMuted,
                    onSetInputVolume = repository::setInputVolume,
                    onFinishInputVolumeDrag = repository::finishInputVolumeDrag,
                    onSetAudioMetersEnabled = repository::setAudioMetersEnabled,
                    onParseObswsUri = repository::parseObswsUri,
                )
            }
        }
    }
}
