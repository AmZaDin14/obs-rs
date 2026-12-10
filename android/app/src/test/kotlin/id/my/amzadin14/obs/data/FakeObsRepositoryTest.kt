package id.my.amzadin14.obs.data

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import uniffi.obs_core.ConnectionStatus
import uniffi.obs_core.ObsScene
import uniffi.obs_core.ObsStateSnapshot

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
            )
        )

        repo.connect("192.168.1.50", 4455, "secret")
        assertEquals(ConnectionStatus.CONNECTING, repo.state.first().status)
        assertEquals("192.168.1.50:4455", repo.state.first().hostDisplay)
        assertEquals(Triple("192.168.1.50", 4455, "secret"), repo.lastConnectArgs)

        repo.disconnect()
        assertEquals(ConnectionStatus.DISCONNECTED, repo.state.first().status)
    }
}
