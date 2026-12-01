// FILE: SettingsStore.kt
// VERSION: 0.5.0
// START_MODULE_CONTRACT
//   PURPOSE: Persist user-editable runtime settings (API base URL override, notification preferences, quiet hours,
//     MIUI onboarding flag, poll watermark/status).
//   SCOPE: read/write API base URL override, manual-server flag, notification toggle, per-camera disabled set,
//     quiet hours enabled/start/end, MIUI onboarding completion flag, poll watermark & status; in-memory variant for tests.
//   DEPENDS: none
//   LINKS: M-CONFIG, M-PUSH, M-ONBOARDING, NOTF-02, NOTF-03, NOTF-05, T-09-06
//   ROLE: RUNTIME
//   MAP_MODE: EXPORTS
// END_MODULE_CONTRACT
package com.yicamalt.config

import android.content.Context
import android.content.SharedPreferences
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

// START_MODULE_MAP
//   SettingsStore - persisted runtime settings (API base URL override, manual-server flag, notifications & poll status).
//   PrefsSettingsStore - SharedPreferences-backed implementation.
//   InMemorySettingsStore - test-only in-memory implementation.
// END_MODULE_MAP

// START_CHANGE_SUMMARY
//   LAST_CHANGE: v0.5.0 - Phase 09-03 (NOTF-05): added isMiuiOnboardingDone / setMiuiOnboardingDone persistence.
//   PREV_CHANGE: v0.4.0 - Phase 09-02 (NOTF-03, T-09-06): added per-camera disabled set and quiet hours keys.
//   OLDER_CHANGE: v0.3.0 - Phase 09-01 (NOTF-02): added notification toggle and poll watermark/status keys.
//   OLDEST_CHANGE: v0.2.0 - CAM-02: manual-server flag (prefs key api_base_url_manual, default false).
//     true = the user typed the server in Settings; region hop and region discovery are then disabled.
// END_CHANGE_SUMMARY

/** Runtime settings store. Kept as an interface so tests can inject an in-memory variant. */
interface SettingsStore {
    /** Optional user-configured API base URL override, or null to use the BuildConfig default. */
    fun getApiBaseUrl(): String?

    /** Persist an API base URL override; pass null/blank to clear and fall back to the default. */
    fun setApiBaseUrl(url: String?)

    /** True when the override was typed by the user in Settings (never changed automatically). */
    fun isManualBaseUrl(): Boolean

    /** Mark the override as user-typed (true) or automatic (false). */
    fun setManualBaseUrl(manual: Boolean)

    /** True when local event notifications are enabled (default true). */
    fun isNotificationsEnabled(): Boolean

    /** Enable or disable local event notifications. */
    fun setNotificationsEnabled(enabled: Boolean)

    /** Timestamp (epoch ms) of the last notified event watermark, or null if not initialized yet. */
    fun getLastNotifiedMs(): Long?

    /** Persist the last notified event watermark (epoch ms). */
    fun setLastNotifiedMs(ms: Long)

    /** Timestamp (epoch ms) of the last background poll attempt, or null if never polled. */
    fun getLastPollMs(): Long?

    /** Result code of the last background poll attempt, or null if never polled. */
    fun getLastPollResult(): String?

    /** Persist the timestamp (epoch ms) and result code of the last background poll attempt. */
    fun setLastPollStatus(ms: Long, result: String)

    /** Set of camera deviceIds for which local notifications are disabled. */
    fun getDisabledNotificationCameras(): Set<String>

    /** Enable or disable local notifications for a specific camera deviceId. */
    fun setCameraNotificationEnabled(deviceId: String, enabled: Boolean)

    /** True when quiet hours suppression is enabled (default false). */
    fun isQuietHoursEnabled(): Boolean

    /** Enable or disable quiet hours suppression. */
    fun setQuietHoursEnabled(enabled: Boolean)

    /** Start of quiet hours in minutes from midnight [0, 1439] (default 23:00 = 1380). */
    fun getQuietStartMinutes(): Int

    /** End of quiet hours in minutes from midnight [0, 1439] (default 07:00 = 420). */
    fun getQuietEndMinutes(): Int

    /** Persist quiet hours start and end in minutes from midnight, clamped to [0, 1439]. */
    fun setQuietHours(startMin: Int, endMin: Int)

    /** True when the first-run MIUI/background onboarding dialog has been completed or dismissed (default false). */
    fun isMiuiOnboardingDone(): Boolean

    /** Mark the first-run MIUI/background onboarding dialog as completed or reset it. */
    fun setMiuiOnboardingDone(done: Boolean)
}

/** SharedPreferences-backed implementation used in production. */
@Singleton
class PrefsSettingsStore @Inject constructor(
    @ApplicationContext context: Context,
) : SettingsStore {

    private val prefs: SharedPreferences =
        context.getSharedPreferences("yicamalt_settings", Context.MODE_PRIVATE)

    override fun getApiBaseUrl(): String? = prefs.getString(KEY_API_BASE_URL, null)

    override fun setApiBaseUrl(url: String?) {
        prefs.edit().putString(KEY_API_BASE_URL, url).apply()
    }

    override fun isManualBaseUrl(): Boolean = prefs.getBoolean(KEY_API_BASE_URL_MANUAL, false)

    override fun setManualBaseUrl(manual: Boolean) {
        prefs.edit().putBoolean(KEY_API_BASE_URL_MANUAL, manual).apply()
    }

    override fun isNotificationsEnabled(): Boolean = prefs.getBoolean(KEY_NOTIFICATIONS_ENABLED, true)

    override fun setNotificationsEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_NOTIFICATIONS_ENABLED, enabled).apply()
    }

    override fun getLastNotifiedMs(): Long? =
        if (prefs.contains(KEY_LAST_NOTIFIED_MS)) prefs.getLong(KEY_LAST_NOTIFIED_MS, 0L) else null

    override fun setLastNotifiedMs(ms: Long) {
        prefs.edit().putLong(KEY_LAST_NOTIFIED_MS, ms).apply()
    }

    override fun getLastPollMs(): Long? =
        if (prefs.contains(KEY_LAST_POLL_MS)) prefs.getLong(KEY_LAST_POLL_MS, 0L) else null

    override fun getLastPollResult(): String? = prefs.getString(KEY_LAST_POLL_RESULT, null)

    override fun setLastPollStatus(ms: Long, result: String) {
        prefs.edit()
            .putLong(KEY_LAST_POLL_MS, ms)
            .putString(KEY_LAST_POLL_RESULT, result)
            .apply()
    }

    override fun getDisabledNotificationCameras(): Set<String> =
        (prefs.getStringSet(KEY_DISABLED_NOTIFICATION_CAMERAS, emptySet()) ?: emptySet()).toSet()

    override fun setCameraNotificationEnabled(deviceId: String, enabled: Boolean) {
        val updated = getDisabledNotificationCameras().toMutableSet()
        if (enabled) updated.remove(deviceId) else updated.add(deviceId)
        prefs.edit().putStringSet(KEY_DISABLED_NOTIFICATION_CAMERAS, updated).apply()
    }

    override fun isQuietHoursEnabled(): Boolean = prefs.getBoolean(KEY_QUIET_HOURS_ENABLED, false)

    override fun setQuietHoursEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_QUIET_HOURS_ENABLED, enabled).apply()
    }

    override fun getQuietStartMinutes(): Int =
        prefs.getInt(KEY_QUIET_START_MIN, DEFAULT_QUIET_START_MIN).coerceIn(0, MAX_MINUTES_OF_DAY)

    override fun getQuietEndMinutes(): Int =
        prefs.getInt(KEY_QUIET_END_MIN, DEFAULT_QUIET_END_MIN).coerceIn(0, MAX_MINUTES_OF_DAY)

    override fun setQuietHours(startMin: Int, endMin: Int) {
        prefs.edit()
            .putInt(KEY_QUIET_START_MIN, startMin.coerceIn(0, MAX_MINUTES_OF_DAY))
            .putInt(KEY_QUIET_END_MIN, endMin.coerceIn(0, MAX_MINUTES_OF_DAY))
            .apply()
    }

    override fun isMiuiOnboardingDone(): Boolean = prefs.getBoolean(KEY_MIUI_ONBOARDING_DONE, false)

    override fun setMiuiOnboardingDone(done: Boolean) {
        prefs.edit().putBoolean(KEY_MIUI_ONBOARDING_DONE, done).apply()
    }

    private companion object {
        const val KEY_API_BASE_URL = "api_base_url"
        const val KEY_API_BASE_URL_MANUAL = "api_base_url_manual"
        const val KEY_NOTIFICATIONS_ENABLED = "notifications_enabled"
        const val KEY_LAST_NOTIFIED_MS = "last_notified_ms"
        const val KEY_LAST_POLL_MS = "last_poll_ms"
        const val KEY_LAST_POLL_RESULT = "last_poll_result"
        const val KEY_DISABLED_NOTIFICATION_CAMERAS = "disabled_notification_cameras"
        const val KEY_QUIET_HOURS_ENABLED = "quiet_hours_enabled"
        const val KEY_QUIET_START_MIN = "quiet_start_min"
        const val KEY_QUIET_END_MIN = "quiet_end_min"
        const val KEY_MIUI_ONBOARDING_DONE = "miui_onboarding_done"
        const val DEFAULT_QUIET_START_MIN = 23 * 60
        const val DEFAULT_QUIET_END_MIN = 7 * 60
        const val MAX_MINUTES_OF_DAY = 1439
    }
}

/** In-memory implementation for unit tests. */
class InMemorySettingsStore : SettingsStore {
    private var url: String? = null
    override fun getApiBaseUrl(): String? = url
    override fun setApiBaseUrl(url: String?) { this.url = url }
    private var manual: Boolean = false
    override fun isManualBaseUrl(): Boolean = manual
    override fun setManualBaseUrl(manual: Boolean) { this.manual = manual }
    private var notificationsEnabled: Boolean = true
    override fun isNotificationsEnabled(): Boolean = notificationsEnabled
    override fun setNotificationsEnabled(enabled: Boolean) { this.notificationsEnabled = enabled }
    private var lastNotifiedMs: Long? = null
    override fun getLastNotifiedMs(): Long? = lastNotifiedMs
    override fun setLastNotifiedMs(ms: Long) { this.lastNotifiedMs = ms }
    private var lastPollMs: Long? = null
    private var lastPollResult: String? = null
    override fun getLastPollMs(): Long? = lastPollMs
    override fun getLastPollResult(): String? = lastPollResult
    override fun setLastPollStatus(ms: Long, result: String) {
        this.lastPollMs = ms
        this.lastPollResult = result
    }
    private val disabledNotificationCameras = mutableSetOf<String>()
    override fun getDisabledNotificationCameras(): Set<String> = disabledNotificationCameras.toSet()
    override fun setCameraNotificationEnabled(deviceId: String, enabled: Boolean) {
        if (enabled) disabledNotificationCameras.remove(deviceId) else disabledNotificationCameras.add(deviceId)
    }
    private var quietHoursEnabled: Boolean = false
    override fun isQuietHoursEnabled(): Boolean = quietHoursEnabled
    override fun setQuietHoursEnabled(enabled: Boolean) { this.quietHoursEnabled = enabled }
    private var quietStartMin: Int = 23 * 60
    private var quietEndMin: Int = 7 * 60
    override fun getQuietStartMinutes(): Int = quietStartMin
    override fun getQuietEndMinutes(): Int = quietEndMin
    override fun setQuietHours(startMin: Int, endMin: Int) {
        this.quietStartMin = startMin.coerceIn(0, 1439)
        this.quietEndMin = endMin.coerceIn(0, 1439)
    }
    private var miuiOnboardingDone: Boolean = false
    override fun isMiuiOnboardingDone(): Boolean = miuiOnboardingDone
    override fun setMiuiOnboardingDone(done: Boolean) { this.miuiOnboardingDone = done }
}
