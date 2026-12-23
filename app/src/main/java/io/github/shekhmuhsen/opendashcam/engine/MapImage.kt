package io.github.shekhmuhsen.opendashcam.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import io.github.shekhmuhsen.opendashcam.core.GeoPos
import io.github.shekhmuhsen.opendashcam.core.Route
import io.github.shekhmuhsen.opendashcam.data.K
import io.github.shekhmuhsen.opendashcam.data.Settings
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.snapshotter.MapSnapshotter
import java.util.Calendar
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.tan

/**
 * Keeps a small map picture around the current position, made off screen so it also works in the background.
 * The route and position are drawn by us, so they stay visible when no map tiles are available.
 */
class MapImage(private val context: Context, private val settings: Settings) {
    private val main = Handler(Looper.getMainLooper())
    private var snapshotter: MapSnapshotter? = null
    private var style = ""
    private var busySince = 0L
    private var picture: Bitmap? = null
    private var pictureCenter: GeoPos? = null
    private var position: GeoPos? = null
    private var heading = 0f
    private var route: Route? = null
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.style = Paint.Style.STROKE; color = 0xFF2F7DF6.toInt(); strokeWidth = 14f
        strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }

    fun setRoute(value: Route?) { route = value }

    /** Main thread. Asks for a new picture when the car has moved. */
    fun move(p: GeoPos, direction: Float) {
        position = p; heading = direction
        val now = SystemClock.elapsedRealtime()
        if (busySince != 0L) {
            if (now - busySince < 20_000) return
            snapshotter?.cancel(); snapshotter = null // Never answered: start again.
        }
        val wanted = styleNow()
        val last = pictureCenter
        if (last != null && style == wanted && io.github.shekhmuhsen.opendashcam.core.meters(last, p) < 25) return
        busySince = now
        try {
            val camera = CameraPosition.Builder().target(LatLng(p.lat, p.lon)).zoom(ZOOM).build()
            if (snapshotter == null || style != wanted) {
                snapshotter?.cancel()
                style = wanted
                snapshotter = MapSnapshotter(context, MapSnapshotter.Options(SIZE, SIZE).withPixelRatio(1f).withStyle(wanted)
                    .withCameraPosition(camera).withLogo(false).withAttribution(false))
            } else snapshotter?.setCameraPosition(camera)
            snapshotter?.start({ shot ->
                if (picture == null) Log.i("OpenDashCam", "Map picture ready")
                picture = shot.bitmap; pictureCenter = p; busySince = 0
            }, { error -> Log.w("OpenDashCam", "Map picture: $error"); busySince = SystemClock.elapsedRealtime() - 10_000 })
        } catch (e: RuntimeException) { Log.w("OpenDashCam", "Map picture failed; recording continues", e) }
    }

    fun close() = main.post { snapshotter?.cancel(); snapshotter = null; busySince = 0 }

    private fun styleNow(): String {
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        return settings[if (hour in 6..17) K.mapStyle else K.mapStyleNight]
    }

    fun draw(c: Canvas, box: RectF, alpha: Int) {
        val center = position
        c.drawRect(box, Paint().apply { color = Color.argb(alpha, 32, 40, 48) })
        if (center == null) return
        val scale = box.width() / VIEW
        fun point(g: GeoPos): PointF {
            val (x, y) = world(g); val (cx, cy) = world(center)
            return PointF(box.centerX() + ((x - cx) * scale).toFloat(), box.centerY() + ((y - cy) * scale).toFloat())
        }
        picture?.let { pic ->
            val at = point(pictureCenter ?: center)
            val half = SIZE / 2f * scale
            c.drawBitmap(pic, null, RectF(at.x - half, at.y - half, at.x + half, at.y + half),
                Paint(Paint.FILTER_BITMAP_FLAG).apply { this.alpha = alpha })
        }
        route?.let { r ->
            val path = Path()
            var pen = false
            for (g in r.points) {
                val q = point(g)
                val near = q.x in box.left - box.width()..box.right + box.width() && q.y in box.top - box.height()..box.bottom + box.height()
                if (!near) { pen = false; continue }
                if (pen) path.lineTo(q.x, q.y) else path.moveTo(q.x, q.y)
                pen = true
            }
            line.strokeWidth = box.width() / 32
            c.drawPath(path, line)
        }
        c.save()
        c.rotate(heading, box.centerX(), box.centerY())
        val s = box.width() / 14
        val arrow = Path().apply {
            moveTo(box.centerX(), box.centerY() - s); lineTo(box.centerX() + s * .75f, box.centerY() + s)
            lineTo(box.centerX(), box.centerY() + s * .5f); lineTo(box.centerX() - s * .75f, box.centerY() + s); close()
        }
        c.drawPath(arrow, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFC233.toInt() })
        c.drawPath(arrow, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; this.style = Paint.Style.STROKE; strokeWidth = s / 6 })
        c.restore()
    }

    private fun world(g: GeoPos): Pair<Double, Double> {
        val size = 512 * 2.0.pow(ZOOM)
        val lat = Math.toRadians(g.lat)
        return (g.lon + 180) / 360 * size to (1 - ln(tan(lat) + 1 / cos(lat)) / PI) / 2 * size
    }

    private companion object { const val SIZE = 512; const val VIEW = 340f; const val ZOOM = 15.0 }
}
