package com.inferni.radar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File

/** The test file has a few made-up roads, written by the same Python code that makes the real one. */
class LimitsTest {
    private val source = File("src/test/resources/limits-test.bin")
    private val limits = Limits(source)

    private fun fix(lat: Double, lon: Double, heading: Double? = 90.0, speed: Double = 13.0) = Fix(lat, lon, speed, heading)

    /** What is shown after a few readings at one spot. */
    private fun at(lat: Double, lon: Double, heading: Double = 90.0): Int {
        val t = LimitTracker(limits)
        repeat(3) { t.update(fix(lat, lon, heading)) }
        return t.limit
    }

    @Test fun readsTheFile() {
        assertEquals("2026-12-29", limits.date)
        assertEquals(6, limits.roads)
        limits.verify()
    }

    @Test fun findsTheRoadBothWays() {
        assertEquals(30, at(53.0, -1.19))
        assertEquals(30, at(53.0001, -1.19, 270.0))
    }

    @Test fun showsNothingAwayFromRoadsOrAcrossThem() {
        assertEquals(0, at(53.0005, -1.19))
        assertEquals(0, at(53.0, -1.19, 0.0))
        assertEquals(0, at(53.0, -1.175))
    }

    @Test fun oneWayAndDifferentEachWay() {
        assertEquals(40, at(53.01, -1.19))
        assertEquals(0, at(53.01, -1.19, 270.0))
        assertEquals(50, at(53.02, -1.19))
        assertEquals(20, at(53.02, -1.19, 270.0))
    }

    @Test fun saysNothingWhenTwoRoadsDisagree() = assertEquals(0, at(53.03004, -1.19))

    @Test fun crossesTileEdges() {
        assertEquals(70, at(53.049995, -1.19990, 80.0))
        assertEquals(70, at(53.050095, -1.19502, 80.0))
    }

    @Test fun oneStrayReadingChangesNothing() {
        val t = LimitTracker(limits)
        assertEquals(0, t.update(fix(53.0, -1.19)))
        assertEquals(30, t.update(fix(53.0, -1.1899)))
        // Stopped at lights: kept.
        assertEquals(30, t.update(fix(53.0, -1.1899, null, 0.0)))
        // Two readings off the map are a wobble, the third means it.
        assertEquals(30, t.update(fix(53.0003, -1.1899)))
        assertEquals(30, t.update(fix(53.0003, -1.1898)))
        assertEquals(0, t.update(fix(53.0003, -1.1897)))
    }

    @Test fun dropsTheLimitOnceTheMapStopsSaying() {
        val t = LimitTracker(limits)
        t.update(fix(53.0, -1.182)); t.update(fix(53.0, -1.181))
        assertEquals(30, t.limit)
        for (i in 0 until 4) t.update(fix(53.0, -1.1790 + i * .0002))
        assertEquals(0, t.limit)
    }

    @Test fun refusesACutShortFile() {
        val f = File.createTempFile("limits", ".bin")
        f.writeBytes(source.readBytes().let { it.copyOf(it.size - 3) })
        assertNull(runCatching { Limits(f) }.getOrNull())
        f.delete()
    }

    @Test fun slowDownUsesTheRoadOnlyWhenTheCameraHasNoLimit() {
        val at35 = fix(53.0, -1.19, speed = 35 * MPH)
        fun camera(limit: Int) = Camera(53.0, -1.18, Kind.FIXED, limit, emptyList(), "")
        assertEquals(true, tooFast(at35, camera(0), 30))
        assertEquals(false, tooFast(at35, camera(40), 30))
        assertEquals(false, tooFast(at35, camera(0), 0))
    }
}
