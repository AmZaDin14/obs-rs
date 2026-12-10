package id.my.amzadin14.obs.data

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import uniffi.obs_core.ConnectionStatus
import uniffi.obs_core.ObsAudioInput
import uniffi.obs_core.ObsAudioMeter
import uniffi.obs_core.ObsMeterChannel
import uniffi.obs_core.ObsPreviewFrame
import uniffi.obs_core.ObsScene
import uniffi.obs_core.ObsStateSnapshot
import uniffi.obs_core.PreviewTarget

class FakeObsRepositoryTest {
    @Test
    fun setProgramSceneUpdatesStateSnapshot() = runTest {
        val repo = FakeObsRepository(
            ObsStateSnapshot(
                status = ConnectionStatus.CONNECTED,
                hostDisplay = "127.0.0.1:4455",
                errorMessage = null,
                scenes = listOf(
                    ObsScene("Camera 1", 0u),
                    ObsScene("Slides", 1u),
                ),
                programScene = "Camera 1",
                previewScene = null,
                studioModeEnabled = false,
                transitions = listOf("Cut", "Fade"),
                currentTransition = "Fade",
                audioInputs = emptyList(),
            )
        )

        repo.setProgramScene("Slides")

        assertEquals("Slides", repo.state.first().programScene)
    }

    @Test
    fun studioModePreviewTakeAndTransitionUpdateState() = runTest {
        val repo = FakeObsRepository(
            ObsStateSnapshot(
                status = ConnectionStatus.CONNECTED,
                hostDisplay = "127.0.0.1:4455",
                errorMessage = null,
                scenes = listOf(
                    ObsScene("Camera 1", 0u),
                    ObsScene("Slides", 1u),
                    ObsScene("Break", 2u),
                ),
                programScene = "Camera 1",
                previewScene = null,
                studioModeEnabled = false,
                transitions = listOf("Cut", "Fade", "Stinger"),
                currentTransition = "Fade",
                audioInputs = emptyList(),
            )
        )

        repo.setStudioModeEnabled(true)
        assertEquals(true, repo.state.first().studioModeEnabled)
        assertEquals("Camera 1", repo.state.first().previewScene)

        repo.setPreviewScene("Break")
        assertEquals("Break", repo.state.first().previewScene)
        assertEquals("Camera 1", repo.state.first().programScene)

        repo.setTransition("Cut")
        assertEquals("Cut", repo.state.first().currentTransition)

        repo.triggerTake()
        assertEquals("Break", repo.state.first().programScene)

        repo.setStudioModeEnabled(false)
        assertEquals(false, repo.state.first().studioModeEnabled)
        assertEquals(null, repo.state.first().previewScene)
    }

    @Test
    fun connectAndDisconnectUpdateConnectionStatus() = runTest {
        val repo = FakeObsRepository(
            ObsStateSnapshot(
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
            )
        )

        repo.connect("192.168.1.50", 4455, "secret")
        assertEquals(ConnectionStatus.CONNECTING, repo.state.first().status)
        assertEquals("192.168.1.50:4455", repo.state.first().hostDisplay)
        assertEquals(Triple("192.168.1.50", 4455, "secret"), repo.lastConnectArgs)

        repo.disconnect()
        assertEquals(ConnectionStatus.DISCONNECTED, repo.state.first().status)
    }

    @Test
    fun previewPollingAndFramesUpdateIndependently() = runTest {
        val repo = FakeObsRepository(
            ObsStateSnapshot(
                status = ConnectionStatus.CONNECTED,
                hostDisplay = "127.0.0.1:4455",
                errorMessage = null,
                scenes = listOf(ObsScene("Slides", 0u)),
                programScene = "Slides",
                previewScene = "Main Camera",
                studioModeEnabled = true,
                transitions = listOf("Cut", "Fade"),
                currentTransition = "Fade",
                audioInputs = emptyList(),
            )
        )

        repo.setPreviewPolling(enabled = true, intervalMs = 1000, width = 640, height = 360)
        assertEquals(true, repo.lastPreviewPollingConfig?.enabled)
        assertEquals(1000, repo.lastPreviewPollingConfig?.intervalMs)
        assertEquals(640, repo.lastPreviewPollingConfig?.width)
        assertEquals(360, repo.lastPreviewPollingConfig?.height)

        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xD9.toByte())
        repo.emitPreviewFrame(ObsPreviewFrame(PreviewTarget.PROGRAM, "Slides", jpeg))
        assertEquals("Slides", repo.previewFrames.first().programFrame?.sceneName)

        repo.setPreviewPolling(enabled = false, intervalMs = 1000, width = 640, height = 360)
        assertEquals(false, repo.lastPreviewPollingConfig?.enabled)
    }

    @Test
    fun audioMixerMuteVolumeAndMeterToggleUpdateRepositoryState() = runTest {
        val repo = FakeObsRepository(
            initialSnapshot = ObsStateSnapshot(
                status = ConnectionStatus.CONNECTED,
                hostDisplay = "127.0.0.1:4455",
                errorMessage = null,
                scenes = emptyList(),
                programScene = "Main",
                previewScene = null,
                studioModeEnabled = false,
                transitions = emptyList(),
                currentTransition = null,
                audioInputs = listOf(
                    ObsAudioInput(
                        name = "Mic/Aux",
                        volumeMul = 1.0f,
                        volumeDb = 0.0f,
                        muted = false,
                        isGlobal = true,
                        inProgramScene = false,
                    )
                ),
            ),
            initialMeters = mapOf(
                "Mic/Aux" to ObsAudioMeter(
                    name = "Mic/Aux",
                    levels = listOf(ObsMeterChannel(0.25f, 0.5f, 0.6f)),
                )
            ),
        )

        repo.setInputMuted("Mic/Aux", true)
        assertTrue(repo.state.first().audioInputs.first().muted)

        repo.setInputVolume("Mic/Aux", 0.5f)
        val updated = repo.state.first().audioInputs.first()
        assertEquals(0.125f, updated.volumeMul, 1e-5f)

        repo.setAudioMetersEnabled(true)
        assertTrue(repo.audioMetersEnabled)
        assertEquals(1, repo.audioMeters.first().size)

        repo.setAudioMetersEnabled(false)
        assertFalse(repo.audioMetersEnabled)
        assertTrue(repo.audioMeters.first().isEmpty())
    }
}
