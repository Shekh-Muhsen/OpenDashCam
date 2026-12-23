package io.github.shekhmuhsen.opendashcam

import android.app.Application
import dagger.hilt.android.HiltAndroidApp
import io.github.shekhmuhsen.opendashcam.auto.Jobs
import io.github.shekhmuhsen.opendashcam.data.ClipStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import org.maplibre.android.MapLibre
import org.maplibre.android.module.http.HttpRequestUtil
import javax.inject.Inject

@HiltAndroidApp
class App : Application() {
    @Inject lateinit var clips: ClipStore

    override fun onCreate() {
        super.onCreate()
        MapLibre.getInstance(this)
        HttpRequestUtil.setOkHttpClient(OkHttpClient.Builder().addInterceptor {
            it.proceed(it.request().newBuilder().header("User-Agent", USER_AGENT).build())
        }.build())
        CoroutineScope(Dispatchers.IO).launch { clips.recover() }
        Jobs.schedule(this)
    }

    companion object { const val USER_AGENT = "OpenDashCam-Android" }
}

/** Short bilingual texts kept next to their use. */
object Lang { @Volatile var bangla = false }

fun tr(en: String, bn: String) = if (Lang.bangla) bn else en
