package io.github.shekhmuhsen.opendashcam.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.Uri
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.shekhmuhsen.opendashcam.auto.Update
import io.github.shekhmuhsen.opendashcam.auto.VoiceCommands
import io.github.shekhmuhsen.opendashcam.core.GeoPos
import io.github.shekhmuhsen.opendashcam.data.Clip
import io.github.shekhmuhsen.opendashcam.data.ClipStore
import io.github.shekhmuhsen.opendashcam.data.Settings
import io.github.shekhmuhsen.opendashcam.data.Trip
import io.github.shekhmuhsen.opendashcam.data.TripDao
import io.github.shekhmuhsen.opendashcam.engine.CameraHub
import io.github.shekhmuhsen.opendashcam.engine.GlEngine
import io.github.shekhmuhsen.opendashcam.nav.Navigator
import io.github.shekhmuhsen.opendashcam.nav.Place
import io.github.shekhmuhsen.opendashcam.nav.PlaceSearch
import io.github.shekhmuhsen.opendashcam.nav.RouteData
import io.github.shekhmuhsen.opendashcam.service.TripBus
import io.github.shekhmuhsen.opendashcam.tr
import io.github.shekhmuhsen.opendashcam.vlog.Exporter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

data class TripRow(val trip: Trip, val clips: List<Clip>)

@HiltViewModel
class MainViewModel @Inject constructor(
    @ApplicationContext private val context: Context, val settings: Settings, val dao: TripDao, val store: ClipStore, val engine: GlEngine,
    val camera: CameraHub, val navigator: Navigator, private val search: PlaceSearch, val routeData: RouteData, val voice: VoiceCommands, val exporter: Exporter,
) : ViewModel() {
    val trips = combine(dao.trips(), dao.allClips()) { t, c ->
        val byTrip = c.groupBy { it.tripId }
        t.map { TripRow(it, byTrip[it.id].orEmpty()) }.filter { it.clips.isNotEmpty() }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val results = MutableStateFlow<List<Place>>(emptyList())
    /** Text of the running job, or its result. */
    val job = MutableStateFlow("")
    val exported = MutableStateFlow<Uri?>(null)
    val update = MutableStateFlow<Update?>(null)
    private var searching: Job? = null
    private var working: Job? = null

    fun find(text: String) {
        searching?.cancel()
        searching = viewModelScope.launch { delay(350); results.value = search.find(text) }
    }

    @SuppressLint("MissingPermission")
    fun position(): GeoPos? {
        TripBus.ui.value.position?.let { return it }
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) return null
        val lm = context.getSystemService(LocationManager::class.java)
        return lm.allProviders.mapNotNull { lm.getLastKnownLocation(it) }.maxByOrNull { it.time }?.let { GeoPos(it.latitude, it.longitude) }
    }

    fun go(place: Place) {
        val from = position()
        if (from == null) navigator.status.value = tr("Waiting for your position. Go outside and try again.", "আপনার অবস্থান পাওয়া যায়নি। খোলা জায়গায় আবার চেষ্টা করুন।")
        else navigator.go(from, place)
    }

    fun work(name: String, block: suspend ((String) -> Unit) -> Uri?) {
        if (working?.isActive == true) return
        exported.value = null
        working = viewModelScope.launch {
            job.value = name
            try {
                exported.value = block { job.value = "$name  $it" }
                job.value = "$name: ${tr("done", "শেষ")}"
            } catch (e: CancellationException) { job.value = ""; throw e } catch (e: Exception) {
                Log.e("OpenDashCam", "$name failed", e)
                job.value = "$name: ${tr("failed", "ব্যর্থ")}. ${e.message.orEmpty()}"
            }
        }
    }

    fun cancelWork() { working?.cancel() }
}
