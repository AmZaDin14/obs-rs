package id.my.amzadin14.obs.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

@Serializable
enum class PreviewFps(val intervalMs: Int, val label: String) {
    FPS_0_5(2000, "0.5 fps"),
    FPS_1(1000, "1 fps"),
    FPS_2(500, "2 fps"),
}

@Serializable
enum class PreviewResolution(val width: Int, val height: Int, val label: String) {
    LOW_480X270(480, 270, "480×270"),
    MEDIUM_640X360(640, 360, "640×360"),
    HIGH_960X540(960, 540, "960×540"),
}

@Serializable
enum class ThemeOverride(val label: String) {
    SYSTEM("System"),
    DARK("Dark"),
    LIGHT("Light"),
}

@Serializable
data class AppSettings(
    val previewFps: PreviewFps = PreviewFps.FPS_1,
    val previewResolution: PreviewResolution = PreviewResolution.MEDIUM_640X360,
    val autoKeepAwake: Boolean = true,
    val themeOverride: ThemeOverride = ThemeOverride.SYSTEM,
)

class AppSettingsStore(private val storageFile: File) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; prettyPrint = false }
    private val _settings = MutableStateFlow(loadFromDisk())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    @Synchronized
    fun update(transform: (AppSettings) -> AppSettings) {
        val next = transform(_settings.value)
        _settings.value = next
        saveToDisk(next)
    }

    private fun loadFromDisk(): AppSettings {
        if (!storageFile.exists()) return AppSettings()
        val raw = runCatching { storageFile.readText() }.getOrNull()?.takeIf { it.isNotBlank() }
            ?: return AppSettings()
        return runCatching { json.decodeFromString<AppSettings>(raw) }.getOrDefault(AppSettings())
    }

    private fun saveToDisk(settings: AppSettings) {
        storageFile.parentFile?.mkdirs()
        storageFile.writeText(json.encodeToString(settings))
    }
}
