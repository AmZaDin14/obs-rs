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
import uniffi.obs_core.ObsMediaAction
import uniffi.obs_core.ObsMeterChannel
import uniffi.obs_core.ObsPreviewFrame
import uniffi.obs_core.ObsScene
import uniffi.obs_core.ObsSceneItem
import uniffi.obs_core.ObsSceneItemKind
import uniffi.obs_core.PreviewTarget

class FakeObsRepositoryTest {
    @Test
    fun setProgramSceneUpdatesStateSnapshot() = runTest {
        val repo = FakeObsRepository(
            emptyObsStateSnapshot(
                status = ConnectionStatus.CONNECTED,
                hostDisplay = "127.0.0.1:4455",
                scenes = listOf(
                    ObsScene("Camera 1", 0u),
                    ObsScene("Slides", 1u),
                ),
                programScene = "Camera 1",
                transitions = listOf("Cut", "Fade"),
                currentTransition = "Fade",
                activeEditScene = "Camera 1",
            )
        )

        repo.setProgramScene("Slides")

        assertEquals("Slides", repo.state.first().programScene)
    }

    @Test
    fun studioModePreviewTakeAndTransitionUpdateState() = runTest {
        val repo = FakeObsRepository(
            emptyObsStateSnapshot(
                status = ConnectionStatus.CONNECTED,
                hostDisplay = "127.0.0.1:4455",
                scenes = listOf(
                    ObsScene("Camera 1", 0u),
                    ObsScene("Slides", 1u),
                    ObsScene("Break", 2u),
                ),
                programScene = "Camera 1",
                transitions = listOf("Cut", "Fade", "Stinger"),
                currentTransition = "Fade",
                activeEditScene = "Camera 1",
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
        val repo = FakeObsRepository(emptyObsStateSnapshot())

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
            emptyObsStateSnapshot(
                status = ConnectionStatus.CONNECTED,
                hostDisplay = "127.0.0.1:4455",
                scenes = listOf(ObsScene("Slides", 0u)),
                programScene = "Slides",
                previewScene = "Main Camera",
                studioModeEnabled = true,
                transitions = listOf("Cut", "Fade"),
                currentTransition = "Fade",
                activeEditScene = "Main Camera",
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
    fun setSceneItemEnabledUpdatesTopLevelAndGroupChild() = runTest {
        val repo = FakeObsRepository(
            emptyObsStateSnapshot(
                status = ConnectionStatus.CONNECTED,
                hostDisplay = "127.0.0.1:4455",
                scenes = listOf(ObsScene("Slides", 0u)),
                programScene = "Slides",
                transitions = listOf("Fade"),
                currentTransition = "Fade",
                activeEditScene = "Slides",
                sceneItems = listOf(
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
                                enabled = false,
                                children = emptyList(),
                            ),
                        ),
                    ),
                ),
            )
        )

        repo.setSceneItemEnabled("Slides", 1L, false)
        assertEquals(false, repo.state.first().sceneItems[0].enabled)

        repo.setSceneItemEnabled("Lower Thirds", 101L, true)
        assertEquals(true, repo.state.first().sceneItems[1].children[0].enabled)
    }

    @Test
    fun audioMixerMuteVolumeAndMeterToggleUpdateRepositoryState() = runTest {
        val repo = FakeObsRepository(
            initialSnapshot = emptyObsStateSnapshot(
                status = ConnectionStatus.CONNECTED,
                hostDisplay = "127.0.0.1:4455",
                programScene = "Main",
                activeEditScene = "Main",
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

    @Test
    fun triggerMediaActionRecordsDispatches() = runTest {
        val repo = FakeObsRepository(
            initialSnapshot = emptyObsStateSnapshot(
                status = ConnectionStatus.CONNECTED,
                hostDisplay = "127.0.0.1:4455",
                programScene = "Slides",
                activeEditScene = "Slides",
            )
        )

        repo.triggerMediaAction("Deck 1", ObsMediaAction.PREVIOUS)
        repo.triggerMediaAction("Deck 1", ObsMediaAction.NEXT)
        repo.triggerMediaAction("Deck 1", ObsMediaAction.RESTART)

        assertEquals(
            listOf(
                "Deck 1" to ObsMediaAction.PREVIOUS,
                "Deck 1" to ObsMediaAction.NEXT,
                "Deck 1" to ObsMediaAction.RESTART,
            ),
            repo.recordedMediaActions,
        )
    }

    @Test
    fun sceneThumbnailsLifecycleTracksUpdatesPruningCollectionSwitchAndDisconnect() = runTest {
        val repo = FakeObsRepository(
            initialSnapshot = emptyObsStateSnapshot(
                status = ConnectionStatus.CONNECTED,
                hostDisplay = "127.0.0.1:4455",
                scenes = listOf(ObsScene("Slides", 0u), ObsScene("Camera", 1u)),
                programScene = "Slides",
                currentSceneCollection = "Main",
            )
        )

        repo.setSceneThumbnailsEnabled(true)
        assertTrue(repo.sceneThumbnailsEnabled)

        val slidesBytes = byteArrayOf(1, 2, 3)
        val cameraBytes = byteArrayOf(4, 5, 6)
        repo.emitSceneThumbnail("Slides", slidesBytes)
        repo.emitSceneThumbnail("Camera", cameraBytes)
        assertEquals(setOf("Slides", "Camera"), repo.sceneThumbnails.first().keys)

        // Removing a scene from the snapshot prunes its cached thumbnail
        repo.simulateSnapshot(
            repo.state.first().copy(scenes = listOf(ObsScene("Slides", 0u)))
        )
        assertEquals(setOf("Slides"), repo.sceneThumbnails.first().keys)

        // Switching scene collection clears cached thumbnails
        repo.setSceneCollection("Backup")
        assertTrue(repo.sceneThumbnails.first().isEmpty())

        // Disconnect clears cached thumbnails
        repo.emitSceneThumbnail("Slides", slidesBytes)
        assertEquals(1, repo.sceneThumbnails.first().size)
        repo.disconnect()
        assertTrue(repo.sceneThumbnails.first().isEmpty())

        repo.setSceneThumbnailsEnabled(false)
        assertFalse(repo.sceneThumbnailsEnabled)
    }
}
