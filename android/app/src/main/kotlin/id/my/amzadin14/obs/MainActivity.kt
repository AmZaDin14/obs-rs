package id.my.amzadin14.obs

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import id.my.amzadin14.obs.ui.ObsControlScreen
import id.my.amzadin14.obs.ui.theme.ObsControlTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val repository = (application as ObsApplication).repository
        setContent {
            ObsControlTheme {
                val state by repository.state.collectAsStateWithLifecycle()
                val previewFrames by repository.previewFrames.collectAsStateWithLifecycle()
                ObsControlScreen(
                    state = state,
                    previewFrames = previewFrames,
                    audioMetersFlow = repository.audioMeters,
                    onConnect = repository::connect,
                    onDisconnect = repository::disconnect,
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
                    onSetInputMuted = repository::setInputMuted,
                    onSetInputVolume = repository::setInputVolume,
                    onFinishInputVolumeDrag = repository::finishInputVolumeDrag,
                    onSetAudioMetersEnabled = repository::setAudioMetersEnabled,
                )
            }
        }
    }
}
