package com.inferni.radar

/** What websites and motoring clubs say about camera apps for drivers. Checked 28 Dec 2026, not legal advice. */
enum class Law { ALLOWED, UNCLEAR, BANNED }

enum class Country(val label: String, val law: Law) {
    GB("United Kingdom", Law.ALLOWED), PL("Poland", Law.ALLOWED), IE("Ireland", Law.ALLOWED), AT("Austria", Law.ALLOWED),
    BE("Belgium", Law.ALLOWED), CZ("Czechia", Law.ALLOWED), DK("Denmark", Law.ALLOWED), ES("Spain", Law.ALLOWED),
    HU("Hungary", Law.ALLOWED), NL("Netherlands", Law.ALLOWED), PT("Portugal", Law.ALLOWED), RO("Romania", Law.ALLOWED),
    SE("Sweden", Law.ALLOWED),
    BG("Bulgaria", Law.UNCLEAR), HR("Croatia", Law.UNCLEAR), CY("Cyprus", Law.UNCLEAR), EE("Estonia", Law.UNCLEAR),
    FI("Finland", Law.UNCLEAR), GR("Greece", Law.UNCLEAR), IT("Italy", Law.UNCLEAR), LV("Latvia", Law.UNCLEAR),
    LT("Lithuania", Law.UNCLEAR), LU("Luxembourg", Law.UNCLEAR), MT("Malta", Law.UNCLEAR), SK("Slovakia", Law.UNCLEAR),
    SI("Slovenia", Law.UNCLEAR),
    // France only allows vague "danger zones", which this app does not do. Never ship cameras for these.
    DE("Germany", Law.BANNED), FR("France", Law.BANNED), CH("Switzerland", Law.BANNED);

    val metric get() = this != GB
    val file get() = "cameras_$name.tsv"
}

/** Speed in one mph or one km/h, as metres a second. */
fun speedUnit(metric: Boolean) = if (metric) 1 / 3.6 else MPH

/** Country borders, right to about 300 m. */
class Borders(lines: Sequence<String>) {
    private class Shape(val country: Country, val lat: DoubleArray, val lon: DoubleArray) {
        val s = lat.min(); val n = lat.max(); val w = lon.min(); val e = lon.max()
        fun has(y: Double, x: Double): Boolean {
            if (y < s || y > n || x < w || x > e) return false
            var inside = false
            var j = lat.size - 1
            for (i in lat.indices) {
                if ((lat[i] > y) != (lat[j] > y) && x < (lon[j] - lon[i]) * (y - lat[i]) / (lat[j] - lat[i]) + lon[i]) inside = !inside
                j = i
            }
            return inside
        }
    }
    private val shapes = lines.filter { it.isNotBlank() }.map { l ->
        val p = l.substring(3).split(' ').map { q -> q.split(',').let { it[0].toInt() / 1000.0 to it[1].toInt() / 1000.0 } }
        Shape(Country.valueOf(l.substring(0, 2)), DoubleArray(p.size) { p[it].first }, DoubleArray(p.size) { p[it].second })
    }.toList()

    /** Harbours and river mouths are drawn as water, so just off the land counts as that country. */
    fun find(lat: Double, lon: Double): Country? = inside(lat, lon) ?: listOf(-.02 to 0.0, .02 to 0.0, 0.0 to -.03, 0.0 to .03)
        .mapNotNull { inside(lat + it.first, lon + it.second) }.distinct().singleOrNull()

    private fun inside(lat: Double, lon: Double): Country? =
        shapes.filter { it.has(lat, lon) }.groupingBy { it.country }.eachCount().entries.firstOrNull { it.value % 2 == 1 }?.key

    /** Well inside a country where warnings are banned, not just near its border. */
    fun banned(lat: Double, lon: Double) = listOf(0.0 to 0.0, .02 to 0.0, -.02 to 0.0, 0.0 to .03, 0.0 to -.03)
        .all { find(lat + it.first, lon + it.second)?.law == Law.BANNED }

    /** Zones and tunnels that cross a border can bring in cameras from the other side: drops those in banned countries. */
    fun clean(lines: List<String>) = lines.filter { l ->
        !l[0].isDigit() || l.split('\t', limit = 3).let { !banned(it[0].toDouble(), it[1].toDouble()) }
    }

    /** Countries within about 30 km, so their cameras are ready before the border. */
    fun around(lat: Double, lon: Double): Set<Country> {
        val out = HashSet<Country>()
        for (y in -1..1) for (x in -1..1) find(lat + y * .27, lon + x * .4)?.let { out += it }
        return out
    }
}
