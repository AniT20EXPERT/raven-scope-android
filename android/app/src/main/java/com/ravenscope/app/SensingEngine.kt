package com.ravenscope.app

import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.round

/** Background sensing engine matching ravenscope/engine.py. */
class SensingEngine(
    private var backend: CaptureBackend,
    private val store: Store,
    private val intervalMs: Long = 400L,
    private val calibrateSeconds: Double = 30.0
) {
    private val sectorNames = listOf("left", "center", "right")
    private val lock = Any()
    private val procs = LinkedHashMap<String, LinkProcessor>()
    private val order = ArrayList<String>()
    private var stateCfg = StateConfig()
    private var room = RoomState(stateCfg)
    private var anomaly = AnomalyZScore()
    private var tStart = System.currentTimeMillis() / 1000.0
    private var calibDone = false

    private var snapshotJson: JSONObject = emptySnapshot(backend)
    private val listeners = CopyOnWriteArrayList<(String, JSONObject) -> Unit>()

    @Volatile
    private var running = false
    private var worker: Thread? = null

    private fun emptySnapshot(b: CaptureBackend): JSONObject = JSONObject().apply {
        put("ts", System.currentTimeMillis() / 1000.0)
        put("energy", 0.0)
        put("z", 0.0)
        put("state", RoomState.EMPTY)
        put("dwell", 0.0)
        put("n_links", 0)
        put("n_reliable", 0)
        put("calibrating", true)
        put("calib_remaining", calibrateSeconds)
        put("backend", b.name)
        put("backend_desc", b.description)
        put("unit", "dBm")
        put("sector", "")
        put("sector_conf", 0.0)
        put("sectors", JSONArray())
        put("links", JSONArray())
        put(
            "ruview_note",
            "Android RSSI tier — set phone down still for 30s calibration. " +
                "Disable Wi-Fi scan throttling in Developer Options for faster multi-AP updates."
        )
        put("ruview_installed", false)
    }

    fun start() {
        if (running) return
        running = true
        tStart = System.currentTimeMillis() / 1000.0
        calibDone = false
        worker = Thread({ loop() }, "ravenscope-engine").apply {
            isDaemon = true
            start()
        }
    }

    fun stop() {
        running = false
        worker?.interrupt()
        worker?.join(1500L)
        worker = null
        synchronized(lock) {
            backend.close()
        }
    }

    fun setBackend(newBackend: CaptureBackend) {
        synchronized(lock) {
            backend.close()
            backend = newBackend
            resetLocked()
        }
    }

    fun setStateConfig(cfg: StateConfig) {
        synchronized(lock) {
            stateCfg = cfg
            room = RoomState(cfg)
        }
    }

    fun recalibrate() {
        synchronized(lock) {
            resetLocked()
        }
    }

    private fun resetLocked() {
        procs.clear()
        order.clear()
        room = RoomState(stateCfg)
        anomaly = AnomalyZScore()
        tStart = System.currentTimeMillis() / 1000.0
        calibDone = false
        snapshotJson = emptySnapshot(backend)
    }

    fun addListener(fn: (String, JSONObject) -> Unit) {
        listeners.add(fn)
    }

    fun removeListener(fn: (String, JSONObject) -> Unit) {
        listeners.remove(fn)
    }

    fun getSnapshot(): JSONObject = synchronized(lock) { snapshotJson }

    private fun loop() {
        while (running) {
            val tickMs = System.currentTimeMillis()
            val curBackend: CaptureBackend
            val calibrating: Boolean
            synchronized(lock) {
                curBackend = backend
                val elapsed = tickMs / 1000.0 - tStart
                calibrating = elapsed < calibrateSeconds
            }

            val sample = try {
                curBackend.read()
            } catch (_: Exception) {
                null
            }

            if (sample != null && sample.links.isNotEmpty()) {
                processSample(curBackend, sample, calibrating)
            } else {
                val snap = synchronized(lock) {
                    val nowSec = System.currentTimeMillis() / 1000.0
                    val rem = maxOf(0.0, calibrateSeconds - (nowSec - tStart))
                    JSONObject(snapshotJson.toString()).apply {
                        put("ts", nowSec)
                        put("n_links", 0)
                        put("calibrating", calibrating)
                        put("calib_remaining", rem)
                        put("backend", curBackend.name)
                        put("backend_desc", curBackend.description)
                    }.also { snapshotJson = it }
                }
                broadcast("state", snap)
            }

            synchronized(lock) {
                if (!calibrating && !calibDone) {
                    procs.values.forEach { it.finalizeCalibration() }
                    calibDone = true
                }
            }

            val dt = System.currentTimeMillis() - tickMs
            val sleepMs = maxOf(0L, intervalMs - dt)
            if (sleepMs > 0L) {
                try {
                    Thread.sleep(sleepMs)
                } catch (_: InterruptedException) {
                    break
                }
            }
        }
    }

    private fun roundTo(v: Double, decimals: Int): Double {
        var factor = 1.0
        repeat(decimals) { factor *= 10.0 }
        return round(v * factor) / factor
    }

    private fun processSample(curBackend: CaptureBackend, sample: Sample, calibrating: Boolean) {
        var transition: String? = null
        var isAnomaly = false
        var zVal = 0.0
        var fusedVal = 0.0
        val snap: JSONObject

        synchronized(lock) {
            for ((bssid, rssi) in sample.links) {
                val proc = procs.getOrPut(bssid) {
                    order.add(bssid)
                    LinkProcessor(bssid, ssid = sample.ssids[bssid].orEmpty())
                }
                proc.push(rssi, calibrating, sample.ssids[bssid].orEmpty())
            }

            val linkStats = procs.mapValues { it.value.stats }
            val (fused, nReliable) = Fusion.fuseEnergy(linkStats)
            val secE = Fusion.sectorEnergies(linkStats, order, sectors = 3)
            val (secIdx, secConf) = Fusion.dominantSector(secE)
            val (z, anom) = anomaly.push(fused)
            val (state, trans) = room.update(fused, sample.ts)

            fusedVal = fused
            zVal = z
            isAnomaly = anom
            transition = trans

            val sortedLinks = order.map { procs.getValue(it).stats }
                .sortedByDescending { it.lastRssi }
            val linksArr = JSONArray()
            for (st in sortedLinks) {
                linksArr.put(JSONObject().apply {
                    put("bssid", st.bssid)
                    put("ssid", st.ssid.ifEmpty { "(hidden)" })
                    put("rssi", roundTo(st.lastRssi, 1))
                    put("energy", roundTo(st.energy, 3))
                    put("coherence", roundTo(st.coherence, 3))
                    put("reliable", st.reliable)
                })
            }

            val sectorsArr = JSONArray().apply {
                secE.forEach { put(roundTo(it, 3)) }
            }

            val nowSec = System.currentTimeMillis() / 1000.0
            val rem = maxOf(0.0, calibrateSeconds - (nowSec - tStart))

            snap = JSONObject().apply {
                put("ts", sample.ts)
                put("energy", roundTo(fused, 4))
                put("z", roundTo(z, 2))
                put("state", state)
                put("dwell", roundTo(room.dwell(nowSec), 1))
                put("n_links", sample.links.size)
                put("n_reliable", nReliable)
                put("calibrating", calibrating)
                put("calib_remaining", rem)
                put("backend", curBackend.name)
                put("backend_desc", curBackend.description)
                put("unit", sample.unit)
                put("sector", if (secIdx >= 0) sectorNames[secIdx] else "")
                put("sector_conf", roundTo(secConf, 2))
                put("sectors", sectorsArr)
                put("links", linksArr)
                put(
                    "ruview_note",
                    "Android RSSI tier — set phone down still for 30s calibration. " +
                        "Disable Wi-Fi scan throttling in Developer Options for faster multi-AP updates."
                )
                put("ruview_installed", false)
            }
            snapshotJson = snap
        }

        store.logSample(sample.ts, fusedVal, snap.getString("state"), sample.links.size, zVal)
        transition?.let { tr ->
            store.logEvent(sample.ts, "transition", tr)
            broadcast(
                "event",
                JSONObject().apply {
                    put("_event", "transition")
                    put("detail", tr)
                    put("ts", sample.ts)
                }
            )
        }
        if (isAnomaly) {
            val detail = "z=%.1f".format(zVal)
            store.logEvent(sample.ts, "anomaly", "$detail energy=%.2f".format(fusedVal))
            broadcast(
                "event",
                JSONObject().apply {
                    put("_event", "anomaly")
                    put("detail", detail)
                    put("ts", sample.ts)
                }
            )
        }
        broadcast("state", snap)
    }

    private fun broadcast(eventName: String, payload: JSONObject) {
        for (fn in listeners) {
            try {
                fn(eventName, payload)
            } catch (_: Exception) {
            }
        }
    }
}
