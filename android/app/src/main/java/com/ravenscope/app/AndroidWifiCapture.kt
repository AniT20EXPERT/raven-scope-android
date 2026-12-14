package com.ravenscope.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.wifi.WifiManager
import android.os.Build

/**
 * Android Wi-Fi RSSI capture via WifiManager.
 *
 * Reads the connected AP every tick (~2.5 Hz) via connectionInfo and merges
 * any visible neighboring BSSIDs from scanResults (refreshing startScan()
 * gently at most once every 15 s to respect Android scan throttling).
 */
class AndroidWifiCapture(context: Context) : CaptureBackend {
    private val appContext = context.applicationContext
    private val wifiManager = appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
    private var lastScanTriggerMs = 0L

    override val name: String = "android"
    override var description: String = "Android WifiManager RSSI (dBm)"
        private set
    override val quantity: String = "rssi"

    private fun hasWifiPermissions(): Boolean {
        val fine = appContext.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        if (!fine) return false
        if (Build.VERSION.SDK_INT >= 33) {
            val nearby = appContext.checkSelfPermission(Manifest.permission.NEARBY_WIFI_DEVICES) ==
                PackageManager.PERMISSION_GRANTED
            if (!nearby) return false
        }
        return true
    }

    @Suppress("DEPRECATION")
    override fun read(): Sample? {
        val wm = wifiManager ?: run {
            description = "Android Wi-Fi unavailable on this device"
            return null
        }

        if (!wm.isWifiEnabled) {
            description = "Android Wi-Fi disabled — turn on Wi-Fi"
            return null
        }

        val hasPerm = hasWifiPermissions()
        val nowMs = System.currentTimeMillis()
        val sample = Sample(ts = nowMs / 1000.0, unit = "dBm")

        // 1) Connected AP (fast, updates live without triggering a full scan)
        try {
            val info = wm.connectionInfo
            if (info != null && info.rssi in -126..-1) {
                val rawBssid = info.bssid?.trim().orEmpty()
                val bssid = if (rawBssid.isNotEmpty() && rawBssid != "02:00:00:00:00:00") {
                    rawBssid
                } else {
                    "connected"
                }
                val rawSsid = info.ssid?.trim()?.removeSurrounding("\"").orEmpty()
                val ssid = if (rawSsid == "<unknown ssid>") "" else rawSsid
                sample.primary = bssid
                sample.links[bssid] = info.rssi.toDouble()
                if (ssid.isNotEmpty()) sample.ssids[bssid] = ssid
            }
        } catch (_: SecurityException) {
        }

        // 2) All visible neighbor APs from the OS scan cache
        if (hasPerm) {
            if (nowMs - lastScanTriggerMs >= 15_000L) {
                lastScanTriggerMs = nowMs
                try {
                    wm.startScan()
                } catch (_: Exception) {
                }
            }
            try {
                val results = wm.scanResults
                if (results != null) {
                    for (res in results) {
                        val bssid = res.BSSID?.trim().orEmpty()
                        if (bssid.isEmpty()) continue
                        if (res.level !in -126..-1) continue
                        val ssid = if (Build.VERSION.SDK_INT >= 33) {
                            res.wifiSsid?.toString()?.removeSurrounding("\"").orEmpty()
                        } else {
                            res.SSID?.trim().orEmpty()
                        }
                        if (!sample.links.containsKey(bssid)) {
                            sample.links[bssid] = res.level.toDouble()
                        }
                        if (ssid.isNotEmpty() && !sample.ssids.containsKey(bssid)) {
                            sample.ssids[bssid] = ssid
                        }
                    }
                }
            } catch (_: SecurityException) {
            }
            description = "Android WifiManager RSSI (dBm)"
        } else {
            description = "Android Wi-Fi RSSI (grant Location permission for multi-AP)"
        }

        return if (sample.links.isNotEmpty()) sample else null
    }
}
