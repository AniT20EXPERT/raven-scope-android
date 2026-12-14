package com.ravenscope.app

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.sqrt

internal fun median(values: Collection<Double>): Double {
    if (values.isEmpty()) return 0.0
    val s = values.sorted()
    val mid = s.size / 2
    return if (s.size % 2 == 1) s[mid] else (s[mid - 1] + s[mid]) / 2.0
}

internal fun mean(values: Collection<Double>): Double =
    if (values.isEmpty()) 0.0 else values.sum() / values.size

internal fun stdev(values: Collection<Double>, precomputedMean: Double? = null): Double {
    val n = values.size
    if (n < 2) return 0.0
    val m = precomputedMean ?: mean(values)
    var sumSq = 0.0
    for (v in values) {
        val d = v - m
        sumSq += d * d
    }
    return sqrt(sumSq / (n - 1))
}

/**
 * Rolling Hampel filter with an integer-RSSI quantization floor.
 *
 * Android WifiManager reports integer dBm values that may repeat across ticks;
 * without a minimum MAD floor, median absolute deviation collapses to 0 and
 * suppresses genuine 1-3 dBm motion steps.
 */
class Hampel(
    window: Int = 7,
    private val k: Double = 4.0,
    private val madFloor: Double = 1.5
) {
    private val windowSize = maxOf(3, window or 1)
    private val buf = ArrayDeque<Double>(windowSize)

    fun push(x: Double): Double {
        if (buf.size >= windowSize) buf.removeFirst()
        buf.addLast(x)
        if (buf.size < 3) return x
        val med = median(buf)
        val deviations = buf.map { abs(it - med) }
        val mad = maxOf(median(deviations) * 1.4826, madFloor)
        return if (abs(x - med) > k * mad) med else x
    }
}

data class LinkStats(
    val bssid: String,
    var ssid: String = "",
    var lastRssi: Double = 0.0,
    var baseline: Double = 0.0,
    var energy: Double = 0.0,
    var rawEnergy: Double = 0.0,
    var coherence: Double = 0.0,
    var samples: Int = 0,
    var reliable: Boolean = false
)

/** Per-AP RSSI motion energy processor tuned for Android integer RSSI streams. */
class LinkProcessor(
    bssid: String,
    ssid: String = "",
    private val baselineAlpha: Double = 0.025,
    private val motionWindow: Int = 24,
    hampelWindow: Int = 7
) {
    val stats = LinkStats(bssid = bssid, ssid=ssid)
    private val hampel = Hampel(window = hampelWindow)
    private val detrended = ArrayDeque<Double>(motionWindow)
    private var noiseFloor = 0.0
    private val noiseCal = ArrayDeque<Double>(256)
    private var initialized = false

    fun push(rssi: Double, calibrating: Boolean, ssidUpdate: String = ""): LinkStats {
        if (ssidUpdate.isNotEmpty() && stats.ssid.isEmpty()) {
            stats.ssid = ssidUpdate
        }
        stats.lastRssi = rssi
        stats.samples += 1

        val clean = hampel.push(rssi)
        if (!initialized) {
            stats.baseline = clean
            initialized = true
        } else {
            // Fast initial convergence during the first ~5 s so calibration locks cleanly
            val alpha = if (stats.samples <= 12) 0.20 else baselineAlpha
            stats.baseline = (1.0 - alpha) * stats.baseline + alpha * clean
        }

        val residual = clean - stats.baseline
        if (detrended.size >= motionWindow) detrended.removeFirst()
        detrended.addLast(residual)

        val rms = if (detrended.size >= 4) {
            var sumSq = 0.0
            for (d in detrended) sumSq += d * d
            sqrt(sumSq / detrended.size)
        } else {
            abs(residual)
        }
        stats.rawEnergy = rms

        if (calibrating) {
            if (noiseCal.size >= 256) noiseCal.removeFirst()
            noiseCal.addLast(rms)
            noiseFloor = if (noiseCal.isNotEmpty()) median(noiseCal) else rms
        }

        // 0.55 dBm floor absorbs +/-1 dBm integer quantization toggling in an empty room
        val floor = maxOf(noiseFloor, 0.55)
        val excess = maxOf(0.0, rms - floor)
        stats.energy = 1.0 - exp(-excess / (1.5 * floor))
        stats.coherence = min(1.0, excess / (3.0 * floor))
        stats.reliable = stats.samples > 8 && floor < 8.0
        return stats
    }

    fun finalizeCalibration() {
        if (noiseCal.isNotEmpty()) {
            val vals = noiseCal.sorted()
            val idx = min(vals.size - 1, (0.75 * vals.size).toInt())
            noiseFloor = maxOf(vals[idx], 0.55)
        }
    }
}

/** Adaptive z-score anomaly detector with debounce and cooldown. */
class AnomalyZScore(
    private val window: Int = 240,
    private val k: Double = 4.0,
    private val debounce: Int = 3,
    private val cooldown: Int = 30
) {
    private val buf = ArrayDeque<Double>(window)
    private var hot = 0
    private var cool = 0

    fun push(energy: Double): Pair<Double, Boolean> {
        if (cool > 0) cool -= 1
        var z = 0.0
        if (buf.size >= 20) {
            val m = mean(buf)
            val sd = stdev(buf, m)
            if (sd > 1e-6) z = (energy - m) / sd
        }
        if (buf.size >= window) buf.removeFirst()
        buf.addLast(energy)

        var isAnomaly = false
        if (z >= k && cool == 0) {
            hot += 1
            if (hot >= debounce) {
                isAnomaly = true
                hot = 0
                cool = cooldown
            }
        } else {
            hot = maxOf(0, hot - 1)
        }
        return z to isAnomaly
    }
}
