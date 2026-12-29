package com.inferni.radar

import kotlin.math.*

/** Everything that decides when to warn. No Android code in here, so it can be tested on its own. */
enum class Kind(val spoken: String) {
    FIXED("Speed camera"), AVERAGE("Average speed camera"), RED("Red light camera"), MINE("Your saved camera"), VAN("Mobile camera spot")
}

class Camera(
    val lat: Double, val lon: Double, val kind: Kind, val limit: Int,
    /** Directions of the road(s) at the camera, 0-179. Empty = not known. */
    val roads: List<Double>, val name: String,
    /** The roads leading to the camera, each from the camera outwards. */
    val paths: List<List<Point>> = emptyList(),
    val metric: Boolean = false,
    /** Traffic directions the camera watches, 0-359. Empty = not known, so both. */
    val heads: List<Double> = emptyList(),
)

class Point(val lat: Double, val lon: Double)

class Fix(val lat: Double, val lon: Double, val speed: Double, val heading: Double?)

class Threat(val camera: Camera, val metres: Double)

enum class Stage { AHEAD, CLOSE, PASSED }

class Alert(val stage: Stage, val camera: Camera, val metres: Double)

class Picture(
    /** Nearest camera being warned about right now. */
    val threat: Threat?,
    /** Next camera on the route, however far away. */
    val nextOnRoute: Threat?,
    val leftOnRoute: Int,
    val offRoute: Boolean,
    val alerts: List<Alert>,
)

const val MPH = 0.44704

fun angle(a: Double, b: Double): Double = abs(((a - b) % 360 + 540) % 360 - 180)

/** Difference between a heading and a road, which can be driven both ways. */
fun roadAngle(heading: Double, road: Double): Double = angle(heading, road).let { min(it, 180 - it) }

/** East and north distance in metres. Accurate enough over the few miles used here. */
fun offset(lat: Double, lon: Double, toLat: Double, toLon: Double): Pair<Double, Double> =
    (toLon - lon) * 111320 * cos(Math.toRadians((lat + toLat) / 2)) to (toLat - lat) * 110540

/** False only when the map says the camera watches the other direction. */
fun watches(c: Camera, heading: Double) = c.heads.isEmpty() || c.heads.any { angle(heading, it) <= 100 }

fun distance(lat: Double, lon: Double, toLat: Double, toLon: Double): Double =
    offset(lat, lon, toLat, toLon).let { hypot(it.first, it.second) }

fun parseCameras(lines: Sequence<String>, metric: Boolean = false): List<Camera> = lines.filter { it.isNotBlank() && it[0] != '#' && it[0] != 'Z' }.map { l ->
    val f = l.split('\t')
    Camera(f[0].toDouble(), f[1].toDouble(), Kind.entries[f[2].toInt()], f[3].toInt(),
        f[4].split(',').filter { it.isNotEmpty() }.map { it.toDouble() }, f[5],
        f.getOrNull(6).orEmpty().split('|').filter { it.isNotEmpty() }.map { decode(it, f[0].toDouble(), f[1].toDouble()) }, metric,
        f.getOrNull(7).orEmpty().split(',').filter { it.isNotEmpty() }.map { it.toDouble() })
}.toList()

class Route(val points: List<Point>, cameras: Collection<Camera>) {
    private val along = DoubleArray(points.size)
    /** Cameras on the route with their distance from its start, in driving order. */
    val cameras: List<Pair<Camera, Double>>
    val length get() = along.last()

    init {
        require(points.size >= 2) { "a route needs two points" }
        for (i in 1 until points.size)
            along[i] = along[i - 1] + distance(points[i - 1].lat, points[i - 1].lon, points[i].lat, points[i].lon)
        val s = points.minOf { it.lat } - .001; val n = points.maxOf { it.lat } + .001
        val w = points.minOf { it.lon } - .001; val e = points.maxOf { it.lon } + .001
        this.cameras = cameras.filter { it.lat in s..n && it.lon in w..e }.mapNotNull { c ->
            var best = 30.0
            var at = -1.0
            for (i in 0 until points.size - 1) {
                val hit = project(c.lat, c.lon, i)
                if (hit.off < best && watches(c, hit.heading) && (c.roads.isEmpty() || c.roads.any { roadAngle(hit.heading, it) <= 35 })) {
                    best = hit.off; at = hit.along
                }
            }
            if (at >= 0) c to at else null
        }.sortedBy { it.second }
    }

    class Hit(val off: Double, val along: Double, val heading: Double)

    private fun project(lat: Double, lon: Double, i: Int): Hit {
        val a = points[i]; val b = points[i + 1]
        val (ax, ay) = offset(lat, lon, a.lat, a.lon)
        val (bx, by) = offset(lat, lon, b.lat, b.lon)
        val dx = bx - ax; val dy = by - ay
        val len = dx * dx + dy * dy
        val t = if (len == 0.0) 0.0 else (-(ax * dx + ay * dy) / len).coerceIn(0.0, 1.0)
        return Hit(hypot(ax + t * dx, ay + t * dy), along[i] + t * (along[i + 1] - along[i]),
            (Math.toDegrees(atan2(dx, dy)) + 360) % 360)
    }

    private var last = -1.0

    /** Where the car is on the route, or null when it has left it. */
    fun locate(fix: Fix, reach: Double = 50.0, slack: Double = 75.0): Double? {
        var best: Hit? = null
        var bestScore = Double.MAX_VALUE
        for (i in 0 until points.size - 1) {
            val h = project(fix.lat, fix.lon, i)
            if (h.off > reach) continue
            if (fix.heading != null && fix.speed > 4 && angle(fix.heading, h.heading) > slack) continue
            // A route can cross itself: prefer the part near where the car last was.
            val score = h.off + if (last >= 0) min(abs(h.along - last), 2000.0) * .05 else 0.0
            if (score < bestScore) { best = h; bestScore = score }
        }
        return best?.along?.also { last = it }
    }
}

class Engine(cameras: Collection<Camera>) {
    private val grid = HashMap<Long, MutableList<Camera>>()
    var route: Route? = null

    private class Track(var stage: Stage, var nearest: Double, var misses: Int = 0)
    private val tracks = HashMap<Camera, Track>()
    private val done = HashMap<Camera, Fix>()

    init { cameras.forEach(::add) }

    private fun cell(lat: Double, lon: Double) = floor(lat * 50).toLong() * 100000 + floor(lon * 50).toLong()

    fun add(c: Camera) { grid.getOrPut(cell(c.lat, c.lon)) { ArrayList() }.add(c) }

    fun remove(c: Camera) { grid[cell(c.lat, c.lon)]?.remove(c); tracks.remove(c); done.remove(c) }

    fun near(lat: Double, lon: Double, metres: Double): List<Camera> {
        val out = ArrayList<Camera>()
        for (y in -2..2) for (x in -3..3)
            grid[cell(lat + y * .02, lon + x * .02)]?.filterTo(out) { distance(lat, lon, it.lat, it.lon) <= metres }
        return out
    }

    /** About 20 seconds' notice, never under 300 m or over 1.2 km. */
    fun warnAt(speed: Double) = (speed * 20).coerceIn(300.0, 1200.0)
    private fun closeAt(speed: Double) = (speed * 7).coerceIn(90.0, 250.0)

    /** Distance by road when the car is on a road that leads to the camera, round bends included. */
    private fun byRoad(fix: Fix, heading: Double, c: Camera): Double? {
        var found: Double? = null
        for (path in c.paths) {
            var gone = 0.0
            var best = 25.0
            var at = -1.0
            for (i in 0 until path.size - 1) {
                val (ax, ay) = offset(fix.lat, fix.lon, path[i].lat, path[i].lon)
                val (bx, by) = offset(fix.lat, fix.lon, path[i + 1].lat, path[i + 1].lon)
                val dx = bx - ax; val dy = by - ay
                val len = hypot(dx, dy)
                if (len > 0) {
                    val t = (-(ax * dx + ay * dy) / (len * len)).coerceIn(0.0, 1.0)
                    val off = hypot(ax + t * dx, ay + t * dy)
                    // The path runs away from the camera, the car must be coming towards it.
                    if (off < best && angle(heading, Math.toDegrees(atan2(-dx, -dy))) <= 45) { best = off; at = gone + t * len }
                }
                gone += len
            }
            if (at > 0 && (found == null || at < found)) found = at
        }
        return found
    }

    private fun ahead(fix: Fix, c: Camera): Double? {
        val heading = fix.heading ?: return null
        byRoad(fix, heading, c)?.let { return it }
        if (!watches(c, heading)) return null
        val (e, n) = offset(fix.lat, fix.lon, c.lat, c.lon)
        val h = Math.toRadians(heading)
        val along = e * sin(h) + n * cos(h)
        val across = abs(e * cos(h) - n * sin(h))
        if (along <= 0 || across > 25 + along * .5) return null
        // Skip roads crossing ours. Loose on purpose: tighter values warned too late on bends (see RoadsTest).
        val slack = if (along > 150) 80 else 60
        if (c.roads.isNotEmpty() && c.roads.none { roadAngle(heading, it) <= slack }) return null
        return hypot(e, n)
    }

    fun update(fix: Fix): Picture {
        val reach = warnAt(fix.speed)
        val r = route
        val at = r?.locate(fix)
        val onRoute = if (r != null && at != null) r.cameras.filter { it.second > at }.map { Threat(it.first, it.second - at) } else emptyList()
        val seen = HashMap<Camera, Double>()
        onRoute.filter { it.metres <= reach }.forEach { seen[it.camera] = it.metres }
        // The road ahead is always checked too: the driver may not follow the planned route.
        if (fix.speed > 2) for (c in near(fix.lat, fix.lon, reach)) if (c !in seen) ahead(fix, c)?.let { if (it <= reach) seen[c] = it }

        done.entries.removeAll { (c, f) -> distance(fix.lat, fix.lon, c.lat, c.lon) > 500 || (fix.heading != null && f.heading != null && angle(fix.heading, f.heading) > 120) }

        val alerts = ArrayList<Alert>()
        for ((c, m) in seen) {
            if (c in done) continue
            val t = tracks[c]
            if (t == null) {
                val stage = if (m <= closeAt(fix.speed)) Stage.CLOSE else Stage.AHEAD
                tracks[c] = Track(stage, m)
                alerts += Alert(stage, c, m)
            } else {
                t.misses = 0
                t.nearest = min(t.nearest, m)
                if (t.stage == Stage.AHEAD && m <= closeAt(fix.speed)) { t.stage = Stage.CLOSE; alerts += Alert(Stage.CLOSE, c, m) }
            }
        }
        val gone = tracks.filter { (c, _) -> c !in seen }
        for ((c, t) in gone) {
            val m = distance(fix.lat, fix.lon, c.lat, c.lon)
            t.nearest = min(t.nearest, m)
            if (t.nearest <= 60) {
                tracks.remove(c); done[c] = fix
                alerts += Alert(Stage.PASSED, c, m)
            } else if (++t.misses >= 8) tracks.remove(c) // turned off before reaching it
        }
        val threat = seen.filter { it.key !in done }.minByOrNull { it.value }?.let { Threat(it.key, it.value) }
        return Picture(threat, onRoute.firstOrNull(), onRoute.size, r != null && at == null, alerts)
    }
}

fun distanceText(metres: Double, metric: Boolean, spoken: Boolean = false): String {
    if (!metric) return ukDistance(metres, spoken)
    if (metres < 950) {
        val step = if (metres < 200) 10 else 50
        val m = max(step, (metres / step).roundToInt() * step)
        return if (spoken) "$m metres" else "$m m"
    }
    val km = metres / 1000
    if (km >= 10) return "${km.roundToInt()} " + if (spoken) "kilometres" else "km"
    val n = String.format(java.util.Locale.UK, "%.1f", km).removeSuffix(".0")
    return if (!spoken) "$n km" else if (n == "1") "one kilometre" else "$n kilometres"
}

/** UK road distances: yards when near, miles when far. */
fun ukDistance(metres: Double, spoken: Boolean = false): String {
    val yards = metres * 1.09361
    if (yards < 800) {
        val step = if (yards < 200) 10 else 50
        val y = max(step, (yards / step).roundToInt() * step)
        return if (spoken) "$y yards" else "$y yd"
    }
    val miles = metres / 1609.344
    if (!spoken) return if (miles < 10) String.format(java.util.Locale.UK, "%.1f mi", miles) else "${miles.roundToInt()} mi"
    return when {
        miles < .62 -> "half a mile"
        miles < .87 -> "three quarters of a mile"
        miles < 1.2 -> "one mile"
        else -> String.format(java.util.Locale.UK, "%.1f miles", miles)
    }
}
