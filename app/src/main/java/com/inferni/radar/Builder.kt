package com.inferni.radar

import java.io.Reader
import kotlin.math.*

/** Turns an OpenStreetMap answer into the app's camera list. No Android code: the PC build and the phone both use it. */
class Builder private constructor(private val metric: Boolean) {
    private class Way(val lat: DoubleArray, val lon: DoubleArray, val name: String, val limit: Int, val oneway: Boolean)
    private class Node(val lat: Double, val lon: Double, val tags: Map<String, String>)
    private class Member(val type: String, val ref: Long, val role: String)
    private class Relation(val tags: Map<String, String>, val members: List<Member>)
    private class Cam(val lat: Double, val lon: Double, val kind: Kind, val limit: Int, val roads: MutableList<Double>,
        val name: String, val paths: MutableList<List<Point>>, val heads: MutableList<Double>)

    private val nodes = LinkedHashMap<Long, Node>()
    private val ways = LinkedHashMap<Long, Way>()
    private val relations = ArrayList<Relation>()
    private var date = ""

    companion object {
        /** Throws when the answer is broken or cut short. */
        fun build(reader: Reader, metric: Boolean): List<String> = Builder(metric).run { read(reader); listOf("#$date") + cameras() + zones() }

        private val UK = Regex("""\s*(\d+)\s*(mph)?\s*""")
        private val KMH = Regex("""\s*(\d+)\s*(km/?h)?\s*""")
    }

    private fun limit(text: String?): Int = text?.let { (if (metric) KMH else UK).matchEntire(it) }?.groupValues?.get(1)?.toIntOrNull()
        ?.takeIf { it % 10 == 0 && it in (if (metric) 20..140 else 20..70) } ?: 0

    private fun strings(v: Any?): Map<String, String> =
        (v as? Map<*, *>).orEmpty().entries.associate { it.key.toString() to it.value.toString() }

    private fun read(reader: Reader) {
        val json = Json(reader)
        var complete = false
        json.members { key ->
            when (key) {
                "osm3s" -> date = strings(json.value())["timestamp_osm_base"].orEmpty().take(10)
                "remark" -> error("OpenStreetMap: ${json.value()}")
                "elements" -> { json.items { element(json.value() as Map<*, *>) }; complete = true }
                else -> json.value()
            }
        }
        check(complete && date.length == 10) { "incomplete answer" }
    }

    private fun element(e: Map<*, *>) {
        val id = (e["id"] as Double).toLong()
        val tags = strings(e["tags"])
        when (e["type"]) {
            "node" -> nodes[id] = Node(e["lat"] as Double, e["lon"] as Double, tags)
            "relation" -> relations += Relation(tags, (e["members"] as List<*>).map { m ->
                (m as Map<*, *>).let { Member(it["type"].toString(), (it["ref"] as Double).toLong(), it["role"].toString()) }
            })
            "way" -> {
                val g = (e["geometry"] as? List<*>).orEmpty().filterIsInstance<Map<*, *>>()
                if (g.size > 1) ways[id] = Way(DoubleArray(g.size) { g[it]["lat"] as Double }, DoubleArray(g.size) { g[it]["lon"] as Double },
                    (tags["ref"] ?: tags["name"].orEmpty()).replace(Regex("\\s+"), " "), limit(tags["maxspeed"]),
                    tags["oneway"] == "yes" || tags["junction"] == "roundabout" || (tags["highway"] == "motorway" && tags["oneway"] != "no"))
            }
        }
    }

    // ---- cameras

    private fun cell(lat: Double, lon: Double) = floor(lat * 200).toLong() * 1000000 + floor(lon * 200).toLong()
    private fun spot(lat: Double, lon: Double) = (lat * 1e7).roundToLong() * 4000000000L + (lon * 1e7).roundToLong()

    private class Near(val way: Way, val off: Double, val segment: Int, val part: Double, val heading: Double)

    private fun nearest(lat: Double, lon: Double, w: Way): Near {
        val kx = 111320 * cos(Math.toRadians(lat))
        var best = Near(w, 1e9, 0, 0.0, 0.0)
        for (i in 0 until w.lat.size - 1) {
            val ax = (w.lon[i] - lon) * kx; val ay = (w.lat[i] - lat) * 110540
            val dx = (w.lon[i + 1] - w.lon[i]) * kx; val dy = (w.lat[i + 1] - w.lat[i]) * 110540
            val len = dx * dx + dy * dy
            if (len == 0.0) continue
            val t = (-(ax * dx + ay * dy) / len).coerceIn(0.0, 1.0)
            val off = hypot(ax + t * dx, ay + t * dy)
            if (off < best.off) best = Near(w, off, i, t, (Math.toDegrees(atan2(dx, dy)) + 360) % 360)
        }
        return best
    }

    private fun cameras(): List<String> {
        val found = LinkedHashMap<Long, Pair<Kind, Int>>()
        for ((id, n) in nodes) {
            val t = n.tags
            if (t["highway"] != "speed_camera" || t["active"] == "no") continue
            val s = listOf("enforcement", "speed_camera", "speed_camera_type", "speed_camera:type").joinToString(" ") { t[it].orEmpty() }.lowercase()
            val kind = if ("average" in s || "specs" in s || t["average_speed"] == "yes") Kind.AVERAGE
                else if ("traffic_signals" in s || "red_light" in s) Kind.RED else Kind.FIXED
            found[id] = kind to limit(t["maxspeed"])
        }
        for (r in relations) {
            val kind = when (r.tags["enforcement"]) {
                "maxspeed", "traffic_signals;maxspeed" -> Kind.FIXED
                "average_speed" -> Kind.AVERAGE
                "traffic_signals", "red_light_camera" -> Kind.RED
                else -> continue
            }
            for (m in r.members) if (m.type == "node" && m.role == "device" && m.ref in nodes) {
                val old = found[m.ref] ?: (kind to 0)
                found[m.ref] = (if (kind == Kind.AVERAGE) kind else old.first) to (if (old.second > 0) old.second else limit(r.tags["maxspeed"]))
            }
        }

        // Where the watched traffic comes from, for cameras where every speed or light relation says so.
        val froms = HashMap<Long, MutableList<Node>>()
        val unsure = HashSet<Long>()
        for (r in relations) {
            if (r.tags["enforcement"] !in listOf("maxspeed", "traffic_signals;maxspeed", "traffic_signals", "red_light_camera")) continue
            val from = r.members.filter { it.role == "from" && it.type == "node" }.mapNotNull { nodes[it.ref] }
            for (m in r.members) if (m.type == "node" && m.role == "device") {
                if (from.isEmpty()) unsure += m.ref else froms.getOrPut(m.ref) { ArrayList() }.addAll(from)
            }
        }

        val grid = HashMap<Long, MutableSet<Way>>()
        val joins = HashMap<Long, MutableList<Pair<Way, Int>>>()
        for (w in ways.values) for (i in w.lat.indices) {
            joins.getOrPut(spot(w.lat[i], w.lon[i])) { ArrayList(2) } += w to i
            // Long straight roads have few points, so mark the cells in between as well.
            val steps = if (i == 0) 1 else max(1, (distance(w.lat[i - 1], w.lon[i - 1], w.lat[i], w.lon[i]) / 200).toInt() + 1)
            for (s in 1..steps) {
                val f = s.toDouble() / steps; val j = max(0, i - 1)
                grid.getOrPut(cell(w.lat[j] + (w.lat[i] - w.lat[j]) * f, w.lon[j] + (w.lon[i] - w.lon[j]) * f)) { LinkedHashSet() } += w
            }
        }

        val merged = ArrayList<Cam>()
        for ((id, what) in found) {
            val n = nodes.getValue(id)
            val around = LinkedHashSet<Way>()
            for (y in -1..1) for (x in -1..1) grid[cell(n.lat + y * .005, n.lon + x * .005)]?.let(around::addAll)
            val near = around.map { nearest(n.lat, n.lon, it) }.filter { it.off <= 25 }.sortedBy { it.off }
            // Every road within 6 m of the closest: at a junction we can't tell which one is watched.
            val close = near.filter { it.off <= near[0].off + 6 }
            val roads = ArrayList<Double>()
            for (c in close) (c.heading % 180).let { b -> if (roads.all { roadAngle(b, it) > 12 }) roads += b }
            val limit = if (what.second > 0) what.second else close.firstOrNull()?.way?.limit ?: 0
            val name = close.firstOrNull()?.way?.name.orEmpty()
            // The other side of a dual carriageway counts too.
            val paths = near.filter { c -> c in close || roadAngle(c.heading, close[0].heading) < 20 }.take(4)
                .flatMap { listOfNotNull(approach(it, true, joins), approach(it, false, joins)) }.toMutableList()
            val heads = ArrayList<Double>()
            if (id !in unsure && found[id]!!.first != Kind.AVERAGE) for (f in froms[id].orEmpty()) {
                if (distance(f.lat, f.lon, n.lat, n.lon) < 5) { heads.clear(); break }
                heads += bearing(Point(f.lat, f.lon), Point(n.lat, n.lon))
            }
            if (heads.isNotEmpty() && paths.isNotEmpty()) {
                // A path runs from the camera back towards the traffic, so it points against the traffic.
                val watched = paths.filter { p -> heads.any { angle(bearing(p[0], p[1]), it) >= 90 } }
                // No road fits: the map contradicts itself, so warn both ways rather than not at all.
                if (watched.isEmpty()) heads.clear() else paths.retainAll(watched.toSet())
            }
            // Several boxes at one spot are one warning, not several.
            val twin = merged.find { it.kind == what.first && it.limit == limit && it.name == name &&
                abs(it.lat - n.lat) < .0005 && distance(it.lat, it.lon, n.lat, n.lon) < 40 }
            if (twin != null) {
                roads.forEach { b -> if (b !in twin.roads) twin.roads += b }
                twin.paths += paths
                if (heads.isEmpty() || twin.heads.isEmpty()) twin.heads.clear() else twin.heads += heads
            } else merged += Cam(n.lat, n.lon, what.first, limit, roads, name, paths, heads)
        }
        return merged.sortedWith(compareBy({ it.lat }, { it.lon })).map { c ->
            String.format(java.util.Locale.US, "%.6f\t%.6f\t", c.lat, c.lon) + "${c.kind.ordinal}\t${c.limit}\t" +
                c.roads.joinToString(",") { it.roundToInt().toString() } + "\t${c.name}\t" +
                c.paths.map { encode(it, c.lat, c.lon) }.distinct().joinToString("|") +
                (if (c.heads.isEmpty()) "" else "\t" + c.heads.map { it.roundToInt() % 360 }.distinct().joinToString(","))
        }
    }

    /** The road leading to a camera, walked backwards for up to 600 m, from the camera outwards. */
    private fun approach(from: Near, up: Boolean, joins: Map<Long, List<Pair<Way, Int>>>): List<Point>? {
        var w = from.way
        // Walking outwards goes against the traffic, so a one-way road can only be walked towards its start.
        if (w.oneway && up) return null
        var step = if (up) 1 else -1
        var i = if (up) from.segment + 1 else from.segment
        val a = from.segment
        val path = arrayListOf(Point(w.lat[a] + (w.lat[a + 1] - w.lat[a]) * from.part, w.lon[a] + (w.lon[a + 1] - w.lon[a]) * from.part))
        var length = 0.0
        val used = hashSetOf(w)
        while (length < 600) {
            while (i in w.lat.indices && length < 600) {
                val q = Point(w.lat[i], w.lon[i])
                val d = distance(path.last().lat, path.last().lon, q.lat, q.lon)
                if (d > .5) { path += q; length += d }
                i += step
            }
            if (length >= 600 || path.size < 2) break
            val end = i - step
            val heading = bearing(path[path.size - 2], path.last())
            // Follow the same road on, or else the straightest one.
            var best = 1e9
            var next: Triple<Way, Int, Int>? = null
            for ((o, at) in joins[spot(w.lat[end], w.lon[end])].orEmpty()) if (o !in used) for (s in intArrayOf(1, -1)) {
                if (at + s !in o.lat.indices || (o.oneway && s == 1)) continue
                val turn = angle(heading, bearing(Point(o.lat[at], o.lon[at]), Point(o.lat[at + s], o.lon[at + s])))
                val same = o.name.isNotEmpty() && o.name == w.name
                if (turn > (if (same) 100 else 50)) continue
                val score = turn - if (same) 60 else 0
                if (score < best) { best = score; next = Triple(o, at + s, s) }
            }
            val (o, at, s) = next ?: break
            w = o; i = at; step = s; used += o
        }
        return if (length < 60) null else thin(path)
    }

    private fun bearing(a: Point, b: Point) = offset(a.lat, a.lon, b.lat, b.lon).let { (Math.toDegrees(atan2(it.first, it.second)) + 360) % 360 }

    /** Drops points that change the line by less than 3 m. */
    private fun thin(p: List<Point>): List<Point> {
        if (p.size < 3) return p
        var worst = 0.0
        var at = 0
        for (i in 1 until p.size - 1) {
            val (bx, by) = offset(p[0].lat, p[0].lon, p.last().lat, p.last().lon)
            val (x, y) = offset(p[0].lat, p[0].lon, p[i].lat, p[i].lon)
            val len = bx * bx + by * by
            val t = if (len == 0.0) 0.0 else ((x * bx + y * by) / len).coerceIn(0.0, 1.0)
            val d = hypot(x - t * bx, y - t * by)
            if (d > worst) { worst = d; at = i }
        }
        if (worst < 3) return listOf(p[0], p.last())
        return thin(p.subList(0, at + 1)).dropLast(1) + thin(p.subList(at, p.size))
    }

    // ---- average speed zones

    private fun zones(): List<String> = relations.filter { it.tags["enforcement"] == "average_speed" }.flatMap { r ->
        val parts = r.members.filter { it.type == "way" && (it.role == "section" || it.role == "") }.mapNotNull { ways[it.ref] }
        val limit = limit(r.tags["maxspeed"]).takeIf { it > 0 } ?: parts.map { it.limit }.distinct().singleOrNull() ?: 0
        val chains = chains(parts)
        // Two lines of about the same length are the two sides of a dual carriageway.
        // Anything else is a zone with holes in it: its length would be wrong, so it is left out.
        val good = chains.size == 1 || (chains.size == 2 && chains.minOf(::length) > .75 * chains.maxOf(::length))
        if (limit == 0 || !good) emptyList()
        else chains.map(::thin).filter { length(it) >= 250 }.map { line ->
            val name = parts.groupingBy { it.name }.eachCount().filter { it.key.isNotEmpty() }.maxByOrNull { it.value }?.key.orEmpty()
            val first = line[0]
            String.format(java.util.Locale.US, "Z\t%.6f\t%.6f\t", first.lat, first.lon) +
                "$limit\t${if (parts.all { it.oneway }) 1 else 0}\t$name\t${encode(line, first.lat, first.lon)}"
        }
    }.distinct()

    private fun length(p: List<Point>) = p.zipWithNext { a, b -> distance(a.lat, a.lon, b.lat, b.lon) }.sum()

    /** Joins road pieces end to end. One-way pieces are never turned round. */
    private fun chains(parts: List<Way>): List<List<Point>> {
        val left = parts.toMutableList()
        val out = ArrayList<List<Point>>()
        fun points(w: Way) = List(w.lat.size) { Point(w.lat[it], w.lon[it]) }
        fun gap(a: Point, b: Point) = distance(a.lat, a.lon, b.lat, b.lon)
        while (left.isNotEmpty()) {
            var line = points(left.removeAt(0))
            while (true) {
                var best = 30.0
                var join: (() -> List<Point>)? = null
                var used: Way? = null
                for (w in left) {
                    val p = points(w)
                    val options = if (w.oneway) listOf(p) else listOf(p, p.reversed())
                    for (o in options) {
                        gap(line.last(), o[0]).let { if (it < best) { best = it; used = w; join = { line + o } } }
                        gap(o.last(), line[0]).let { if (it < best) { best = it; used = w; join = { o + line } } }
                    }
                }
                val j = join ?: break
                line = j(); left.remove(used)
            }
            out += line
        }
        return out
    }
}

/** Points as whole steps of 0.00001 degree (about 1 m) from a base point. */
fun encode(p: List<Point>, lat: Double, lon: Double) =
    p.joinToString(" ") { "${((it.lat - lat) * 1e5).roundToInt()},${((it.lon - lon) * 1e5).roundToInt()}" }

fun decode(s: String, lat: Double, lon: Double): List<Point> = s.split(' ').map { q ->
    val c = q.indexOf(',')
    Point(lat + q.substring(0, c).toInt() / 1e5, lon + q.substring(c + 1).toInt() / 1e5)
}

/** A small JSON reader that never holds the whole file, which is about 50 MB. */
class Json(private val input: Reader) {
    private val buffer = CharArray(1 shl 16)
    private var size = 0
    private var at = 0

    private fun peek(): Char {
        if (at == size) { size = input.read(buffer); at = 0; if (size <= 0) { size = 0; error("the answer was cut short") } }
        return buffer[at]
    }
    private fun next() = peek().also { at++ }
    private fun skip(): Char { while (peek().isWhitespace()) at++; return peek() }
    private fun expect(c: Char) { val g = skip(); check(g == c) { "expected $c, got $g" }; at++ }

    fun members(each: (String) -> Unit) {
        expect('{')
        if (skip() == '}') { at++; return }
        while (true) {
            skip(); val k = string(); expect(':'); each(k)
            skip(); if (next() == '}') return
        }
    }
    fun items(each: () -> Unit) {
        expect('[')
        if (skip() == ']') { at++; return }
        while (true) { each(); skip(); if (next() == ']') return }
    }
    fun value(): Any? = when (skip()) {
        '{' -> HashMap<String, Any?>().also { m -> members { m[it] = value() } }
        '[' -> ArrayList<Any?>().also { l -> items { l += value() } }
        '"' -> string()
        else -> {
            val s = StringBuilder()
            while (peek().let { it.isLetterOrDigit() || it in "+-." }) s.append(next())
            when (val t = s.toString()) { "true" -> true; "false" -> false; "null" -> null; else -> t.toDouble() }
        }
    }
    private fun string(): String {
        expect('"')
        val s = StringBuilder()
        while (true) when (val c = next()) {
            '"' -> return s.toString()
            '\\' -> when (val e = next()) {
                'n' -> s.append('\n'); 't' -> s.append('\t'); 'r' -> s.append('\r'); 'b' -> s.append('\b'); 'f' -> s.append('\u000c')
                'u' -> s.append(String(CharArray(4) { next() }).toInt(16).toChar())
                else -> s.append(e)
            }
            else -> s.append(c)
        }
    }
}
