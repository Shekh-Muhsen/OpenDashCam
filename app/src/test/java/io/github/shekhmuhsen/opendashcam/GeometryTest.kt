package io.github.shekhmuhsen.opendashcam

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GeometryTest {
    @Test fun `video size fits, is aligned and keeps shape`() {
        for ((w, h) in listOf(1080 to 2400, 2400 to 1080, 1440 to 3120, 720 to 1280, 2208 to 1840)) {
            val v = fitVideoSize(w, h)
            assertTrue(maxOf(v.width, v.height) <= 1280)
            assertEquals(0, v.width % 16)
            assertEquals(0, v.height % 16)
            assertEquals(w.toDouble() / h, v.width.toDouble() / v.height, 0.05 * w / h)
        }
    }

    @Test fun `small screens are not enlarged`() = assertEquals(VideoSize(480, 800), fitVideoSize(480, 800))

    @Test fun `window snaps to nearest side`() {
        assertEquals(0, snapX(100, 300, 1080))
        assertEquals(780, snapX(500, 300, 1080))
        assertEquals(0, snapX(500, 1200, 1080))
    }

    @Test fun `clock ignores ten pauses`() {
        val c = PausableClock()
        var now = 0L
        repeat(10) {
            c.start(now); now += 1_000
            c.pause(now); now += 5_000
        }
        assertEquals(10_000, c.elapsed(now))
    }

    @Test fun `repeated start and pause are harmless`() {
        val c = PausableClock()
        c.start(0); c.start(500); c.pause(1_000); c.pause(2_000)
        assertEquals(1_000, c.elapsed(9_000))
    }

    @Test fun `time format`() {
        assertEquals("01:05", formatTime(65_000))
        assertEquals("1:00:01", formatTime(3_601_000))
    }
}
