package id.my.amzadin14.obs

import android.app.Application
import id.my.amzadin14.obs.data.ObsRepository
import id.my.amzadin14.obs.data.RustObsRepository

class ObsApplication : Application() {
    val repository: ObsRepository by lazy { RustObsRepository() }
}
