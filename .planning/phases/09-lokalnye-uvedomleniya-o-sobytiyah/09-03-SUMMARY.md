---
phase: 09-lokalnye-uvedomleniya-o-sobytiyah
plan: 03
subsystem: miui-onboarding-permissions
tags: [miui, onboarding, autostart, battery-optimization, post-notifications, settings-ui]
requires:
  - M-CONFIG (SettingsStore)
  - M-UI-SHELL (AppShellScreen)
  - M-UI-SETTINGS (SettingsViewModel, SettingsScreen)
provides:
  - MiuiIntentHelper OEM autostart & battery optimization intents with ACTION_APPLICATION_DETAILS_SETTINGS fallback
  - SettingsStore miuiOnboardingDone flag persistence (PrefsSettingsStore + InMemorySettingsStore)
  - MiuiOnboardingDialog first-run post-login guidance and on-demand Settings dialog
  - API 33+ POST_NOTIFICATIONS runtime permission prompt in onboarding and SettingsScreen
affects:
  - Phase 09 completion & verification
tech-stack:
  added: []
  patterns:
    - Safe try/catch (ActivityNotFoundException, SecurityException) OEM intent launcher with ACTION_APPLICATION_DETAILS_SETTINGS fallback
    - rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) for API 33+ POST_NOTIFICATIONS
    - First-run post-login dialog gated by SettingsViewModel.miuiOnboardingDone
key-files:
  created:
    - app/src/main/java/com/yicamalt/ui/onboarding/MiuiIntentHelper.kt
    - app/src/main/java/com/yicamalt/ui/onboarding/MiuiOnboardingDialog.kt
    - app/src/test/java/com/yicamalt/ui/onboarding/MiuiIntentHelperTest.kt
  modified:
    - app/src/main/java/com/yicamalt/config/SettingsStore.kt
    - app/src/main/java/com/yicamalt/ui/settings/SettingsViewModel.kt
    - app/src/main/java/com/yicamalt/ui/shell/AppShellScreen.kt
    - app/src/main/java/com/yicamalt/ui/settings/SettingsScreen.kt
    - app/src/test/java/com/yicamalt/ui/settings/SettingsViewModelTest.kt
decisions:
  - Used Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS in MiuiIntentHelper.batteryOptimizationIntent so no extra manifest permission is required and Play-safe behavior is preserved.
  - Added @Suppress("UNUSED_PARAMETER") on batteryOptimizationIntent(packageName) to preserve the planned signature without Kotlin compiler warnings.
metrics:
  tasks: 2
  completed_date: 2026-12-01
  commits: pending (parent will handle git commit)
status: complete
---

# Phase 9 Plan 3: MIUI Onboarding, Safe OEM Intents & POST_NOTIFICATIONS Summary

**`MiuiIntentHelper` safe OEM autostart/battery-optimization intent fallback chain, `MiuiOnboardingDialog` first-run post-login & on-demand guidance, and API 33+ `POST_NOTIFICATIONS` runtime permission handling (`NOTF-05`).**

## What Was Built

### Task 1: `MiuiIntentHelper` and `SettingsStore` Onboarding Flag
- **`SettingsStore.kt`:** Extended `SettingsStore`, `PrefsSettingsStore` (`miui_onboarding_done`, default `false`), and `InMemorySettingsStore` with `isMiuiOnboardingDone()` and `setMiuiOnboardingDone(done)`.
- **`MiuiIntentHelper.kt`:** Created `com.yicamalt.ui.onboarding.MiuiIntentHelper` (`M-ONBOARDING`) with `isMiuiDevice(manufacturer)`, `autostartIntent()` (`com.miui.securitycenter` / `com.miui.permcenter.autostart.AutoStartManagementActivity`), `batteryOptimizationIntent(packageName)` (`Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS`), `appDetailsIntent(packageName)` (`Settings.ACTION_APPLICATION_DETAILS_SETTINGS`), `launchWithFallback(context, primary, fallback)` catching `ActivityNotFoundException` and `SecurityException` with value-free `[Onboarding][intent][BLOCK_OPEN_MIUI_SETTINGS]` Timber logs, plus `openAutostartSettings(context)` and `openBatterySettings(context)` convenience helpers.
- **`MiuiIntentHelperTest.kt`:** Added 4 Robolectric + MockK tests verifying case-insensitive Xiaomi detection, autostart fallback on `ActivityNotFoundException` and `SecurityException`, battery optimization fallback and non-crashing failure when both fail, and `InMemorySettingsStore` / `PrefsSettingsStore` `miuiOnboardingDone` persistence.

### Task 2: `MiuiOnboardingDialog`, `POST_NOTIFICATIONS` Prompt (API 33+), and Shell/Settings Integration
- **`MiuiOnboardingDialog.kt`:** Created `MiuiOnboardingDialog(onDismiss)` explaining MIUI Автозапуск and Батарея → «Без ограничений» in Russian, with «Разрешить уведомления» (on API 33+ when `POST_NOTIFICATIONS` is not granted via `ActivityResultContracts.RequestPermission()`), «Открыть автозапуск», «Настройки батареи», and «Готово».
- **`SettingsViewModel.kt` & `SettingsViewModelTest.kt`:** Exposed `miuiOnboardingDone: StateFlow<Boolean>` and `markMiuiOnboardingDone()` backed by `SettingsStore`, plus a unit test verifying default `false` and `true` persistence.
- **`AppShellScreen.kt`:** Wired `hiltViewModel<SettingsViewModel>()` and displayed `MiuiOnboardingDialog` once on first post-login entry (`!miuiOnboardingDone && userId.isNotBlank()`), calling `markMiuiOnboardingDone()` on dismissal.
- **`SettingsScreen.kt`:** Added `ActivityResultContracts.RequestPermission()` for `Manifest.permission.POST_NOTIFICATIONS` on API 33+ when toggling global notifications ON without permission granted, and added «Фоновая работа и MIUI» button in the Notifications section to reopen `MiuiOnboardingDialog` on demand.

## Deviations from Plan

None - plan executed as written (with an extra unit test added in `SettingsViewModelTest.kt` for `miuiOnboardingDone` / `markMiuiOnboardingDone()`).

## Verification Results

- `powershell -NoProfile -ExecutionPolicy Bypass -File tools/gradle.ps1 :app:testDebugUnitTest --tests "com.yicamalt.ui.onboarding.MiuiIntentHelperTest" --tests "com.yicamalt.ui.settings.SettingsViewModelTest" :app:assembleDebug` -> **BUILD SUCCESSFUL**
  - `com.yicamalt.ui.onboarding.MiuiIntentHelperTest`: **4 tests, 0 failures, 0 errors, 0 skipped**
  - `com.yicamalt.ui.settings.SettingsViewModelTest`: **5 tests, 0 failures, 0 errors, 0 skipped**
  - `:app:assembleDebug`: **PASSED** (`vendor natives: OK (8 libs, manifest match)`)
- Note: Running `tools/gradle.ps1` required `BypassSandbox: true` because Gradle wrapper lock/cache files reside under `C:\Users\Pavel\.gradle`.

## Known Stubs

None.

## Self-Check: PASSED

All created and modified files exist on disk, and all targeted unit tests and `:app:assembleDebug` passed after the final edit.
