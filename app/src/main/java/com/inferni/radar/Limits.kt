package com.inferni.radar

import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.zip.DataFormatException
import java.util.zip.Inflater
import kotlin.math.*

/**
 * The speed limit of the road being driven, from the file tools/build_limits.py makes. No Android code.
 * The file stays on disk: only the few map tiles around the car are read.
 */
class Limits(file: File) : Closeable {
    private companion object {
        const val TILE = 5000 // 0.05 degree, in steps of 0.00001
        const val NONE = 255
    }

    private val f = RandomAccessFile(file, "r")
    /** Date of the map data. */
    val date: String
    val roads: Int
    private val keys: IntArray
    private val starts: IntArray
    private val sizes: IntArray

    /** Five numbers a segment: x1, y1, x2, y2, then forward limit + backward limit * 256. */
    private val cache = object : LinkedHashMap<Int, IntArray>(16, .75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<Int, IntArray>?) = size > 12
    }

    init {
        try {
            val head = ByteArray(14).also(f::readFully)
            if (String(head, 0, 4, Charsets.US_ASCII) != "IRL1") throw IOException("not a speed limit file")
            date = String(head, 4, 10, Charsets.US_ASCII)
            roads = f.readInt()
            val n = f.readInt()
            if (n !in 1..100_000) throw IOException("bad file")
            val index = ByteArray(n * 12).also(f::readFully)
            val b = java.nio.ByteBuffer.wrap(index).asIntBuffer()
            keys = IntArray(n) { b[it * 3] }
            starts = IntArray(n) { b[it * 3 + 1] }
            sizes = IntArray(n) { b[it * 3 + 2] }
            var end = 22L + n * 12
            for (i in 0 until n) {
                if (starts[i].toLong() != end || sizes[i] <= 0 || (i > 0 && keys[i] <= keys[i - 1])) throw IOException("bad file")
                end += sizes[i]
            }
            if (end != f.length()) throw IOException("the file was cut short")
        } catch (e: Exception) {
            f.close()
            throw e
        }
    }

    override fun close() = f.close()

    /** Reads every tile once, so a damaged download is never kept. */
    fun verify() { for (i in keys.indices) read(i) }

    private fun read(i: Int): IntArray {
        val packed = ByteArray(sizes[i])
        f.seek(starts[i].toLong()); f.readFully(packed)
        val z = Inflater()
        var data = ByteArray(packed.size * 4 + 64)
        var size = 0
        try {
            z.setInput(packed)
            while (!z.finished()) {
                if (size == data.size) data = data.copyOf(size * 2)
                val got = z.inflate(data, size, data.size - size)
                if (got == 0 && !z.finished() && size < data.size) throw IOException("bad tile")
                size += got
                if (size > 8_000_000) throw IOException("bad tile")
            }
        } catch (e: DataFormatException) {
            throw IOException("bad tile")
        } finally { z.end() }

        var at = 0
        fun number(): Int {
            var v = 0
            var shift = 0
            while (true) {
                val b = data[at++].toInt()
                v = v or ((b and 127) shl shift)
                if (b >= 0) return (v ushr 1) xor -(v and 1)
                shift += 7
            }
        }
        var out = IntArray(1024)
        var n = 0
        val tx = Math.floorMod(keys[i], 100000) - 50000
        val ty = Math.floorDiv(keys[i], 100000)
        while (at < size) {
            val both = (data[at].toInt() and 255) or ((data[at + 1].toInt() and 255) shl 8)
            at += 2
            val points = number()
            var x = tx * TILE + number()
            var y = ty * TILE + number()
            for (p in 1 until points) {
                if (n + 5 > out.size) out = out.copyOf(out.size * 2)
                out[n] = x; out[n + 1] = y
                x += number(); y += number()
                out[n + 2] = x; out[n + 3] = y; out[n + 4] = both
                n += 5
            }
        }
        return out.copyOf(n)
    }

    private fun tile(key: Int): IntArray? {
        cache[key]?.let { return it }
        val i = keys.binarySearch(key)
        if (i < 0) return null
        return read(i).also { cache[key] = it }
    }

    /** A road the car could be on. Limit 0 = the map doesn't say. A lower score fits better. */
    class Match(val limit: Int, val score: Double)

    fun around(lat: Double, lon: Double, heading: Double): List<Match> {
        val x = lon * 1e5
        val y = lat * 1e5
        val east = 1.1132 * cos(Math.toRadians(lat))
        val north = 1.1054
        // Segments are filed where they start and are at most 400 m long.
        val rx = 450 / east
        val ry = 450 / north
        val out = ArrayList<Match>()
        for (ty in floor((y - ry) / TILE).toInt()..floor((y + ry) / TILE).toInt())
            for (tx in floor((x - rx) / TILE).toInt()..floor((x + rx) / TILE).toInt()) {
                val s = tile(ty * 100000 + tx + 50000) ?: continue
                var i = 0
                while (i < s.size) {
                    val ax = (s[i] - x) * east; val ay = (s[i + 1] - y) * north
                    val dx = (s[i + 2] - s[i]) * east; val dy = (s[i + 3] - s[i + 1]) * north
                    val both = s[i + 4]
                    i += 5
                    val len = dx * dx + dy * dy
                    if (len == 0.0) continue
                    val t = (-(ax * dx + ay * dy) / len).coerceIn(0.0, 1.0)
                    val off = hypot(ax + t * dx, ay + t * dy)
                    if (off > 22) continue
                    var turn = angle(heading, Math.toDegrees(atan2(dx, dy)))
                    var limit = both and 255
                    if (turn > 90) { turn = 180 - turn; limit = both shr 8 }
                    if (turn > 35 || limit == NONE) continue
                    out += Match(limit, off + turn * .2)
                }
            }
        return out
    }
}

/** Steadies the answer from one GPS reading to the next. Shows nothing rather than a doubtful limit. */
class LimitTracker(private val limits: Limits) {
    /** In mph. 0 = show nothing. */
    var limit = 0
        private set
    private var next = 0
    private var misses = 0
    private var at: Fix? = null

    fun update(fix: Fix): Int {
        val last = at
        if (last != null && distance(last.lat, last.lon, fix.lat, fix.lon) > 200) reset()
        at = fix
        // Standing or crawling, the direction is not reliable: keep what there was.
        val heading = fix.heading
        if (heading == null || fix.speed < 2) return limit
        val found = limits.around(fix.lat, fix.lon, heading)
        val best = found.minByOrNull { it.score }
        var seen = best?.limit ?: 0
        // Two roads fit about as well and disagree: stay with the current one, or say nothing.
        if (best != null && found.any { it.limit != best.limit && it.score <= best.score + 5 })
            seen = if (limit > 0 && found.any { it.limit == limit && it.score <= best.score + 5 }) limit else 0
        when (seen) {
            limit -> { next = 0; misses = 0 }
            0 -> { next = 0; if (++misses >= 3) { limit = 0; misses = 0 } }
            next -> { limit = seen; next = 0; misses = 0 }
            else -> { next = seen; misses = 0 }
        }
        return limit
    }

    fun reset() { limit = 0; next = 0; misses = 0; at = null }
}
