package com.inferni.radar

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.StringReader

class ZonesAndBendsTest {
    private val lines = File("src/main/assets/cameras_GB.tsv").readLines()
    private val cams = parseCameras(lines.asSequence())
    private val zones = parseZones(lines.asSequence())

    private class Trip(val events: List<ZoneEvent>, val average: Double, val holds: List<Double>)
    private fun drive(points: List<Point>, speeds: (Int) -> Double): Trip {
        val t = ZoneTracker(zones)
        val events = ArrayList<ZoneEvent>(); val holds = ArrayList<Double>()
        // one metre steps, then pick one per second at the wanted speed
        val fine = Drive(points, 1.0).fixes().toList()
        var at = 0.0; var s = 0
        while (at < fine.size) {
            val v = speeds(s)
            val f = fine[at.toInt()]
            t.update(Fix(f.lat, f.lon, v, f.heading), s.toDouble())?.holdTo?.let { holds += it }
            t.event?.let { events += it }
            at += v; s++
        }
        // drive on past the end, away from the road
        val f = fine.last()
        for (i in 1..12) { t.update(Fix(f.lat + i * .001, f.lon, 13.0, 0.0), s + i.toDouble()); t.event?.let { events += it } }
        return Trip(events, t.lastAverage, holds)
    }

    @Test fun everyZoneMeasuresTheRightAverage() {
        assertTrue("${zones.size} zones", zones.size >= 50)
        var good = 0
        val bad = ArrayList<String>()
        for (z in zones) {
            val v = z.limit * MPH * .9
            val r = drive(z.forward.points) { v }
            if (r.events == listOf(ZoneEvent.START, ZoneEvent.END) && Math.abs(r.average - v) < v * .04) good++
            else bad += "${z.name} ${z.limit} ${z.forward.length.toInt()} m ${r.events} ${r.average / MPH}"
        }
        println("zones: $good of ${zones.size} measured within 4%; not: $bad")
        assertTrue(bad.toString(), bad.size * 10 <= zones.size)
    }

    @Test fun averageIsRightFromTheStart() {
        val z = zones.filter { it.oneway }.maxByOrNull { it.forward.length }!!
        val p = z.forward.points
        // come from 100 m before the zone
        val lead = Point(p[0].lat * 2 - p[1].lat, p[0].lon * 2 - p[1].lon)
        val v = z.limit * MPH
        val t = ZoneTracker(listOf(z))
        val got = Drive(listOf(lead) + p, v).fixes().withIndex().mapNotNull { (s, f) -> t.update(f, s.toDouble())?.average }.toList()
        assertTrue(got.size > 20)
        for (a in got) assertEquals(v, a, v * .05)
    }

    @Test fun tooFastSaysHowSlowToGo() {
        val z = zones.maxByOrNull { it.forward.length }!!
        val v = z.limit * MPH
        // too fast for the first half, then the advised speed
        val half = (z.forward.length / 2 / (v * 1.2)).toInt()
        val r = drive(z.forward.points) { if (it < half) v * 1.2 else v * .8 }
        assertTrue(ZoneEvent.OVER in r.events)
        assertTrue(r.holds.isNotEmpty() && r.holds.all { it < v })
        assertTrue("average ${r.average / v}", r.average < v * 1.01)
    }

    /** Every camera whose road bends sharply in the last 300 m: is the warning earlier now? */
    @Test fun bends() {
        var bends = 0; var before = 0; var after = 0
        for (c in cams) for (p in c.paths) {
            val way = p.reversed()
            val fixes = Drive(way, 35 * MPH).fixes().toList()
            if (fixes.size < 24) continue
            val last = fixes.takeLast(20)
            if (angle(last.first().heading!!, last.last().heading!!) < 60) continue
            bends++
            fun notice(paths: List<List<Point>>): Int {
                val e = Engine(listOf(Camera(c.lat, c.lon, c.kind, c.limit, c.roads, c.name, paths)))
                val i = fixes.indexOfFirst { f -> e.update(f).alerts.any { it.stage != Stage.PASSED } }
                return if (i < 0) 0 else fixes.size - i
            }
            if (notice(emptyList()) < 10) before++
            if (notice(c.paths) < 10) after++
        }
        println("bends: $bends sharp approaches, under 10 s notice: $before before, $after now")
        assertTrue(bends > 50 && after < before)
        assertTrue(after * 50 <= bends)
    }

    @Test fun refusesBrokenDownloads() {
        for (bad in listOf("", "<html>busy</html>", """{"osm3s":{"timestamp_osm_base":"2026-12-28T00:00:00Z"},"elements":[{"type":"node"""",
            """{"osm3s":{"timestamp_osm_base":"2026-12-28T00:00:00Z"},"elements":[],"remark":"runtime error: timed out"}"""))
            assertThrows(Exception::class.java) { Builder.build(StringReader(bad), false) }
    }
}
