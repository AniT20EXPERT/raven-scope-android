package com.ravenscope.app

import java.util.Random
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/** Physics-grounded RSSI simulator matching ravenscope/capture/simulate.py. */
class SimulateCapture(nAps: Int = 5) : CaptureBackend {
    private data class SimAp(
        val bssid: String,
        val ssid: String,
        val base: Double,
        val bearing: Double,
        var drift: Double = 0.0
    )

    private data class ScriptSegment(
        val startS: Double,
        val endS: Double,
        val bearing: Double,
        val intensity: Double
    )

    override val name: String = "simulate"
    override val description: String = "Physics simulator (no radio)"
    override val quantity: String = "rssi"

    private val rng = Random()
    private val aps: List<SimAp>
    private val t0 = System.currentTimeMillis() / 1000.0
    private val period = 90.0
    private val script = listOf(
        ScriptSegment(8.0, 26.0, 30.0, 0.6),
        ScriptSegment(26.0, 50.0, 30.0, 0.12),
        ScriptSegment(50.0, 58.0, 210.0, 1.0),
        ScriptSegment(58.0, 80.0, 0.0, 0.0)
    )

    init {
        val names = listOf(
            "HomeMesh-5G", "HomeMesh-2G", "NETGEAR47",
            "xfinitywifi", "ATT-Guest", "eero-upstairs", "Linksys00231"
        )
        aps = (0 until nAps).map { i ->
            SimAp(
                bssid = "02:00:00:00:00:%02x".format(i),
                ssid = names[i % names.size],
                base = -40.0 - rng.nextDouble() * 35.0,
                bearing = (360.0 / nAps) * i
            )
        }
    }

    private fun intensityAndBearing(t: Double): Pair<Double, Double> {
        val tt = t % period
        for (seg in script) {
            if (tt >= seg.startS && tt < seg.endS) return seg.intensity to seg.bearing
        }
        return 0.0 to 0.0
    }

    override fun read(): Sample {
        val now = System.currentTimeMillis() / 1000.0
        val t = now - t0
        val (inten, personBearing) = intensityAndBearing(t)
        val s = Sample(ts = now, primary = aps.first().bssid, unit = "dBm")

        for (ap in aps) {
            ap.drift = (ap.drift + rng.nextGaussian() * 0.05).coerceIn(-3.0, 3.0)
            var value = ap.base + ap.drift + rng.nextGaussian() * 0.6
            if (inten > 0.0) {
                val d = abs((ap.bearing - personBearing + 180.0) % 360.0 - 180.0)
                val w = maxOf(0.0, cos(Math.toRadians(min(d, 90.0))))
                val wobble = sin(t * 2.0 * Math.PI * 1.3 + ap.bearing) * 2.5
                val fade = rng.nextGaussian() * 3.5
                value += inten * w * (wobble + fade)
            }
            s.links[ap.bssid] = value
            s.ssids[ap.bssid] = ap.ssid
        }
        return s
    }
}
