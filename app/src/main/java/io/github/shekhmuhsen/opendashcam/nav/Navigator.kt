package io.github.shekhmuhsen.opendashcam.nav

import android.content.Context
import android.speech.tts.TextToSpeech
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.shekhmuhsen.opendashcam.core.GeoPos
import io.github.shekhmuhsen.opendashcam.core.NavInfo
import io.github.shekhmuhsen.opendashcam.core.Route
import io.github.shekhmuhsen.opendashcam.core.RouteFollower
import io.github.shekhmuhsen.opendashcam.core.TurnAnnouncer
import io.github.shekhmuhsen.opendashcam.data.K
import io.github.shekhmuhsen.opendashcam.data.Settings
import io.github.shekhmuhsen.opendashcam.tr
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class Speaker @Inject constructor(@ApplicationContext private val context: Context, private val settings: Settings) {
    private var ready = false
    private var tts: TextToSpeech? = null
    private var pending: String? = null

    fun say(text: String) {
        val t = tts
        if (t == null) { pending = text; tts = TextToSpeech(context) { ready = it == TextToSpeech.SUCCESS; pending?.let(::say); pending = null }; return }
        if (!ready) { pending = text; return }
        val wanted = if (settings.bangla) Locale.forLanguageTag("bn-BD") else Locale.US
        if (t.isLanguageAvailable(wanted) >= TextToSpeech.LANG_AVAILABLE) t.language = wanted
        t.speak(text, TextToSpeech.QUEUE_ADD, null, text)
    }

    /** False when the phone has no Bangla voice installed. */
    fun hasBangla() = tts?.let { it.isLanguageAvailable(Locale.forLanguageTag("bn-BD")) >= TextToSpeech.LANG_AVAILABLE } ?: true
}

/** Guides along a route. Any failure here only affects guidance, never the recording. */
@Singleton
class Navigator @Inject constructor(private val engine: RouteEngine, private val settings: Settings, private val speaker: Speaker) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val route = MutableStateFlow<Route?>(null)
    val status = MutableStateFlow("")
    val missing = MutableStateFlow<List<String>>(emptyList())
    var destination: Place? = null
        private set
    private var follower: RouteFollower? = null
    private var announcer = TurnAnnouncer(false)
    private var job: Job? = null
    private var retryAt = 0L

    fun go(from: GeoPos, to: Place, heading: Float? = null) {
        destination = to
        job?.cancel()
        status.value = tr("Finding route", "পথ খোঁজা হচ্ছে")
        job = scope.launch {
            try {
                val r = engine.route(from, to.pos, settings[K.motorcycle], heading)
                follower = RouteFollower(r); announcer = TurnAnnouncer(settings.bangla)
                route.value = r; status.value = ""; missing.value = emptyList()
            } catch (e: CancellationException) { throw e } catch (e: MissingRouteData) {
                missing.value = e.tiles
                status.value = tr("Download offline routing data first", "আগে অফলাইন পথের ডেটা ডাউনলোড করুন")
            } catch (e: Throwable) {
                Log.w("OpenDashCam", "Routing failed", e)
                status.value = tr("No route found", "পথ পাওয়া যায়নি")
            }
        }
    }

    fun stop() { job?.cancel(); route.value = null; follower = null; destination = null; status.value = "" }

    fun update(p: GeoPos, mps: Double, heading: Float?): NavInfo? {
        val f = follower ?: return null
        val info = f.update(p)
        if (info.arrived) {
            if (settings[K.voiceDirections]) speaker.say(tr("You have arrived", "আপনি পৌঁছে গেছেন"))
            stop(); return null
        }
        val now = System.currentTimeMillis()
        if (info.offRoute && job?.isActive != true && now > retryAt) {
            retryAt = now + 8_000
            destination?.let { go(p, it, heading?.takeIf { mps > 3 }) }
        } else if (settings[K.voiceDirections]) announcer.next(info, mps)?.let(speaker::say)
        return info
    }
}
