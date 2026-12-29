package com.inferni.radar

/** Is a tracker moving with you? All the rules, no Android in them. */
enum class Tag(val label: String) { APPLE("AirTag or Find My tag"), SAMSUNG("Samsung SmartTag"), TILE("Tile"), GOOGLE("Google Find My tag") }

/**
 * Apple's manufacturer data when a tag is away from its owner: 0x12, 0x19, then a status byte.
 * Device type 0 is an iPhone, iPad or Mac, which is somebody's own device, not a tag.
 */
fun appleTag(data: ByteArray) = data.size >= 3 && data[0] == 0x12.toByte() && data[1] == 0x19.toByte() && (data[2].toInt() and 0x30) != 0

class Seen(val id: String, val tag: Tag, var first: Long, var last: Long) {
    /** Places well apart where it was heard. */
    val spots = mutableListOf<Point>()
    var warned = false
}

class Follower {
    companion object {
        const val APART = 250.0
        const val SPOTS = 3
        const val LONG = 10 * 60_000L
        const val GONE = 60 * 60_000L
        private const val MOST = 20
    }

    private val seen = HashMap<String, Seen>()

    /** The tag, the first time it counts as following you. Otherwise null. */
    fun heard(id: String, tag: Tag, at: Long, lat: Double, lon: Double): Seen? {
        seen.values.removeAll { !it.warned && at - it.last > GONE }
        val s = seen.getOrPut(id) { Seen(id, tag, at, at) }
        s.last = at
        if (s.spots.size < MOST && s.spots.all { distance(it.lat, it.lon, lat, lon) >= APART }) s.spots += Point(lat, lon)
        if (s.warned || s.spots.size < SPOTS || at - s.first < LONG) return null
        s.warned = true
        return s
    }

    fun all() = seen.values.sortedByDescending { it.spots.size }
}

/** A network anyone can join without a password. OWE has no password but is still scrambled. */
fun wifiOpen(capabilities: String) = listOf("WPA", "WEP", "PSK", "SAE", "EAP", "OWE", "RSN").none { it in capabilities }

class Shop(val name: String, val metres: Double)

/** Lines of "lat, lon, name" with tabs, as Overpass sends them. Nearest first, each name once. */
fun parseShops(text: String, lat: Double, lon: Double): List<Shop> = text.lineSequence().mapNotNull { l ->
    val f = l.split('\t')
    val a = f.getOrNull(0)?.toDoubleOrNull()
    val b = f.getOrNull(1)?.toDoubleOrNull()
    val name = f.getOrNull(2)?.trim()
    if (a == null || b == null || name.isNullOrEmpty()) null else Shop(name, distance(lat, lon, a, b))
}.sortedBy { it.metres }.distinctBy { it.name }.toList()
