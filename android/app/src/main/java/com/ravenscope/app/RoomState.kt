package com.ravenscope.app

data class StateConfig(
    val stillEnter: Double = 0.10,
    val motionEnter: Double = 0.28,
    val activeEnter: Double = 0.62,
    val hysteresis: Double = 0.06,
    val debounce: Int = 3,
    val emptyHold: Double = 6.0
)

/** Hysteretic room state machine matching ravenscope/state.py. */
class RoomState(private val cfg: StateConfig = StateConfig()) {
    companion object {
        const val EMPTY = "EMPTY"
        const val STILL = "STILL"
        const val MOTION = "MOTION"
        const val ACTIVE = "ACTIVE"

        private val ORDER = mapOf(
            EMPTY to 0,
            STILL to 1,
            MOTION to 2,
            ACTIVE to 3
        )
    }

    var state: String = EMPTY
        private set
    private var since: Double = System.currentTimeMillis() / 1000.0
    private var pending: String? = null
    private var pendingCount: Int = 0
    private var belowFloorSince: Double? = null

    private fun level(energy: Double): String = when {
        energy >= cfg.activeEnter -> ACTIVE
        energy >= cfg.motionEnter -> MOTION
        energy >= cfg.stillEnter -> STILL
        else -> EMPTY
    }

    private fun target(energy: Double): String {
        val cur = ORDER.getValue(state)
        val t = level(energy)
        if (ORDER.getValue(t) < cur) {
            val thresholds = mapOf(
                ACTIVE to cfg.activeEnter,
                MOTION to cfg.motionEnter,
                STILL to cfg.stillEnter,
                EMPTY to 0.0
            )
            var stepDownTo = state
            for (s in listOf(ACTIVE, MOTION, STILL, EMPTY)) {
                if (ORDER.getValue(s) < cur && energy < thresholds.getValue(s) - cfg.hysteresis) {
                    stepDownTo = s
                }
            }
            return stepDownTo
        }
        return t
    }

    fun update(energy: Double, nowSec: Double = System.currentTimeMillis() / 1000.0): Pair<String, String?> {
        var tgt = target(energy)

        if (tgt == EMPTY && state != EMPTY) {
            if (belowFloorSince == null) belowFloorSince = nowSec
            if (nowSec - (belowFloorSince ?: nowSec) < cfg.emptyHold) {
                tgt = STILL
            }
        } else {
            belowFloorSince = null
        }

        if (tgt == state) {
            pending = null
            pendingCount = 0
            return state to null
        }

        if (tgt == pending) {
            pendingCount += 1
        } else {
            pending = tgt
            pendingCount = 1
        }

        if (pendingCount >= cfg.debounce) {
            val prev = state
            state = tgt
            since = nowSec
            pending = null
            pendingCount = 0
            return state to "$prev->$state"
        }
        return state to null
    }

    fun dwell(nowSec: Double = System.currentTimeMillis() / 1000.0): Double =
        maxOf(0.0, nowSec - since)
}
