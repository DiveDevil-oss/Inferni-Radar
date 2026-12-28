package com.inferni.radar

/** Pretend GPS along a list of points, one fix a second. Used by Demo and the tests. */
class Drive(private val points: List<Point>, private val speed: Double) {
    fun fixes(): Sequence<Fix> = sequence {
        var carry = 0.0
        for ((a, b) in points.zipWithNext()) {
            val (e, n) = offset(a.lat, a.lon, b.lat, b.lon)
            val len = Math.hypot(e, n)
            if (len < .5) continue
            val heading = (Math.toDegrees(Math.atan2(e, n)) + 360) % 360
            var d = carry
            while (d < len) {
                yield(Fix(a.lat + (b.lat - a.lat) * d / len, a.lon + (b.lon - a.lon) * d / len, speed, heading))
                d += speed
            }
            carry = d - len
        }
    }
}
