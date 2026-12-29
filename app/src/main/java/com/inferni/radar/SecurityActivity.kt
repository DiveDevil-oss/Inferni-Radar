package com.inferni.radar

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.location.Location
import android.location.LocationManager
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.WindowInsets
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import kotlin.concurrent.thread

/** The Security screen: tracker watch, free Wi-Fi, shops nearby and the parked car. */
@SuppressLint("MissingPermission")
class SecurityActivity : Activity() {
    private companion object { const val WATCH = 1; const val WIFI = 2; const val SHOPS = 3; const val PARK = 4 }
    private enum class View_ { TRACKERS, WIFI, SHOPS }

    private lateinit var watchButton: Button
    private lateinit var status: TextView
    private lateinit var list: LinearLayout
    private var view = View_.TRACKERS

    private val scanned = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) { if (view == View_.WIFI) showWifi() }
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window.setDecorFitsSystemWindows(false)
        val page = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(12), dp(16), dp(24)) }
        page.addView(text("Security", 26f, true))
        watchButton = button(page, "") { toggleWatch() }
        button(page, "FREE WI-FI NEAR ME") { wifi() }
        button(page, "SHOPS NEAR ME") { shops() }
        button(page, "I PARKED HERE") { park() }
        button(page, "FIND MY CAR") { findCar() }
        status = text("", 16f)
        page.addView(status, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(16) })
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        page.addView(list, LinearLayout.LayoutParams(-1, -2))
        setContentView(ScrollView(this).apply {
            setBackgroundColor(getColor(R.color.hull))
            addView(page)
            setOnApplyWindowInsetsListener { v, i ->
                val s = i.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                v.setPadding(s.left, s.top, s.right, s.bottom)
                WindowInsets.CONSUMED
            }
        })
    }

    override fun onStart() {
        super.onStart()
        registerReceiver(scanned, IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION), RECEIVER_NOT_EXPORTED)
        WatchService.onChange = { watchLabel(); if (view == View_.TRACKERS) showTrackers() }
        watchLabel()
        if (view == View_.TRACKERS) showTrackers()
    }

    override fun onStop() {
        WatchService.onChange = null
        unregisterReceiver(scanned)
        super.onStop()
    }

    private fun watchLabel() {
        // Posted: right after a start or stop the service has not caught up yet.
        watchButton.post { watchButton.text = if (WatchService.live != null) "STOP TRACKER WATCH" else "START TRACKER WATCH" }
    }

    private fun toggleWatch() {
        view = View_.TRACKERS
        if (WatchService.live != null) stopService(Intent(this, WatchService::class.java))
        else if (!WatchService.allowed(this)) return requestPermissions(WatchService.needs, WATCH)
        else WatchService.start(this)
        watchButton.postDelayed({ watchLabel(); showTrackers() }, 500)
    }

    private fun showTrackers() {
        list.removeAllViews()
        val w = WatchService.live
        if (w == null) {
            status.text = "Turn the watch on when you go out. It warns you if a tracker is heard in ${Follower.SPOTS} places over ${Follower.LONG / 60000} minutes or more.\n\nIt can miss trackers, and it can't detect GPS trackers that use the mobile network."
            return
        }
        val seen = w.follower.all()
        status.text = when {
            !w.listening -> "Turn Bluetooth on, then stop and start the watch."
            seen.isEmpty() -> "Watching. No trackers heard."
            else -> "Trackers heard. Most are other people's, just passing."
        }
        for (s in seen) row((if (s.warned) "⚠ " else "") + s.tag.label + "\n" +
            (if (s.spots.size == 1) "1 place" else "${s.spots.size} places") + ", over ${(s.last - s.first) / 60000} min") {
            AlertDialog.Builder(this).setTitle(s.tag.label)
                .setMessage((if (s.warned) "It has moved with you. Check your car, bags and pockets. If you think someone is tracking you, don't destroy it: ring the police on 101, or 999 if you are in danger.\n\n" else "") +
                    "If it is yours or your family's, mark it and it will be ignored. Some tags change their code every day, so it may show again.")
                .setPositiveButton("It's mine") { _, _ -> MyCameras(this).myTag(s.id); stopService(Intent(this, WatchService::class.java)); watchButton.postDelayed({ WatchService.start(this); watchLabel(); showTrackers() }, 500) }
                .setNegativeButton("Close", null).show()
        }
    }

    private fun wifi() {
        view = View_.WIFI
        if (!fine()) return askLocation(WIFI)
        @Suppress("DEPRECATION")
        getSystemService(WifiManager::class.java).startScan()
        showWifi()
    }

    private fun showWifi() {
        list.removeAllViews()
        val manager = getSystemService(WifiManager::class.java)
        if (!manager.isWifiEnabled || !getSystemService(LocationManager::class.java).isLocationEnabled) {
            status.text = "Turn Wi-Fi and Location on, then tap again."
            return
        }
        @Suppress("DEPRECATION")
        val open = manager.scanResults.filter { wifiOpen(it.capabilities) && !it.SSID.isNullOrBlank() }
            .sortedByDescending { it.level }.distinctBy { it.SSID }
        status.text = if (open.isEmpty()) "No networks without a password found here."
            else "No password needed. That does not make them safe: don't bank or sign in on them."
        @Suppress("DEPRECATION")
        for (n in open) row(n.SSID + "\n" + if (n.level > -60) "Strong" else if (n.level > -75) "OK" else "Weak") {
            open(Intent(Settings.ACTION_WIFI_SETTINGS))
        }
    }

    private fun shops() {
        view = View_.SHOPS
        if (!fine()) return askLocation(SHOPS)
        list.removeAllViews()
        status.text = "Finding shops. Your position, to about 100 metres, goes to a public map server."
        here { at ->
            // About 100 metres is enough to find shops, so no more than that is sent.
            val lat = "%.3f".format(Locale.UK, at.latitude)
            val lon = "%.3f".format(Locale.UK, at.longitude)
            thread {
                val r = runCatching { fetchShops(lat, lon) }
                r.onFailure { Log.w("Radar", "shops failed", it) }
                runOnUiThread { if (!isDestroyed && view == View_.SHOPS) showShops(r.getOrNull()?.let { parseShops(it, at.latitude, at.longitude) }) }
            }
        }
    }

    private fun fetchShops(lat: String, lon: String): String {
        val query = "[out:csv(::lat,::lon,name;false)][timeout:25];nwr(around:600,$lat,$lon)[shop][name];out center 80;"
        val h = URL("https://overpass-api.de/api/interpreter").openConnection() as HttpURLConnection
        try {
            h.connectTimeout = 15000; h.readTimeout = 40000
            h.doOutput = true
            h.setRequestProperty("User-Agent", AGENT)
            h.outputStream.use { it.write(("data=" + URLEncoder.encode(query, "UTF-8")).toByteArray()) }
            check(h.responseCode == 200) { "server answered ${h.responseCode}" }
            return h.inputStream.bufferedReader().use { it.readText() }
        } finally { h.disconnect() }
    }

    private fun showShops(shops: List<Shop>?) {
        list.removeAllViews()
        status.text = when {
            shops == null -> "Could not get shops. Check the internet and try again."
            shops.isEmpty() -> "No shops on the map within 600 m."
            else -> "Tap a shop to search the web for its discount codes."
        }
        for (s in shops.orEmpty()) row(s.name + "\n" + distanceText(s.metres, false)) {
            open(Intent(Intent.ACTION_VIEW, Uri.parse("https://duckduckgo.com/?q=" + Uri.encode("${s.name} discount code UK"))))
        }
    }

    private fun park() {
        if (!fine()) return askLocation(PARK)
        status.text = "Saving"
        list.removeAllViews()
        view = View_.SHOPS
        here { MyCameras(this).park(it.latitude, it.longitude); status.text = "Parking spot saved." }
    }

    private fun findCar() {
        val car = MyCameras(this).parked
        list.removeAllViews()
        view = View_.SHOPS
        if (car == null) { status.text = "No parking spot saved yet. Tap \"I parked here\" when you leave the car."; return }
        status.text = "Opening your map."
        open(Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=${car.lat},${car.lon}(My car)")))
    }

    private fun here(use: (Location) -> Unit) {
        getSystemService(LocationManager::class.java).getCurrentLocation(LocationManager.FUSED_PROVIDER, null, mainExecutor) {
            if (isDestroyed) return@getCurrentLocation
            if (it == null) status.text = "No position. Turn Location on and try again." else use(it)
        }
    }

    private fun fine() = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun askLocation(code: Int) =
        requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION), code)

    override fun onRequestPermissionsResult(code: Int, names: Array<out String>, results: IntArray) {
        if (names.isEmpty()) return
        if (if (code == WATCH) !WatchService.allowed(this) else !fine()) {
            status.text = "Android needs your permission for this. Allow it in the app's settings."
            return
        }
        when (code) { WATCH -> toggleWatch(); WIFI -> wifi(); SHOPS -> shops(); PARK -> park() }
    }

    private fun open(i: Intent) {
        try { startActivity(i) } catch (e: ActivityNotFoundException) { status.text = "No app on this phone can open that." }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun text(s: String, size: Float, bold: Boolean = false) = TextView(this).apply {
        text = s
        textSize = size
        typeface = resources.getFont(if (bold) R.font.atkinson_bold else R.font.atkinson_regular)
        setTextColor(0xffe6eef0.toInt())
    }

    private fun shape() = RippleDrawable(ColorStateList.valueOf(0x665fd0ff), GradientDrawable().apply {
        cornerRadius = dp(14).toFloat(); setColor(0xff0f1a36.toInt()); setStroke(dp(1), 0xff27407a.toInt())
    }, null)

    private fun button(into: LinearLayout, label: String, tap: () -> Unit) = Button(this, null, 0, 0).apply {
        text = label
        gravity = Gravity.CENTER
        textSize = 16f
        typeface = resources.getFont(R.font.atkinson_bold)
        setTextColor(0xffe6eef0.toInt())
        isClickable = true
        isFocusable = true
        background = shape()
        setOnClickListener { tap() }
        into.addView(this, LinearLayout.LayoutParams(-1, dp(60)).apply { topMargin = dp(10) })
    }

    private fun row(s: String, tap: () -> Unit) {
        list.addView(text(s, 17f).apply {
            setPadding(dp(16), dp(12), dp(16), dp(12))
            background = shape()
            setOnClickListener { tap() }
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
    }
}
