package com.inferni.radar

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.roundToInt

class RadarService : Service() {
    companion object {
        const val STOP = "stop"
        const val DEMO = "demo"
        const val CAR = "car"
        var live: RadarService? = null
            private set

        fun start(context: Context, action: String? = null) {
            context.startForegroundService(Intent(context, RadarService::class.java).setAction(action))
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private val network = Executors.newSingleThreadExecutor()
    private lateinit var engine: Engine
    private lateinit var known: List<Camera>
    private lateinit var zones: List<Zone>
    private lateinit var borders: Borders
    private val loader = Executors.newSingleThreadExecutor()
    private val updates = Executors.newSingleThreadExecutor()
    private var loads = 0
    private val loaded = HashSet<Country>()
    private var changing: Country? = null
    private var changes = 0
    private var checkedAt = 0L
    private var nowhere = 0
    private lateinit var tracker: ZoneTracker
    private var limits: Limits? = null
    private var roads: LimitTracker? = null
    private var stale = false
    lateinit var mine: MyCameras
        private set
    private lateinit var speaker: Speaker
    private lateinit var locations: LocationManager
    private var wake: PowerManager.WakeLock? = null
    private var heading: Double? = null
    private var target: Place? = null
    private var offSince = 0L
    private var routedAt = 0L
    private var routing = false
    private var lastBeep = 0L
    private var told = false
    /** True when the car started the radar, so the car may stop it too. */
    var byCar = false
        private set
    private var noteText = ""
    private var demo: Iterator<Fix>? = null
    private var beforeDemo: Country? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        live = this
        mine = MyCameras(this)
        borders = assets.open("borders.tsv").bufferedReader().useLines { Borders(it) }
        Hub.country = mine.lastCountry
        loaded += mine.lastCountry
        take(loaded.filter(mine::wanted).map { Updater.load(this, it) })
        enter(mine.lastCountry, false)
        Updater.schedule(this)
        openLimits()
        fetchLimits()
        speaker = Speaker(this).also { it.on = mine.voice }
        locations = getSystemService(LocationManager::class.java)
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel("radar", "Radar running", NotificationManager.IMPORTANCE_LOW))
    }

    private fun take(lists: List<CameraList>) {
        known = lists.flatMap { it.cameras }
        zones = lists.flatMap { it.zones }
        lists.lastOrNull()?.let { Hub.dataDate = it.date }
        Hub.cameraCount = known.size
        Hub.zoneCount = zones.size
        engine = Engine(known + mine.all)
        tracker = ZoneTracker(zones)
    }

    /** Brings in the lists for more countries without stopping the warnings. */
    private fun need(countries: Collection<Country>, then: () -> Unit = {}) {
        val fresh = countries.filter { it !in loaded && it.law != Law.BANNED }
        loaded += fresh
        if (fresh.none { mine.wanted(it) }) return then()
        loader.execute {
            val lists = fresh.filter { mine.wanted(it) }.map { Updater.load(this, it) }
            main.post {
                if (live !== this) return@post
                for (l in lists) {
                    known = known + l.cameras; zones = zones + l.zones
                    l.cameras.forEach(engine::add); tracker.add(l.zones)
                    Hub.dataDate = l.date
                    Log.i("Radar", "LOADED ${l.country.name} ${l.cameras.size} cameras, ${l.zones.size} zones")
                }
                loads++
                Hub.cameraCount = known.size; Hub.zoneCount = zones.size
                then()
            }
        }
    }

    private fun enter(c: Country, speak: Boolean) {
        Hub.country = c
        mine.lastCountry = c
        val on = mine.wanted(c)
        Hub.off = if (on) null else if (c.law == Law.BANNED) "Not allowed in ${c.label}" else "Law unclear in ${c.label}"
        Log.i("Radar", "COUNTRY ${c.name} ${if (on) "on" else "off"}")
        if (!on) { Hub.picture = null; Hub.zone = null; Hub.near = emptyList() }
        if (speak) speaker.say("${c.label}. " + when {
            on -> "Warnings on, in ${if (c.metric) "kilometres" else "miles"}."
            c.law == Law.BANNED -> "Camera warnings are not allowed here, so they are off."
            else -> "The law on camera warnings is unclear here, so they are off."
        })
    }

    /** Looks at the borders every few seconds. */
    private fun whereAmI(fix: Fix, now: Long) {
        if (now - checkedAt < 3000) return
        checkedAt = now
        need(borders.around(fix.lat, fix.lon))
        val c = borders.find(fix.lat, fix.lon)
        if (c == null) { // at sea, or a country without a list: keep the last units
            if (++nowhere >= 5 || !told) Hub.covered = false
            return
        }
        nowhere = 0
        Hub.covered = true
        if (c == Hub.country) { changes = 0; return }
        if (c != changing) { changing = c; changes = 0 }
        // Twice in a row, because the borders are only right to about 300 m. The first fix counts at once.
        if (++changes >= 2 || !told) { changes = 0; enter(c, told) }
    }

    fun countriesChanged() {
        Hub.country?.let { enter(it, false) }
        stale = true
        reload()
    }

    /** Takes a new list at once when nothing is going on, otherwise as soon as the road is clear. */
    fun reload() {
        stale = true
        if (demo == null && engine.route == null && target == null && Hub.picture?.threat == null && Hub.zone == null) {
            stale = false
            val want = loaded.filter(mine::wanted)
            val at = loads
            loader.execute {
                val lists = want.map { Updater.load(this, it) }
                main.post {
                    if (live !== this) return@post
                    // Something changed while it was reading, or a drive event started: try again later.
                    if (at != loads || demo != null || engine.route != null || Hub.picture?.threat != null || Hub.zone != null) stale = true
                    else take(lists)
                }
            }
        }
    }

    /** Reads the speed limit file again, after a download. */
    fun openLimits() {
        limits?.close()
        limits = LimitsData.open(this)
        roads = limits?.let(::LimitTracker)
        Hub.limitsDate = limits?.date.orEmpty()
    }

    private fun fetchLimits() = updates.execute {
        val new = runCatching { LimitsData.fetch(this) }.onFailure { Log.w("Radar", "speed limits failed", it) }.getOrDefault(false)
        if (new) main.post { if (live === this) openLimits() }
    }

    /** UK only. A damaged file is dropped, and a new one comes on the next Wi-Fi. */
    private fun roadLimit(fix: Fix): Int {
        if (Hub.country != Country.GB) return 0
        return runCatching { roads?.update(fix) ?: 0 }.getOrElse {
            Log.w("Radar", "bad speed limit file", it)
            LimitsData.file(this).delete()
            openLimits()
            0
        }
    }

    /** Updates now, because the driver asked. */
    fun updateNow() {
        Hub.say("Updating cameras")
        fetchLimits()
        updates.execute {
            val r = runCatching { Updater.fetchAll(this) }
            main.post {
                if (live !== this) return@post
                r.onSuccess { reload(); Hub.say("Cameras updated") }
                    .onFailure { Log.w("Radar", "update failed", it); Hub.say("Update failed. Old list kept.") }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP || checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            stopSelf()
            return START_NOT_STICKY
        }
        startForeground(1, note("Watching for cameras"), ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        if (!Hub.running) {
            byCar = intent?.action == CAR
            Hub.running = true
            wake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "radar:drive").also {
                it.acquire(12 * 3600_000L)
            }
            listen()
            main.postDelayed(watchdog, 1000)
        }
        if (intent?.action == DEMO) startDemo()
        return START_NOT_STICKY
    }

    private val listener = object : LocationListener {
        override fun onLocationChanged(l: Location) {
            if (demo != null) return
            // A vague position (indoors, tunnels) would warn about the wrong road.
            if (l.hasAccuracy() && l.accuracy > 60) return
            // Exactly 0 can mean "not known", so then the direction comes from the last 20 m driven.
            if (l.speed > 1.5) heading = if (l.hasBearing() && l.bearing != 0f) l.bearing.toDouble() else travelled(l) ?: heading
            moved(Fix(l.latitude, l.longitude, if (l.hasSpeed()) l.speed.toDouble() else 0.0, heading))
        }
        override fun onProviderDisabled(provider: String) = Hub.say("Turn on Location on the phone")
        override fun onProviderEnabled(provider: String) {}
    }

    private var from: Location? = null
    private var travel: Double? = null

    private fun travelled(l: Location): Double? {
        val f = from
        if (f == null || l.elapsedRealtimeNanos - f.elapsedRealtimeNanos > 20_000_000_000L) { from = l; travel = null }
        else if (f.distanceTo(l) >= 20) { travel = (f.bearingTo(l) + 360.0) % 360; from = l }
        return travel
    }

    private fun listen() {
        try {
            locations.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, listener, Looper.getMainLooper())
        } catch (e: SecurityException) {
            Hub.say("Location is not allowed")
            stopSelf()
        } catch (e: IllegalArgumentException) {
            Hub.say("This phone has no GPS")
        }
    }

    private val watchdog = object : Runnable {
        override fun run() {
            val lost = SystemClock.elapsedRealtime() - Hub.fixAt > 8000
            if (lost && Hub.gpsOk) {
                Hub.gpsOk = false
                Hub.picture = null
                Hub.zone = null
                Hub.roadLimit = 0
                roads?.reset()
                speaker.say("G P S lost. No camera warnings.")
                notify("GPS lost: no warnings")
            }
            main.postDelayed(this, 1000)
        }
    }

    private fun moved(fix: Fix) {
        val now = SystemClock.elapsedRealtime()
        val back = !Hub.gpsOk && told
        Hub.gpsOk = true
        Hub.fix = fix
        Hub.fixAt = now
        if (demo == null) whereAmI(fix, now)
        if (stale) reload()
        if (back) speaker.say("G P S is back.")
        if (!told) {
            told = true
            speaker.say(when {
                demo != null -> "Demo drive."
                Hub.off != null -> "${Hub.off}. Camera warnings are off."
                !Hub.covered -> "There is no camera list for this country."
                else -> "Radar on."
            })
        }
        if (Hub.off != null && demo == null) {
            Hub.roadLimit = 0
            notify(Hub.off + ": warnings off")
            return
        }
        val p = engine.update(fix)
        Hub.picture = p
        val zone = tracker.update(fix, now / 1000.0)
        Hub.zone = zone
        Hub.near = engine.near(fix.lat, fix.lon, 2500.0)
        Hub.roadLimit = roadLimit(fix)
        engine.route?.let { r -> Hub.line = r.points.filter { distance(fix.lat, fix.lon, it.lat, it.lon) < 3000 } }

        for (a in p.alerts) Log.i("Radar", "${a.stage} ${a.camera.kind} ${a.camera.name} ${a.metres.roundToInt()} m")
        // One voice at a time: the most urgent wins.
        // Inside a zone its own cameras stay quiet: the average is what counts there.
        val alert = p.alerts.filter { it.stage != Stage.PASSED && !(zone != null && it.camera.kind == Kind.AVERAGE) }.minByOrNull { it.metres }
        val event = tracker.event
        if (event != null) Log.i("Radar", "ZONE $event ${zone?.zone?.name} average ${((zone?.average ?: tracker.lastAverage) / speedUnit(Hub.metric)).roundToInt()}")
        if (event != null && (alert == null || event == ZoneEvent.START)) {
            speaker.say(when (event) {
                ZoneEvent.START -> "Average speed zone. Limit ${zone!!.zone.limit}, for ${distanceText(zone.left, Hub.metric, true)}."
                ZoneEvent.OVER -> "Your average is ${(zone!!.average / zone.zone.unit).roundToInt()}. " + holdText(zone, true)
                ZoneEvent.END -> "Zone ended. Average ${(tracker.lastAverage / speedUnit(Hub.metric)).roundToInt()}."
            })
        } else if (alert != null) {
            val c = alert.camera
            val limit = if (c.limit > 0) " Limit ${c.limit}." else ""
            val slow = if (tooFast(fix, c, Hub.roadLimit)) " Slow down." else ""
            speaker.say(if (alert.stage == Stage.AHEAD) "${c.kind.spoken} in ${distanceText(alert.metres, Hub.metric, true)}.$limit$slow"
                else "${c.kind.spoken} now.$limit$slow")
        } else if (p.alerts.isNotEmpty() && p.threat == null) speaker.beep(false)
        val t = p.threat
        if (t != null && alert == null && event == null && !(zone != null && t.camera.kind == Kind.AVERAGE) && tooFast(fix, t.camera, Hub.roadLimit) && now - lastBeep > 3000) {
            lastBeep = now
            speaker.beep(true)
        }
        notify(t?.let { "${it.camera.kind.spoken}: ${distanceText(it.metres, Hub.metric)}" } ?: "Watching for cameras")
        followRoute(fix, p, now)
    }

    private fun followRoute(fix: Fix, p: Picture, now: Long) {
        val to = target ?: return
        if (distance(fix.lat, fix.lon, to.lat, to.lon) < 60) {
            clearRoute()
            speaker.say("You have arrived.")
            return
        }
        if (!p.offRoute) { offSince = 0; return }
        if (offSince == 0L) offSince = now
        if (now - offSince > 8000 && now - routedAt > 30000 && !routing) plan(to, true)
    }

    fun plan(to: Place, again: Boolean = false) {
        val from = Hub.fix ?: return Hub.say("Waiting for GPS. Try again soon.")
        routing = true
        routedAt = SystemClock.elapsedRealtime()
        if (!again) { target = to; Hub.destination = to.name; Hub.say("Finding the route") }
        network.execute {
            val line = runCatching { Directions.route(from, to) }
            val lands = line.getOrNull().orEmpty().let { p -> p.filterIndexed { i, _ -> i % max(1, p.size / 400) == 0 }.mapNotNull { borders.find(it.lat, it.lon) }.toSet() }
            main.post { if (live === this) need(lands) {
                val all = known + mine.all
                network.execute {
                val result = line.mapCatching { Route(it, all) }
                main.post {
                if (live !== this) return@post
                routing = false
                if (target !== to) return@post
                result.onSuccess { r ->
                    engine.route = r
                    val n = r.cameras.size
                    Log.i("Radar", "ROUTE ${r.length.roundToInt()} m, $n cameras")
                    if (!again) speaker.say("Route set. ${if (n == 0) "No known cameras" else if (n == 1) "1 camera" else "$n cameras"} on it." +
                        lands.filter { !mine.wanted(it) }.joinToString("") { " Warnings are off in ${it.label}." })
                }.onFailure {
                    Log.w("Radar", "route failed: ${it.javaClass.simpleName}") // never the address, it holds the position
                    if (!again) { clearRoute(); Hub.say("No route found. Check the internet.") }
                }
                } }
            } }
        }
    }

    fun clearRoute() {
        target = null; offSince = 0
        engine.route = null; Hub.destination = null; Hub.line = emptyList()
    }

    fun find(text: String, done: (Result<List<Place>>) -> Unit) = network.execute {
        val r = runCatching { Directions.find(this, text) }
        main.post { done(r) }
    }

    fun toggleVoice(): Boolean {
        speaker.on = true
        speaker.say(if (mine.voice) "Sound off." else "Sound on.")
        mine.voice = !mine.voice
        speaker.on = mine.voice
        return mine.voice
    }

    fun addHere(): Camera? {
        val f = Hub.fix?.takeIf { Hub.gpsOk && !Hub.demo } ?: return null
        val c = Camera(f.lat, f.lon, Kind.MINE, 0, listOfNotNull(f.heading?.let { it % 180 }), "Added by you")
        mine.add(c)
        engine.add(c)
        speaker.say("Camera saved.")
        return c
    }

    fun forget(c: Camera) { mine.remove(c); engine.remove(c) }

    /** Marks a saved camera as a place where vans park, or back again. */
    fun setVan(c: Camera, van: Boolean) {
        forget(c)
        val n = Camera(c.lat, c.lon, if (van) Kind.VAN else Kind.MINE, c.limit, c.roads, c.name)
        mine.add(n)
        engine.add(n)
    }

    private fun startDemo() {
        clearRoute()
        beforeDemo = beforeDemo ?: Hub.country
        Hub.country = Country.GB; Hub.off = null
        val points = assets.open("demo.txt").bufferedReader().readLines().map { l ->
            l.split(',').let { Point(it[0].toDouble(), it[1].toDouble()) }
        }
        engine = Engine(known + mine.all).also { it.route = Route(points, known) }
        if (Country.GB !in loaded) need(listOf(Country.GB)) { if (demo != null) engine.route = Route(points, known) }
        // The real road has no measured zone in the map data, so the demo makes its own.
        tracker = ZoneTracker(zones + Zone(30, "A60 demo", true, points.subList(464, 525)))
        Hub.demo = true
        Hub.destination = "Demo drive, Nottingham"
        told = false
        main.removeCallbacks(demoStep)
        // Skip to the part with cameras. Too fast at first, then slow enough to bring the average down.
        demo = (Drive(points.take(486), 34 * MPH).fixes().drop(560) + Drive(points.drop(485), 26 * MPH).fixes()).iterator()
        main.post(demoStep)
    }

    private val demoStep = object : Runnable {
        override fun run() {
            val d = demo ?: return
            if (d.hasNext()) { moved(d.next()); main.postDelayed(this, 1000) } else stopDemo()
        }
    }

    fun stopDemo() {
        demo = null
        main.removeCallbacks(demoStep)
        clearRoute()
        engine = Engine(known + mine.all)
        tracker = ZoneTracker(zones)
        Hub.zone = null
        Hub.roadLimit = 0
        roads?.reset()
        beforeDemo?.let { enter(it, false) }
        beforeDemo = null
        Hub.demo = false; Hub.gpsOk = false; Hub.fix = null; Hub.picture = null; Hub.near = emptyList()
        told = false
        heading = null
    }

    private fun note(text: String): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, RadarService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, "radar").setSmallIcon(R.drawable.ic_radar).setColor(0xff1565d8.toInt())
            .setContentTitle("Inferni Radar").setContentText(text).setContentIntent(open).setOngoing(true)
            .setOnlyAlertOnce(true).addAction(Notification.Action.Builder(null, "Stop", stop).build()).build()
    }

    private fun notify(text: String) {
        if (text == noteText) return
        noteText = text
        getSystemService(NotificationManager::class.java).notify(1, note(text))
    }

    /** Swiping the app away turns it off, so it never runs on unnoticed. */
    override fun onTaskRemoved(rootIntent: Intent?) = stopSelf()

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        locations.removeUpdates(listener)
        network.shutdownNow()
        loader.shutdownNow()
        updates.shutdownNow()
        speaker.close()
        wake?.takeIf { it.isHeld }?.release()
        limits?.close()
        live = null
        Hub.clear()
        super.onDestroy()
    }
}

fun tooFast(f: Fix, limit: Int, metric: Boolean) = limit > 0 && f.speed > (limit + 1) * speedUnit(metric)

/** By the camera's own limit, or the road's when the map gives the camera none. The road's is only known in the UK. */
fun tooFast(f: Fix, c: Camera, road: Int = 0) = if (c.limit > 0) tooFast(f, c.limit, c.metric) else tooFast(f, road, false)

/** What to do about an average that is too high. Never suggests a speed over the limit. */
fun holdText(z: ZoneState, spoken: Boolean = false): String {
    val mph = z.holdTo?.let { (it / z.zone.unit).toInt() } ?: return if (spoken) "" else "Average is fine"
    return if (mph < z.zone.limit / 2) "Slow down" + if (spoken) "." else "" else if (spoken) "Stay under $mph." else "Stay under $mph ${if (z.zone.metric) "km/h" else "mph"}"
}
