package id.my.amzadin14.obs.ui

import id.my.amzadin14.obs.data.PreviewFrames
import uniffi.obs_core.ObsStateSnapshot

/**
 * Resolves the JPEG bytes to display for a Scene tile:
 * prefers the live Program/Preview frame when [livePreviewActive] is true and matching,
 * then cached Scene thumbnail, else null.
 */
internal fun resolveSceneTileThumbnailBytes(
    sceneName: String,
    state: ObsStateSnapshot,
    previewFrames: PreviewFrames,
    sceneThumbnails: Map<String, ByteArray>,
    livePreviewActive: Boolean = true,
): ByteArray? {
    if (livePreviewActive) {
        if (sceneName == state.programScene && previewFrames.programFrame?.sceneName == sceneName) {
            return previewFrames.programFrame.jpegBytes
        }
        if (state.studioModeEnabled &&
            sceneName == state.previewScene &&
            previewFrames.previewFrame?.sceneName == sceneName
        ) {
            return previewFrames.previewFrame.jpegBytes
        }
    }
    return sceneThumbnails[sceneName]
}
