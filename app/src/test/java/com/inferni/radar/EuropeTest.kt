package com.inferni.radar

import org.junit.Assert.*
import org.junit.Test
import java.io.File

class EuropeTest {
    private val assets = File("src/main/assets")
    private val borders = File(assets, "borders.tsv").useLines { Borders(it) }

    @Test fun findsTheCountry() {
        for ((want, lat, lon) in listOf(Triple("PL", 52.23, 21.01), Triple("GB", 52.95, -1.15), Triple("GB", 54.60, -5.93), Triple("IE", 53.35, -6.26),
            Triple("DE", 52.52, 13.40), Triple("FR", 48.86, 2.35), Triple("LU", 49.61, 6.13), Triple("IT", 41.90, 12.49), Triple("MT", 35.90, 14.51),
            Triple("CY", 34.71, 33.02), Triple("ES", 28.12, -15.43), Triple("PT", 38.72, -9.14), Triple("GR", 37.98, 23.73), Triple("SE", 59.33, 18.06),
            Triple("CH", 46.95, 7.45), Triple("PL", 54.35, 18.65), Triple("DK", 55.68, 12.57)))
            assertEquals("$lat $lon", want, borders.find(lat, lon)?.name)
        assertNull("the North Sea", borders.find(56.0, 3.0))
        assertNull("Oslo", borders.find(59.91, 10.75))
    }

    @Test fun neighboursAreReadyBeforeTheBorder() {
        // Frankfurt (Oder), 2 km from Poland
        assertTrue(Country.PL in borders.around(52.34, 14.53))
        assertTrue(Country.DE in borders.around(52.34, 14.53))
    }

    @Test fun bannedCountriesHaveNoCameras() {
        for (c in Country.entries) assertEquals(c.name, c.law != Law.BANNED, File(assets, c.file).exists())
    }

    /** No list may hold a camera that is well inside a banned country. A few just over a friendly border are fine. */
    @Test fun camerasAreInTheirCountry() {
        for (c in Country.entries.filter { it.law != Law.BANNED }) {
            val cams = File(assets, c.file).useLines { parseCameras(it, c.metric) }
            assertTrue(c.name, cams.isNotEmpty())
            val wrong = cams.count { k -> borders.find(k.lat, k.lon).let { it?.law == Law.BANNED } }
            println("lists: ${c.name} ${cams.size} cameras, limit known ${cams.count { it.limit > 0 } * 100 / cams.size}%, wrong side of the rough border $wrong")
            val deep = cams.filter { k -> borders.banned(k.lat, k.lon) }
            assertTrue("${c.name} ${deep.map { "${it.lat},${it.lon}" }}", deep.isEmpty())
        }
    }

    @Test fun drivesInEurope() {
        for (f in File("src/test/roads_eu").listFiles()!!.sorted()) {
            val c = Country.valueOf(f.nameWithoutExtension)
            val cams = File(assets, c.file).useLines { parseCameras(it, c.metric) }
            val pts = f.readLines().map { l -> l.split(',').let { Point(it[0].toDouble(), it[1].toDouble()) } }
            val route = Route(pts, cams)
            val e = Engine(cams)
            val v = 90 / 3.6
            val seen = HashMap<Camera, Double>()
            var gone = 0.0
            val truth = route.cameras.filter { it.second > 700 }.toMap()
            for (fix in Drive(pts, v).fixes()) {
                for (a in e.update(fix).alerts) if (a.stage != Stage.PASSED) seen.putIfAbsent(a.camera, (truth[a.camera] ?: 0.0) - gone)
                gone += v
            }
            val missed = truth.keys.count { it !in seen }
            println("europe: ${c.name} ${(route.length / 1000).toInt()} km, ${truth.size} cameras, missed $missed, under 8 s notice ${truth.keys.count { (seen[it] ?: 1e9) < v * 8 }}, other roads ${(seen.keys - truth.keys).size}")
            assertTrue("${c.name} missed $missed", missed * 50 <= truth.size)
        }
    }

    @Test fun zonesInEurope() {
        for (c in Country.entries.filter { it.law != Law.BANNED && it != Country.GB }) {
            val zones = File(assets, c.file).useLines { parseZones(it, c.metric) }
            if (zones.isEmpty()) continue
            val good = zones.count { z ->
                val v = z.limit * z.unit * .9
                val t = ZoneTracker(listOf(z))
                val got = Drive(z.forward.points, v).fixes().withIndex().mapNotNull { (s, f) -> t.update(f, s.toDouble())?.average }.toList()
                got.size > 3 && Math.abs(got.last() - v) < v * .04
            }
            println("zones abroad: ${c.name} $good of ${zones.size}")
            assertTrue("${c.name} $good of ${zones.size}", good * 10 >= zones.size * 8)
        }
    }

    @Test fun metricWords() {
        assertEquals("300 metres", distanceText(290.0, true, true)); assertEquals("1 km", distanceText(1010.0, true))
        assertEquals("one kilometre", distanceText(1000.0, true, true)); assertEquals("1.2 km", distanceText(1200.0, true))
        assertEquals(27.78, 100 * speedUnit(true), .01)
    }
}
