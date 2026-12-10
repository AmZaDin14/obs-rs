package id.my.amzadin14.obs.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import uniffi.obs_core.ConnectionStatus
import uniffi.obs_core.ObsController
import uniffi.obs_core.ObsEventListener
import uniffi.obs_core.ObsSceneItemKind
import uniffi.obs_core.ObsStateSnapshot

interface ObsRepository {
    val state: StateFlow<ObsStateSnapshot>
    fun connect(host: String, port: Int, password: String?)
    fun disconnect()
    fun setProgramScene(sceneName: String)
    fun setPreviewScene(sceneName: String)
    fun setStudioModeEnabled(enabled: Boolean)
    fun triggerTake()
    fun setTransition(transitionName: String)
    fun setSceneItemEnabled(sceneName: String, itemId: Long, enabled: Boolean)
}

class RustObsRepository : ObsRepository {
    private val _state = MutableStateFlow(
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
            activeEditScene = null,
            sceneItems = emptyList(),
        )
    )
    override val state: StateFlow<ObsStateSnapshot> = _state.asStateFlow()

    private val controller = ObsController(object : ObsEventListener {
        override fun onStateSnapshot(snapshot: ObsStateSnapshot) {
            _state.value = snapshot
        }
    })

    override fun connect(host: String, port: Int, password: String?) {
        controller.connect(host, port.toUShort(), password)
    }

    override fun disconnect() {
        controller.disconnect()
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

    override fun setSceneItemEnabled(sceneName: String, itemId: Long, enabled: Boolean) {
        controller.setSceneItemEnabled(sceneName, itemId, enabled)
    }
}

class FakeObsRepository(
    initialSnapshot: ObsStateSnapshot,
) : ObsRepository {
    private val _state = MutableStateFlow(initialSnapshot)
    override val state: StateFlow<ObsStateSnapshot> = _state.asStateFlow()

    var lastConnectArgs: Triple<String, Int, String?>? = null
        private set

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
            )
        }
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
}
