// FILE: NotificationPolicy.kt
// VERSION: 0.1.0
// START_MODULE_CONTRACT
//   PURPOSE: Evaluate quiet hours and per-camera notification preferences to filter polled events.
//   SCOPE: QuietHours.isQuiet() (same-day and overnight spans) and NotificationPolicy.filter() returning
//     allowed events and suppression metadata without exposing identifiers.
//   DEPENDS: M-CONFIG (SettingsStore), M-LOCAL-DB (EventEntity)
//   LINKS: M-PUSH, V-M-PUSH, NOTF-03, T-09-06
//   ROLE: RUNTIME
//   MAP_MODE: EXPORTS
// END_MODULE_CONTRACT
package com.yicamalt.push

import com.yicamalt.config.SettingsStore
import com.yicamalt.database.EventEntity

// START_MODULE_MAP
//   QuietHours - pure time-of-day span evaluator (same-day and overnight wrap).
//   PolicyResult - filtered event list with global/quiet/per-camera suppression metadata.
//   NotificationPolicy - applies global toggle, quiet hours, and per-camera disabled set.
// END_MODULE_MAP

// START_CHANGE_SUMMARY
//   LAST_CHANGE: v0.1.0 - Phase 09-02 (NOTF-03): created QuietHours and NotificationPolicy.
// END_CHANGE_SUMMARY

object QuietHours {

    // START_CONTRACT: isQuiet
    //   PURPOSE: Determine whether nowMinutes falls within [startMinutes, endMinutes), supporting overnight wrap.
    //   INPUTS: { nowMinutes: Int, startMinutes: Int, endMinutes: Int - minutes from midnight [0, 1439] }
    //   OUTPUTS: { Boolean - true if quiet hours are currently active; false if start == end }
    //   SIDE_EFFECTS: none
    //   LINKS: NOTF-03
    // END_CONTRACT: isQuiet
    fun isQuiet(nowMinutes: Int, startMinutes: Int, endMinutes: Int): Boolean {
        // START_BLOCK_QUIET_HOURS_EVAL
        val now = nowMinutes.coerceIn(0, MAX_MINUTE)
        val start = startMinutes.coerceIn(0, MAX_MINUTE)
        val end = endMinutes.coerceIn(0, MAX_MINUTE)
        return when {
            start == end -> false
            start < end -> now in start until end
            else -> now >= start || now < end
        }
        // END_BLOCK_QUIET_HOURS_EVAL
    }

    private const val MAX_MINUTE = 1439
}

data class PolicyResult(
    val events: List<EventEntity>,
    val suppressedGlobal: Boolean = false,
    val suppressedQuiet: Boolean = false,
    val suppressedCameraCount: Int = 0,
)

object NotificationPolicy {

    // START_CONTRACT: filter
    //   PURPOSE: Filter newly polled events against global notification toggle, quiet hours, and per-camera toggles.
    //   INPUTS: { events: List<EventEntity>, settings: SettingsStore, nowMinutes: Int }
    //   OUTPUTS: { PolicyResult - allowed events and suppression counts/flags }
    //   SIDE_EFFECTS: none
    //   LINKS: NOTF-03, QuietHours.isQuiet
    // END_CONTRACT: filter
    fun filter(
        events: List<EventEntity>,
        settings: SettingsStore,
        nowMinutes: Int,
    ): PolicyResult {
        // START_BLOCK_FILTER_EVENTS
        if (!settings.isNotificationsEnabled()) {
            return PolicyResult(
                events = emptyList(),
                suppressedGlobal = true,
            )
        }
        if (settings.isQuietHoursEnabled() &&
            QuietHours.isQuiet(nowMinutes, settings.getQuietStartMinutes(), settings.getQuietEndMinutes())
        ) {
            return PolicyResult(
                events = emptyList(),
                suppressedQuiet = true,
            )
        }
        val disabled = settings.getDisabledNotificationCameras()
        if (disabled.isEmpty()) {
            return PolicyResult(events = events)
        }
        val allowed = events.filter { it.deviceId !in disabled }
        return PolicyResult(
            events = allowed,
            suppressedCameraCount = events.size - allowed.size,
        )
        // END_BLOCK_FILTER_EVENTS
    }
}
