package com.inferni.radar

import android.Manifest
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.SystemClock
import android.util.Log

/** Starts the radar when the phone connects to the car, and stops it when it leaves. */
class CarStart : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val car = MyCameras(context).car
        val device = intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE)
        if (car.isEmpty() || device?.address != car) return
        when (intent.action) {
            BluetoothDevice.ACTION_ACL_CONNECTED -> {
                val needs = listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_BACKGROUND_LOCATION)
                if (Hub.running || needs.any { context.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }) return
                runCatching { RadarService.start(context, RadarService.CAR) }.onFailure { Log.w("Radar", "could not start with the car", it) }
            }
            BluetoothDevice.ACTION_ACL_DISCONNECTED -> {
                // Leaving the car: remember where it is, if the position is fresh.
                Hub.fix?.takeIf { !Hub.demo && SystemClock.elapsedRealtime() - Hub.fixAt < 60_000 }?.let { MyCameras(context).park(it.lat, it.lon) }
                RadarService.live?.let { if (it.byCar) it.stopSelf() }
            }
        }
    }
}
