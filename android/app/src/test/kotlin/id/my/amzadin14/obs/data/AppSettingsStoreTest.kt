package id.my.amzadin14.obs.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class AppSettingsStoreTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun defaultsAreInitializedWhenStorageFileMissing() {
        val file = File(tempFolder.root, "settings.json")
        val store = AppSettingsStore(file)

        assertEquals(PreviewFps.FPS_1, store.settings.value.previewFps)
        assertEquals(PreviewResolution.MEDIUM_640X360, store.settings.value.previewResolution)
        assertTrue(store.settings.value.autoKeepAwake)
        assertEquals(ThemeOverride.SYSTEM, store.settings.value.themeOverride)
    }

    @Test
    fun updatesPersistAcrossStoreReload() {
        val file = File(tempFolder.root, "settings.json")
        val store = AppSettingsStore(file)

        store.update {
            it.copy(
                previewFps = PreviewFps.FPS_2,
                previewResolution = PreviewResolution.HIGH_960X540,
                autoKeepAwake = false,
                themeOverride = ThemeOverride.DARK,
            )
        }

        val reloaded = AppSettingsStore(file)
        assertEquals(PreviewFps.FPS_2, reloaded.settings.value.previewFps)
        assertEquals(PreviewResolution.HIGH_960X540, reloaded.settings.value.previewResolution)
        assertFalse(reloaded.settings.value.autoKeepAwake)
        assertEquals(ThemeOverride.DARK, reloaded.settings.value.themeOverride)
    }

    @Test
    fun corruptJsonFallsBackToDefaults() {
        val file = File(tempFolder.root, "settings.json").apply {
            writeText("{not valid json")
        }
        val store = AppSettingsStore(file)

        assertEquals(AppSettings(), store.settings.value)
    }
}
