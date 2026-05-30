package com.innomen.twistlaunch

import android.Manifest
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.widget.Button
import android.widget.CheckBox
import android.widget.SeekBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

/**
 * Settings + live calibration screen. While this screen is open it runs its own
 * copy of [TwistDetector] on the gyroscope so you can watch the magnitude meter,
 * pick a threshold above your resting/walking noise but below a real flick, and
 * confirm the double-twist fires before you rely on the background service.
 */
class MainActivity : AppCompatActivity(), SensorEventListener {

    private lateinit var prefs: Prefs
    private lateinit var sensorManager: SensorManager
    private var gyroscope: Sensor? = null
    private lateinit var detector: TwistDetector

    private lateinit var enableToggle: CheckBox
    private lateinit var vibrateToggle: CheckBox
    private lateinit var wakeLockToggle: CheckBox
    private lateinit var thresholdBar: SeekBar
    private lateinit var windowBar: SeekBar
    private lateinit var peaksBar: SeekBar
    private lateinit var thresholdLabel: TextView
    private lateinit var windowLabel: TextView
    private lateinit var peaksLabel: TextView
    private lateinit var meterLabel: TextView
    private lateinit var hitLabel: TextView
    private lateinit var statusLabel: TextView

    private var lastHitAt = 0L

    /** Notification permission request; on result, continue the setup chain. */
    private val requestNotif = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { continueSetup() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        prefs = Prefs(this)

        sensorManager = getSystemService(SENSOR_SERVICE) as SensorManager
        gyroscope = sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE)

        enableToggle = findViewById(R.id.enableToggle)
        vibrateToggle = findViewById(R.id.vibrateToggle)
        wakeLockToggle = findViewById(R.id.wakeLockToggle)
        thresholdBar = findViewById(R.id.thresholdBar)
        windowBar = findViewById(R.id.windowBar)
        peaksBar = findViewById(R.id.peaksBar)
        thresholdLabel = findViewById(R.id.thresholdLabel)
        windowLabel = findViewById(R.id.windowLabel)
        peaksLabel = findViewById(R.id.peaksLabel)
        meterLabel = findViewById(R.id.meterLabel)
        hitLabel = findViewById(R.id.hitLabel)
        statusLabel = findViewById(R.id.statusLabel)

        if (gyroscope == null) {
            meterLabel.text = getString(R.string.no_gyro)
        }

        // SeekBars use integer ranges; map them to the real units.
        // threshold: 1.0 .. 20.0 rad/s in 0.5 steps -> progress 0..38
        thresholdBar.max = 38
        thresholdBar.progress = ((prefs.threshold - 1.0f) / 0.5f).toInt().coerceIn(0, 38)
        // window: 300 .. 1500 ms in 50 ms steps -> progress 0..24
        windowBar.max = 24
        windowBar.progress = ((prefs.windowMs - 300) / 50).coerceIn(0, 24)
        // peaks: 2 .. 4 -> progress 0..2
        peaksBar.max = 2
        peaksBar.progress = (prefs.peakCount - 2).coerceIn(0, 2)

        vibrateToggle.isChecked = prefs.vibrate
        wakeLockToggle.isChecked = prefs.wakeLock
        enableToggle.isChecked = prefs.enabled

        wireListeners()
        refreshLabels()
        rebuildDetector()
    }

    private fun wireListeners() {
        val barListener = object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                prefs.threshold = 1.0f + thresholdBar.progress * 0.5f
                prefs.windowMs = 300 + windowBar.progress * 50
                prefs.peakCount = 2 + peaksBar.progress
                refreshLabels()
                rebuildDetector()
                TwistService.update(this@MainActivity)
            }

            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        }
        thresholdBar.setOnSeekBarChangeListener(barListener)
        windowBar.setOnSeekBarChangeListener(barListener)
        peaksBar.setOnSeekBarChangeListener(barListener)

        vibrateToggle.setOnCheckedChangeListener { _, v ->
            prefs.vibrate = v
            TwistService.update(this)
        }
        wakeLockToggle.setOnCheckedChangeListener { _, v ->
            prefs.wakeLock = v
            TwistService.update(this)
        }
        enableToggle.setOnCheckedChangeListener { _, v ->
            prefs.enabled = v
            if (v) {
                requestNotificationPermissionIfNeeded()
                TwistService.start(this)
            } else {
                TwistService.stop(this)
            }
            // Service start/stop is async; let it settle, then reflect the state.
            statusLabel.postDelayed({ refreshStatus() }, 500)
        }

        findViewById<Button>(R.id.setupButton).setOnClickListener { runSetup() }

        findViewById<Button>(R.id.testButton).setOnClickListener {
            startActivity(
                Intent(android.provider.MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }

    /**
     * Walk the user through the permissions the background service needs to
     * survive: notifications (so the foreground notification shows and the OS is
     * less likely to kill it) then battery-optimization exemption (so GrapheneOS
     * does not doze it the moment you leave the app).
     */
    private fun runSetup() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            requestNotif.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            continueSetup()
        }
    }

    /**
     * Requests the next missing permission. The OS permission screens don't call
     * back, so this handles one per tap; the status line shows what's left. Order:
     * battery exemption (keep the service alive) then overlay / "display over
     * other apps" (let the service launch the camera from the background).
     */
    private fun continueSetup() {
        // Full-screen-intent access first: it is what lets the camera launch from
        // the background / over the lock screen, so the most useful tap lands here.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && !canUseFullScreen()) {
            try {
                startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT,
                        Uri.parse("package:$packageName"),
                    ),
                )
            } catch (e: Exception) {
                openAppSettings()
            }
            Toast.makeText(this, R.string.setup_flip_switch, Toast.LENGTH_LONG).show()
            return
        }
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        if (!pm.isIgnoringBatteryOptimizations(packageName)) {
            try {
                startActivity(
                    Intent(
                        Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                        Uri.parse("package:$packageName"),
                    ),
                )
            } catch (e: Exception) {
                openAppSettings()
            }
            return
        }
        Toast.makeText(this, R.string.setup_done, Toast.LENGTH_LONG).show()
        refreshStatus()
    }

    private fun canUseFullScreen(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return true
        return (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).canUseFullScreenIntent()
    }

    private fun openAppSettings() {
        startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")),
        )
    }

    private fun refreshStatus() {
        val running = TwistService.isRunning
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        val exempt = pm.isIgnoringBatteryOptimizations(packageName)
        statusLabel.text = getString(
            R.string.status_label,
            getString(if (running) R.string.status_running else R.string.status_stopped),
            getString(if (exempt) R.string.status_yes else R.string.status_no),
            getString(if (canUseFullScreen()) R.string.status_yes else R.string.status_no),
        )
    }

    private fun rebuildDetector() {
        detector = TwistDetector(
            threshold = prefs.threshold,
            peakCount = prefs.peakCount,
            windowMs = prefs.windowMs,
        )
    }

    private fun refreshLabels() {
        thresholdLabel.text = getString(R.string.threshold_label, prefs.threshold)
        windowLabel.text = getString(R.string.window_label, prefs.windowMs)
        peaksLabel.text = getString(R.string.peaks_label, prefs.peakCount)
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(
                this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1,
            )
        }
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
        gyroscope?.let {
            sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME)
        }
    }

    override fun onPause() {
        super.onPause()
        sensorManager.unregisterListener(this)
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (event.sensor.type != Sensor.TYPE_GYROSCOPE) return
        val now = SystemClock.elapsedRealtime()
        val fired = detector.onSample(event.values[0], event.values[1], event.values[2], now)
        meterLabel.text = getString(R.string.meter_label, detector.lastMagnitude)
        if (fired) lastHitAt = now
        hitLabel.text = if (now - lastHitAt < 1200) getString(R.string.hit_yes)
        else getString(R.string.hit_no)
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
}
