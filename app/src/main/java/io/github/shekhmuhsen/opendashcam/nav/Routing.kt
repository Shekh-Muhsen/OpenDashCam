package io.github.shekhmuhsen.opendashcam.nav

import android.content.Context
import android.location.Geocoder
import btools.router.HintReader
import btools.router.OsmNodeNamed
import btools.router.RoutingContext
import btools.router.RoutingEngine
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import io.github.shekhmuhsen.opendashcam.App
import io.github.shekhmuhsen.opendashcam.core.GeoPos
import io.github.shekhmuhsen.opendashcam.core.Route
import io.github.shekhmuhsen.opendashcam.core.Turn
import io.github.shekhmuhsen.opendashcam.data.K
import io.github.shekhmuhsen.opendashcam.data.Settings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.floor

data class Place(val name: String, val pos: GeoPos)

/** Replaceable: another routing or search engine only needs to implement these. */
interface RouteEngine { suspend fun route(from: GeoPos, to: GeoPos, motorcycle: Boolean, heading: Float?): Route }
interface PlaceSearch { suspend fun find(query: String): List<Place> }

@Module
@InstallIn(SingletonComponent::class)
abstract class NavModule {
    @Binds abstract fun routes(engine: BRouterEngine): RouteEngine
    @Binds abstract fun places(search: OfflineFirstSearch): PlaceSearch
}

/** Routing data on the phone: 5 by 5 degree files in BRouter format. */
@Singleton
class RouteData @Inject constructor(@ApplicationContext private val context: Context, private val settings: Settings) {
    val folder = File(context.filesDir, "brouter/segments").apply { mkdirs() }

    fun profile(name: String): File {
        val dir = File(context.filesDir, "brouter/profiles").apply { mkdirs() }
        for (asset in context.assets.list("brouter").orEmpty()) {
            val f = File(dir, asset)
            if (!f.exists()) context.assets.open("brouter/$asset").use { i -> f.outputStream().use { i.copyTo(it) } }
        }
        return File(dir, "$name.brf")
    }

    fun tile(p: GeoPos): String {
        val lon = floor(p.lon / 5).toInt() * 5; val lat = floor(p.lat / 5).toInt() * 5
        return "${if (lon < 0) "W${-lon}" else "E$lon"}_${if (lat < 0) "S${-lat}" else "N$lat"}.rd5"
    }

    fun has(name: String) = File(folder, name).exists()
    fun bangladeshReady() = BANGLADESH.all(::has)

    suspend fun download(names: List<String>, progress: (String) -> Unit) = withContext(Dispatchers.IO) {
        names.filterNot(::has).forEachIndexed { n, name ->
            val part = File(folder, "$name.part")
            val c = URL(settings[K.routeData].trimEnd('/') + "/" + name).openConnection() as HttpURLConnection
            try {
                c.connectTimeout = 20_000; c.readTimeout = 30_000
                c.setRequestProperty("User-Agent", App.USER_AGENT)
                if (c.responseCode != 200) throw IOException("Server answered ${c.responseCode}")
                val total = c.contentLengthLong
                if (total > folder.usableSpace - 200_000_000) throw IOException("Not enough storage")
                var got = 0L
                c.inputStream.use { input ->
                    part.outputStream().use { out ->
                        val buf = ByteArray(65_536)
                        while (true) {
                            val r = input.read(buf); if (r < 0) break
                            out.write(buf, 0, r); got += r
                            progress("${n + 1}: ${got / 1_000_000} / ${total / 1_000_000} MB")
                        }
                    }
                }
                if (total > 0 && got != total) throw IOException("Download was cut off")
                if (!part.renameTo(File(folder, name))) throw IOException("Cannot save $name")
            } finally { c.disconnect(); part.delete() }
        }
    }

    companion object { val BANGLADESH = listOf("E85_N20.rd5", "E85_N25.rd5", "E90_N20.rd5", "E90_N25.rd5") }
}

class MissingRouteData(val tiles: List<String>) : IOException("Routing data missing: $tiles")

@Singleton
class BRouterEngine @Inject constructor(private val data: RouteData) : RouteEngine {
    private val one = Mutex()

    override suspend fun route(from: GeoPos, to: GeoPos, motorcycle: Boolean, heading: Float?): Route = one.withLock {
        withContext(Dispatchers.Default) {
            val missing = listOf(data.tile(from), data.tile(to)).distinct().filterNot(data::has)
            if (missing.isNotEmpty()) throw MissingRouteData(missing)
            val rc = RoutingContext().apply {
                localFunction = data.profile("car-vario").path
                turnInstructionMode = 9 // Without this, BRouter returns no turns.
                // A motorcycle is a light car that stays off motorways, where it is often not allowed.
                if (motorcycle) keyValues = mutableMapOf("avoid_motorways" to "1", "vmax" to "70", "totalweight" to "250", "f_roll" to "50")
                if (heading != null) { startDirection = heading.toInt(); startDirectionValid = true }
            }
            val engine = RoutingEngine(null, null, data.folder, mutableListOf(node("from", from), node("to", to)), rc)
            engine.quite = true
            engine.doRun(60_000)
            // BRouter edits the list above, and returns an empty track after an error.
            engine.errorMessage?.let { throw IOException(it) }
            val track = engine.foundTrack ?: throw IOException("No route found")
            val points = track.nodes.map { GeoPos(it.getILat() / 1e6 - 90, it.getILon() / 1e6 - 180) }
            if (points.size < 2) throw IOException("No route found")
            val turns = HintReader.read(track).filter { it[0] in points.indices }.map { Turn(it[0], it[1], it[2]) }
            Route(points, turns, track.totalSeconds)
        }
    }

    private fun node(label: String, p: GeoPos) = OsmNodeNamed().apply {
        name = label; ilon = ((p.lon + 180) * 1e6 + .5).toInt(); ilat = ((p.lat + 90) * 1e6 + .5).toInt()
    }
}

/** Coordinates, then the built-in Bangladesh place list, then the phone's own geocoder when online. */
@Singleton
class OfflineFirstSearch @Inject constructor(@ApplicationContext private val context: Context) : PlaceSearch {
    private class Row(val name: String, val bangla: String, val pos: GeoPos)
    private val rows by lazy {
        context.assets.open("places_bd.tsv").bufferedReader().useLines { lines ->
            lines.map { it.split('\t') }.filter { it.size == 4 }.map { Row(it[0], it[1], GeoPos(it[2].toDouble(), it[3].toDouble())) }.toList()
        }
    }

    override suspend fun find(query: String): List<Place> = withContext(Dispatchers.IO) {
        val q = query.trim()
        Regex("""(-?\d+(?:\.\d+)?)\s*[, ]\s*(-?\d+(?:\.\d+)?)""").matchEntire(q)?.let {
            val p = GeoPos(it.groupValues[1].toDouble(), it.groupValues[2].toDouble())
            if (p.lat in -90.0..90.0 && p.lon in -180.0..180.0) return@withContext listOf(Place(q, p))
        }
        if (q.length < 2) return@withContext emptyList()
        fun label(r: Row) = if (r.bangla.isEmpty()) r.name else "${r.name} · ${r.bangla}"
        val starts = rows.asSequence().filter { it.name.startsWith(q, true) || it.bangla.startsWith(q) }.take(8).toList()
        val inside = rows.asSequence().filter { it.name.contains(q, true) }.take(8).toList()
        val local = (starts + inside).distinct().take(8).map { Place(label(it), it.pos) }
        @Suppress("DEPRECATION")
        val online = if (!Geocoder.isPresent()) emptyList() else try {
            Geocoder(context, Locale.getDefault()).getFromLocationName(q, 5).orEmpty().map {
                Place(it.getAddressLine(0) ?: it.featureName ?: q, GeoPos(it.latitude, it.longitude))
            }
        } catch (_: IOException) { emptyList() }
        online + local
    }

    @Suppress("DEPRECATION")
    suspend fun street(p: GeoPos): String = withContext(Dispatchers.IO) {
        if (!Geocoder.isPresent()) "" else try {
            Geocoder(context, Locale.getDefault()).getFromLocation(p.lat, p.lon, 1)?.firstOrNull()?.thoroughfare.orEmpty()
        } catch (_: IOException) { "" }
    }
}
