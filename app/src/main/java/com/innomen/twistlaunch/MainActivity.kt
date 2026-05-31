// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 Brandon Sergent
package com.innomen.twistlaunch

import android.Manifest
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.MediaStore
import android.provider.Settings
import android.widget.Button
import android.widget.CheckBox
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Settings + calibration. The headline feature is record-to-calibrate: tap a
 * record button, perform the gesture once, tap again, and the app derives the
 * thresholds from your actual motion (like enrolling a fingerprint). While this
 * screen is open the real camera/torch never fire — gestures show a *simulated*
 * banner instead (the service is told to suppress). The sliders remain as an
 * advanced surface, auto-filled by recording.
 */
class MainActivity : AppCompatActivity(), SensorEventListener {

    private enum class Need { NOTIF, FULLSCREEN, BATTERY }
    private enum class Recording { NONE, TWIST, CHOP }

    private lateinit var prefs: Prefs
    private lateinit var sensorManager: SensorManager
    private var gyroscope: Sensor? = null
    private var linearAccel: Sensor? = null
    private lateinit var recognizer: GestureRecognizer

    private lateinit var enableToggle: CheckBox
    private lateinit var vibrateToggle: CheckBox
    private lateinit var wakeLockToggle: CheckBox
    private lateinit var chopToggle: CheckBox
    private lateinit var thresholdBar: SeekBar
    private lateinit var windowBar: SeekBar
    private lateinit var peaksBar: SeekBar
    private lateinit var chopThresholdBar: SeekBar
    private lateinit var thresholdLabel: TextView
    private lateinit var windowLabel: TextView
    private lateinit var peaksLabel: TextView
    private lateinit var chopThresholdLabel: TextView
    private lateinit var meterLabel: TextView
    private lateinit var hitLabel: TextView
    private lateinit var chopMeterLabel: TextView
    private lateinit var chopHitLabel: TextView
    private lateinit var statusLabel: TextView
    private lateinit var setupButton: Button
    private lateinit var cameraButton: Button
    private lateinit var recordTwistButton: Button
    private lateinit var recordChopButton: Button
    private lateinit var recordStatus: TextView
    private lateinit var simBanner: TextView

    private var lastTwistHit = 0L
    private var lastChopHit = 0L
    private var lastSimAt = 0L

    private var recording = Recording.NONE
    private val recGyro = ArrayList<FloatArray>()   // [x, y, z, tRelMs]
    private val recAccel = ArrayList<FloatArray>()
    private var recStart = 0L
    private val handler = Handler(Looper.getMainLooper())
    private val autoStop = Runnable { if (recording != Recording.NONE) stopRecording() }

    private var updatingBars = false

    // Setup-chain state.
    private var setupActive = false
    private var awaitingSettingsReturn = false
    private var lastRemaining = Int.MAX_VALUE

    private val requestNotif = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { if (setupActive) advanceSetup() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        prefs = Prefs(this)

        sensorManager = getSystemService(SENSOR_SERVICE) as SensorManager
        gyroscope = sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
        linearAccel = sensorManager.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION)

        enableToggle = findViewById(R.id.enableToggle)
        vibrateToggle = findViewById(R.id.vibrateToggle)
        wakeLockToggle = findViewById(R.id.wakeLockToggle)
        chopToggle = findViewById(R.id.chopToggle)
        thresholdBar = findViewById(R.id.thresholdBar)
        windowBar = findViewById(R.id.windowBar)
        peaksBar = findViewById(R.id.peaksBar)
        chopThresholdBar = findViewById(R.id.chopThresholdBar)
        thresholdLabel = findViewById(R.id.thresholdLabel)
        windowLabel = findViewById(R.id.windowLabel)
        peaksLabel = findViewById(R.id.peaksLabel)
        chopThresholdLabel = findViewById(R.id.chopThresholdLabel)
        meterLabel = findViewById(R.id.meterLabel)
        hitLabel = findViewById(R.id.hitLabel)
        chopMeterLabel = findViewById(R.id.chopMeterLabel)
        chopHitLabel = findViewById(R.id.chopHitLabel)
        statusLabel = findViewById(R.id.statusLabel)
        setupButton = findViewById(R.id.setupButton)
        cameraButton = findViewById(R.id.cameraButton)
        recordTwistButton = findViewById(R.id.recordTwistButton)
        recordChopButton = findViewById(R.id.recordChopButton)
        recordStatus = findViewById(R.id.recordStatus)
        simBanner = findViewById(R.id.simBanner)

        if (gyroscope == null) meterLabel.text = getString(R.string.no_gyro)
        if (linearAccel == null) {
            chopMeterLabel.text = getString(R.string.no_accel)
            chopToggle.isEnabled = false
            recordChopButton.isEnabled = false
        }

        vibrateToggle.isChecked = prefs.vibrate
        wakeLockToggle.isChecked = prefs.wakeLock
        enableToggle.isChecked = prefs.enabled
        chopToggle.isChecked = prefs.chopEnabled

        thresholdBar.max = 38   // 1.0..20.0 rad/s, 0.5 steps
        windowBar.max = 24      // 300..1500 ms, 50 steps
        peaksBar.max = 2        // 2..4 reversals
        chopThresholdBar.max = 25 // 5..30 m/s^2, 1.0 steps

        wireListeners()
        updateBarsFromPrefs()
        rebuildRecognizer()
        refreshCameraButton()
    }

    private fun wireListeners() {
        val barListener = object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                if (updatingBars) return
                prefs.threshold = 1.0f + thresholdBar.progress * 0.5f
                prefs.windowMs = 300 + windowBar.progress * 50
                prefs.peakCount = 2 + peaksBar.progress
                prefs.chopThreshold = 5f + chopThresholdBar.progress
                refreshLabels()
                rebuildRecognizer()
                TwistService.update(this@MainActivity)
            }

            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        }
        thresholdBar.setOnSeekBarChangeListener(barListener)
        windowBar.setOnSeekBarChangeListener(barListener)
        peaksBar.setOnSeekBarChangeListener(barListener)
        chopThresholdBar.setOnSeekBarChangeListener(barListener)

        vibrateToggle.setOnCheckedChangeListener { _, v -> prefs.vibrate = v; TwistService.update(this) }
        wakeLockToggle.setOnCheckedChangeListener { _, v -> prefs.wakeLock = v; TwistService.update(this) }
        chopToggle.setOnCheckedChangeListener { _, v -> prefs.chopEnabled = v; TwistService.update(this) }
        enableToggle.setOnCheckedChangeListener { _, v ->
            prefs.enabled = v
            if (v) {
                requestNotificationPermissionIfNeeded()
                TwistService.start(this)
            } else {
                TwistService.stop(this)
            }
            statusLabel.postDelayed({ refreshStatus() }, 500)
        }

        setupButton.setOnClickListener { runSetup() }
        cameraButton.setOnClickListener { showCameraPicker() }
        recordTwistButton.setOnClickListener { onRecordButton(Recording.TWIST) }
        recordChopButton.setOnClickListener { onRecordButton(Recording.CHOP) }
        findViewById<Button>(R.id.testButton).setOnClickListener {
            startActivity(Intent(this, TriggerActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    // --- Record-to-calibrate ---

    private fun onRecordButton(which: Recording) {
        when (recording) {
            Recording.NONE -> startRecording(which)
            which -> stopRecording()
            else -> {} // a different recording is in progress; ignore
        }
    }

    private fun startRecording(which: Recording) {
        recording = which
        recStart = SystemClock.elapsedRealtime()
        recGyro.clear()
        recAccel.clear()
        recordStatus.text = getString(
            if (which == Recording.TWIST) R.string.record_now_twist else R.string.record_now_chop,
        )
        (if (which == Recording.TWIST) recordTwistButton else recordChopButton)
            .text = getString(R.string.record_stop)
        (if (which == Recording.TWIST) recordChopButton else recordTwistButton).isEnabled = false
        handler.removeCallbacks(autoStop)
        handler.postDelayed(autoStop, 6000) // safety stop
    }

    private fun stopRecording() {
        handler.removeCallbacks(autoStop)
        val which = recording
        recording = Recording.NONE
        recordTwistButton.text = getString(R.string.record_twist)
        recordChopButton.text = getString(R.string.record_chop)
        recordTwistButton.isEnabled = true
        recordChopButton.isEnabled = linearAccel != null

        if (which == Recording.TWIST) analyzeTwist() else if (which == Recording.CHOP) analyzeChop()
    }

    private fun analyzeTwist() {
        val s = recGyro
        if (s.size < 5) { recordStatus.text = getString(R.string.record_fail); return }
        // Dominant axis = most rotational energy.
        var ex = 0.0; var ey = 0.0; var ez = 0.0
        for (r in s) { ex += r[0] * r[0]; ey += r[1] * r[1]; ez += r[2] * r[2] }
        val axis = if (ex >= ey && ex >= ez) 0 else if (ey >= ez) 1 else 2
        var gmax = 0f
        for (r in s) gmax = maxOf(gmax, abs(r[axis]))
        if (gmax < 1.5f) { recordStatus.text = getString(R.string.record_fail); return }

        // Find alternating-sign excursions and their peak magnitudes/times.
        val floor = maxOf(0.8f, gmax * 0.35f)
        val signs = ArrayList<Int>(); val mags = ArrayList<Float>(); val times = ArrayList<Long>()
        var above = false; var curSign = 0; var curPeak = 0f; var curTime = 0L
        for (r in s) {
            val v = r[axis]; val a = abs(v); val t = r[3].toLong()
            if (a >= floor) {
                if (!above) { above = true; curSign = if (v >= 0) 1 else -1; curPeak = a; curTime = t }
                else if (a > curPeak) { curPeak = a; curTime = t }
            } else if (a < floor * 0.5f && above) {
                if (signs.isEmpty() || signs.last() != curSign) {
                    signs.add(curSign); mags.add(curPeak); times.add(curTime)
                }
                above = false
            }
        }
        if (above && (signs.isEmpty() || signs.last() != curSign)) {
            signs.add(curSign); mags.add(curPeak); times.add(curTime)
        }
        if (signs.size < 2) { recordStatus.text = getString(R.string.record_fail); return }

        // Forgiving: require one fewer reversal than demonstrated (min 2), and set
        // the trigger at half your demonstrated peak so the real gesture clears it
        // easily. Lock the axis so the runtime chain stops resetting on noise.
        val reversals = (signs.size - 1).coerceIn(2, 4)
        val threshold = (mags.min() * 0.5f).coerceIn(0.8f, 10.0f)
        val span = times.last() - times.first()
        val window = (span * 2.0f).toInt().coerceIn(500, 1800)

        prefs.twistAxis = axis
        prefs.threshold = threshold
        prefs.peakCount = reversals
        prefs.windowMs = window
        applyCalibrated()
        recordStatus.text = getString(
            R.string.record_done_twist, axisName(axis), gmax, reversals, threshold,
        )
    }

    private fun axisName(axis: Int) = when (axis) { 0 -> "X"; 1 -> "Y"; else -> "Z" }

    private fun analyzeChop() {
        val s = recAccel
        if (s.size < 5) { recordStatus.text = getString(R.string.record_fail); return }
        val mags = s.map { sqrt(it[0] * it[0] + it[1] * it[1] + it[2] * it[2]) }
        val gmax = mags.max()
        if (gmax < 9f) { recordStatus.text = getString(R.string.record_fail); return }

        val floor = maxOf(6f, gmax * 0.4f)
        val peakMags = ArrayList<Float>(); val times = ArrayList<Long>()
        var above = false; var curPeak = 0f; var curTime = 0L
        for (i in s.indices) {
            val m = mags[i]; val t = s[i][3].toLong()
            if (m >= floor) {
                if (!above) { above = true; curPeak = m; curTime = t }
                else if (m > curPeak) { curPeak = m; curTime = t }
            } else if (m < floor * 0.5f && above) {
                peakMags.add(curPeak); times.add(curTime); above = false
            }
        }
        if (above) { peakMags.add(curPeak); times.add(curTime) }
        if (peakMags.size < 2) { recordStatus.text = getString(R.string.record_fail); return }

        val threshold = (peakMags.min() * 0.5f).coerceIn(6f, 26f)
        val span = times.last() - times.first()
        val window = (span * 2.0f).toInt().coerceIn(400, 1800)

        prefs.chopThreshold = threshold
        prefs.chopWindowMs = window
        applyCalibrated()
        recordStatus.text = getString(R.string.record_done_chop, gmax, threshold)
    }

    private fun applyCalibrated() {
        updateBarsFromPrefs()
        rebuildRecognizer()
        TwistService.update(this)
    }

    // --- Camera-app selection ---

    private fun cameraApps(): List<Pair<String?, CharSequence>> {
        val pm = packageManager
        val resolved = pm.queryIntentActivities(Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA), 0)
            .distinctBy { it.activityInfo.packageName }
            .map { it.activityInfo.packageName to it.loadLabel(pm) }
        return listOf<Pair<String?, CharSequence>>(null to getString(R.string.camera_system_default)) + resolved
    }

    private fun showCameraPicker() {
        val apps = cameraApps()
        AlertDialog.Builder(this)
            .setTitle(R.string.camera_pick_title)
            .setItems(apps.map { it.second }.toTypedArray()) { _, which ->
                prefs.cameraPackage = apps[which].first
                refreshCameraButton()
            }
            .show()
    }

    private fun refreshCameraButton() {
        val pkg = prefs.cameraPackage
        val label = if (pkg == null) getString(R.string.camera_system_default) else try {
            packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0))
        } catch (e: Exception) { pkg }
        cameraButton.text = getString(R.string.camera_button, label)
    }

    // --- Permission setup chain ---

    private fun missingNeeds(): List<Need> {
        val list = mutableListOf<Need>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) list += Need.NOTIF
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && !canUseFullScreen()) {
            list += Need.FULLSCREEN
        }
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        if (!pm.isIgnoringBatteryOptimizations(packageName)) list += Need.BATTERY
        return list
    }

    private fun runSetup() { setupActive = true; advanceSetup() }

    private fun advanceSetup() {
        val needs = missingNeeds()
        if (needs.isEmpty()) { finishSetup(); return }
        lastRemaining = needs.size
        when (needs.first()) {
            Need.NOTIF -> requestNotif.launch(Manifest.permission.POST_NOTIFICATIONS)
            Need.FULLSCREEN -> {
                awaitingSettingsReturn = true
                launchSettings(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT)
                Toast.makeText(this, R.string.setup_flip_switch, Toast.LENGTH_LONG).show()
            }
            Need.BATTERY -> {
                awaitingSettingsReturn = true
                launchSettings(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
            }
        }
    }

    private fun launchSettings(action: String) {
        try {
            startActivity(Intent(action, Uri.parse("package:$packageName")))
        } catch (e: Exception) {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        }
    }

    private fun finishSetup() {
        setupActive = false
        Toast.makeText(this, R.string.setup_done, Toast.LENGTH_LONG).show()
        refreshStatus()
    }

    private fun canUseFullScreen(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return true
        return (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).canUseFullScreenIntent()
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
        setupButton.text = if (missingNeeds().isEmpty()) getString(R.string.setup_all_set)
        else getString(R.string.setup_label)
    }

    private fun rebuildRecognizer() {
        recognizer = GestureRecognizer(
            prefs.threshold, prefs.peakCount, prefs.windowMs, prefs.chopThreshold, prefs.chopWindowMs,
            prefs.twistAxis,
        )
    }

    private fun updateBarsFromPrefs() {
        updatingBars = true
        thresholdBar.progress = ((prefs.threshold - 1.0f) / 0.5f).toInt().coerceIn(0, 38)
        windowBar.progress = ((prefs.windowMs - 300) / 50).coerceIn(0, 24)
        peaksBar.progress = (prefs.peakCount - 2).coerceIn(0, 2)
        chopThresholdBar.progress = (prefs.chopThreshold - 5f).toInt().coerceIn(0, 25)
        updatingBars = false
        refreshLabels()
    }

    private fun refreshLabels() {
        thresholdLabel.text = getString(R.string.threshold_label, prefs.threshold)
        windowLabel.text = getString(R.string.window_label, prefs.windowMs)
        peaksLabel.text = getString(R.string.peaks_label, prefs.peakCount)
        chopThresholdLabel.text = getString(R.string.chop_threshold_label, prefs.chopThreshold)
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
    }

    override fun onResume() {
        super.onResume()
        TwistService.suppressActions = true   // calibration owns the foreground
        refreshStatus()
        gyroscope?.let { sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
        linearAccel?.let { sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }

        if (setupActive && awaitingSettingsReturn) {
            awaitingSettingsReturn = false
            val now = missingNeeds().size
            when {
                now == 0 -> finishSetup()
                now < lastRemaining -> advanceSetup()
                else -> setupActive = false
            }
        }
    }

    override fun onPause() {
        super.onPause()
        TwistService.suppressActions = false  // hand real firing back to the service
        sensorManager.unregisterListener(this)
        if (recording != Recording.NONE) stopRecording()
    }

    override fun onSensorChanged(event: SensorEvent) {
        val now = SystemClock.elapsedRealtime()
        val v = event.values
        when (event.sensor.type) {
            Sensor.TYPE_GYROSCOPE -> {
                if (recording == Recording.TWIST) recGyro.add(floatArrayOf(v[0], v[1], v[2], (now - recStart).toFloat()))
                val g = recognizer.onGyro(v[0], v[1], v[2], now)
                if (g == GestureRecognizer.Gesture.TWIST) { lastTwistHit = now; flashSim(true) }
                meterLabel.text = getString(R.string.meter_label, recognizer.lastGyroMag)
                hitLabel.text = if (now - lastTwistHit < 1200) getString(R.string.hit_yes)
                else getString(R.string.hit_progress, recognizer.currentReversals, prefs.peakCount)
            }
            Sensor.TYPE_LINEAR_ACCELERATION -> {
                if (recording == Recording.CHOP) recAccel.add(floatArrayOf(v[0], v[1], v[2], (now - recStart).toFloat()))
                val g = recognizer.onAccel(v[0], v[1], v[2], now)
                if (g == GestureRecognizer.Gesture.CHOP) { lastChopHit = now; flashSim(false) }
                chopMeterLabel.text = getString(R.string.chop_meter_label, recognizer.lastAccelMag)
                chopHitLabel.text = if (now - lastChopHit < 1200) getString(R.string.chop_hit_yes)
                else getString(R.string.chop_hit_progress, recognizer.currentChops)
            }
        }
        if (lastSimAt != 0L && now - lastSimAt > 1500) {
            lastSimAt = 0L
            simBanner.text = getString(R.string.sim_idle)
        }
    }

    /** Show the simulated result (never the real camera/torch while focused). */
    private fun flashSim(twist: Boolean) {
        if (recording != Recording.NONE) return
        lastSimAt = SystemClock.elapsedRealtime()
        simBanner.text = getString(if (twist) R.string.sim_camera else R.string.sim_flashlight)
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
}
