package id.my.amzadin14.obs.ui

import id.my.amzadin14.obs.data.PreviewFrames
import id.my.amzadin14.obs.data.emptyObsStateSnapshot
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNull
import org.junit.Test
import uniffi.obs_core.ConnectionStatus
import uniffi.obs_core.ObsPreviewFrame
import uniffi.obs_core.PreviewTarget

class SceneThumbnailSelectionTest {
    @Test
    fun prefersLiveProgramAndPreviewFramesOverCachedThumbnails() {
        val liveProgram = byteArrayOf(1, 2, 3)
        val livePreview = byteArrayOf(4, 5, 6)
        val cachedProgram = byteArrayOf(7, 8, 9)
        val cachedPreview = byteArrayOf(10, 11, 12)
        val cachedOther = byteArrayOf(13, 14, 15)

        val state = emptyObsStateSnapshot(
            status = ConnectionStatus.CONNECTED,
            programScene = "Slides",
            previewScene = "Main Camera",
            studioModeEnabled = true,
        )
        val previewFrames = PreviewFrames(
            programFrame = ObsPreviewFrame(PreviewTarget.PROGRAM, "Slides", liveProgram),
            previewFrame = ObsPreviewFrame(PreviewTarget.PREVIEW, "Main Camera", livePreview),
        )
        val cached = mapOf(
            "Slides" to cachedProgram,
            "Main Camera" to cachedPreview,
            "Break" to cachedOther,
        )

        assertArrayEquals(
            liveProgram,
            resolveSceneTileThumbnailBytes("Slides", state, previewFrames, cached),
        )
        assertArrayEquals(
            livePreview,
            resolveSceneTileThumbnailBytes("Main Camera", state, previewFrames, cached),
        )
        assertArrayEquals(
            cachedOther,
            resolveSceneTileThumbnailBytes("Break", state, previewFrames, cached),
        )
        assertNull(
            resolveSceneTileThumbnailBytes("Uncached", state, previewFrames, cached),
        )
    }

    @Test
    fun ignoresStaleLivePreviewFrameForDifferentSceneAndNonStudioPreview() {
        val staleLive = byteArrayOf(1, 2, 3)
        val cachedSlides = byteArrayOf(7, 8, 9)

        val state = emptyObsStateSnapshot(
            status = ConnectionStatus.CONNECTED,
            programScene = "Slides",
            previewScene = "Main Camera",
            studioModeEnabled = false,
        )
        val previewFrames = PreviewFrames(
            programFrame = ObsPreviewFrame(PreviewTarget.PROGRAM, "Old Scene", staleLive),
            previewFrame = ObsPreviewFrame(PreviewTarget.PREVIEW, "Main Camera", staleLive),
        )
        val cached = mapOf("Slides" to cachedSlides)

        assertArrayEquals(
            cachedSlides,
            resolveSceneTileThumbnailBytes("Slides", state, previewFrames, cached),
        )
        assertNull(
            resolveSceneTileThumbnailBytes("Main Camera", state, previewFrames, cached),
        )
    }

    @Test
    fun fallsBackToCachedThumbnailsWhenLivePreviewIsInactive() {
        val staleProgram = byteArrayOf(1, 2, 3)
        val stalePreview = byteArrayOf(4, 5, 6)
        val cachedSlides = byteArrayOf(7, 8, 9)
        val cachedCamera = byteArrayOf(10, 11, 12)

        val state = emptyObsStateSnapshot(
            status = ConnectionStatus.CONNECTED,
            programScene = "Slides",
            previewScene = "Main Camera",
            studioModeEnabled = true,
        )
        val previewFrames = PreviewFrames(
            programFrame = ObsPreviewFrame(PreviewTarget.PROGRAM, "Slides", staleProgram),
            previewFrame = ObsPreviewFrame(PreviewTarget.PREVIEW, "Main Camera", stalePreview),
        )
        val cached = mapOf(
            "Slides" to cachedSlides,
            "Main Camera" to cachedCamera,
        )

        assertArrayEquals(
            cachedSlides,
            resolveSceneTileThumbnailBytes(
                sceneName = "Slides",
                state = state,
                previewFrames = previewFrames,
                sceneThumbnails = cached,
                livePreviewActive = false,
            ),
        )
        assertArrayEquals(
            cachedCamera,
            resolveSceneTileThumbnailBytes(
                sceneName = "Main Camera",
                state = state,
                previewFrames = previewFrames,
                sceneThumbnails = cached,
                livePreviewActive = false,
            ),
        )
    }
}
