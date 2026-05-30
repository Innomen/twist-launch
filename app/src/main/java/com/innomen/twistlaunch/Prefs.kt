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

    companion object {
        private const val KEY_ENABLED = "enabled"
        private const val KEY_THRESHOLD = "threshold"
        private const val KEY_PEAKS = "peaks"
        private const val KEY_WINDOW = "window_ms"
        private const val KEY_VIBRATE = "vibrate"
        private const val KEY_WAKELOCK = "wakelock"

        const val DEFAULT_THRESHOLD = 6.0f
        const val DEFAULT_PEAKS = 2
        const val DEFAULT_WINDOW = 800
    }
}
