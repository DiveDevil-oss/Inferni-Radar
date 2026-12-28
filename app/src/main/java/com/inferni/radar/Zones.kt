package com.inferni.radar

import kotlin.math.*

/** A stretch of road between average speed cameras. */
class Zone(val limit: Int, val name: String, val oneway: Boolean, points: List<Point>, val metric: Boolean = false) {
    val unit = speedUnit(metric)
    val forward = Route(points, emptyList())
    val back = if (oneway) null else Route(points.reversed(), emptyList())
    private val south = points.minOf { it.lat } - .001
    private val north = points.maxOf { it.lat } + .001
    private val west = points.minOf { it.lon } - .001
    private val east = points.maxOf { it.lon } + .001
    fun around(f: Fix) = f.lat in south..north && f.lon in west..east
}

fun parseZones(lines: Sequence<String>, metric: Boolean = false): List<Zone> = lines.filter { it.startsWith("Z\t") }.map { l ->
    val f = l.split('\t')
    Zone(f[3].toInt(), f[5], f[4] == "1", decode(f[6], f[1].toDouble(), f[2].toDouble()), metric)
}.toList()

class ZoneState(
    val zone: Zone, val average: Double, val left: Double,
    /** Speed for the rest of the zone that brings the average down to the limit. Null when it is fine already. */
    val holdTo: Double?,
    /** False when the driver joined part way along, so the cameras may count differently. */
    val whole: Boolean,
)

enum class ZoneEvent { START, OVER, END }

/** Measures the average like the cameras do: distance along the road divided by time. */
class ZoneTracker(zones: List<Zone>) {
    private val zones = zones.toMutableList()
    fun add(more: List<Zone>) { zones += more }

    private class Run(val zone: Zone, val line: Route, val from: Double, val since: Double) {
        var at = from
        var seenAt = since
        var hits = 1
        var told = -1e9
    }
    private var run: Run? = null
    private var tries = ArrayList<Run>()
    var state: ZoneState? = null
        private set
    var event: ZoneEvent? = null
        private set
    var lastAverage = 0.0
        private set

    /** [now] is in seconds. */
    fun update(fix: Fix, now: Double): ZoneState? {
        event = null
        val r = run
        if (r != null) {
            val at = r.line.locate(fix, 30.0, 45.0)
            // Forward only: a jump back along the road is another road or a U-turn.
            if (at != null && at >= r.at - 30) {
                r.at = max(r.at, at)
                r.seenAt = now
            }
            val left = r.line.length - r.at
            val gone = r.at - r.from
            val time = r.seenAt - r.since
            if (left < 15 || now - r.seenAt > (if (left < 120) 3 else 8)) {
                run = null; state = null
                if (left < 120 && time > 0) { lastAverage = gone / time; event = ZoneEvent.END }
                return null
            }
            val average = if (time > 0 && gone > 0) gone / time else fix.speed
            val limit = r.zone.limit * r.zone.unit
            val over = average > limit + .3 && gone > 60
            val spare = (gone + left) / limit - time
            val hold = if (!over) null else if (spare <= 0) 0.0 else left / spare
            if (over && average > limit + MPH && now - r.told > 25) { r.told = now; event = ZoneEvent.OVER }
            return ZoneState(r.zone, average, left, hold, r.from < 150).also { state = it }
        }
        if (fix.speed < 3 || fix.heading == null) return null
        val next = ArrayList<Run>()
        for (z in zones) if (z.around(fix)) for (line in listOfNotNull(z.forward, z.back)) {
            val old = tries.find { it.line === line }
            val at = line.locate(fix, 25.0, 30.0) ?: continue
            // At exactly 0 the car has not reached the start yet: timing now would make the average too low.
            if (at <= 0 || line.length - at < 150) continue
            if (old != null && at > old.at) { old.at = at; old.seenAt = now; old.hits++; next += old }
            else next += Run(z, line, at, now)
        }
        tries = next
        // Three readings in a row, so crossing a zone at a junction does not start it.
        next.filter { it.hits >= 3 }.maxByOrNull { it.line.length - it.at }?.let {
            run = it; tries = ArrayList(); event = ZoneEvent.START
            state = ZoneState(it.zone, (it.at - it.from) / max(.1, now - it.since), it.line.length - it.at, null, it.from < 150)
        }
        return state
    }
}
