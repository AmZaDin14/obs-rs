package id.my.amzadin14.obs.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import uniffi.obs_core.ConnectionStatus
import uniffi.obs_core.ObsController
import uniffi.obs_core.ObsEventListener
import uniffi.obs_core.ObsStateSnapshot
import uniffi.obs_core.ObsWsUri
import uniffi.obs_core.parseObswsUri as rustParseObswsUri

interface ObsRepository {
    val state: StateFlow<ObsStateSnapshot>
    fun connect(host: String, port: Int, password: String?)
    fun disconnect()
    fun setProgramScene(sceneName: String)
    fun setPreviewScene(sceneName: String)
    fun setStudioModeEnabled(enabled: Boolean)
    fun triggerTake()
    fun setTransition(transitionName: String)
    fun parseObswsUri(raw: String): Result<ObsWsUri>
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

    override fun parseObswsUri(raw: String): Result<ObsWsUri> =
        runCatching { rustParseObswsUri(raw) }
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
            )
        }
    }

    override fun setProgramScene(sceneName: String) {
        _state.update { it.copy(programScene = sceneName) }
    }

    override fun setPreviewScene(sceneName: String) {
        _state.update { it.copy(previewScene = sceneName) }
    }

    override fun setStudioModeEnabled(enabled: Boolean) {
        _state.update {
            it.copy(
                studioModeEnabled = enabled,
                previewScene = if (enabled) it.previewScene ?: it.programScene else null,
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
