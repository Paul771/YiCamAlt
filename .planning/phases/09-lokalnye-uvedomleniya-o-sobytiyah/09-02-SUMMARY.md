---
phase: 09-lokalnye-uvedomleniya-o-sobytiyah
plan: 02
subsystem: push-policy-deeplink-settings
tags: [notification-policy, quiet-hours, deeplink, singletop, settings-ui, workinfo]
requires:
  - M-PUSH (EventPollWorker, EventPollScheduler, EventNotifier from 09-01)
  - M-CONFIG (SettingsStore)
  - M-CAMERA-LIST (CameraListPort)
  - M-UI-SHELL (MainActivity, AppShellScreen)
  - M-UI-SETTINGS (SettingsViewModel, SettingsScreen)
provides:
  - NotificationPolicy & QuietHours pure JVM filtering (same-day and overnight wrap)
  - SettingsStore per-camera disabled set & quiet-hours persistence (clamped [0, 1439])
  - EventPollWorker policy filtering with watermark advancement even when suppressed
  - singleTop + onNewIntent value-free notification deep-link to Events tab (NOTF-04)
  - SettingsScreen/SettingsViewModel notification toggles, quiet hours TimePicker, and polling status (NOTF-03, NOTF-05)
affects:
  - 09-03 (MIUI onboarding & full phase verification)
tech-stack:
  added: []
  patterns:
    - QuietHours pure minute-of-day arithmetic (start == end -> false, start < end -> in [start, end), start > end -> >= start || < end)
    - Value-free deep-link trigger (openEventsTrigger counter) passed from MainActivity to AppShellScreen only when loggedIn == true
    - Material3 AlertDialog + TimePicker for quiet hours start/end selection
key-files:
  created:
    - app/src/main/java/com/yicamalt/push/NotificationPolicy.kt
    - app/src/test/java/com/yicamalt/push/NotificationPolicyTest.kt
    - app/src/test/java/com/yicamalt/ui/settings/SettingsViewModelTest.kt
  modified:
    - app/src/main/java/com/yicamalt/config/SettingsStore.kt
    - app/src/main/java/com/yicamalt/push/EventPollWorker.kt
    - app/src/main/java/com/yicamalt/push/EventNotifier.kt
    - app/src/main/AndroidManifest.xml
    - app/src/main/java/com/yicamalt/MainActivity.kt
    - app/src/main/java/com/yicamalt/ui/shell/AppShellScreen.kt
    - app/src/main/java/com/yicamalt/ui/settings/SettingsViewModel.kt
    - app/src/main/java/com/yicamalt/ui/settings/SettingsScreen.kt
decisions:
  - Used Material3 AlertDialog + TimePicker (rememberTimePickerState) in SettingsScreen for quiet-hours start/end selection without extra dependencies.
  - Watermark in EventPollWorker advances to maxOf(watermarkMs, newEvents.maxOf { it.timeMs }) whenever newEvents is non-empty, even if NotificationPolicy suppresses all events.
metrics:
  tasks: 2
  completed_date: 2026-12-01
  commits: pending (parent will handle git commit)
status: complete
---

# Phase 9 Plan 2: Notification Policy, Quiet Hours, Deep-Link & Settings UI Summary

**`NotificationPolicy` + `QuietHours` per-camera and time-window filtering, `singleTop`/`onNewIntent` value-free deep-linking to the Events tab (`NOTF-04`), and `SettingsScreen` notification/quiet-hours/polling-status controls (`NOTF-03`, `NOTF-05`).**

## What Was Built

### Task 1: `NotificationPolicy`, `QuietHours`, and `SettingsStore` Persistence
- **`SettingsStore.kt`:** Extended `SettingsStore`, `PrefsSettingsStore`, and `InMemorySettingsStore` with `getDisabledNotificationCameras()` / `setCameraNotificationEnabled(deviceId, enabled)` (`StringSet` in `SharedPreferences`), `isQuietHoursEnabled()` / `setQuietHoursEnabled(enabled)`, and `getQuietStartMinutes()` / `getQuietEndMinutes()` / `setQuietHours(startMin, endMin)` clamped to `[0, 1439]` (defaults `23:00` = `1380`, `07:00` = `420`).
- **`NotificationPolicy.kt`:** Created `QuietHours.isQuiet(nowMinutes, startMinutes, endMinutes)` handling equal bounds (`false`), same-day spans (`start < end`), and overnight wraps (`start > end`), plus `NotificationPolicy.filter(events, settings, nowMinutes)` returning `PolicyResult` with `suppressedGlobal`, `suppressedQuiet`, and `suppressedCameraCount`.
- **`EventPollWorker.kt`:** Wired `NotificationPolicy.filter(...)` using `LocalTime.now()` minute-of-day while advancing `lastNotifiedMs` watermark whenever `newEvents.isNotEmpty()`, even when all events are suppressed.
- **`NotificationPolicyTest.kt`:** Added 5 unit/Robolectric tests covering `QuietHours` ranges, global/quiet suppression, per-camera filtering, `SettingsStore` clamping, and `EventPollWorker` watermark advancement when suppressed.

### Task 2: Value-Free Deep-Link (`NOTF-04`) and Notification Settings UI (`NOTF-03`, `NOTF-05`)
- **`AndroidManifest.xml`, `MainActivity.kt`, `EventNotifier.kt`, `AppShellScreen.kt`:** Set `android:launchMode="singleTop"` on `.MainActivity`; added `EXTRA_OPEN_TAB = "open_tab"` and `TAB_EVENTS = "events"` constants (reused by `EventNotifier`), `openEventsTrigger`, `handleTabIntent(intent)` in `onCreate` and `onNewIntent` logging `[Shell][deeplink][BLOCK_DEEPLINK] target=events`, and `LaunchedEffect(openEventsTrigger)` in `AppShellScreen` clearing overlays (`liveCamera`, `liveArchiveMs`, `probeCamera`, `clipKey`) and switching to `ShellTab.Events` (only when `loggedIn == true`).
- **`SettingsViewModel.kt`, `SettingsScreen.kt`:** Injected `SettingsStore`, `CameraListPort`, and `EventPollScheduler` into `SettingsViewModel`; exposed `NotificationUiState` (`notificationsEnabled`, `cameras`, `quietHoursEnabled`, `quietStartMin`, `quietEndMin`, `lastPollMs`, `lastPollResult`, `workerState`) and actions (`setNotificationsEnabled`, `setCameraNotificationEnabled`, `setQuietHoursEnabled`, `setQuietStart`, `setQuietEnd`, `refreshCameras`). Added «Уведомления о событиях» section in `SettingsScreen` with global switch, per-camera switches (displaying `camera.name` only), quiet hours switch + `AlertDialog`/`TimePicker` buttons, and polling status line (`Состояние опроса: ...`).
- **`SettingsViewModelTest.kt`:** Added 4 JUnit5 tests covering global toggle + scheduler calls, per-camera toggle, quiet hours updates, and `WorkInfo` status observation with empty camera list when signed out.

## Deviations from Plan

None - plan executed as written.

## Verification Results

- `powershell -NoProfile -ExecutionPolicy Bypass -File tools/gradle.ps1 :app:testDebugUnitTest --tests "com.yicamalt.push.NotificationPolicyTest" --tests "com.yicamalt.push.EventPollWorkerTest" --tests "com.yicamalt.ui.settings.SettingsViewModelTest" :app:assembleDebug` -> **BUILD SUCCESSFUL**
  - `com.yicamalt.push.NotificationPolicyTest`: **5 tests, 0 failures, 0 errors, 0 skipped**
  - `com.yicamalt.push.EventPollWorkerTest`: **4 tests, 0 failures, 0 errors, 0 skipped**
  - `com.yicamalt.ui.settings.SettingsViewModelTest`: **4 tests, 0 failures, 0 errors, 0 skipped**
  - `:app:assembleDebug`: **PASSED** (`vendor natives: OK (8 libs, manifest match)`)
- Note: Running `tools/gradle.ps1` required `BypassSandbox: true` because Gradle wrapper lock/cache files reside under `C:\Users\Pavel\.gradle`.

## Known Stubs

None.

## Self-Check: PASSED

All created and modified files exist on disk and all targeted tests and `:app:assembleDebug` passed after the final edit.
