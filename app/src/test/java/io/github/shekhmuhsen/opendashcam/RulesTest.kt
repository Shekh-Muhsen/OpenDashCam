package io.github.shekhmuhsen.opendashcam

import io.github.shekhmuhsen.opendashcam.core.*
import org.junit.Assert.*
import org.junit.Test

class RulesTest {
    @Test fun `only a higher version is an update`() {
        assertTrue(isNewer("0.1.2", "0.1.1"))
        assertTrue(isNewer("0.1.10", "0.1.9"))
        assertTrue(isNewer("1.0", "0.9.9"))
        assertTrue(isNewer("0.0.2", "0.0.1-test"))
        assertFalse(isNewer("0.1.1", "0.1.1"))
        assertFalse(isNewer("0.1", "0.1.0"))
        assertFalse(isNewer("0.1.0", "0.1.1"))
        assertFalse(isNewer("broken", "0.1.1"))
    }

    @Test fun `60 real seconds give 60 divided by speed`() {
        for (speed in SizeRules.SPEEDS + listOf(0.5f, 0.25f)) for (fps in listOf(10, 15, 24, 30)) {
            val gate = FrameGate(fps, speed)
            val cameraFps = if (speed < 1) 120 else 30
            var last = 0L
            var count = 0
            for (i in 0 until 60 * cameraFps) {
                val pts = gate.accept(i * 1_000_000_000L / cameraFps)
                if (pts >= 0) { assertTrue(pts > last || count == 0); last = pts; count++ }
            }
            assertEquals("speed $speed fps $fps", 60.0 / speed, last / 1e9 + 1.0 / fps, 0.5)
            assertTrue("frame rate kept", count >= 60 / speed * fps * 0.75 && count <= 60 / speed * fps * 1.1)
        }
    }

    @Test fun `sizes from the specification`() {
        for ((speed, mb) in listOf(1f to 200.0, 5f to 40.0, 10f to 20.0)) {
            assertEquals(mb, SizeRules.mbPerRealHour(SizeRules.mbps(200, SizeOption.DIVIDE, speed, 1.33), speed), 0.01)
        }
        assertEquals(1.33, SizeRules.mbps(200, SizeOption.MAXIMUM, 5f, 1.33), 0.001)
        assertEquals(0.444, SizeRules.mbps(200, SizeOption.MAXIMUM, 1f, 1.33), 0.001)
        assertEquals(Quality(480, 15), SizeRules.quality(0.444))
        assertEquals(Quality(720, 30), SizeRules.quality(1.33))
        assertEquals(Quality(1080, 30), SizeRules.quality(4.0))
    }

    @Test fun `size correction converges`() {
        var f = 1.0
        repeat(12) { f = SizeRules.correct(f, 100.0, 100 * f * 1.3) }
        assertEquals(1 / 1.3, f, 0.03)
    }

    @Test fun `motorcycle bumps are ignored but a crash is found`() {
        val bike = ImpactDetector(true)
        assertFalse(bike.sample(0, 0f, 0f, 60f))
        assertFalse(bike.sample(8, 0f, 0f, 9.8f))
        assertFalse(bike.sample(100, 0f, 0f, 70f))
        assertTrue(bike.sample(130, 0f, 0f, 70f))
        val car = ImpactDetector(false)
        assertFalse(car.sample(0, 0f, 0f, 45f))
        assertTrue(car.sample(10, 0f, 0f, 45f))
        assertFalse(car.sample(30, 0f, 0f, 45f))
    }

    @Test fun `vlog speed`() {
        val v = VlogRules()
        assertEquals(5f, v.speed(0, 5f)); v.mark(1000)
        assertEquals(1f, v.speed(5000, 5f)); assertEquals(5f, v.speed(11_001, 5f))
    }

    @Test fun `sprint and braking`() {
        val m = SportMeter()
        for (s in 0..12) m.sample(s * 1000L, s * 10.0)
        assertEquals(4.9, m.sprints.first { it.toKmh == 50 }.seconds, 0.05)
        assertEquals(9.9, m.sprints.first { it.toKmh == 100 }.seconds, 0.05)
        for (s in 1..4) m.sample((12 + s) * 1000L, 120 - s * 30.0)
        assertEquals(120, m.brake!!.startKmh); assertEquals(4.0, m.brake!!.seconds, 0.01)
        assertEquals(66.7, m.brake!!.meters, 0.5); assertEquals(0.85, m.brake!!.decelG, 0.01)
    }

    private val route = Route(listOf(GeoPos(23.0, 90.0), GeoPos(23.01, 90.0), GeoPos(23.01, 90.01)), listOf(Turn(1, 5, 0)), 200)

    @Test fun `route following, announcements and reroute`() {
        val f = RouteFollower(route)
        val a = f.update(GeoPos(23.005, 90.0001))
        assertEquals(556.0, a.toTurn, 3.0); assertFalse(a.offRoute); assertEquals(5, a.turn!!.command)
        val say = TurnAnnouncer(false)
        assertNull(say.next(a, 10.0))
        assertEquals("In 200 meters, turn right", say.next(f.update(GeoPos(23.0081, 90.0)), 10.0))
        assertNull(say.next(f.update(GeoPos(23.0083, 90.0)), 10.0))
        assertEquals("turn right", say.next(f.update(GeoPos(23.0098, 90.0)), 10.0))
        assertNull(f.update(GeoPos(23.01, 90.002)).turn)
        repeat(2) { assertFalse(f.update(GeoPos(23.02, 90.02)).offRoute) }
        assertTrue(f.update(GeoPos(23.02, 90.02)).offRoute)
        assertTrue(f.update(GeoPos(23.01, 90.0099)).arrived)
        assertEquals("ডানে ঘুরুন", Phrases.turn(5, 0, true))
    }

    @Test fun `bearing and time`() {
        assertEquals(90.0, bearing(GeoPos(23.0, 90.0), GeoPos(23.0, 90.1)), 0.1)
        assertEquals("1:00:01", formatTime(3_601_000)); assertEquals("0.5x", formatSpeed(0.5f)); assertEquals("10x", formatSpeed(10f))
    }

    @Test fun lastPictureEndsTheClipOnTime() {
        for ((previous, own, end) in listOf(Triple(22_988L, 26_110L, 27_000L), Triple(100L, 133L, 166L), Triple(100L, 133L, 900L))) {
            val at = io.github.shekhmuhsen.opendashcam.core.Timing.lastFrameUs(previous, own, end)
            org.junit.Assert.assertTrue(at > previous)
            org.junit.Assert.assertEquals(end.toDouble(), (at + (at - previous)).toDouble(), 1.0)
        }
        org.junit.Assert.assertEquals(0L, io.github.shekhmuhsen.opendashcam.core.Timing.lastFrameUs(0, 0, 500))
    }
}
