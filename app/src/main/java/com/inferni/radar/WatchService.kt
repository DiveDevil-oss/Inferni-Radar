package com.inferni.radar

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanRecord
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.location.LocationRequest
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiInfo
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelUuid
import android.os.SystemClock
import android.util.Log

private fun uuid(short: String) = ParcelUuid.fromString("0000$short-0000-1000-8000-00805f9b34fb")
private const val APPLE = 0x004C
private val SAMSUNG = uuid("fd5a")
private val TILE = uuid("feed")
private val GOOGLE = uuid("feaa")

/** Which kind of tracker is calling, away from its owner. Null for anything else. */
fun tagOf(data: ScanRecord) = when {
    data.getManufacturerSpecificData(APPLE)?.let { appleTag(it) } == true -> Tag.APPLE
    data.getServiceData(SAMSUNG) != null -> Tag.SAMSUNG
    data.serviceUuids?.contains(TILE) == true -> Tag.TILE
    data.getServiceData(GOOGLE)?.firstOrNull() == 0x41.toByte() -> Tag.GOOGLE
    else -> null
}

/** Listens for trackers moving with the phone, and warns about Wi-Fi with no password. */
@SuppressLint("MissingPermission")
class WatchService : Service() {
    companion object {
        private const val STOP = "stop"
        private const val RESTART = 10 * 60_000L
        var live: WatchService? = null
            private set
        var onChange: (() -> Unit)? = null

        fun start(context: Context) { context.startForegroundService(Intent(context, WatchService::class.java)) }

        val needs = arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.BLUETOOTH_SCAN, "android.permission.POST_NOTIFICATIONS")

        /** Notifications are nice to have. The rest the watch can't do without. */
        fun allowed(c: Context) = listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.BLUETOOTH_SCAN)
            .all { c.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
    }

    val follower = Follower()
    /** False when Bluetooth is off or the scan could not start. */
    var listening = false
        private set
    private var fix: Location? = null
    private val handler = Handler(Looper.getMainLooper())
    private var warned = 0

    private val places = LocationListener { fix = it }

    private val found = object : ScanCallback() {
        override fun onScanResult(type: Int, r: ScanResult) = heard(r)
        override fun onScanFailed(code: Int) { Log.w("Radar", "tracker scan failed $code"); listening = false; show() }
    }

    private val wifi = object : ConnectivityManager.NetworkCallback(FLAG_INCLUDE_LOCATION_INFO) {
        private var last: String? = null
        override fun onCapabilitiesChanged(network: Network, c: NetworkCapabilities) {
            val info = c.transportInfo as? WifiInfo ?: return
            if (info.currentSecurityType != WifiInfo.SECURITY_TYPE_OPEN) { last = null; return }
            val name = info.ssid.trim('"')
            if (name == last) return
            last = name
            alert(2, "Wi-Fi with no password", "Others nearby may see what you send. Don't bank or sign in on it.")
        }
    }

    private val restart = object : Runnable {
        override fun run() { scan(false); scan(true); handler.postDelayed(this, RESTART) }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val notes = getSystemService(NotificationManager::class.java)
        notes.createNotificationChannel(NotificationChannel("watch", "Security watch running", NotificationManager.IMPORTANCE_LOW))
        notes.createNotificationChannel(NotificationChannel("alert", "Security warnings", NotificationManager.IMPORTANCE_HIGH))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, id: Int): Int {
        if (intent?.action == STOP || intent == null || !allowed(this)) { stopSelf(); return START_NOT_STICKY }
        startForeground(10, note("watch", "Security watch is on", "Listening for trackers"), ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        if (live == null) {
            live = this
            val where = getSystemService(LocationManager::class.java)
            runCatching {
                where.requestLocationUpdates(LocationManager.FUSED_PROVIDER, LocationRequest.Builder(30_000).build(), mainExecutor, places)
            }.onFailure { Log.w("Radar", "no location for the watch", it) }
            getSystemService(ConnectivityManager::class.java).registerNetworkCallback(
                NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(), wifi, handler)
            restart.run()
            show()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        if (live == this) {
            live = null
            handler.removeCallbacks(restart)
            scan(false)
            getSystemService(LocationManager::class.java).removeUpdates(places)
            runCatching { getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(wifi) }
            onChange?.invoke()
        }
        super.onDestroy()
    }

    /** Android drops a long scan to almost nothing, so it is started afresh now and then. */
    private fun scan(on: Boolean) {
        val scanner = getSystemService(BluetoothManager::class.java).adapter?.bluetoothLeScanner
        if (scanner == null) { listening = false; return }
        runCatching {
            if (!on) scanner.stopScan(found) else {
                // With the screen off Android only reports what a filter asks for.
                val filters = listOf(
                    ScanFilter.Builder().setManufacturerData(APPLE, byteArrayOf(0x12, 0x19), byteArrayOf(-1, -1)).build(),
                    ScanFilter.Builder().setServiceData(SAMSUNG, byteArrayOf(0), byteArrayOf(0)).build(),
                    ScanFilter.Builder().setServiceUuid(TILE).build(),
                    ScanFilter.Builder().setServiceData(GOOGLE, byteArrayOf(0x41), byteArrayOf(-1)).build())
                scanner.startScan(filters, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_POWER).build(), found)
                listening = true
            }
        }.onFailure { Log.w("Radar", "tracker scan", it); listening = false }
    }

    private fun heard(r: ScanResult) {
        val data = r.scanRecord ?: return
        val tag = tagOf(data) ?: return
        val id = r.device.address
        if (MyCameras(this).isMyTag(id)) return
        val here = fix ?: return
        if (SystemClock.elapsedRealtimeNanos() - here.elapsedRealtimeNanos > 90_000_000_000L) return
        val s = follower.heard(id, tag, SystemClock.elapsedRealtime(), here.latitude, here.longitude)
        if (s != null) {
            warned++
            alert(100 + warned, "A tracker may be following you", "${s.tag.label} heard in ${s.spots.size} places. Tap for details.")
        }
        onChange?.invoke()
    }

    private fun show() {
        getSystemService(NotificationManager::class.java).notify(10,
            note("watch", "Security watch is on", if (listening) "Listening for trackers" else "Turn Bluetooth on"))
        onChange?.invoke()
    }

    private fun alert(id: Int, title: String, text: String) =
        getSystemService(NotificationManager::class.java).notify(id, note("alert", title, text))

    private fun note(channel: String, title: String, text: String): Notification {
        val open = PendingIntent.getActivity(this, 2, Intent(this, SecurityActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val b = Notification.Builder(this, channel).setSmallIcon(R.drawable.ic_radar).setColor(0xff1565d8.toInt())
            .setContentTitle(title).setContentText(text).setStyle(Notification.BigTextStyle().bigText(text)).setContentIntent(open)
        if (channel == "watch") {
            val stop = PendingIntent.getService(this, 3, Intent(this, WatchService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
            b.setOngoing(true).setOnlyAlertOnce(true).addAction(Notification.Action.Builder(null, "Stop", stop).build())
        } else b.setAutoCancel(true)
        return b.build()
    }
}
