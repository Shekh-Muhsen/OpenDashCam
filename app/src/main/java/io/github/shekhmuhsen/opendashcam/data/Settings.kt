package io.github.shekhmuhsen.opendashcam.data

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.shekhmuhsen.opendashcam.core.SizeOption
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

private val Context.store by preferencesDataStore("settings")

class Key<T>(val pref: Preferences.Key<T>, val default: T)

private fun flag(name: String, default: Boolean) = Key(booleanPreferencesKey(name), default)
private fun number(name: String, default: Int) = Key(intPreferencesKey(name), default)
private fun text(name: String, default: String) = Key(stringPreferencesKey(name), default)
private fun decimal(name: String, default: Float) = Key(floatPreferencesKey(name), default)

object K {
    val profile = text("profile", "Saver")
    val speed = decimal("speed", 1f)
    val sizeMb = number("sizeMb", 200)
    val sizeOption = text("sizeOption", SizeOption.DIVIDE.name)
    val better = flag("better", false)
    val highQuality = flag("highQuality", false)
    val vlog = flag("vlog", false)
    val vlogRoadSpeed = decimal("vlogRoadSpeed", 5f)
    val codec = text("codec", "HEVC")
    val audio = flag("audio", true)
    val mapMode = text("mapMode", "OPEN")
    val googleLayout = text("googleLayout", "A")
    val privacyCapture = flag("privacyCapture", true)
    val windowMode = text("windowMode", "FLOATING")
    val floatAlpha = number("floatAlpha", 100)
    val loopMinutes = number("loopMinutes", 3)
    val storageGb = number("storageGb", 5)
    val sdCard = flag("sdCard", false)
    val mph = flag("mph", false)
    val showMap = flag("showMap", true)
    val mapX = decimal("mapX", 0.62f)
    val mapY = decimal("mapY", 0.10f)
    val mapSize = decimal("mapSize", 0.36f)
    val mapAlpha = number("mapAlpha", 90)
    val overlayOff = text("overlayOff", "")
    val overlayGraphics = flag("overlayGraphics", true)
    val motorcycle = flag("motorcycle", false)
    val stabilize = flag("stabilize", true)
    val autoResume = flag("autoResume", true)
    val autoPauseSec = number("autoPauseSec", 0)
    val autoStopMin = number("autoStopMin", 10)
    val dim = flag("dim", true)
    val dual = text("dual", "OFF")
    val voiceCommands = flag("voiceCommands", false)
    val voiceDirections = flag("voiceDirections", true)
    val language = text("language", "")
    val autoStartDevice = text("autoStartDevice", "")
    val autoStartCharging = flag("autoStartCharging", false)
    val photoStamp = flag("photoStamp", false)
    val shrinkOld = flag("shrinkOld", false)
    val sport = flag("sport", false)
    val sportTarget = number("sportTarget", 80)
    val mapStyle = text("mapStyle", "https://tiles.openfreemap.org/styles/liberty")
    val mapStyleNight = text("mapStyleNight", "https://tiles.openfreemap.org/styles/dark")
    val routeData = text("routeData", "https://brouter.de/brouter/segments4/")
    val youtubeId = text("youtubeId", "")
    val youtubeSecret = text("youtubeSecret", "")
    val youtubeToken = text("youtubeToken", "")
    val plateWarned = flag("plateWarned", false)
    val autoUpdate = flag("autoUpdate", true)
    val theme = text("theme", "DARK")
    val intro = flag("intro", false)
}

/** speed, MB per hour. Every profile uses "Divide by speed". */
val PROFILES = mapOf("Saver" to (1f to 200), "Dashcam" to (1f to 600), "Travel" to (5f to 600), "Vlog" to (1f to 600))

@Singleton
class Settings @Inject constructor(@ApplicationContext private val context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val flow = context.store.data.stateIn(scope, SharingStarted.Eagerly, runBlocking { context.store.data.first() })

    operator fun <T> get(key: Key<T>): T = flow.value[key.pref] ?: key.default

    fun <T> set(key: Key<T>, value: T) { scope.launch { context.store.edit { it[key.pref] = value } } }

    /** Applies a profile. An edited profile keeps the user's own speed and size. */
    fun applyProfile(name: String) {
        val (speed, size) = PROFILES.getValue(name)
        scope.launch {
            context.store.edit {
                it[K.profile.pref] = name
                it[K.speed.pref] = it[floatPreferencesKey("$name.speed")] ?: speed
                it[K.sizeMb.pref] = it[intPreferencesKey("$name.size")] ?: size
                it[K.sizeOption.pref] = SizeOption.DIVIDE.name
                it[K.highQuality.pref] = false
                it[K.vlog.pref] = name == "Vlog"
            }
        }
    }

    fun setSpeed(value: Float) = saveToProfile { p, name -> p[K.speed.pref] = value; p[floatPreferencesKey("$name.speed")] = value }

    fun setSize(value: Int) = saveToProfile { p, name -> p[K.sizeMb.pref] = value; p[intPreferencesKey("$name.size")] = value }

    private fun saveToProfile(change: (androidx.datastore.preferences.core.MutablePreferences, String) -> Unit) {
        scope.launch { context.store.edit { change(it, it[K.profile.pref] ?: K.profile.default) } }
    }

    val bangla get() = this[K.language].ifEmpty { Locale.getDefault().language } == "bn"
}

operator fun <T> Preferences.invoke(key: Key<T>): T = this[key.pref] ?: key.default
val NoPreferences: Preferences = emptyPreferences()
