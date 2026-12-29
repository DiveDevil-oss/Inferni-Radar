package com.inferni.radar

import android.content.Context
import android.os.SystemClock

/** What the service knows and the screen shows. Main thread only. */
object Hub {
    var running = false
    var demo = false
    var gpsOk = false
    var fix: Fix? = null
    var fixAt = 0L
    var picture: Picture? = null
    var zone: ZoneState? = null
    /** Limit of the road being driven, in mph. 0 = not known. */
    var roadLimit = 0
    /** Date of the speed limit file, or empty before it is downloaded. */
    var limitsDate = ""
    var country: Country? = null
    /** False in a country, or at sea, where the app has no camera list. */
    var covered = true
    /** Why there are no warnings in this country, or null when they are on. */
    var off: String? = null
    var zoneCount = 0
    var destination: String? = null
    var near: List<Camera> = emptyList()
    var line: List<Point> = emptyList()
    var cameraCount = 0
    var dataDate = ""
    var message: String? = null
        private set
    private var messageAt = 0L

    val metric get() = country?.metric ?: false

    /** A camera's or an average zone's own limit comes first, then the road's. 0 = show nothing. */
    val limit get() = picture?.threat?.camera?.limit?.takeIf { it > 0 } ?: zone?.zone?.limit?.takeIf { it > 0 } ?: roadLimit

    fun say(text: String) { message = text; messageAt = SystemClock.elapsedRealtime() }
    fun currentMessage() = message?.takeIf { SystemClock.elapsedRealtime() - messageAt < 5000 }

    fun clear() {
        running = false; demo = false; gpsOk = false; fix = null; picture = null; zone = null; roadLimit = 0; covered = true
        destination = null; near = emptyList(); line = emptyList()
    }
}

/** Cameras the driver added, kept on the phone only. */
class MyCameras(context: Context) {
    private val prefs = context.getSharedPreferences("radar", Context.MODE_PRIVATE)
    val all: MutableList<Camera> = parseCameras(prefs.getString("mine", "")!!.lineSequence()).toMutableList()

    fun add(c: Camera) { all += c; save() }
    fun remove(c: Camera) { all -= c; save() }
    private fun save() = prefs.edit().putString("mine", all.joinToString("\n") {
        "${it.lat}\t${it.lon}\t${it.kind.ordinal}\t${it.limit}\t${it.roads.joinToString(",")}\t${it.name}"
    }).apply()

    /** Countries where the law is unclear start switched off. Banned ones can't be switched on. */
    fun wanted(c: Country) = c.law != Law.BANNED && prefs.getBoolean("country_${c.name}", c.law == Law.ALLOWED)
    fun want(c: Country, on: Boolean) = prefs.edit().putBoolean("country_${c.name}", on).apply()

    var welcomed: Boolean
        get() = prefs.getBoolean("welcomed", false)
        set(v) = prefs.edit().putBoolean("welcomed", v).apply()
    var checkedForApp: Long
        get() = prefs.getLong("app_check", 0)
        set(v) = prefs.edit().putLong("app_check", v).apply()

    /** Where the phone was last, so the right list is there from the first second. */
    var lastCountry: Country
        get() = Country.entries.find { it.name == prefs.getString("last_country", "GB") } ?: Country.GB
        set(v) = prefs.edit().putString("last_country", v.name).putLong("seen_${v.name}", System.currentTimeMillis()).apply()

    /** Lists worth updating: the UK and wherever the phone has been in the last 60 days. */
    fun toUpdate() = Country.entries.filter {
        it.law != Law.BANNED && (it == Country.GB || System.currentTimeMillis() - prefs.getLong("seen_${it.name}", 0) < 60 * 86400_000L)
    }

    /** Bluetooth address of the car that starts the radar, or empty. */
    var car: String
        get() = prefs.getString("car", "")!!
        set(v) = prefs.edit().putString("car", v).apply()

    /** Where the car was left, or null. */
    val parked: Point?
        get() = prefs.getString("parked", null)?.split(',')?.let { Point(it[0].toDouble(), it[1].toDouble()) }
    fun park(lat: Double, lon: Double) = prefs.edit().putString("parked", "$lat,$lon").apply()

    /** Trackers the owner said are theirs. */
    fun isMyTag(id: String) = id in prefs.getStringSet("my_tags", emptySet())!!
    fun myTag(id: String) = prefs.edit().putStringSet("my_tags", prefs.getStringSet("my_tags", emptySet())!! + id).apply()

    /** The front screen switches. */
    fun shown(what: String) = prefs.getBoolean("show_$what", what == "cameras")
    fun show(what: String, on: Boolean) = prefs.edit().putBoolean("show_$what", on).apply()

    var voice: Boolean
        get() = prefs.getBoolean("voice", true)
        set(v) = prefs.edit().putBoolean("voice", v).apply()
}
