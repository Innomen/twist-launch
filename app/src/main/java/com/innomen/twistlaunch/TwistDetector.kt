package com.innomen.twistlaunch

import kotlin.math.sqrt

/**
 * Detects a Motorola-style "double twist" from raw gyroscope samples.
 *
 * The signal is the magnitude of angular velocity, |omega| = sqrt(x^2+y^2+z^2),
 * in rad/s. A deliberate wrist twist produces a short, sharp spike regardless of
 * how the phone is held, which makes magnitude more robust than locking onto a
 * single axis. We count discrete spikes (one per rise above the threshold, with
 * a refractory gap so a single physical flick is not double-counted) and fire
 * when [Prefs.peakCount] spikes land inside [Prefs.windowMs].
 *
 * The detector is pure (no Android dependencies) so the thresholds can be reasoned
 * about and, if desired, unit-tested.
 */
class TwistDetector(
    var threshold: Float,
    var peakCount: Int,
    var windowMs: Int,
    /** Minimum gap between two counted spikes; debounces one flick into one peak. */
    var refractoryMs: Int = 120,
) {
    private val peakTimes = ArrayDeque<Long>()
    private var aboveThreshold = false
    private var lastPeakAt = 0L

    /** Latest magnitude, exposed so the UI can draw a live calibration meter. */
    @Volatile var lastMagnitude: Float = 0f
        private set

    /**
     * Feed one gyroscope sample.
     * @return true exactly once when a full gesture is recognised.
     */
    fun onSample(x: Float, y: Float, z: Float, nowMs: Long): Boolean {
        val mag = sqrt(x * x + y * y + z * z)
        lastMagnitude = mag

        // Rising-edge detection with hysteresis: count a peak only on the
        // crossing from below to above the threshold, and only after the
        // refractory period has elapsed.
        if (mag >= threshold) {
            if (!aboveThreshold && nowMs - lastPeakAt >= refractoryMs) {
                aboveThreshold = true
                lastPeakAt = nowMs
                registerPeak(nowMs)
                if (gestureComplete(nowMs)) {
                    reset()
                    return true
                }
            }
        } else if (mag < threshold * 0.6f) {
            // Drop well below threshold before we will count the next peak.
            aboveThreshold = false
        }
        return false
    }

    private fun registerPeak(nowMs: Long) {
        peakTimes.addLast(nowMs)
        // Drop peaks that have aged out of the window.
        while (peakTimes.isNotEmpty() && nowMs - peakTimes.first() > windowMs) {
            peakTimes.removeFirst()
        }
    }

    private fun gestureComplete(nowMs: Long): Boolean {
        if (peakTimes.size < peakCount) return false
        // The oldest of the last `peakCount` peaks must be within the window.
        val oldestRelevant = peakTimes.elementAt(peakTimes.size - peakCount)
        return nowMs - oldestRelevant <= windowMs
    }

    fun reset() {
        peakTimes.clear()
        aboveThreshold = false
    }
}
