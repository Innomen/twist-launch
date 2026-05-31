// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 Brandon Sergent
package com.innomen.twistlaunch

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Central recognizer for both gestures, fed *both* sensor streams so it can tell
 * them apart — which a single magnitude-spike counter cannot, and which two
 * separate apps could never coordinate.
 *
 * Twist (camera): a wrist twist is an *oscillation*, not a spike. We track the
 * gyroscope on its dominant axis and require several peaks of **alternating
 * sign** (rotate one way, back, one way…) within a window. A single jerk or
 * general shaking has no clean alternation and is rejected. Cross-gated on the
 * linear acceleration staying low, so a chop's translation can't pose as a twist.
 *
 * Chop (flashlight): two sharp linear-acceleration spikes within a window,
 * cross-gated on the rotation staying low, so a twist's spin can't pose as a chop.
 *
 * A shared refractory means whichever gesture fires suppresses the other briefly,
 * so one motion never triggers both.
 *
 * Pure Kotlin (no Android deps) so the logic is testable and tunable.
 */
class GestureRecognizer(
    var twistThreshold: Float,   // rad/s, per rotation peak
    var twistReversals: Int,     // alternating peaks required (higher = stricter)
    var twistWindowMs: Int,
    var chopThreshold: Float,    // m/s^2, per chop spike
    var chopWindowMs: Int,
    /** Gyro axis (0=x,1=y,2=z) to watch for the twist, or -1 to auto-pick the
     *  strongest axis each sample. Recording locks this so the reversal chain
     *  stops resetting on axis noise. */
    var twistAxis: Int = -1,
) {
    enum class Gesture { NONE, TWIST, CHOP }

    // Cross-gate ceilings, deliberately generous: only a *violent* amount of the
    // other kind of motion vetoes a gesture. Tight ceilings were silently
    // blocking legitimate twists/chops.
    private val accelCeiling = 25f   // m/s^2 — only a real slam blocks a twist
    private val gyroCeiling = 8f     // rad/s — only a real spin blocks a chop
    private val refractoryMs = 1000L
    private val spikeGapMs = 110L

    /** Live progress, for the calibration UI. */
    val currentReversals: Int get() = twistRun.size
    val currentChops: Int get() = chopTimes.size

    @Volatile var lastGyroMag = 0f
        private set
    @Volatile var lastAccelMag = 0f
        private set

    private var lastFire = 0L

    // Twist state: a run of alternating-sign peaks on one axis.
    private data class Peak(val axis: Int, val sign: Int, val time: Long)
    private val twistRun = ArrayDeque<Peak>()
    private var gyroAbove = false

    // Chop state: spike times.
    private val chopTimes = ArrayDeque<Long>()
    private var accelAbove = false
    private var lastSpike = 0L

    fun onGyro(x: Float, y: Float, z: Float, now: Long): Gesture {
        val mag = sqrt(x * x + y * y + z * z)
        lastGyroMag = mag
        if (now - lastFire < refractoryMs) return Gesture.NONE

        val axis = if (twistAxis in 0..2) twistAxis else dominantAxis(x, y, z)
        val value = when (axis) { 0 -> x; 1 -> y; else -> z }
        val a = abs(value)

        if (a >= twistThreshold) {
            if (!gyroAbove) {
                gyroAbove = true
                registerTwistPeak(axis, if (value >= 0) 1 else -1, now)
                if (twistRun.size >= twistReversals && lastAccelMag < accelCeiling) {
                    fire(now)
                    return Gesture.TWIST
                }
            }
        } else if (a < twistThreshold * 0.6f) {
            gyroAbove = false
        }
        return Gesture.NONE
    }

    fun onAccel(x: Float, y: Float, z: Float, now: Long): Gesture {
        val mag = sqrt(x * x + y * y + z * z)
        lastAccelMag = mag
        if (now - lastFire < refractoryMs) return Gesture.NONE

        if (mag >= chopThreshold) {
            if (!accelAbove && now - lastSpike >= spikeGapMs) {
                accelAbove = true
                lastSpike = now
                // Only counts as a chop if rotation is low (not a twist).
                if (lastGyroMag < gyroCeiling) {
                    chopTimes.addLast(now)
                    while (chopTimes.isNotEmpty() && now - chopTimes.first() > chopWindowMs) {
                        chopTimes.removeFirst()
                    }
                    if (chopTimes.size >= 2) {
                        fire(now)
                        return Gesture.CHOP
                    }
                }
            }
        } else if (mag < chopThreshold * 0.6f) {
            accelAbove = false
        }
        return Gesture.NONE
    }

    private fun registerTwistPeak(axis: Int, sign: Int, now: Long) {
        while (twistRun.isNotEmpty() && now - twistRun.first().time > twistWindowMs) {
            twistRun.removeFirst()
        }
        val last = twistRun.lastOrNull()
        if (last != null && last.axis == axis && last.sign != sign) {
            twistRun.addLast(Peak(axis, sign, now))       // alternation continues
        } else {
            twistRun.clear()                               // broken pattern; restart
            twistRun.addLast(Peak(axis, sign, now))
        }
    }

    private fun dominantAxis(x: Float, y: Float, z: Float): Int {
        val ax = abs(x); val ay = abs(y); val az = abs(z)
        return if (ax >= ay && ax >= az) 0 else if (ay >= az) 1 else 2
    }

    private fun fire(now: Long) {
        lastFire = now
        reset()
    }

    fun reset() {
        twistRun.clear()
        chopTimes.clear()
        gyroAbove = false
        accelAbove = false
    }
}
