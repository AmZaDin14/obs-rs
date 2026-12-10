package id.my.amzadin14.obs.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import uniffi.obs_core.ConnectionStatus
import uniffi.obs_core.ObsStateSnapshot

class SlideShowSelectionTest {
    private fun snapshot(
        status: ConnectionStatus = ConnectionStatus.CONNECTED,
        studioModeEnabled: Boolean = false,
        programSlideshowInputs: List<String> = emptyList(),
        previewSlideshowInputs: List<String> = emptyList(),
    ) = ObsStateSnapshot(
        status = status,
        hostDisplay = "127.0.0.1:4455",
        errorMessage = null,
        scenes = emptyList(),
        programScene = "Program",
        previewScene = if (studioModeEnabled) "Preview" else null,
        studioModeEnabled = studioModeEnabled,
        transitions = emptyList(),
        currentTransition = null,
        activeEditScene = "Program",
        sceneItems = emptyList(),
        audioInputs = emptyList(),
        sceneCollections = emptyList(),
        currentSceneCollection = null,
        programSlideshowInputs = programSlideshowInputs,
        previewSlideshowInputs = previewSlideshowInputs,
    )

    @Test
    fun returnsNullWhenDisconnectedOrNoVisibleSlideshows() {
        assertNull(
            resolveStickySlideBarTarget(
                snapshot(
                    status = ConnectionStatus.DISCONNECTED,
                    programSlideshowInputs = listOf("Deck 1"),
                ),
                selectedInputName = null,
            ),
        )
        assertNull(resolveStickySlideBarTarget(snapshot(), selectedInputName = null))
    }

    @Test
    fun prefersProgramSceneOverPreviewSceneInStudioMode() {
        val target = resolveStickySlideBarTarget(
            snapshot(
                studioModeEnabled = true,
                programSlideshowInputs = listOf("Main Deck", "Backup Deck"),
                previewSlideshowInputs = listOf("Preview Deck"),
            ),
            selectedInputName = null,
        )

        assertEquals(
            StickySlideBarTarget(
                inputs = listOf("Main Deck", "Backup Deck"),
                selectedInput = "Main Deck",
                source = SlideShowTargetSource.Program,
            ),
            target,
        )
    }

    @Test
    fun fallsBackToPreviewSceneOnlyWhenStudioModeEnabledAndProgramEmpty() {
        val previewFallback = resolveStickySlideBarTarget(
            snapshot(
                studioModeEnabled = true,
                programSlideshowInputs = emptyList(),
                previewSlideshowInputs = listOf("Preview Deck"),
            ),
            selectedInputName = null,
        )
        assertEquals(
            StickySlideBarTarget(
                inputs = listOf("Preview Deck"),
                selectedInput = "Preview Deck",
                source = SlideShowTargetSource.Preview,
            ),
            previewFallback,
        )

        val nonStudioNoFallback = resolveStickySlideBarTarget(
            snapshot(
                studioModeEnabled = false,
                programSlideshowInputs = emptyList(),
                previewSlideshowInputs = listOf("Preview Deck"),
            ),
            selectedInputName = null,
        )
        assertNull(nonStudioNoFallback)
    }

    @Test
    fun preservesSelectedInputWhileAvailableAndResetsWhenRemoved() {
        val preserved = resolveStickySlideBarTarget(
            snapshot(programSlideshowInputs = listOf("Deck A", "Deck B")),
            selectedInputName = "Deck B",
        )
        assertEquals("Deck B", preserved?.selectedInput)

        val reset = resolveStickySlideBarTarget(
            snapshot(programSlideshowInputs = listOf("Deck A", "Deck C")),
            selectedInputName = "Deck B",
        )
        assertEquals("Deck A", reset?.selectedInput)
    }
}
