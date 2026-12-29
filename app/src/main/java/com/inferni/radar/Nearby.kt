package com.inferni.radar

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log

/** Something heard by radio. A phone can tell how strong it is, never which way it is. */
class Heard(val id: String, val rssi: Int, val marked: Boolean, val at: Long)

/** The Bluetooth and Wi-Fi dots on the front screen. Only listens while the screen is showing. Main thread only. */
@SuppressLint("MissingPermission")
object Nearby {
    private const val STALE = 20_000L
    private const val AGAIN = 35_000L // Android allows four Wi-Fi scans in two minutes

    private val devices = HashMap<String, Heard>()
    /** Marked means a network with no password. */
    var wifi: List<Heard> = emptyList()
        private set
    var showBluetooth = false
        private set
    var showWifi = false
        private set

    private val handler = Handler(Looper.getMainLooper())
    private var app: Context? = null
    private var scanning = false
    private var asked = 0L

    /** Marked means a tracker. */
    fun bluetooth(): List<Heard> {
        val old = SystemClock.elapsedRealtime() - STALE
        devices.values.removeAll { it.at < old }
        return devices.values.toList()
    }

    private val found = object : ScanCallback() {
        override fun onScanResult(type: Int, r: ScanResult) {
            val data = r.scanRecord
            val tracker = data != null && tagOf(data) != null
            devices[r.device.address] = Heard(r.device.address, r.rssi, tracker, SystemClock.elapsedRealtime())
        }
    }

    private val wifiTick = object : Runnable {
        override fun run() {
            val c = app ?: return
            val manager = c.getSystemService(WifiManager::class.java)
            val now = SystemClock.elapsedRealtime()
            runCatching {
                @Suppress("DEPRECATION")
                if (now - asked >= AGAIN) { asked = now; manager.startScan() }
                wifi = if (manager.isWifiEnabled) manager.scanResults.map { Heard(it.BSSID, it.level, wifiOpen(it.capabilities), now) } else emptyList()
            }.onFailure { Log.w("Radar", "wifi scan", it) }
            handler.postDelayed(this, 3000)
        }
    }

    /** Starts and stops listening to match what is wanted and allowed. */
    fun set(context: Context, bluetooth: Boolean, wifiToo: Boolean) {
        val c = context.applicationContext
        app = c
        val fine = c.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        showBluetooth = bluetooth && fine && c.checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED
        showWifi = wifiToo && fine
        val scanner = c.getSystemService(BluetoothManager::class.java).adapter?.bluetoothLeScanner
        runCatching {
            if (showBluetooth && !scanning && scanner != null) {
                scanner.startScan(null, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_BALANCED).build(), found)
                scanning = true
            } else if (!showBluetooth && scanning) {
                scanning = false
                scanner?.stopScan(found)
            }
        }.onFailure { Log.w("Radar", "bluetooth scan", it) }
        if (!showBluetooth) devices.clear()
        handler.removeCallbacks(wifiTick)
        if (showWifi) wifiTick.run() else wifi = emptyList()
    }

    fun stop(context: Context) = set(context, false, false)
}
