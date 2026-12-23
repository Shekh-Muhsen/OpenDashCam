package io.github.shekhmuhsen.opendashcam.ui

import android.os.Bundle
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Card
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.shekhmuhsen.opendashcam.core.GeoPos
import io.github.shekhmuhsen.opendashcam.core.formatDistance
import io.github.shekhmuhsen.opendashcam.core.formatTime
import io.github.shekhmuhsen.opendashcam.data.K
import io.github.shekhmuhsen.opendashcam.nav.OfflineMap
import io.github.shekhmuhsen.opendashcam.nav.Place
import io.github.shekhmuhsen.opendashcam.nav.RouteData
import io.github.shekhmuhsen.opendashcam.tr
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point

@Composable
fun MapScreen(model: MainViewModel, back: () -> Unit) {
    val context = LocalContext.current
    val results by model.results.collectAsStateWithLifecycle()
    val route by model.navigator.route.collectAsStateWithLifecycle()
    val status by model.navigator.status.collectAsStateWithLifecycle()
    val missing by model.navigator.missing.collectAsStateWithLifecycle()
    val job by model.job.collectAsStateWithLifecycle()
    var query by remember { mutableStateOf("") }
    var map by remember { mutableStateOf<MapLibreMap?>(null) }
    var style by remember { mutableStateOf<Style?>(null) }
    val styles = listOf(model.settings[K.mapStyle], model.settings[K.mapStyleNight])
    val view = remember {
        MapView(context).apply {
            onCreate(Bundle())
            getMapAsync { m ->
                map = m
                m.moveCamera(CameraUpdateFactory.newLatLngZoom((model.position() ?: GeoPos(23.78, 90.4)).let { LatLng(it.lat, it.lon) }, 12.0))
                m.addOnMapLongClickListener { p ->
                    model.go(Place("%.5f, %.5f".format(java.util.Locale.ROOT, p.latitude, p.longitude), GeoPos(p.latitude, p.longitude)))
                    true
                }
                m.setStyle(styles[0]) { s ->
                    s.addSource(GeoJsonSource("route")); s.addSource(GeoJsonSource("ends"))
                    s.addLayer(LineLayer("route", "route").withProperties(PropertyFactory.lineColor("#2F7DF6"), PropertyFactory.lineWidth(6f)))
                    s.addLayer(CircleLayer("ends", "ends").withProperties(PropertyFactory.circleRadius(8f), PropertyFactory.circleColor("#E5484D"),
                        PropertyFactory.circleStrokeWidth(3f), PropertyFactory.circleStrokeColor("#FFFFFF")))
                    style = s
                }
            }
        }
    }
    LifecycleStartEffect(view) { view.onStart(); onStopOrDispose { view.onStop() } }
    LifecycleResumeEffect(view) { view.onResume(); onPauseOrDispose { view.onPause() } }
    androidx.compose.runtime.DisposableEffect(view) { onDispose { style = null; view.onDestroy() } }
    LaunchedEffect(route, style) {
        val s = style ?: return@LaunchedEffect
        val r = route
        val points = r?.points.orEmpty().map { Point.fromLngLat(it.lon, it.lat) }
        s.getSourceAs<GeoJsonSource>("route")?.setGeoJson(FeatureCollection.fromFeatures(if (points.size > 1) listOf(Feature.fromGeometry(LineString.fromLngLats(points))) else emptyList()))
        val here = model.position()?.let { Point.fromLngLat(it.lon, it.lat) }
        s.getSourceAs<GeoJsonSource>("ends")?.setGeoJson(FeatureCollection.fromFeatures(listOfNotNull(here, points.lastOrNull()).map { Feature.fromGeometry(it) }))
        if (r != null && r.points.size > 1) {
            val b = LatLngBounds.Builder().apply { r.points.forEach { include(LatLng(it.lat, it.lon)) } }.build()
            map?.animateCamera(CameraUpdateFactory.newLatLngBounds(b, 120))
        }
    }

    Box(Modifier.fillMaxSize()) {
        AndroidView({ view }, Modifier.fillMaxSize())
        Column(Modifier.safeDrawingPadding().padding(8.dp), Arrangement.spacedBy(6.dp)) {
            Card {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(back, Modifier.heightIn(min = 56.dp)) { Text("←") }
                    OutlinedTextField(query, { query = it; model.find(it) }, Modifier.weight(1f).padding(4.dp), singleLine = true,
                        label = { Text(tr("Search, or long-press the map", "খুঁজুন, অথবা ম্যাপ চেপে ধরুন")) })
                }
                if (query.isNotEmpty()) results.forEach { p ->
                    Text(p.name, Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable { model.go(p); query = ""; model.results.value = emptyList() }.padding(16.dp, 14.dp))
                }
            }
        }
        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().safeDrawingPadding().padding(8.dp), Arrangement.spacedBy(6.dp)) {
            val r = route
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), Arrangement.spacedBy(6.dp)) {
                    if (r != null) Text("${model.navigator.destination?.name.orEmpty()}\n${formatDistance(r.meters)}, ${formatTime(r.seconds * 1000L)}")
                    if (status.isNotEmpty()) Text(status)
                    if (job.isNotEmpty()) Text(job)
                    Row(Modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
                        if (r != null) {
                            Pill(tr("Use this route", "এই পথে যান"), back)
                            Pill(tr("Clear route", "পথ মুছুন")) { model.navigator.stop() }
                        }
                        if (missing.isNotEmpty() || !model.routeData.bangladeshReady()) Pill(tr("Offline routing: Bangladesh, 136 MB", "অফলাইন পথ: বাংলাদেশ, 136 MB")) {
                            model.work(tr("Routing data", "পথের ডেটা")) { p -> model.routeData.download((RouteData.BANGLADESH + missing).distinct(), p); model.navigator.missing.value = emptyList(); null }
                        }
                        Pill(tr("Offline map: Bangladesh", "অফলাইন ম্যাপ: বাংলাদেশ")) { model.work(tr("Offline map", "অফলাইন ম্যাপ")) { p -> OfflineMap.country(context, styles, p); null } }
                        Pill(tr("Offline streets: this area", "অফলাইন রাস্তা: এই এলাকা")) {
                            val c = map?.cameraPosition?.target ?: return@Pill
                            model.work(tr("Offline streets", "অফলাইন রাস্তা")) { p -> OfflineMap.area(context, styles, GeoPos(c.latitude, c.longitude), p); null }
                        }
                    }
                    Text("© OpenStreetMap contributors · OpenFreeMap · GeoNames", fontSize = androidx.compose.ui.unit.TextUnit(11f, androidx.compose.ui.unit.TextUnitType.Sp))
                }
            }
        }
    }
}
