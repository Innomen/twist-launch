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
        val secure = Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA_SECURE)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val plain = Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            startActivity(secure)
        } catch (e: Exception) {
            try {
                startActivity(plain)
            } catch (e2: Exception) {
                Log.e("TriggerActivity", "Could not launch camera", e2)
            }
        }
    }
}
