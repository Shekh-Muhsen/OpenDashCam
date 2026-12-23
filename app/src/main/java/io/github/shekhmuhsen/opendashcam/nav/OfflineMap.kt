package io.github.shekhmuhsen.opendashcam.nav

import android.content.Context
import io.github.shekhmuhsen.opendashcam.core.GeoPos
import kotlinx.coroutines.suspendCancellableCoroutine
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.offline.OfflineManager
import org.maplibre.android.offline.OfflineRegion
import org.maplibre.android.offline.OfflineRegionError
import org.maplibre.android.offline.OfflineRegionStatus
import org.maplibre.android.offline.OfflineTilePyramidRegionDefinition
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Map tiles for use without internet. Each download stays under OpenFreeMap's limit of 3,000 tiles and 50 MB. Main thread. */
object OfflineMap {
    private fun bounds(south: Double, west: Double, north: Double, east: Double) =
        LatLngBounds.Builder().include(LatLng(south, west)).include(LatLng(north, east)).build()

    /** All of Bangladesh with towns and main roads: about 1,500 tiles. */
    suspend fun country(context: Context, styles: List<String>, progress: (String) -> Unit) =
        save(context, styles, bounds(20.55, 88.0, 26.65, 92.7), 0.0, 11.0, progress)

    /** About 40 by 40 km around a place, with every street. */
    suspend fun area(context: Context, styles: List<String>, center: GeoPos, progress: (String) -> Unit) =
        save(context, styles, bounds(center.lat - .18, center.lon - .2, center.lat + .18, center.lon + .2), 11.0, 14.0, progress)

    private suspend fun save(context: Context, styles: List<String>, area: LatLngBounds, from: Double, to: Double, progress: (String) -> Unit) {
        // Day and night styles use the same tiles, so the second pass only adds the style itself.
        for (style in styles.distinct()) one(context, style, area, from, to, progress)
    }

    private suspend fun one(context: Context, style: String, area: LatLngBounds, from: Double, to: Double, progress: (String) -> Unit): Unit =
        suspendCancellableCoroutine { c ->
            val definition = OfflineTilePyramidRegionDefinition(style, area, from, to, 1f)
            OfflineManager.getInstance(context).createOfflineRegion(definition, "OpenDashCam".toByteArray(), object : OfflineManager.CreateOfflineRegionCallback {
                override fun onCreate(offlineRegion: OfflineRegion) {
                    fun end() { offlineRegion.setObserver(null); offlineRegion.setDownloadState(OfflineRegion.STATE_INACTIVE) }
                    offlineRegion.setObserver(object : OfflineRegion.OfflineRegionObserver {
                        private var bad = 0
                        override fun onStatusChanged(status: OfflineRegionStatus) {
                            progress("${status.completedResourceCount} / ${status.requiredResourceCount}, ${status.completedResourceSize / 1_000_000} MB")
                            if (status.completedResourceSize > 50_000_000) { end(); if (c.isActive) c.resume(Unit) }
                            if (status.isComplete) { end(); if (c.isActive) c.resume(Unit) }
                        }
                        override fun onError(error: OfflineRegionError) {
                            if (++bad > 20) { end(); if (c.isActive) c.resumeWithException(IOException(error.message)) }
                        }
                        override fun mapboxTileCountLimitExceeded(limit: Long) { end(); if (c.isActive) c.resumeWithException(IOException("Too many tiles")) }
                    })
                    offlineRegion.setDownloadState(OfflineRegion.STATE_ACTIVE)
                    c.invokeOnCancellation { end() }
                }
                override fun onError(error: String) { if (c.isActive) c.resumeWithException(IOException(error)) }
            })
        }
}
