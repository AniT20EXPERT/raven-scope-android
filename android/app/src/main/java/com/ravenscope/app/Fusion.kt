package com.ravenscope.app

import kotlin.math.min

/** Multi-AP fusion and coarse bearing matching ravenscope/fusion.py. */
object Fusion {
    fun fuseEnergy(links: Map<String, LinkStats>): Pair<Double, Int> {
        val eligible = links.values.filter { it.samples >= 5 }
        if (eligible.isEmpty()) return 0.0 to 0

        val reliableLinks = eligible.filter { it.reliable }
        val pool = reliableLinks.ifEmpty { eligible }
        val fused = pool.maxOf { it.energy }
        val nReliable = links.values.count { it.reliable }
        return fused to nReliable
    }

    fun sectorEnergies(
        links: Map<String, LinkStats>,
        order: List<String>,
        sectors: Int = 3
    ): List<Double> {
        val out = DoubleArray(sectors)
        val counts = IntArray(sectors)
        val n = order.size
        if (n == 0) return out.toList()

        order.forEachIndexed { i, bssid ->
            val st = links[bssid] ?: return@forEachIndexed
            val sec = min(sectors - 1, (i * sectors) / maxOf(1, n))
            out[sec] += st.energy
            counts[sec] += 1
        }
        return (0 until sectors).map { idx ->
            if (counts[idx] > 0) out[idx] / counts[idx] else 0.0
        }
    }

    fun dominantSector(sectorE: List<Double>): Pair<Int, Double> {
        if (sectorE.isEmpty()) return -1 to 0.0
        var bestIdx = 0
        for (i in 1 until sectorE.size) {
            if (sectorE[i] > sectorE[bestIdx]) bestIdx = i
        }
        val sum = sectorE.sum()
        val total = if (sum > 0.0) sum else 1.0
        return bestIdx to (sectorE[bestIdx] / total)
    }
}
