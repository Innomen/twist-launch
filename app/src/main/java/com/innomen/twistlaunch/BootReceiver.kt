// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 Brandon Sergent
package com.innomen.twistlaunch

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/**
 * Restarts the service after a reboot if the user had it enabled. On Android
 * 12+ starting a foreground service from the background is restricted; the
 * special-use type is usually allowed from BOOT_COMPLETED, but if the platform
 * refuses we swallow the error — the user can re-enable from the app.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        if (!Prefs(context).enabled) return
        try {
            TwistService.start(context)
        } catch (e: Exception) {
            Log.w("BootReceiver", "Could not auto-start on boot", e)
        }
    }
}
