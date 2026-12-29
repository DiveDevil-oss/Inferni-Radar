package com.inferni.radar

import android.content.Context
import android.graphics.*
import android.os.SystemClock
import android.view.View
import kotlin.math.*
import kotlin.random.Random

/** The radar screen, in the Inferni Blue Flame colours. */
class HudView(context: Context) : View(context) {
    private companion object {
        const val HULL = 0xff070d1f.toInt()
        const val DECK = 0xff0f1a36.toInt()
        const val RAIL = 0xff27407a.toInt()
        const val SEA = 0xff1565d8.toInt()
        const val FLAG = 0xff5fd0ff.toInt()
        const val EMBER = 0xffff6b35.toInt()
        const val TEXT = 0xffe6eef0.toInt()
        const val DIM = 0xff9fb4bd.toInt()
    }

    var onChange: () -> Unit = {}
    var small = false
        set(v) { field = v; invalidate() }
    var active = false
        set(v) { field = v; if (v) invalidate() }

    /** The Cameras switch. A camera being warned about shows even when it is off. */
    var cameras = true
        set(v) { field = v; invalidate() }

    private val d = resources.displayMetrics.density
    private val bold = resources.getFont(R.font.atkinson_bold)
    private val regular = resources.getFont(R.font.atkinson_regular)
    private val crest = BitmapFactory.decodeResource(resources, R.drawable.crest)
    private val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val box = RectF()

    private class Spark(var a: Double = 0.0, var life: Float = 0f, var max: Float = 1f, var size: Float = 0f, var rise: Float = 0f, var sway: Float = 0f)
    private val sparks = List(240) { Spark() }
    /** One soft flame tongue: round at the bottom, a point at the top. */
    private fun glow(core: Int, mid: Int, edge: Int): Bitmap = Bitmap.createBitmap(64, 128, Bitmap.Config.ARGB_8888).also {
        val c = Canvas(it)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        for ((color, scale) in listOf(edge to 1f, mid to .66f, core to .34f)) {
            val w = 20f * scale; val top = 112f - 98f * scale
            val f = Path().apply {
                moveTo(32f, top); cubicTo(34f, 112f - 60f * scale, 32f + w * 1.3f, 112f - 40f * scale, 32f + w, 112f - 16f * scale)
                cubicTo(32f + w * .8f, 114f, 32f - w * .8f, 114f, 32f - w, 112f - 16f * scale)
                cubicTo(32f - w * 1.3f, 112f - 40f * scale, 30f, 112f - 60f * scale, 32f, top); close()
            }
            paint.color = color
            paint.maskFilter = BlurMaskFilter(9f * scale + 2f, BlurMaskFilter.Blur.NORMAL)
            c.drawPath(f, paint)
        }
    }
    private val blueGlow = glow(0x99c8efff.toInt(), 0x883aa0ff.toInt(), 0x991565d8.toInt())
    private val fireGlow = glow(0x99ffe2a0.toInt(), 0x99ff8a2a.toInt(), 0x99e0380c.toInt())
    private val add = PorterDuffXfermode(PorterDuff.Mode.ADD)

    private var last = 0L
    private var sweep = 0f
    private var turn = 0.0
    private var range = 700.0
    private var heat = 0f
    private var state = ""

    override fun onDraw(c: Canvas) {
        val now = SystemClock.elapsedRealtime()
        val dt = ((now - last) / 1000f).coerceIn(0f, .1f)
        last = now
        val fix = Hub.fix
        val threat = Hub.picture?.threat
        val mph = (fix?.speed ?: 0.0) / speedUnit(Hub.metric)
        val zone = Hub.zone
        val over = if (zone != null && (threat == null || threat.camera.kind == Kind.AVERAGE)) mph > zone.zone.limit + 1 || zone.holdTo != null else fix != null && Hub.gpsOk && if (threat != null && threat.camera.limit > 0) tooFast(fix, threat.camera) else tooFast(fix, Hub.limit, Hub.metric)
        heat += ((if (over) 1f else if (threat == null) 0f else .45f) - heat) * min(1f, dt * 3)
        sweep = (sweep + dt * (if (threat != null) 200 else 110)) % 360
        fix?.heading?.let { turn += (((it - turn) % 360 + 540) % 360 - 180) * min(1f, dt * 4) }
        range += ((((fix?.speed ?: 0.0) * 26).coerceIn(500.0, 1600.0)) - range) * min(1f, dt)

        c.drawColor(HULL)
        val w = width.toFloat()
        val h = height.toFloat()
        if (small) {
            val r = min(w, h) / 2 * .9f
            radar(c, w / 2, h / 2, r, dt, now)
            val t = if (zone != null) "avg ${(zone.average / zone.zone.unit).roundToInt()}" else threat?.let { distanceText(it.metres, Hub.metric) } ?: mph.roundToInt().toString()
            text(c, t, w / 2, h / 2 + r * .72f, r * .42f, if (over || threat != null) EMBER else TEXT, bold, Paint.Align.CENTER, r * 1.7f)
        } else if (w > h) {
            val r = min(h / 2 * .84f, w * .25f)
            radar(c, w * .27f, h / 2, r, dt, now)
            header(c, w * .54f, w - 16 * d, 0f)
            val top = 62 * d
            speed(c, w * .54f, w - 16 * d, h - max(90 * d, h * .36f), h - 4 * d, mph, over)
            card(c, w * .54f, w - 16 * d, top, h - max(90 * d, h * .36f) - 6 * d)
        } else {
            header(c, 16 * d, w - 16 * d, 0f)
            val cardH = 132 * d
            val speedH = min(130 * d, h * .19f)
            val room = h - 62 * d - cardH - speedH - 16 * d
            val r = min(w * .43f, room * .45f)
            radar(c, w / 2, 62 * d + room / 2, r, dt, now)
            card(c, 16 * d, w - 16 * d, h - speedH - cardH - 8 * d, h - speedH - 8 * d)
            speed(c, 16 * d, w - 16 * d, h - speedH, h, mph, over)
        }
        val s = "${Hub.running}${Hub.demo}${Hub.destination}${Hub.gpsOk}"
        if (s != state) { state = s; post { onChange() } }
        // 30 pictures a second is smooth enough and saves battery.
        if (active) postInvalidateDelayed(24)
    }

    private fun text(c: Canvas, s: String, x: Float, y: Float, size: Float, color: Int, face: Typeface = regular, align: Paint.Align = Paint.Align.LEFT, fit: Float = 0f) {
        txt.typeface = face; txt.textSize = size; txt.color = color; txt.textAlign = align
        if (fit > 0) txt.measureText(s).let { if (it > fit) txt.textSize = max(size * fit / it, size * .6f) }
        var out = s
        if (fit > 0 && txt.measureText(s) > fit) out = s.take(max(1, txt.breakText(s, true, fit - txt.measureText("..."), null))).trimEnd() + "..."
        c.drawText(out, x, y, txt)
    }

    private fun header(c: Canvas, l: Float, r: Float, t: Float) {
        p.reset(); p.isAntiAlias = true; p.isFilterBitmap = true
        box.set(l, t + 8 * d, l + 44 * d, t + 52 * d)
        c.drawBitmap(crest, null, box, p)
        text(c, "INFERNI", l + 54 * d, t + 38 * d, 23 * d, TEXT, bold)
        val x = l + 54 * d + txt.measureText("INFERNI ")
        text(c, "RADAR", x, t + 38 * d, 23 * d, FLAG, bold)
        val (s, col) = when {
            !Hub.running -> "OFF" to EMBER
            Hub.demo -> "DEMO" to EMBER
            Hub.off != null && Hub.gpsOk -> "WARNINGS OFF" to EMBER
            Hub.gpsOk -> "GPS OK" to FLAG
            else -> "NO GPS" to EMBER
        }
        text(c, s, r, t + 37 * d, 16 * d, col, bold, Paint.Align.RIGHT)
        val sw = txt.measureText(s)
        p.color = col
        c.drawCircle(r - sw - 10 * d, t + 31.5f * d, 4 * d, p)
    }

    private fun radar(c: Canvas, cx: Float, cy: Float, r: Float, dt: Float, now: Long) {
        flames(c, cx, cy, r, dt)
        p.reset(); p.isAntiAlias = true
        p.shader = RadialGradient(cx, cy, r, intArrayOf(0xff143a7e.toInt(), 0xff0b1c42.toInt(), 0xff060b1a.toInt()), floatArrayOf(0f, .6f, 1f), Shader.TileMode.CLAMP)
        c.drawCircle(cx, cy, r, p)
        p.shader = null
        val fix = Hub.fix
        c.save()
        path.reset(); path.addCircle(cx, cy, r, Path.Direction.CW); c.clipPath(path)
        // sweep
        val hot = blend(FLAG, EMBER, heat)
        c.save()
        c.rotate(sweep - 90, cx, cy)
        p.shader = SweepGradient(cx, cy, intArrayOf(0, 0, hot and 0x00ffffff or 0x99000000.toInt()), floatArrayOf(0f, .78f, 1f))
        c.drawCircle(cx, cy, r, p)
        p.shader = null
        p.color = hot; p.strokeWidth = 2 * d
        c.drawLine(cx, cy, cx + r, cy, p)
        c.restore()
        // grid
        p.style = Paint.Style.STROKE; p.strokeWidth = 1 * d; p.color = 0x775fd0ff
        for (i in 1..3) c.drawCircle(cx, cy, r * i / 4, p)
        p.color = 0x335fd0ff
        c.drawLine(cx - r, cy, cx + r, cy, p); c.drawLine(cx, cy - r, cx, cy + r, p)

        if (fix != null && Hub.gpsOk) {
            // Between GPS readings the picture keeps moving at the last speed.
            val ago = min(1.5, (now - Hub.fixAt) / 1000.0) * fix.speed
            val hr = Math.toRadians(turn)
            val k = r / range
            fun place(lat: Double, lon: Double): PointF {
                val (e, n) = offset(fix.lat, fix.lon, lat, lon)
                return PointF(cx + ((e * cos(hr) - n * sin(hr)) * k).toFloat(), cy - ((e * sin(hr) + n * cos(hr) - ago) * k).toFloat())
            }
            if (Hub.line.size > 1) {
                path.reset()
                Hub.line.forEachIndexed { i, q -> place(q.lat, q.lon).let { if (i == 0) path.moveTo(it.x, it.y) else path.lineTo(it.x, it.y) } }
                p.strokeJoin = Paint.Join.ROUND; p.strokeCap = Paint.Cap.ROUND
                p.color = 0x551565d8; p.strokeWidth = 14 * d; c.drawPath(path, p)
                p.color = FLAG; p.strokeWidth = 4 * d; c.drawPath(path, p)
            }
            p.style = Paint.Style.FILL
            val main = Hub.picture?.threat?.camera
            for (cam in Hub.near) {
                val q = place(cam.lat, cam.lon)
                if (hypot(q.x - cx, q.y - cy) > r || (!cameras && cam !== main)) continue
                blip(c, q.x, q.y, cam === main, now)
            }
        }
        if (Nearby.showWifi) for (n in Nearby.wifi.sortedByDescending { it.rssi }.take(40)) dot(c, cx, cy, r, n, if (n.marked) 0xffffb020.toInt() else 0xff4ade80.toInt())
        val devices = if (Nearby.showBluetooth) Nearby.bluetooth() else emptyList()
        for (n in devices.sortedWith(compareByDescending<Heard> { it.marked }.thenByDescending { it.rssi }).take(40)) dot(c, cx, cy, r, n, if (n.marked) 0xffff3b4e.toInt() else 0xffc084fc.toInt())
        c.restore()
        // car
        p.style = Paint.Style.FILL; p.color = TEXT
        val a = max(10 * d, r * .075f)
        path.reset(); path.moveTo(cx, cy - a); path.lineTo(cx + a * .75f, cy + a * .8f); path.lineTo(cx, cy + a * .4f); path.lineTo(cx - a * .75f, cy + a * .8f); path.close()
        c.drawPath(path, p)
        // rim
        p.style = Paint.Style.STROKE; p.strokeWidth = 3 * d; p.color = blend(SEA, EMBER, heat)
        c.drawCircle(cx, cy, r, p)
        p.style = Paint.Style.FILL
        if (!small && Hub.gpsOk) text(c, distanceText(range / 2, Hub.metric), cx + 6 * d, cy - r / 2 - 5 * d, 13 * d, DIM, bold)
        if (!small && (Nearby.showBluetooth || Nearby.showWifi)) {
            val counts = listOfNotNull(if (Nearby.showBluetooth) "${devices.size} Bluetooth" else null,
                if (Nearby.showWifi) "${Nearby.wifi.size} Wi-Fi" else null).joinToString(", ")
            text(c, counts, cx, cy + r * .72f, 16 * d, TEXT, bold, Paint.Align.CENTER, r * 1.3f)
            text(c, "near or far only, not direction", cx, cy + r * .84f, 12 * d, DIM, regular, Paint.Align.CENTER, r * 1.1f)
        }
        if (!Hub.gpsOk && !small) {
            text(c, if (Hub.running) "FINDING GPS" else "RADAR OFF", cx, cy + r * .45f, 24 * d, TEXT, bold, Paint.Align.CENTER, r * 1.5f)
        }
    }

    /** Stronger signal, nearer the middle. The angle is made up from the address, only to keep dots apart. */
    private fun dot(c: Canvas, cx: Float, cy: Float, r: Float, n: Heard, color: Int) {
        val far = r * ((-n.rssi - 35) / 60f).coerceIn(.18f, .95f)
        val a = (n.id.hashCode() and 0x7fffffff) % 360 * PI / 180
        p.style = Paint.Style.FILL; p.color = color
        c.drawCircle(cx + (cos(a) * far).toFloat(), cy + (sin(a) * far).toFloat(), (if (n.marked) 7 else 5) * d, p)
    }

    private fun blip(c: Canvas, x: Float, y: Float, main: Boolean, now: Long) {
        val s = (if (small) 16 else 10) * d * if (main) 1.5f else 1f
        if (main) {
            val t = (now % 900) / 900f
            p.style = Paint.Style.STROKE; p.strokeWidth = 3 * d; p.color = EMBER; p.alpha = (255 * (1 - t)).toInt()
            c.drawCircle(x, y, s * (1 + t * 2), p)
            p.style = Paint.Style.FILL; p.alpha = 255
        }
        p.color = if (main) EMBER else FLAG
        c.drawCircle(x, y, s, p)
        // little camera
        p.color = HULL
        box.set(x - s * .6f, y - s * .32f, x + s * .25f, y + s * .36f)
        c.drawRoundRect(box, s * .12f, s * .12f, p)
        path.reset(); path.moveTo(x + s * .3f, y); path.lineTo(x + s * .65f, y - s * .32f); path.lineTo(x + s * .65f, y + s * .36f); path.close()
        c.drawPath(path, p)
    }

    /** Fire round the rim: blue normally, orange as a camera gets near. */
    private fun flames(c: Canvas, cx: Float, cy: Float, r: Float, dt: Float) {
        p.reset(); p.isFilterBitmap = true; p.xfermode = add
        for (s in sparks) {
            s.life += dt
            if (s.life >= s.max) {
                s.a = Random.nextDouble(2 * PI); s.life = 0f; s.max = .5f + Random.nextFloat() * .8f
                s.size = r * (.07f + Random.nextFloat() * .1f); s.rise = r * (.12f + Random.nextFloat() * .22f); s.sway = Random.nextFloat() * 6
            }
            val t = s.life / s.max
            val out = r * .99f + s.rise * t * .35f
            val x = cx + (cos(s.a) * out).toFloat() + sin(t * 6 + s.sway) * r * .015f
            val y = cy + (sin(s.a) * out).toFloat() - s.rise * t * (1 + heat * .5f)
            val z = s.size * (1 - t * .75f)
            box.set(x - z * .9f, y - z * 2.4f, x + z * .9f, y + z * .7f)
            val al = (190 * sin(PI * min(1f, t + .12f))).toInt().coerceIn(0, 255)
            p.alpha = (al * (1 - heat)).toInt(); if (p.alpha > 3) c.drawBitmap(blueGlow, null, box, p)
            p.alpha = (al * heat).toInt(); if (p.alpha > 3) c.drawBitmap(fireGlow, null, box, p)
        }
        p.xfermode = null
    }

    private fun card(c: Canvas, l: Float, r: Float, t: Float, b: Float) {
        val pic = Hub.picture
        val zone = Hub.zone
        val threat = pic?.threat?.takeIf { zone == null || it.camera.kind != Kind.AVERAGE }
        val hot = threat != null || zone?.holdTo != null
        val next = pic?.nextOnRoute
        p.reset(); p.isAntiAlias = true
        box.set(l, t, r, b)
        p.color = if (hot) 0xff2a1420.toInt() else DECK
        c.drawRoundRect(box, 16 * d, 16 * d, p)
        p.style = Paint.Style.STROKE; p.strokeWidth = 2 * d; p.color = if (hot) EMBER else RAIL
        c.drawRoundRect(box, 16 * d, 16 * d, p)
        p.style = Paint.Style.FILL
        val x = l + 18 * d
        val wide = r - l - 36 * d
        val h = b - t
        fun three(a: String, m: String, z: String, col: Int) {
            text(c, a, x, t + h * .25f, min(20 * d, h * .17f), if (hot) EMBER else DIM, bold, fit = wide)
            text(c, m, x, t + h * .64f, min(48 * d, h * .4f), col, bold, fit = wide)
            text(c, z, x, t + h * .88f, min(18 * d, h * .16f), DIM, fit = wide)
        }
        val route = Hub.destination
        val msg = Hub.currentMessage()
        when {
            threat != null -> three(threat.camera.kind.spoken.uppercase(), distanceText(threat.metres, Hub.metric),
                threat.camera.name.ifEmpty { "On your road" }, TEXT)
            Hub.off != null -> three("WARNINGS OFF", Hub.country?.label ?: "", if (Hub.country?.law == Law.BANNED) "Not allowed for drivers here" else "Law unclear. Menu, Countries", TEXT)
            !Hub.covered && !Hub.demo -> three("NOT COVERED", "No camera list", "This country is not in the app", TEXT)
            zone != null -> three(if (zone.whole) "AVERAGE SPEED ZONE" else "AVERAGE SINCE YOU JOINED",
                "${(zone.average / zone.zone.unit).roundToInt()} average", "${holdText(zone)}, ${distanceText(zone.left, Hub.metric)} left", if (hot) TEXT else FLAG)
            msg != null -> three("RADAR", msg, route ?: "", TEXT)
            !Hub.running -> three("RADAR OFF", "No warnings", "Tap Menu to turn it on", TEXT)
            !Hub.gpsOk -> three("NO GPS", "No warnings yet", "Needs a clear view of the sky", TEXT)
            route != null && pic?.offRoute == true -> three("OFF ROUTE", "Watching road", route, FLAG)
            next != null -> three("NEXT CAMERA ON ROUTE", distanceText(next.metres, Hub.metric), "${pic.leftOnRoute} left. $route", FLAG)
            route != null -> three("ON YOUR ROUTE", "No more cameras", route, FLAG)
            else -> three("ROAD AHEAD", "No known cameras", "${Hub.near.size} within ${if (Hub.metric) "2.5 km" else "1.5 miles"}", FLAG)
        }
        if (threat != null) {
            val part = (1 - threat.metres / 1200).coerceIn(.04, 1.0).toFloat()
            p.color = EMBER
            box.set(x, b - 7 * d, x + wide * part, b - 4 * d)
            c.drawRoundRect(box, 2 * d, 2 * d, p)
        }
    }

    private fun speed(c: Canvas, l: Float, r: Float, t: Float, b: Float, mph: Double, over: Boolean) {
        val h = b - t
        val s = if (Hub.gpsOk) mph.roundToInt().toString() else "--"
        text(c, s, l, b - h * .14f, h * (if (s.length > 2) .68f else .98f), if (over) EMBER else TEXT, bold)
        val x = l + txt.measureText(s) + 10 * d
        text(c, if (Hub.metric) "KM/H" else "MPH", x, b - h * .14f, h * .22f, DIM, bold)
        val limit = Hub.limit
        if (limit > 0) {
            val q = h * .42f
            val cx = r - q
            val cy = t + h / 2
            p.reset(); p.isAntiAlias = true
            p.color = 0xffd4202a.toInt(); c.drawCircle(cx, cy, q, p)
            p.color = Color.WHITE; c.drawCircle(cx, cy, q * .78f, p)
            val big = if (limit > 99) .62f else .86f
            text(c, "$limit", cx, cy + q * big * .35f, q * big, 0xff101010.toInt(), bold, Paint.Align.CENTER)
            if (over) text(c, "SLOW DOWN", x, t + h * .34f, h * .2f, EMBER, bold, fit = cx - q - x - 8 * d)
        }
    }

    private fun blend(a: Int, b: Int, t: Float) = Color.rgb(
        (Color.red(a) + (Color.red(b) - Color.red(a)) * t).toInt(),
        (Color.green(a) + (Color.green(b) - Color.green(a)) * t).toInt(),
        (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t).toInt())
}
