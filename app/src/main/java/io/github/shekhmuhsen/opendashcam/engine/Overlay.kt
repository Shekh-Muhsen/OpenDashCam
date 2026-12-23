package io.github.shekhmuhsen.opendashcam.engine

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.RectF
import android.graphics.Typeface
import io.github.shekhmuhsen.opendashcam.core.Phrases
import io.github.shekhmuhsen.opendashcam.core.formatDistance
import io.github.shekhmuhsen.opendashcam.core.formatSpeed
import io.github.shekhmuhsen.opendashcam.core.formatTime
import io.github.shekhmuhsen.opendashcam.data.K
import io.github.shekhmuhsen.opendashcam.data.Settings
import io.github.shekhmuhsen.opendashcam.service.TripUi
import io.github.shekhmuhsen.opendashcam.tr
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.min
import kotlin.math.roundToInt

/** Draws everything that is burned into the video. Sizes follow the short side, so 480p stays readable. */
class Overlay(private val settings: Settings, private val map: MapImage) {
    private val pages = arrayOfNulls<Bitmap>(2)
    private var turn = 0
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD) }
    private val back = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xB0101418.toInt() }
    private val clock = SimpleDateFormat("yyyy-MM-dd  HH:mm:ss", Locale.ROOT)

    fun draw(ui: TripUi, showMap: Boolean): Bitmap {
        turn = 1 - turn
        val w = ui.width; val h = ui.height
        val page = pages[turn]?.takeIf { it.width == w && it.height == h }
            ?: Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { pages[turn] = it }
        val c = Canvas(page).apply { drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR) }
        val u = min(w, h) / 100f
        val off = settings[K.overlayOff].split(',')
        fun on(item: String) = item !in off
        if (showMap) drawMap(c, ui, w, h, u)
        if (settings[K.overlayGraphics]) graphics(c, ui, w, h, u, ::on) else plain(c, ui, h, u, ::on)
        return page
    }

    private fun speedText(ui: TripUi) =
        if (settings[K.mph]) "${(ui.kmh / 1.609344).roundToInt()} mph" else "${ui.kmh.roundToInt()} km/h"

    private fun items(ui: TripUi, on: (String) -> Boolean) = buildList {
        if (on("altitude")) ui.altitude?.let { add("${it.roundToInt()} m") }
        if (on("distance")) add("%.1f km".format(Locale.ROOT, ui.meters / 1000))
        if (on("storage")) add("${ui.freeBytes / 1_000_000_000} GB")
        if (on("battery")) add("${ui.battery}%")
        if (on("recspeed")) add(formatSpeed(ui.speed))
        if (on("mic")) add(if (ui.mic) "MIC" else "MIC OFF")
        if (on("gps")) add(if (ui.gps) "GPS" else "NO GPS")
    }

    private fun graphics(c: Canvas, ui: TripUi, w: Int, h: Int, u: Float, on: (String) -> Boolean) {
        val pad = 2.5f * u
        val bar = 15f * u
        c.drawRect(0f, h - bar, w.toFloat(), h.toFloat(), back)
        var x = pad
        if (on("speed")) {
            text.textSize = 10f * u
            c.drawText(speedText(ui), x, h - 4.5f * u, text)
            x += text.measureText(speedText(ui)) + 4 * u
        }
        text.textSize = 4f * u
        val list = items(ui, on)
        val rows = fit(list, w - x - pad)
        rows.take(2).forEachIndexed { i, row -> c.drawText(row, x, h - bar + 6.2f * u + i * 5.4f * u, text) }
        if (on("rec")) {
            text.textSize = 4.6f * u
            val label = "REC ${formatTime(ui.recordedMs)}"
            c.drawRoundRect(RectF(pad, pad, pad * 2 + 5 * u + text.measureText(label), pad + 7.5f * u), 1.5f * u, 1.5f * u, back)
            c.drawCircle(pad + 3.4f * u, pad + 3.75f * u, 1.7f * u, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFE5484D.toInt() })
            c.drawText(label, pad + 6.6f * u, pad + 5.4f * u, text)
        }
        if (on("date")) {
            text.textSize = 4f * u
            val now = clock.format(Date())
            val tw = text.measureText(now)
            c.drawRoundRect(RectF(w - pad * 2 - tw, pad, w - pad / 2, pad + 7.5f * u), 1.5f * u, 1.5f * u, back)
            c.drawText(now, w - pad * 1.3f - tw, pad + 5.2f * u, text)
        }
    }

    private fun plain(c: Canvas, ui: TripUi, h: Int, u: Float, on: (String) -> Boolean) {
        text.setShadowLayer(0.6f * u, 0f, 0f, Color.BLACK)
        text.textSize = 4.4f * u
        val lines = buildList {
            if (on("date")) add(clock.format(Date()))
            add(listOfNotNull(speedText(ui).takeIf { on("speed") }, "REC ${formatTime(ui.recordedMs)}".takeIf { on("rec") }).joinToString("  "))
            addAll(fit(items(ui, on), c.width - 5 * u))
        }.filter { it.isNotBlank() }
        lines.forEachIndexed { i, s -> c.drawText(s, 2.5f * u, h - 3 * u - (lines.size - 1 - i) * 5.6f * u, text) }
        text.clearShadowLayer()
    }

    private fun fit(list: List<String>, width: Float): List<String> {
        val rows = mutableListOf<String>()
        for (s in list) {
            val joined = if (rows.isEmpty()) s else rows.last() + "  " + s
            if (rows.isNotEmpty() && text.measureText(joined) <= width) rows[rows.size - 1] = joined else rows += s
        }
        return rows
    }

    private fun drawMap(c: Canvas, ui: TripUi, w: Int, h: Int, u: Float) {
        val side = settings[K.mapSize] * min(w, h)
        val x = (settings[K.mapX] * w).coerceIn(0f, w - side)
        val y = (settings[K.mapY] * h).coerceIn(0f, h - side * 1.45f)
        val alpha = settings[K.mapAlpha] * 255 / 100
        val box = RectF(x, y, x + side, y + side)
        c.save(); c.clipRect(box)
        map.draw(c, box, alpha)
        c.restore()
        text.textSize = 2.3f * u
        val credit = "© OpenStreetMap contributors"
        c.drawRect(x, box.bottom - 3.2f * u, x + text.measureText(credit) + 2 * u, box.bottom, back)
        c.drawText(credit, x + u, box.bottom - u, text)
        val nav = ui.nav
        val lines = buildList {
            if (nav != null) {
                add("${Phrases.arrow(nav.turn?.command ?: 1)} ${formatDistance(nav.toTurn)}")
                val eta = SimpleDateFormat("HH:mm", Locale.ROOT).format(Date(System.currentTimeMillis() + nav.secondsLeft * 1000L))
                add("${tr("Arrive", "পৌঁছাবেন")} $eta  ${formatDistance(nav.remaining)}")
            }
            if (ui.street.isNotEmpty()) add(ui.street)
        }
        if (lines.isEmpty()) return
        val size = 4.2f * u
        c.drawRect(x, box.bottom, x + side, box.bottom + lines.size * size * 1.35f + u, back)
        lines.forEachIndexed { i, s ->
            text.textSize = size
            val tw = text.measureText(s)
            if (tw > side - 2 * u) text.textSize = size * (side - 2 * u) / tw
            c.drawText(s, x + u, box.bottom + (i + 1) * size * 1.3f, text)
        }
    }
}
