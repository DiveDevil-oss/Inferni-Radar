package com.inferni.radar

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.PictureInPictureParams
import android.bluetooth.BluetoothManager
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.util.Rational
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import kotlin.concurrent.thread

class MainActivity : Activity() {
    private companion object { const val CAR = 2; const val BACKGROUND = 3; const val RADIO = 4 }

    private lateinit var hud: HudView
    private lateinit var bar: LinearLayout
    private lateinit var root: LinearLayout
    private lateinit var routeButton: Button
    private lateinit var voiceButton: Button
    private lateinit var addButton: Button
    private var added: Camera? = null
    private lateinit var switches: LinearLayout
    private val toggles = mutableMapOf<String, Button>()

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.setDecorFitsSystemWindows(false)
        hud = HudView(this)
        bar = LinearLayout(this).apply { val p = dp(8); setPadding(p, p, p, p); isBaselineAligned = false }
        routeButton = button("ROUTE") { if (Hub.destination == null) askRoute() else endRoute() }
        voiceButton = button("SOUND ON") { radar()?.let { it.toggleVoice(); labels() } }
        addButton = button("+ CAMERA") { addOrUndo() }
        button("MENU") { menu() }
        switches = LinearLayout(this).apply { setPadding(dp(8), 0, dp(8), 0) }
        for (what in listOf("cameras", "bluetooth", "wifi")) toggles[what] = button("", switches, 48) { flip(what) }
        switchLabels()
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(getColor(R.color.hull))
            addView(hud, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(switches, LinearLayout.LayoutParams(-1, -2))
            addView(bar, LinearLayout.LayoutParams(-1, -2))
            setOnApplyWindowInsetsListener { v, i ->
                val s = i.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                v.setPadding(s.left, s.top, s.right, s.bottom)
                WindowInsets.CONSUMED
            }
        }
        setContentView(root)
        hud.onChange = ::labels
        if (MyCameras(this).welcomed) begin() else welcome()
    }

    private fun begin() { if (allowed()) RadarService.start(this) else askPermission() }

    private fun welcome() = AlertDialog.Builder(this).setTitle("Before you drive")
        .setMessage("This app warns about cameras on a public map. It can't sense radar or lasers, and it doesn't know about police vans or cameras missing from the map.\n\n" +
            "Always keep to the limit on the signs. Put the phone in a holder and don't touch it while driving.\n\n" +
            "Some countries ban camera warnings. The app turns them off where it knows that, but the law is yours to check.\n\n" +
            "Your position stays on the phone. If you set a route, the place you type goes to your phone's place search, and the start and end go to a public route server. Security, Shops near me, sends your position to about 100 metres to a public map server.")
        .setPositiveButton("I understand") { _, _ -> MyCameras(this).welcomed = true; begin() }.setCancelable(false).show()

    /** Offers a newer app. Never while driving. */
    private fun appUpdate(asked: Boolean) {
        val prefs = MyCameras(this)
        if (!asked && (!prefs.welcomed || System.currentTimeMillis() - prefs.checkedForApp < 86400_000L)) return
        if (asked) Hub.say("Checking")
        thread {
            val r = runCatching { AppUpdate.check() }
            runOnUiThread {
                if (isDestroyed || isInPictureInPictureMode) return@runOnUiThread
                if (r.isSuccess) prefs.checkedForApp = System.currentTimeMillis()
                val v = r.getOrNull()
                when {
                    r.isFailure -> if (asked) Hub.say("Can't check. Try later.")
                    v == null -> if (asked) Hub.say("App is up to date")
                    (Hub.fix?.speed ?: 0.0) > 2 && !Hub.demo -> if (asked) Hub.say("Update when parked") else prefs.checkedForApp = 0
                    else -> AlertDialog.Builder(this).setTitle("Version ${v.name} is ready").setMessage(v.notes)
                        .setPositiveButton("Update") { _, _ -> installUpdate(v) }.setNegativeButton("Later", null).show()
                }
            }
        }
    }

    private fun installUpdate(v: NewVersion) {
        if (!packageManager.canRequestPackageInstalls()) {
            AlertDialog.Builder(this).setTitle("One setting first")
                .setMessage("Allow Inferni Radar to install its own updates. Then come back and tap Menu, App update.")
                .setPositiveButton("Open settings") { _, _ ->
                    startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.fromParts("package", packageName, null)))
                }.setNegativeButton("Cancel", null).show()
            return
        }
        Hub.say("Downloading ${v.name}")
        updating = true
        floating()
        val app = applicationContext
        thread {
            runCatching { AppUpdate.install(app, v) }.onFailure { e ->
                Log.w("Radar", "app update failed", e)
                runOnUiThread { updating = false; floating(); Hub.say("Update failed. Nothing changed.") }
            }
        }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun button(label: String, into: LinearLayout = bar, height: Int = 60, tap: () -> Unit) = Button(this, null, 0, 0).apply {
        text = label
        gravity = Gravity.CENTER
        setPadding(dp(4), 0, dp(4), 0)
        textSize = 14f
        typeface = resources.getFont(R.font.atkinson_bold)
        setTextColor(0xffe6eef0.toInt())
        isClickable = true
        isFocusable = true
        val shape = GradientDrawable().apply {
            cornerRadius = dp(14).toFloat(); setColor(0xff0f1a36.toInt()); setStroke(dp(1), 0xff27407a.toInt())
        }
        background = RippleDrawable(ColorStateList.valueOf(0x665fd0ff), shape, null)
        setOnClickListener { tap() }
        into.addView(this, LinearLayout.LayoutParams(0, dp(height), 1f).apply { setMargins(dp(4), 0, dp(4), 0) })
    }

    private fun labels() {
        if (!::routeButton.isInitialized) return
        floating()
        routeButton.text = if (Hub.demo) "END DEMO" else if (Hub.destination == null) "ROUTE" else "END ROUTE"
        voiceButton.text = if (RadarService.live?.mine?.voice != false) "SOUND ON" else "SOUND OFF"
        addButton.text = if (added != null) "UNDO" else "+ CAMERA"
    }

    private fun flip(what: String) {
        val prefs = MyCameras(this)
        val on = !prefs.shown(what)
        prefs.show(what, on)
        if (on && what != "cameras") {
            val needs = arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION) +
                if (what == "bluetooth") arrayOf(Manifest.permission.BLUETOOTH_SCAN) else emptyArray()
            if (needs.any { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }) requestPermissions(needs, RADIO)
        }
        switchLabels()
        listen()
    }

    private fun switchLabels() {
        val prefs = MyCameras(this)
        for ((what, b) in toggles) {
            val on = prefs.shown(what)
            b.text = (if (what == "wifi") "WI-FI" else what.uppercase()) + if (on) " ON" else " OFF"
            b.setTextColor(if (on) 0xff5fd0ff.toInt() else 0xff9fb4bd.toInt())
        }
    }

    private fun listen() = MyCameras(this).let { Nearby.set(this, it.shown("bluetooth"), it.shown("wifi")); hud.cameras = it.shown("cameras") }

    /** The running radar. If it was stopped, starts it again. */
    private fun radar(): RadarService? {
        RadarService.live?.let { return it }
        if (allowed()) { RadarService.start(this); Hub.say("Radar starting") } else askPermission()
        return null
    }

    private fun allowed() = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun askPermission() = requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION,
        Manifest.permission.ACCESS_COARSE_LOCATION, "android.permission.POST_NOTIFICATIONS"), 1)

    override fun onRequestPermissionsResult(code: Int, names: Array<out String>, results: IntArray) {
        if (names.isEmpty()) return
        if (code == RADIO) return listen()
        if (code == CAR) { if (results[0] == PackageManager.PERMISSION_GRANTED) startWithCar(); return }
        if (code == BACKGROUND) return Hub.say(if (results[0] == PackageManager.PERMISSION_GRANTED) "Will start with the car" else "Start with car needs that setting")
        if (allowed()) RadarService.start(this)
        else AlertDialog.Builder(this).setTitle("Location needed")
            .setMessage("The radar can't warn you without your precise location. It stays on this phone unless you set a route or look for shops.")
            .setPositiveButton("Open settings") { _, _ ->
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
            }.setNegativeButton("Not now", null).show()
    }

    private fun endRoute() { radar()?.let { if (Hub.demo) it.stopDemo() else it.clearRoute() }; labels() }

    private fun askRoute() {
        radar() ?: return
        val box = EditText(this).apply {
            hint = "Postcode or place"
            textSize = 20f
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
            imeOptions = EditorInfo.IME_ACTION_GO
        }
        val frame = FrameLayout(this).apply { setPadding(dp(20), dp(8), dp(20), 0); addView(box) }
        val dialog = AlertDialog.Builder(this).setTitle("Where to?").setView(frame)
            .setPositiveButton("Go") { _, _ -> search(box.text.toString()) }.setNegativeButton("Cancel", null).create()
        box.setOnEditorActionListener { _, _, _ -> dialog.dismiss(); search(box.text.toString()); true }
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
        dialog.show()
        box.requestFocus()
    }

    private fun search(text: String) {
        if (text.isBlank()) return
        Hub.say("Searching")
        RadarService.live?.find(text.trim()) { r ->
            if (isDestroyed) return@find
            val places = r.getOrNull()
            when {
                places == null -> Hub.say("Search failed. Check the internet.")
                places.isEmpty() -> Hub.say("Place not found")
                places.size == 1 -> RadarService.live?.plan(places[0])
                else -> AlertDialog.Builder(this).setTitle("Which one?")
                    .setItems(places.map { it.name }.toTypedArray()) { _, i -> RadarService.live?.plan(places[i]) }.show()
            }
        }
    }

    private val undoOver = Runnable { added = null; labels() }

    private fun addOrUndo() {
        val s = radar() ?: return
        root.removeCallbacks(undoOver)
        val a = added
        if (a != null) { s.forget(a); added = null; Hub.say("Camera removed") }
        else {
            added = s.addHere()
            if (added == null) Hub.say(if (Hub.demo) "Not in the demo" else "Waiting for GPS")
            else { Hub.say("Camera saved here"); root.postDelayed(undoOver, 10000) }
        }
        labels()
    }

    private fun menu() {
        val items = if (Hub.running) arrayOf("Demo drive", "My cameras", "Countries", "Update cameras", "App update", "About", "Turn radar off", "Start with car", "Security") else arrayOf("Demo drive", "My cameras", "Countries", "Update cameras", "App update", "About", "Turn radar on", "Start with car", "Security")
        AlertDialog.Builder(this).setItems(items) { _, i ->
            when (i) {
                0 -> if (allowed()) RadarService.start(this, RadarService.DEMO) else askPermission()
                1 -> myCameras()
                2 -> countries()
                3 -> radar()?.updateNow()
                4 -> appUpdate(true)
                5 -> about()
                6 -> if (Hub.running) stopService(Intent(this, RadarService::class.java)) else radar()
                7 -> startWithCar()
                8 -> startActivity(Intent(this, SecurityActivity::class.java))
            }
        }.show()
    }

    private fun startWithCar() {
        if (checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED)
            return requestPermissions(arrayOf(Manifest.permission.BLUETOOTH_CONNECT), CAR)
        if (!allowed()) return askPermission()
        val prefs = MyCameras(this)
        val paired = getSystemService(BluetoothManager::class.java).adapter?.bondedDevices.orEmpty().sortedBy { it.name.orEmpty() }
        if (paired.isEmpty()) return Hub.say("Pair the phone with the car first")
        val names = listOf("Off") + paired.map { it.name ?: it.address }
        val now = paired.indexOfFirst { it.address == prefs.car } + 1
        AlertDialog.Builder(this).setTitle("Which one is your car?")
            .setSingleChoiceItems(names.toTypedArray(), now) { d, i ->
                prefs.car = if (i == 0) "" else paired[i - 1].address
                d.dismiss()
                if (i > 0) allTheTime() else Hub.say("Start with car is off")
            }.setNegativeButton("Cancel", null).show()
    }

    /** Android only lets an app that isn't open use GPS with this permission. */
    private fun allTheTime() {
        if (checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED) return Hub.say("Will start with the car")
        AlertDialog.Builder(this).setTitle("One more setting")
            .setMessage("To start on its own, the radar needs location set to \"Allow all the time\". It still only runs while the radar is on.")
            .setPositiveButton("Open setting") { _, _ -> requestPermissions(arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION), BACKGROUND) }
            .setNegativeButton("Cancel", null).show()
    }

    private fun myCameras() {
        val s = radar() ?: return
        val list = s.mine.all.toList()
        val here = Hub.fix
        val names = list.mapIndexed { i, c ->
            (if (c.kind == Kind.VAN) "Van spot " else "Camera ") + "${i + 1}" + (here?.let { ", " + distanceText(distance(it.lat, it.lon, c.lat, c.lon), Hub.metric) + " away" } ?: "")
        }
        AlertDialog.Builder(this).setTitle(if (list.isEmpty()) "No saved cameras yet" else "Tap one to change it")
            .setItems(names.toTypedArray()) { _, i ->
                val van = list[i].kind == Kind.VAN
                AlertDialog.Builder(this).setTitle(names[i])
                    .setPositiveButton("Delete") { _, _ -> RadarService.live?.forget(list[i]) }
                    .setNeutralButton(if (van) "Normal camera" else "Van spot") { _, _ -> RadarService.live?.setVan(list[i], !van) }
                    .setNegativeButton("Keep", null).show()
            }.setNegativeButton("Close", null).show()
    }

    private fun countries() {
        val s = radar() ?: return
        val list = Country.entries.filter { it.law != Law.BANNED }.sortedWith(compareBy({ it.law }, { it != Country.GB }, { it.label }))
        val names = list.map { it.label + if (it.law == Law.UNCLEAR) " (law unclear)" else "" }.toTypedArray()
        AlertDialog.Builder(this).setTitle("Warnings on in")
            .setMultiChoiceItems(names, BooleanArray(list.size) { s.mine.wanted(list[it]) }) { d, i, on ->
                val c = list[i]
                fun set(v: Boolean) { RadarService.live?.let { r -> r.mine.want(c, v); r.countriesChanged() } }
                if (on && c.law == Law.UNCLEAR) AlertDialog.Builder(this).setTitle(c.label)
                    .setMessage("Websites disagree on whether camera apps are legal for drivers here. You could be fined. Check before you drive.")
                    .setPositiveButton("Turn on") { _, _ -> set(true) }
                    .setNegativeButton("Keep off") { _, _ -> (d as AlertDialog).listView.setItemChecked(i, false) }.setCancelable(false).show()
                else set(on)
            }.setPositiveButton("Done", null).setNeutralButton("Always off") { _, _ ->
                AlertDialog.Builder(this).setTitle("Always off").setMessage("Germany, France and Switzerland. The law there bans or limits camera warnings for drivers.")
                    .setPositiveButton("OK", null).show()
            }.show()
    }

    private fun about() = AlertDialog.Builder(this).setTitle("Inferni Radar ${packageManager.getPackageInfo(packageName, 0).versionName}")
        .setMessage("${Hub.cameraCount} camera sites and ${Hub.zoneCount} average speed stretches loaded, for where you are now. List from ${Hub.dataDate}. The UK and countries you visit update weekly on Wi-Fi.\n\n" +
            (if (Hub.limitsDate.isEmpty()) "UK speed limits: not downloaded yet. The app gets them from GitHub on Wi-Fi."
            else "UK speed limits from ${Hub.limitsDate}, kept on this phone and renewed about monthly on Wi-Fi.") +
            " A road shows a limit only where the map has one, and it can be wrong or old.\n\n" +
            "It uses GPS and a camera list. It can't sense radar or lasers. Police vans and cameras missing from the list give no warning.\n\nThe average speed is worked out from GPS. It is close, but not the police figure.\n\n" +
            "Always keep to the limit on the signs.\n\nCamera, speed limit and route data © OpenStreetMap contributors (ODbL), openstreetmap.org/copyright. Routes by project-osrm.org. Borders from Natural Earth.")
        .setPositiveButton("OK", null).show()

    // Leaving the app during a drive keeps a small radar on top of the map app.
    /** Android's own update question must not shrink the app to the floating radar. */
    private var updating = false

    private fun floating() {
        if (!packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) return
        runCatching { setPictureInPictureParams(PictureInPictureParams.Builder().setAspectRatio(Rational(1, 1))
            .setAutoEnterEnabled(!updating && Hub.running && Hub.gpsOk).build()) }
    }

    override fun onPictureInPictureModeChanged(small: Boolean, config: Configuration) {
        super.onPictureInPictureModeChanged(small, config)
        bar.visibility = if (small) View.GONE else View.VISIBLE
        switches.visibility = bar.visibility
        hud.small = small
    }

    override fun onResume() { super.onResume(); updating = false; floating() }
    override fun onStart() { super.onStart(); hud.active = true; labels(); listen(); appUpdate(false) }
    override fun onStop() { hud.active = false; Nearby.stop(this); super.onStop() }
}
