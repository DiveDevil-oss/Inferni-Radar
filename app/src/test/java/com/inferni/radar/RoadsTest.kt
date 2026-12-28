package com.inferni.radar

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Real roads, no route set: how early is each camera announced, and how many warnings are for other roads? */
class RoadsTest {
    @Test fun realRoads() {
        val files = File("src/test/roads").listFiles { f -> f.name.matches(Regex("r\\d+\\.txt")) }.orEmpty().sorted()
        val cams = File("src/main/assets/cameras_GB.tsv").useLines { parseCameras(it) }
        var total = 0; var missed = 0; var late = 0; var short = 0; var extra = 0; var extraClose = 0; var km = 0.0
        for (f in files) for (mph in listOf(35.0, 55.0)) {
            val pts = f.readLines().map { l -> l.split(',').let { Point(it[0].toDouble(), it[1].toDouble()) } }
            val route = Route(pts, cams)
            val truth = route.cameras.toMap()
            km += route.length / 1000
            val e = Engine(cams)
            val seen = HashMap<Camera, Double>()
            val close = HashSet<Camera>()
            var gone = 0.0
            for (fix in Drive(pts, mph * MPH).fixes()) {
                for (a in e.update(fix).alerts) if (a.stage != Stage.PASSED) {
                    seen.putIfAbsent(a.camera, (truth[a.camera] ?: 0.0) - gone)
                    if (a.stage == Stage.CLOSE) close += a.camera
                }
                gone += mph * MPH
            }
            for ((c, at) in truth) if (at > 400) {
                total++
                val m = seen[c]
                if (m == null) missed++ else { if (m < mph * MPH * 8) late++; if (m < e.warnAt(mph * MPH) * .8) short++ }
            }
            extra += (seen.keys - truth.keys).size
            extraClose += (close - truth.keys).size
        }
        println("roads: ${km.toInt()} km, $total camera passes, missed $missed, under 8 s notice $late, under 80% of full notice $short, other-road warnings $extra ($extraClose reached the close stage)")
        assertTrue("no roads found", files.isNotEmpty())
        File("build/roads.txt").writeText("$missed $late $short $extra $extraClose")
        assertTrue("$late late", late * 50 <= total)
        assertTrue("missed $missed of $total", missed * 50 <= total)
    }
}
