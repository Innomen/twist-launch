// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 Brandon Sergent
package com.innomen.twistlaunch

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.Log

/**
 * Foreground service that watches the motion sensors and reacts to two gestures:
 * a double wrist-twist (gyroscope) launches the camera, and a double chop
 * (linear acceleration) toggles the flashlight. Runs as a foreground service
 * (persistent low-priority notification) and optionally holds a partial wake lock
 * so the sensors keep delivering samples while the screen is off — that is what
 * makes an in-pocket, screen-off gesture possible. On GrapheneOS / Android 12+
 * this is the only reliable way to keep sensor delivery alive in the background.
 */
class TwistService : Service(), SensorEventListener {

    private lateinit var sensorManager: SensorManager
    private var gyroscope: Sensor? = null
    private var linearAccel: Sensor? = null
    private var recognizer: GestureRecognizer? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var twistRegistered = false
    private var chopRegistered = false

    private var cameraManager: CameraManager? = null
    private var torchOn = false

    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        sensorManager = getSystemService(Context.SENSOR_SERVICE) as SensorManager
        gyroscope = sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
        linearAccel = sensorManager.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION)
        cameraManager = getSystemService(Context.CAMERA_SERVICE) as? CameraManager
        // Keep our torch-state guess in sync with the real hardware state, which
        // can change from outside the app (quick settings tile, other apps).
        cameraManager?.registerTorchCallback(
            object : CameraManager.TorchCallback() {
                override fun onTorchModeChanged(cameraId: String, enabled: Boolean) {
                    torchOn = enabled
                }
            },
            mainHandler,
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // ALWAYS satisfy the foreground-service contract first, on every path.
        // If startForegroundService() was used to launch us, the platform kills
        // the process unless startForeground() runs within ~5s — this guarantees
        // it, eliminating ForegroundServiceDidNotStartInTimeException.
        startForegroundCompat()

        if (intent?.action == ACTION_STOP) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        if (gyroscope == null) {
            Log.w(TAG, "No gyroscope on this device; stopping.")
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        val prefs = Prefs(this)
        applyPrefs(prefs)

        if (prefs.wakeLock) acquireWakeLock() else releaseWakeLock()

        updateRegistrations(prefs)
        return START_STICKY
    }

    private fun applyPrefs(prefs: Prefs) {
        recognizer = (recognizer ?: GestureRecognizer(
            prefs.threshold, prefs.peakCount, prefs.windowMs, prefs.chopThreshold, prefs.chopWindowMs,
        )).apply {
            twistThreshold = prefs.threshold
            twistReversals = prefs.peakCount
            twistWindowMs = prefs.windowMs
            chopThreshold = prefs.chopThreshold
            chopWindowMs = prefs.chopWindowMs
            twistAxis = prefs.twistAxis
            reset()
        }
    }

    /** Registers/unregisters each sensor to match the current prefs. The twist
     *  (gyroscope) is always on while the service runs; the chop (accelerometer)
     *  follows [Prefs.chopEnabled]. */
    private fun updateRegistrations(prefs: Prefs) {
        if (!twistRegistered) {
            sensorManager.registerListener(this, gyroscope, SensorManager.SENSOR_DELAY_GAME)
            twistRegistered = true
        }
        val wantChop = prefs.chopEnabled && linearAccel != null
        if (wantChop && !chopRegistered) {
            sensorManager.registerListener(this, linearAccel, SensorManager.SENSOR_DELAY_GAME)
            chopRegistered = true
        } else if (!wantChop && chopRegistered) {
            sensorManager.unregisterListener(this, linearAccel)
            chopRegistered = false
        }
    }

    override fun onSensorChanged(event: SensorEvent) {
        val now = SystemClock.elapsedRealtime()
        val v = event.values
        val r = recognizer ?: return
        when (event.sensor.type) {
            Sensor.TYPE_GYROSCOPE ->
                if (r.onGyro(v[0], v[1], v[2], now) == GestureRecognizer.Gesture.TWIST) onTwistDetected()
            Sensor.TYPE_LINEAR_ACCELERATION ->
                if (r.onAccel(v[0], v[1], v[2], now) == GestureRecognizer.Gesture.CHOP) onChopDetected()
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    private fun onTwistDetected() {
        // While the app is in the foreground it owns calibration and shows
        // simulated results, so the service must not actually fire.
        if (suppressActions) return
        if (Prefs(this).vibrate) vibrate()
        toast(R.string.toast_detected)
        launchCamera()
    }

    private fun onChopDetected() {
        if (suppressActions) return
        if (Prefs(this).vibrate) vibrate()
        toast(R.string.toast_chop)
        toggleTorch()
    }

    private fun toast(resId: Int) {
        mainHandler.post {
            android.widget.Toast.makeText(this, resId, android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    private fun toggleTorch() {
        val cm = cameraManager ?: return
        try {
            val id = cm.cameraIdList.firstOrNull {
                cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            } ?: return
            torchOn = !torchOn
            cm.setTorchMode(id, torchOn)
        } catch (e: Exception) {
            Log.e(TAG, "Torch toggle failed", e)
        }
    }

    private fun launchCamera() {
        val trigger = Intent(this, TriggerActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        // 1) Direct start: succeeds when the app is already in the foreground.
        //    From the background it is silently dropped by the BAL restriction,
        //    which is why we also do (2).
        try {
            startActivity(trigger)
        } catch (e: Exception) {
            Log.w(TAG, "Direct start failed", e)
        }

        // 2) Full-screen-intent notification: the mechanism Android *does* allow
        //    to launch an activity from the background and over the keyguard. When
        //    the phone is locked / screen off it auto-launches TriggerActivity;
        //    when unlocked it surfaces as a heads-up the user can tap.
        val pi = PendingIntent.getActivity(
            this, 1, trigger,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val launch = Notification.Builder(this, LAUNCH_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_twist)
            .setContentTitle(getString(R.string.launch_notif_title))
            .setContentText(getString(R.string.launch_notif_text))
            .setCategory(Notification.CATEGORY_CALL)
            .setAutoCancel(true)
            .setFullScreenIntent(pi, true)
            .setTimeoutAfter(5000)
            .build()
        (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
            .notify(LAUNCH_NOTIF_ID, launch)
    }

    @Suppress("DEPRECATION")
    private fun vibrate() {
        val vibrator = getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            vibrator.vibrate(VibrationEffect.createOneShot(60, VibrationEffect.DEFAULT_AMPLITUDE))
        } else {
            vibrator.vibrate(60)
        }
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "twistlaunch:gyro").apply {
            setReferenceCounted(false)
            acquire()
        }
    }

    private fun releaseWakeLock() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
    }

    private fun startForegroundCompat() {
        val channelId = ensureChannel()
        val tapIntent = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val notification: Notification = Notification.Builder(this, channelId)
            .setContentTitle(getString(R.string.notif_title))
            .setContentText(getString(R.string.notif_text))
            .setSmallIcon(R.drawable.ic_twist)
            .setContentIntent(tapIntent)
            .setOngoing(true)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIF_ID, notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            )
        } else {
            startForeground(NOTIF_ID, notification)
        }
    }

    private fun ensureChannel(): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val ongoing = NotificationChannel(
                CHANNEL_ID, getString(R.string.channel_name),
                NotificationManager.IMPORTANCE_LOW,
            ).apply { description = getString(R.string.channel_desc) }
            nm.createNotificationChannel(ongoing)

            // High-importance channel for the full-screen launch trigger.
            val launch = NotificationChannel(
                LAUNCH_CHANNEL_ID, getString(R.string.launch_channel_name),
                NotificationManager.IMPORTANCE_HIGH,
            ).apply { description = getString(R.string.launch_channel_desc) }
            nm.createNotificationChannel(launch)
        }
        return CHANNEL_ID
    }

    override fun onDestroy() {
        try {
            sensorManager.unregisterListener(this)
        } catch (_: Exception) {
        }
        twistRegistered = false
        chopRegistered = false
        releaseWakeLock()
        isRunning = false
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val TAG = "TwistService"

        /** True while the foreground service is alive; read by the UI for status. */
        @Volatile
        var isRunning: Boolean = false
            private set

        /** Set by the activity while it is in the foreground: detect, but don't
         *  actually launch the camera / toggle the torch (calibration shows a
         *  simulated result instead). */
        @Volatile
        var suppressActions: Boolean = false
        private const val CHANNEL_ID = "twist_service"
        private const val LAUNCH_CHANNEL_ID = "twist_launch_trigger"
        private const val NOTIF_ID = 1
        private const val LAUNCH_NOTIF_ID = 2
        const val ACTION_STOP = "com.innomen.twistlaunch.STOP"
        const val ACTION_UPDATE = "com.innomen.twistlaunch.UPDATE"

        /** Push new threshold prefs into a running service without restarting it. */
        fun update(context: Context) {
            if (!isRunning) return
            context.startService(
                Intent(context, TwistService::class.java).setAction(ACTION_UPDATE),
            )
        }

        fun start(context: Context) {
            val intent = Intent(context, TwistService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            context.startService(
                Intent(context, TwistService::class.java).setAction(ACTION_STOP),
            )
        }
    }
}
