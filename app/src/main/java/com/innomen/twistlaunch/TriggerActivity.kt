// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 Brandon Sergent
package com.innomen.twistlaunch

import android.app.Activity
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.util.Log
import android.view.WindowManager

/**
 * Invisible bridge activity. The background service cannot reliably launch the
 * camera directly when the screen is off or the phone is locked, so it starts
 * this instead. As a real (if transparent) activity we are allowed to turn the
 * screen on and show over the keyguard, then we forward to the secure camera and
 * finish immediately. The user never sees this screen.
 */
class TriggerActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or
                    WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
            )
        }

        launchCamera()
        finish()
    }

    private fun launchCamera() {
        val pkg = Prefs(this).cameraPackage
        // Prefer the secure action (shows over the keyguard); fall back to the
        // plain action, and to no package pin if the chosen app can't handle it.
        val candidates = listOf(
            Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA_SECURE).maybePackage(pkg),
            Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA).maybePackage(pkg),
            Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA_SECURE),
            Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA),
        )
        for (intent in candidates) {
            try {
                startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return
            } catch (e: Exception) {
                Log.w("TriggerActivity", "Camera intent failed, trying next", e)
            }
        }
        Log.e("TriggerActivity", "No camera app could be launched")
    }

    private fun Intent.maybePackage(pkg: String?): Intent =
        if (pkg.isNullOrEmpty()) this else setPackage(pkg)
}
