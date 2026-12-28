package com.inferni.radar

import org.junit.Assert.*
import org.junit.Test
import java.io.File

class EngineTest {
    private val lat = 53.0
    private val lon = -1.2
    private fun north(m: Double) = lat + m / 110540
    private fun east(m: Double) = lon + m / (111320 * Math.cos(Math.toRadians(lat)))
    private fun cam(n: Double, e: Double, vararg roads: Double) = Camera(north(n), east(e), Kind.FIXED, 30, roads.toList(), "A1")
    private fun drive(engine: Engine, from: Double, to: Double, mph: Double = 30.0): List<Alert> {
        val v = mph * MPH
        val dir = if (to > from) 1 else -1
        return generateSequence(from) { it + dir * v }.takeWhile { (to - it) * dir > 0 }
            .flatMap { engine.update(Fix(north(it), lon, v, if (dir > 0) 0.0 else 180.0)).alerts }.toList()
    }

    @Test fun warnsOnceThenCloseThenPassed() {
        val a = drive(Engine(listOf(cam(1000.0, 8.0, 0.0))), 0.0, 1400.0)
        assertEquals(listOf(Stage.AHEAD, Stage.CLOSE, Stage.PASSED), a.map { it.stage })
        assertTrue(a[0].metres in 280.0..300.0)
    }
    @Test fun motorwaySpeedWarnsEarlier() {
        val a = drive(Engine(listOf(cam(2000.0, 8.0, 0.0))), 0.0, 2300.0, 70.0)
        assertTrue(a[0].metres in 590.0..630.0)
    }
    @Test fun ignoresCrossingRoad() = assertTrue(drive(Engine(listOf(cam(1000.0, 5.0, 90.0))), 0.0, 1400.0).isEmpty())
    @Test fun ignoresParallelRoad() =
        assertTrue(drive(Engine(listOf(cam(1000.0, 120.0, 0.0))), 0.0, 1400.0).none { it.stage != Stage.AHEAD })
    @Test fun ignoresCameraBehind() = assertTrue(drive(Engine(listOf(cam(-50.0, 5.0, 0.0))), 0.0, 900.0).isEmpty())
    @Test fun worksInBothDirections() = assertEquals(3, drive(Engine(listOf(cam(500.0, 8.0, 0.0))), 1200.0, 0.0).size)
    @Test fun warnsAgainOnTheWayBack() {
        val e = Engine(listOf(cam(500.0, 8.0, 0.0)))
        assertEquals(3, drive(e, 0.0, 700.0).size)
        assertEquals(3, drive(e, 700.0, 0.0).size)
    }
    @Test fun routeFindsCameraRoundTheCorner() {
        val round = cam(300.0, 400.0, 90.0)
        val side = cam(150.0, 60.0, 90.0)
        val e = Engine(listOf(round, side))
        e.route = Route(listOf(Point(lat, lon), Point(north(300.0), lon), Point(north(300.0), east(900.0))), listOf(round, side))
        val p = e.update(Fix(north(10.0), lon, 13.0, 0.0))
        assertEquals(1, p.leftOnRoute)
        assertEquals(690.0, p.nextOnRoute!!.metres, 5.0)
        assertFalse(p.offRoute)
        assertTrue(e.update(Fix(north(10.0), east(-200.0), 13.0, 0.0)).offRoute)
    }
    /** Real data: every camera close to the demo road and facing its way must be announced. */
    @Test fun demoDriveMissesNothing() {
        val cams = File("src/main/assets/cameras_GB.tsv").useLines { parseCameras(it) }
        assertTrue(cams.size > 3000)
        val pts = File("src/main/assets/demo.txt").readLines().map { l -> l.split(',').let { Point(it[0].toDouble(), it[1].toDouble()) } }
        val expected = Route(pts, cams).cameras.map { it.first }.toSet()
        assertTrue(expected.size >= 3)
        val e = Engine(cams)
        val heard = Drive(pts, 40 * MPH).fixes().flatMap { e.update(it).alerts }.toList()
        val close = heard.filter { it.stage != Stage.PASSED }.map { it.camera }.toSet()
        println("demo: ${expected.size} on route, ${close.size} announced without a route, extra ${(close - expected).size}")
        assertEquals(emptySet<Camera>(), expected - close)
    }
    @Test fun distances() {
        assertEquals("300 yd", ukDistance(275.0)); assertEquals("1.0 mi", ukDistance(1609.0))
        assertEquals("half a mile", ukDistance(805.0, true))
    }
}
