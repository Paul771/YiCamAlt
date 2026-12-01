// FILE: MiuiIntentHelper.kt
// VERSION: 0.1.0
// START_MODULE_CONTRACT
//   PURPOSE: Safe OEM intent builders and fallback launcher for MIUI autostart, battery optimization,
//     and Android app-details settings.
//   SCOPE: device manufacturer check, Intent factories (autostart, battery optimization, app details),
//     and try/catch fallback launcher that never crashes on non-MIUI or restricted ROMs.
//   DEPENDS: none
//   LINKS: M-ONBOARDING, NOTF-05, T-09-07, T-09-08
//   ROLE: RUNTIME
//   MAP_MODE: EXPORTS
// END_MODULE_CONTRACT
package com.yicamalt.ui.onboarding

import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import timber.log.Timber

// START_MODULE_MAP
//   MiuiIntentHelper - OEM intent builders (autostart, battery optimization, app details) and safe fallback launcher.
// END_MODULE_MAP

// START_CHANGE_SUMMARY
//   LAST_CHANGE: v0.1.0 - Phase 09-03 (NOTF-05, T-09-07, T-09-08): created MiuiIntentHelper.
// END_CHANGE_SUMMARY

object MiuiIntentHelper {

    private const val MIUI_SECURITY_PACKAGE = "com.miui.securitycenter"
    private const val MIUI_AUTOSTART_ACTIVITY = "com.miui.permcenter.autostart.AutoStartManagementActivity"

    // START_CONTRACT: isMiuiDevice
    //   PURPOSE: Detect Xiaomi/MIUI devices by manufacturer string (case-insensitive).
    //   INPUTS: { manufacturer: String }
    //   OUTPUTS: { Boolean - true if Xiaomi }
    //   SIDE_EFFECTS: none
    //   LINKS: M-ONBOARDING, NOTF-05
    // END_CONTRACT: isMiuiDevice
    fun isMiuiDevice(manufacturer: String = Build.MANUFACTURER): Boolean =
        manufacturer.equals("xiaomi", ignoreCase = true)

    // START_CONTRACT: autostartIntent
    //   PURPOSE: Build explicit Intent for MIUI AutoStartManagementActivity.
    //   INPUTS: none
    //   OUTPUTS: { Intent }
    //   SIDE_EFFECTS: none
    //   LINKS: M-ONBOARDING, NOTF-05
    // END_CONTRACT: autostartIntent
    fun autostartIntent(): Intent =
        Intent().setComponent(ComponentName(MIUI_SECURITY_PACKAGE, MIUI_AUTOSTART_ACTIVITY))

    // START_CONTRACT: batteryOptimizationIntent
    //   PURPOSE: Build Intent for Android battery optimization settings.
    //   INPUTS: { packageName: String }
    //   OUTPUTS: { Intent }
    //   SIDE_EFFECTS: none
    //   LINKS: M-ONBOARDING, NOTF-05
    // END_CONTRACT: batteryOptimizationIntent
    fun batteryOptimizationIntent(@Suppress("UNUSED_PARAMETER") packageName: String): Intent =
        Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)

    // START_CONTRACT: appDetailsIntent
    //   PURPOSE: Build fallback Intent for Android application details settings.
    //   INPUTS: { packageName: String }
    //   OUTPUTS: { Intent }
    //   SIDE_EFFECTS: none
    //   LINKS: M-ONBOARDING, T-09-07
    // END_CONTRACT: appDetailsIntent
    fun appDetailsIntent(packageName: String): Intent =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))

    // START_CONTRACT: launchWithFallback
    //   PURPOSE: Launch primary settings Intent and safely fall back to secondary Intent on failure.
    //   INPUTS: { context: Context, primary: Intent, fallback: Intent }
    //   OUTPUTS: { Boolean - true if either primary or fallback launched }
    //   SIDE_EFFECTS: starts a system settings Activity; logs value-free BLOCK_OPEN_MIUI_SETTINGS
    //   LINKS: M-ONBOARDING, T-09-07, T-09-08
    // END_CONTRACT: launchWithFallback
    fun launchWithFallback(context: Context, primary: Intent, fallback: Intent): Boolean {
        // START_BLOCK_OPEN_MIUI_SETTINGS
        try {
            context.startActivity(primary)
            Timber.d("[Onboarding][intent][BLOCK_OPEN_MIUI_SETTINGS] launched=primary")
            return true
        } catch (_: ActivityNotFoundException) {
            Timber.d("[Onboarding][intent][BLOCK_OPEN_MIUI_SETTINGS] fallback=activity_not_found")
        } catch (_: SecurityException) {
            Timber.d("[Onboarding][intent][BLOCK_OPEN_MIUI_SETTINGS] fallback=security_exception")
        }
        return try {
            context.startActivity(fallback)
            Timber.d("[Onboarding][intent][BLOCK_OPEN_MIUI_SETTINGS] launched=fallback")
            true
        } catch (_: ActivityNotFoundException) {
            Timber.w("[Onboarding][intent][BLOCK_OPEN_MIUI_SETTINGS] failed=activity_not_found")
            false
        } catch (_: SecurityException) {
            Timber.w("[Onboarding][intent][BLOCK_OPEN_MIUI_SETTINGS] failed=security_exception")
            false
        }
        // END_BLOCK_OPEN_MIUI_SETTINGS
    }

    /** Convenience helper: open MIUI autostart settings with app-details fallback. */
    fun openAutostartSettings(context: Context): Boolean =
        launchWithFallback(context, autostartIntent(), appDetailsIntent(context.packageName))

    /** Convenience helper: open battery optimization settings with app-details fallback. */
    fun openBatterySettings(context: Context): Boolean =
        launchWithFallback(context, batteryOptimizationIntent(context.packageName), appDetailsIntent(context.packageName))
}
