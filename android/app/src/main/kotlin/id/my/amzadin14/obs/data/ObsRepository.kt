package id.my.amzadin14.obs.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import uniffi.obs_core.ConnectionStatus
import uniffi.obs_core.ObsAudioInput
import uniffi.obs_core.ObsAudioMeter
import uniffi.obs_core.ObsController
import uniffi.obs_core.ObsEventListener
import uniffi.obs_core.ObsMediaAction
import uniffi.obs_core.ObsPreviewFrame
import uniffi.obs_core.ObsScene
import uniffi.obs_core.ObsSceneItem
import uniffi.obs_core.ObsSceneItemKind
import uniffi.obs_core.ObsStateSnapshot
import uniffi.obs_core.ObsWsUri
import uniffi.obs_core.PreviewTarget
import uniffi.obs_core.parseObswsUri as rustParseObswsUri

data class PreviewFrames(
    val programFrame: ObsPreviewFrame? = null,
    val previewFrame: ObsPreviewFrame? = null,
)

data class PreviewPollingConfig(
    val enabled: Boolean,
    val intervalMs: Int,
    val width: Int,
    val height: Int,
)

interface ObsRepository {
    val state: StateFlow<ObsStateSnapshot>
    val previewFrames: StateFlow<PreviewFrames>
    val audioMeters: StateFlow<Map<String, ObsAudioMeter>>
    val sceneThumbnails: StateFlow<Map<String, ByteArray>>
    fun connect(host: String, port: Int, password: String?)
    fun disconnect()
    fun setProgramScene(sceneName: String)
    fun setPreviewScene(sceneName: String)
    fun setStudioModeEnabled(enabled: Boolean)
    fun triggerTake()
    fun setTransition(transitionName: String)
    fun setPreviewPolling(enabled: Boolean, intervalMs: Int, width: Int, height: Int)
    fun setSceneThumbnailsEnabled(enabled: Boolean)
    fun setSceneItemEnabled(sceneName: String, itemId: Long, enabled: Boolean)
    fun triggerMediaAction(inputName: String, action: ObsMediaAction)
    fun setInputMuted(inputName: String, muted: Boolean)
    fun setInputVolume(inputName: String, faderPos: Float)
    fun finishInputVolumeDrag(inputName: String)
    fun setAudioMetersEnabled(enabled: Boolean)
    fun setSceneCollection(name: String)
    fun parseObswsUri(raw: String): Result<ObsWsUri>
}

fun emptyObsStateSnapshot(
    status: ConnectionStatus = ConnectionStatus.DISCONNECTED,
    hostDisplay: String? = null,
    errorMessage: String? = null,
    scenes: List<ObsScene> = emptyList(),
    programScene: String? = null,
    previewScene: String? = null,
    studioModeEnabled: Boolean = false,
    transitions: List<String> = emptyList(),
    currentTransition: String? = null,
    activeEditScene: String? = null,
    sceneItems: List<ObsSceneItem> = emptyList(),
    audioInputs: List<ObsAudioInput> = emptyList(),
    sceneCollections: List<String> = emptyList(),
    currentSceneCollection: String? = null,
    programSlideshowInputs: List<String> = emptyList(),
    previewSlideshowInputs: List<String> = emptyList(),
): ObsStateSnapshot = ObsStateSnapshot(
    status = status,
    hostDisplay = hostDisplay,
    errorMessage = errorMessage,
    scenes = scenes,
    programScene = programScene,
    previewScene = previewScene,
    studioModeEnabled = studioModeEnabled,
    transitions = transitions,
    currentTransition = currentTransition,
    activeEditScene = activeEditScene,
    sceneItems = sceneItems,
    audioInputs = audioInputs,
    sceneCollections = sceneCollections,
    currentSceneCollection = currentSceneCollection,
    programSlideshowInputs = programSlideshowInputs,
    previewSlideshowInputs = previewSlideshowInputs,
)

internal fun reconcileSceneThumbnails(
    current: Map<String, ByteArray>,
    previousCollection: String?,
    snapshot: ObsStateSnapshot,
): Map<String, ByteArray> {
    if (snapshot.status != ConnectionStatus.CONNECTED) {
        return emptyMap()
    }
    if (previousCollection != null && snapshot.currentSceneCollection != previousCollection) {
        return emptyMap()
    }
    if (current.isEmpty()) return current
    val validScenes = snapshot.scenes.mapTo(HashSet()) { it.name }
    return if (current.keys.all { it in validScenes }) {
        current
    } else {
        current.filterKeys { it in validScenes }
    }
}

class RustObsRepository : ObsRepository {
    private val _state = MutableStateFlow(emptyObsStateSnapshot())
    override val state: StateFlow<ObsStateSnapshot> = _state.asStateFlow()

    private val _previewFrames = MutableStateFlow(PreviewFrames())
    override val previewFrames: StateFlow<PreviewFrames> = _previewFrames.asStateFlow()

    private val _audioMeters = MutableStateFlow<Map<String, ObsAudioMeter>>(emptyMap())
    override val audioMeters: StateFlow<Map<String, ObsAudioMeter>> = _audioMeters.asStateFlow()

    private val _sceneThumbnails = MutableStateFlow<Map<String, ByteArray>>(emptyMap())
    override val sceneThumbnails: StateFlow<Map<String, ByteArray>> = _sceneThumbnails.asStateFlow()

    private var lastSceneCollection: String? = null

    private val controller = ObsController(object : ObsEventListener {
        override fun onStateSnapshot(snapshot: ObsStateSnapshot) {
            val prevCollection = lastSceneCollection
            lastSceneCollection = if (snapshot.status == ConnectionStatus.CONNECTED) {
                snapshot.currentSceneCollection
            } else {
                null
            }
            _state.value = snapshot
            if (snapshot.status != ConnectionStatus.CONNECTED) {
                _previewFrames.value = PreviewFrames()
            } else if (!snapshot.studioModeEnabled) {
                _previewFrames.update { it.copy(previewFrame = null) }
            }
            _sceneThumbnails.update { current ->
                reconcileSceneThumbnails(current, prevCollection, snapshot)
            }
        }

        override fun onPreviewFrame(frame: ObsPreviewFrame) {
            _previewFrames.update { current ->
                when (frame.target) {
                    PreviewTarget.PROGRAM -> current.copy(programFrame = frame)
                    PreviewTarget.PREVIEW -> current.copy(previewFrame = frame)
                }
            }
        }

        override fun onAudioMeters(meters: List<ObsAudioMeter>) {
            _audioMeters.value = meters.associateBy { it.name }
        }

        override fun onSceneThumbnail(sceneName: String, jpegBytes: ByteArray) {
            _sceneThumbnails.update { it + (sceneName to jpegBytes) }
        }
    })

    override fun connect(host: String, port: Int, password: String?) {
        controller.connect(host, port.toUShort(), password)
    }

    override fun disconnect() {
        controller.disconnect()
        lastSceneCollection = null
        _previewFrames.value = PreviewFrames()
        _sceneThumbnails.value = emptyMap()
    }

    override fun setProgramScene(sceneName: String) {
        controller.setProgramScene(sceneName)
    }

    override fun setPreviewScene(sceneName: String) {
        controller.setPreviewScene(sceneName)
    }

    override fun setStudioModeEnabled(enabled: Boolean) {
        controller.setStudioModeEnabled(enabled)
    }

    override fun triggerTake() {
        controller.triggerTake()
    }

    override fun setTransition(transitionName: String) {
        controller.setTransition(transitionName)
    }

    override fun setPreviewPolling(enabled: Boolean, intervalMs: Int, width: Int, height: Int) {
        if (!enabled) {
            _previewFrames.value = PreviewFrames()
        }
        controller.setPreviewPolling(
            enabled = enabled,
            intervalMs = intervalMs.toUInt(),
            width = width.toUInt(),
            height = height.toUInt(),
        )
    }

    override fun setSceneThumbnailsEnabled(enabled: Boolean) {
        controller.setSceneThumbnailsEnabled(enabled)
    }

    override fun setSceneItemEnabled(sceneName: String, itemId: Long, enabled: Boolean) {
        controller.setSceneItemEnabled(sceneName, itemId, enabled)
    }

    override fun triggerMediaAction(inputName: String, action: ObsMediaAction) {
        controller.triggerMediaAction(inputName, action)
    }

    override fun setInputMuted(inputName: String, muted: Boolean) {
        controller.setInputMuted(inputName, muted)
    }

    override fun setInputVolume(inputName: String, faderPos: Float) {
        controller.setInputVolume(inputName, faderPos)
    }

    override fun finishInputVolumeDrag(inputName: String) {
        controller.finishInputVolumeDrag(inputName)
    }

    override fun setAudioMetersEnabled(enabled: Boolean) {
        controller.setAudioMetersEnabled(enabled)
        if (!enabled) {
            _audioMeters.value = emptyMap()
        }
    }

    override fun setSceneCollection(name: String) {
        controller.setSceneCollection(name)
    }

    override fun parseObswsUri(raw: String): Result<ObsWsUri> =
        runCatching { rustParseObswsUri(raw) }
}

class FakeObsRepository(
    initialSnapshot: ObsStateSnapshot,
    initialMeters: Map<String, ObsAudioMeter> = emptyMap(),
) : ObsRepository {
    private val _state = MutableStateFlow(initialSnapshot)
    override val state: StateFlow<ObsStateSnapshot> = _state.asStateFlow()

    private val _previewFrames = MutableStateFlow(PreviewFrames())
    override val previewFrames: StateFlow<PreviewFrames> = _previewFrames.asStateFlow()

    private val _audioMeters = MutableStateFlow(initialMeters)
    override val audioMeters: StateFlow<Map<String, ObsAudioMeter>> = _audioMeters.asStateFlow()

    private val _sceneThumbnails = MutableStateFlow<Map<String, ByteArray>>(emptyMap())
    override val sceneThumbnails: StateFlow<Map<String, ByteArray>> = _sceneThumbnails.asStateFlow()

    var lastConnectArgs: Triple<String, Int, String?>? = null
        private set
    var audioMetersEnabled: Boolean = false
        private set
    var sceneThumbnailsEnabled: Boolean = false
        private set

    var lastPreviewPollingConfig: PreviewPollingConfig? = null
        private set

    private val _recordedMediaActions = mutableListOf<Pair<String, ObsMediaAction>>()
    val recordedMediaActions: List<Pair<String, ObsMediaAction>>
        get() = _recordedMediaActions.toList()

    fun emitPreviewFrame(frame: ObsPreviewFrame) {
        _previewFrames.update { current ->
            when (frame.target) {
                PreviewTarget.PROGRAM -> current.copy(programFrame = frame)
                PreviewTarget.PREVIEW -> current.copy(previewFrame = frame)
            }
        }
    }

    fun emitSceneThumbnail(sceneName: String, jpegBytes: ByteArray) {
        _sceneThumbnails.update { it + (sceneName to jpegBytes) }
    }

    fun simulateSnapshot(snapshot: ObsStateSnapshot) {
        val prevCollection = _state.value.currentSceneCollection
        _state.value = snapshot
        _sceneThumbnails.update { current ->
            reconcileSceneThumbnails(current, prevCollection, snapshot)
        }
    }

    override fun connect(host: String, port: Int, password: String?) {
        lastConnectArgs = Triple(host, port, password)
        _state.update {
            it.copy(
                status = ConnectionStatus.CONNECTING,
                hostDisplay = "$host:$port",
                errorMessage = null,
            )
        }
    }

    override fun disconnect() {
        _state.update {
            it.copy(
                status = ConnectionStatus.DISCONNECTED,
                errorMessage = null,
                scenes = emptyList(),
                programScene = null,
                previewScene = null,
                studioModeEnabled = false,
                transitions = emptyList(),
                currentTransition = null,
                activeEditScene = null,
                sceneItems = emptyList(),
                audioInputs = emptyList(),
                sceneCollections = emptyList(),
                currentSceneCollection = null,
            )
        }
        _audioMeters.value = emptyMap()
        _sceneThumbnails.value = emptyMap()
    }

    override fun setProgramScene(sceneName: String) {
        _state.update {
            it.copy(
                programScene = sceneName,
                activeEditScene = if (it.studioModeEnabled) it.activeEditScene else sceneName,
            )
        }
    }

    override fun setPreviewScene(sceneName: String) {
        _state.update {
            it.copy(
                previewScene = sceneName,
                activeEditScene = if (it.studioModeEnabled) sceneName else it.activeEditScene,
            )
        }
    }

    override fun setStudioModeEnabled(enabled: Boolean) {
        _state.update {
            val nextPreview = if (enabled) it.previewScene ?: it.programScene else null
            it.copy(
                studioModeEnabled = enabled,
                previewScene = nextPreview,
                activeEditScene = if (enabled) nextPreview else it.programScene,
            )
        }
    }

    override fun triggerTake() {
        _state.update {
            it.copy(programScene = it.previewScene ?: it.programScene)
        }
    }

    override fun setTransition(transitionName: String) {
        _state.update { it.copy(currentTransition = transitionName) }
    }

    override fun setPreviewPolling(enabled: Boolean, intervalMs: Int, width: Int, height: Int) {
        lastPreviewPollingConfig = PreviewPollingConfig(enabled, intervalMs, width, height)
    }

    override fun setSceneThumbnailsEnabled(enabled: Boolean) {
        sceneThumbnailsEnabled = enabled
    }

    override fun setSceneItemEnabled(sceneName: String, itemId: Long, enabled: Boolean) {
        _state.update { current ->
            val updatedItems = current.sceneItems.map { item ->
                when {
                    current.activeEditScene == sceneName && item.id == itemId -> {
                        item.copy(enabled = enabled)
                    }
                    item.kind == ObsSceneItemKind.GROUP && item.sourceName == sceneName -> {
                        item.copy(
                            children = item.children.map { child ->
                                if (child.id == itemId) child.copy(enabled = enabled) else child
                            }
                        )
                    }
                    else -> item
                }
            }
            current.copy(sceneItems = updatedItems)
        }
    }

    override fun triggerMediaAction(inputName: String, action: ObsMediaAction) {
        _recordedMediaActions.add(inputName to action)
    }

    override fun setInputMuted(inputName: String, muted: Boolean) {
        _state.update { snap ->
            snap.copy(
                audioInputs = snap.audioInputs.map { inp ->
                    if (inp.name == inputName) inp.copy(muted = muted) else inp
                }
            )
        }
    }

    override fun setInputVolume(inputName: String, faderPos: Float) {
        val mul = ObsAudioMath.faderPosToMul(faderPos)
        val db = ObsAudioMath.mulToDb(mul)
        _state.update { snap ->
            snap.copy(
                audioInputs = snap.audioInputs.map { inp ->
                    if (inp.name == inputName) inp.copy(volumeMul = mul, volumeDb = db) else inp
                }
            )
        }
    }

    override fun finishInputVolumeDrag(inputName: String) {
        // No-op in fake
    }

    override fun setAudioMetersEnabled(enabled: Boolean) {
        audioMetersEnabled = enabled
        if (!enabled) {
            _audioMeters.value = emptyMap()
        }
    }

    override fun setSceneCollection(name: String) {
        val prevCollection = _state.value.currentSceneCollection
        _state.update { it.copy(currentSceneCollection = name) }
        _sceneThumbnails.update { current ->
            reconcileSceneThumbnails(current, prevCollection, _state.value)
        }
    }

    override fun parseObswsUri(raw: String): Result<ObsWsUri> {
        val trimmed = raw.trim()
        if (!trimmed.startsWith("obsws://", ignoreCase = true)) {
            return Result.failure(IllegalArgumentException("Invalid scheme"))
        }
        val rest = trimmed.substring(8)
        val slash = rest.indexOf('/')
        val authority = if (slash >= 0) rest.take(slash) else rest
        val pw = if (slash >= 0) rest.substring(slash + 1).ifEmpty { null } else null
        val colon = authority.lastIndexOf(':')
        val host = if (colon >= 0) authority.take(colon) else authority
        val port = if (colon >= 0) authority.substring(colon + 1).toIntOrNull() ?: return Result.failure(IllegalArgumentException("Invalid port")) else 4455
        if (host.isBlank()) return Result.failure(IllegalArgumentException("Invalid host"))
        return Result.success(ObsWsUri(host = host, port = port.toUShort(), password = pw))
    }
}
