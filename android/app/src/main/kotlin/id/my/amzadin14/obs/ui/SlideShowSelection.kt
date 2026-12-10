package id.my.amzadin14.obs.ui

import uniffi.obs_core.ConnectionStatus
import uniffi.obs_core.ObsStateSnapshot

internal enum class SlideShowTargetSource {
    Program,
    Preview,
}

internal data class StickySlideBarTarget(
    val inputs: List<String>,
    val selectedInput: String,
    val source: SlideShowTargetSource,
)

internal fun resolveStickySlideBarTarget(
    state: ObsStateSnapshot,
    selectedInputName: String?,
): StickySlideBarTarget? {
    if (state.status != ConnectionStatus.CONNECTED) {
        return null
    }
    val (inputs, source) = when {
        state.programSlideshowInputs.isNotEmpty() ->
            state.programSlideshowInputs to SlideShowTargetSource.Program
        state.studioModeEnabled && state.previewSlideshowInputs.isNotEmpty() ->
            state.previewSlideshowInputs to SlideShowTargetSource.Preview
        else -> return null
    }
    val selected = if (selectedInputName != null && selectedInputName in inputs) {
        selectedInputName
    } else {
        inputs.first()
    }
    return StickySlideBarTarget(
        inputs = inputs,
        selectedInput = selected,
        source = source,
    )
}
