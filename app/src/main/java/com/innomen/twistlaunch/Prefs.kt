// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 Brandon Sergent
package com.innomen.twistlaunch

import android.content.Context

/**
 * Thin wrapper over SharedPreferences holding the user-tunable detector
 * parameters and the enabled flag. All thresholds are exposed in the UI so the
 * gesture can be calibrated on-device (the right numbers depend on how hard you
 * flick your wrist, and that cannot be guessed off-device).
 */
class Prefs(context: Context) {

    private val sp = context.getSharedPreferences("twistlaunch", Context.MODE_PRIVATE)

    var enabled: Boolean
        get() = sp.getBoolean(KEY_ENABLED, false)
        set(v) = sp.edit().putBoolean(KEY_ENABLED, v).apply()

    /** Angular speed (rad/s) a single rotation peak must exceed to count. */
    var threshold: Float
        get() = sp.getFloat(KEY_THRESHOLD, DEFAULT_THRESHOLD)
        set(v) = sp.edit().putFloat(KEY_THRESHOLD, v).apply()

    /** How many peaks within the window trigger a launch (2 = "double twist"). */
    var peakCount: Int
        get() = sp.getInt(KEY_PEAKS, DEFAULT_PEAKS)
        set(v) = sp.edit().putInt(KEY_PEAKS, v).apply()

    /** Max time (ms) the peaks may span and still count as one gesture. */
    var windowMs: Int
        get() = sp.getInt(KEY_WINDOW, DEFAULT_WINDOW)
        set(v) = sp.edit().putInt(KEY_WINDOW, v).apply()

    var vibrate: Boolean
        get() = sp.getBoolean(KEY_VIBRATE, true)
        set(v) = sp.edit().putBoolean(KEY_VIBRATE, v).apply()

    /** Hold a partial wake lock so the gyroscope keeps reporting with the screen
     *  off. Required for in-pocket launching; costs battery. */
    var wakeLock: Boolean
        get() = sp.getBoolean(KEY_WAKELOCK, true)
        set(v) = sp.edit().putBoolean(KEY_WAKELOCK, v).apply()

    // --- Flashlight: double-chop gesture (linear acceleration) ---

    var chopEnabled: Boolean
        get() = sp.getBoolean(KEY_CHOP_ENABLED, true)
        set(v) = sp.edit().putBoolean(KEY_CHOP_ENABLED, v).apply()

    /** Linear-acceleration spike (m/s^2) a single chop must exceed. */
    var chopThreshold: Float
        get() = sp.getFloat(KEY_CHOP_THRESHOLD, DEFAULT_CHOP_THRESHOLD)
        set(v) = sp.edit().putFloat(KEY_CHOP_THRESHOLD, v).apply()

    var chopWindowMs: Int
        get() = sp.getInt(KEY_CHOP_WINDOW, DEFAULT_CHOP_WINDOW)
        set(v) = sp.edit().putInt(KEY_CHOP_WINDOW, v).apply()

    /** Package of the camera app to launch; null/empty = let the system pick. */
    var cameraPackage: String?
        get() = sp.getString(KEY_CAMERA_PKG, null)?.takeIf { it.isNotEmpty() }
        set(v) = sp.edit().putString(KEY_CAMERA_PKG, v ?: "").apply()

    /** Gyro axis the twist lives on (0/1/2), or -1 = auto. Set by recording. */
    var twistAxis: Int
        get() = sp.getInt(KEY_TWIST_AXIS, -1)
        set(v) = sp.edit().putInt(KEY_TWIST_AXIS, v).apply()

    companion object {
        private const val KEY_ENABLED = "enabled"
        private const val KEY_THRESHOLD = "threshold"
        private const val KEY_PEAKS = "peaks"
        private const val KEY_WINDOW = "window_ms"
        private const val KEY_VIBRATE = "vibrate"
        private const val KEY_WAKELOCK = "wakelock"
        private const val KEY_CHOP_ENABLED = "chop_enabled"
        private const val KEY_CHOP_THRESHOLD = "chop_threshold"
        private const val KEY_CHOP_WINDOW = "chop_window_ms"
        private const val KEY_CAMERA_PKG = "camera_pkg"
        private const val KEY_TWIST_AXIS = "twist_axis"

        // Forgiving defaults: a low per-peak threshold and just two alternating
        // reversals (one back-and-forth), so a normal twist fires even before
        // you record. Recording tightens/loosens from your actual motion.
        const val DEFAULT_THRESHOLD = 2.5f
        const val DEFAULT_PEAKS = 2      // alternating reversals required
        const val DEFAULT_WINDOW = 1000
        const val DEFAULT_CHOP_THRESHOLD = 14.0f
        const val DEFAULT_CHOP_WINDOW = 900
    }
}
