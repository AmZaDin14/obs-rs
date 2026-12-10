package id.my.amzadin14.obs

import android.app.Application
import id.my.amzadin14.obs.data.AndroidKeystoreCipher
import id.my.amzadin14.obs.data.AppSettingsStore
import id.my.amzadin14.obs.data.HostStore
import id.my.amzadin14.obs.data.ObsRepository
import id.my.amzadin14.obs.data.RustObsRepository
import java.io.File

class ObsApplication : Application() {
    val repository: ObsRepository by lazy { RustObsRepository() }
    val hostStore: HostStore by lazy {
        HostStore(
            storageFile = File(filesDir, "hosts.json"),
            cipher = AndroidKeystoreCipher(),
        )
    }
    val settingsStore: AppSettingsStore by lazy {
        AppSettingsStore(storageFile = File(filesDir, "settings.json"))
    }
}
