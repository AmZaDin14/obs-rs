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
                ObsControlScreen(
                    state = state,
                    audioMetersFlow = repository.audioMeters,
                    onConnect = repository::connect,
                    onDisconnect = repository::disconnect,
                    onSelectScene = repository::setProgramScene,
                    onSetInputMuted = repository::setInputMuted,
                    onSetInputVolume = repository::setInputVolume,
                    onFinishInputVolumeDrag = repository::finishInputVolumeDrag,
                    onSetAudioMetersEnabled = repository::setAudioMetersEnabled,
                )
            }
        }
    }
}
