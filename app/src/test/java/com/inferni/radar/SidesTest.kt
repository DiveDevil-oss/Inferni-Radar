package com.inferni.radar

import org.junit.Assert.*
import org.junit.Test
import java.io.StringReader

class SidesTest {
    /** A two-way road running north, a camera half way, and a relation saying it watches northbound traffic. */
    private fun list(relation: Boolean): List<String> {
        val road = (0..10).joinToString(",") { """{"lat":${52.0 + it * .001},"lon":-1.0}""" }
        val rel = if (!relation) "" else """,{"type":"relation","id":3,"tags":{"enforcement":"maxspeed"},"members":[{"type":"node","ref":1,"role":"device"},{"type":"node","ref":2,"role":"from"}]}"""
        return Builder.build(StringReader("""{"osm3s":{"timestamp_osm_base":"2026-12-29"},"elements":[
            {"type":"node","id":1,"lat":52.005,"lon":-1.0,"tags":{"highway":"speed_camera","maxspeed":"30 mph"}},
            {"type":"node","id":2,"lat":52.003,"lon":-1.0},
            {"type":"way","id":4,"tags":{"highway":"primary"},"geometry":[$road]}$rel]}"""), false)
    }

    private fun warns(lines: List<String>, lat: Double, heading: Double) =
        Engine(parseCameras(lines.asSequence())).update(Fix(lat, -1.0, 13.0, heading)).threat != null

    @Test fun onlyTheWatchedDirection() {
        val l = list(true)
        assertTrue(warns(l, 52.003, 0.0))
        assertFalse(warns(l, 52.007, 180.0))
    }

    @Test fun bothWaysWhenTheMapDoesNotSay() {
        val l = list(false)
        assertTrue(warns(l, 52.003, 0.0))
        assertTrue(warns(l, 52.007, 180.0))
    }
}
