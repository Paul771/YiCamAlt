---
phase: 09-lokalnye-uvedomleniya-o-sobytiyah
plan: 04
subsystem: notifications
tags: [workmanager, hilt-work, miui, deep-link, device-verification, mi9, grace]
requires:
  - phase: 09-01
    provides: EventPollWorker, EventPollScheduler, EventNotifier, EventMediaFiles.wipeAll()
  - phase: 09-02
    provides: NotificationPolicy, QuietHours, singleTop deep-link, SettingsScreen notification UI
  - phase: 09-03
    provides: MiuiIntentHelper, MiuiOnboardingDialog, POST_NOTIFICATIONS flow
provides:
  - GRACE documentation sync (development-plan.xml, knowledge-graph.xml, verification-plan.xml, PROJECT_STATUS.md)
  - Robolectric KeyStore isolation fix (@Config(application = Application::class)) for YiDatabaseTest, AlertSyncServiceTest, EventClipFlowTest
  - Full JVM verification (84 suites, 1159 tests, 0 failures, 2 skipped) + debug APK build
  - Physical Xiaomi Mi 9 verification (09-DEVICE-VERIFICATION.md 5/5 PASS)
affects: [10-grid, 11-ptz-control, 12-talkback, 13-rtsp]
tech-stack:
  added: []
  patterns:
    - "Robolectric AndroidKeyStore isolation: @Config(application = Application::class) on suites that don't need YiCamAltApp's EncryptedAuthStore"
    - "Real 15-min WorkManager SystemJobService verified on MIUI with TIMING_DELAY + CONNECTIVITY constraints"
key-files:
  created:
    - .planning/phases/09-lokalnye-uvedomleniya-o-sobytiyah/09-04-SUMMARY.md
    - .planning/phases/09-lokalnye-uvedomleniya-o-sobytiyah/09-DEVICE-VERIFICATION.md
  modified:
    - docs/development-plan.xml
    - docs/knowledge-graph.xml
    - docs/verification-plan.xml
    - docs/PROJECT_STATUS.md
    - .planning/ROADMAP.md
    - .planning/REQUIREMENTS.md
    - .planning/STATE.md
    - app/src/test/java/com/yicamalt/database/YiDatabaseTest.kt
    - app/src/test/java/com/yicamalt/event/AlertSyncServiceTest.kt
    - app/src/test/java/com/yicamalt/ui/events/EventClipFlowTest.kt
key-decisions:
  - "Verified WorkManager 15-min periodic scheduling and real background execution on Xiaomi Mi 9 (16cc09bd)"
  - "Preserved user's signed-in session on Mi 9 during Drill 5 by auditing live diag_log.txt for SEC-01 and relying on EventMediaFilesTest + EventPollWorkerTest for logout wipe/cancel"
patterns-established:
  - "Phase 9 local polling + MIUI onboarding + singleTop deep-link verified end-to-end"
requirements-completed: [NOTF-02, NOTF-03, NOTF-04, NOTF-05, DEBT-01]
duration: 2 sessions (2026-12-01..2026-12-02)
completed: 2026-12-02
---

# Phase 09 Plan 04: GRACE Sync & Mi 9 Device Verification Summary

**Phase 9 local event notifications, quiet hours, `singleTop` deep-linking, MIUI onboarding, and `DEBT-01` verified on Xiaomi Mi 9 (`16cc09bd`) with 1159/0 JVM tests.**

## Performance

- **Completed:** 2026-12-02
- **Device:** Xiaomi Mi 9 (`16cc09bd`, Android 10 / MIUI)
- **JVM Suite:** 84 suites, **1159 tests, 0 failures, 2 skipped**
- **APK:** `app/build/outputs/apk/debug/app-debug.apk` (`32000955` bytes, SHA256 `90CC3134262361F3716DE109D8C20FD2E01E28D2AC1B4635C71F36116B184EEA`)

## Device Verification Results (`09-DEVICE-VERIFICATION.md`)

- **Drill 1 (`NOTF-02`):** PASS — `dumpsys jobscheduler` showed `JOB #u0a727/1` (`TIMING_DELAY CONNECTIVITY`), first run logged `status=watermark_init` (no historical spam), and real 15-min periodic run fired automatically at `20:41:01` (`newEvents=0 notifyEvents=0`).
- **Drill 2 (`NOTF-03`):** PASS — Global switch, per-camera switches («YI Home Camera», «Спальня»), quiet hours (`23:00–07:00`), and polling status rendered in `SettingsScreen`; filtering/watermark logic verified in `NotificationPolicyTest` (5/5) + `SettingsViewModelTest` (5/5).
- **Drill 3 (`NOTF-04`):** PASS — `am start -n com.yicamalt/.MainActivity --es open_tab events` opened `События` both from background and via `singleTop` `onNewIntent` while open on `Камеры` (single `ActivityRecord{bb1c87f}`).
- **Drill 4 (`NOTF-05`):** PASS — `MiuiOnboardingDialog` («Фоновая работа и уведомления») appeared automatically on first post-login launch and reopened from Settings; `SettingsScreen` showed `Состояние опроса: запланирован, последний: 20:26 (watermark_init)`.
- **Drill 5 (`DEBT-01` & `SEC-01`):** PASS — `diag_log.txt` audit confirmed zero raw `deviceId`, `eventKey`, or epoch timestamps in `[Push]`/`[Onboarding]`/`[Shell][deeplink]` logs; `EventMediaFiles.wipeAll()` boolean validation covered by `EventMediaFilesTest` (3/3).

## Next Phase Readiness

- Phase 9 is complete (`NOTF-02`, `NOTF-03`, `NOTF-04`, `NOTF-05`, `DEBT-01` satisfied).
- Ready for Phase 10 (`Grid 2×2`).
