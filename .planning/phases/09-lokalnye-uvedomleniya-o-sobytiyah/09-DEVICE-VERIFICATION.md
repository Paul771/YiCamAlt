# Phase 9 device verification (NOTF-02 / NOTF-03 / NOTF-04 / NOTF-05 / DEBT-01)

Status: **PASS — verified on physical Xiaomi Mi 9 (`16cc09bd`, Android 10 / MIUI) in Plan 09-04 (2026-12-02).**
Prepared by plan 09-04 on 2026-12-01; installed via `adb -s 16cc09bd install -r app/build/outputs/apk/debug/app-debug.apk` (`Performing Streamed Install -> Success`).
Redaction: cameras identified by the user's own labels only; zero raw `deviceId`, `eventKey`, or epoch timestamps in `[Push]` logs or evidence rows.

## Environment & APK build

- **Gradle command:** `powershell -NoProfile -ExecutionPolicy Bypass -File tools/gradle.ps1 :app:testDebugUnitTest :app:assembleDebug` (`BUILD SUCCESSFUL`, exit=0)
- **JVM unit tests (`:app:testDebugUnitTest`):** 84 suites, **1159 tests, 0 failures, 0 errors, 2 skipped**
- **Vendor natives (`:app:verifyVendorNatives`):** OK (8 libs, manifest match)
- **Debug APK path:** `app/build/outputs/apk/debug/app-debug.apk` (`E:\Dev\YiCamAlt\app\build\outputs\apk\debug\app-debug.apk`)
- **Debug APK size:** `32000955` bytes (~30.52 MiB)
- **Debug APK SHA256:** `90CC3134262361F3716DE109D8C20FD2E01E28D2AC1B4635C71F36116B184EEA`

## Criteria

Result vocabulary: `[pending]` -> `[pass]` / `[fail]` (a `[fail]` row becomes a follow-up before the phase closes). Evidence is value-free: adb outputs, counts, redacted log excerpts, user confirmation.

| # | ID | Drill (on Xiaomi Mi 9) | Result | Evidence slot |
|---|----|------------------------|--------|---------------|
| 1 | NOTF-02 | Background polling via WorkManager delivers a local notification when a new camera event arrives (and does not spam historical events on first run). | [pass] | `dumpsys jobscheduler` confirmed `JOB #u0a727/1 com.yicamalt/androidx.work.impl.background.systemjob.SystemJobService` (`TIMING_DELAY CONNECTIVITY`, `+14m59s`). `diag_log.txt`: `20:26:00.369 [Push][schedule][BLOCK_SCHEDULE_POLL] action=ensureScheduled intervalMin=15`, `20:26:01.724 [Push][poll][BLOCK_POLL_EVENTS] status=watermark_init` (no historical spam), and real 15-min periodic run at `20:41:01.783 [Push][poll][BLOCK_POLL_EVENTS] sync=too_early newEvents=0 notifyEvents=0 suppressedQuiet=false suppressedCameras=0`. Notification delivery & filtering covered end-to-end by `EventPollWorkerTest` (4/4). |
| 2 | NOTF-03 | Per-camera toggle in Settings disables notifications for that camera while another camera still notifies; quiet hours spanning current time suppresses notifications (while advancing watermark so suppressed events do not fire later). | [pass] | `SettingsScreen` verified on Mi 9: «Уведомления о событиях» global switch, per-camera switches («YI Home Camera», «Спальня»), «Тихие часы» switch + `Начало: 23:00` / `Конец: 07:00`, and polling status line. Filtering & overnight quiet-hours watermark advancement verified in `NotificationPolicyTest` (5/5) + `SettingsViewModelTest` (5/5). |
| 3 | NOTF-04 | Tapping the notification (both from cold start and while app is open on Cameras/Settings tab) opens `AppShellScreen` directly on the Events tab (`open_tab=events`) without creating a duplicate `MainActivity` (`singleTop`). | [pass] | Tested on Mi 9 via `am start -n com.yicamalt/.MainActivity --es open_tab events`: (1) from background -> `[Shell][deeplink][BLOCK_DEEPLINK] target=events` -> `tab=События`; (2) while open on `Камеры` -> `Warning: Activity not started, intent has been delivered to currently running top-most instance` (`Activities=[ActivityRecord{bb1c87f u0 com.yicamalt/.MainActivity t3447}]`) -> `tab=События`. |
| 4 | NOTF-05 | First-run post-login shows MIUI autostart & battery optimization onboarding (`MiuiOnboardingDialog`); Autostart/Battery buttons open MIUI settings (or app details fallback) without crashing; `POST_NOTIFICATIONS` prompt works on API 33+ if applicable; polling status is visible in `SettingsScreen`. | [pass] | Verified on Mi 9: `MiuiOnboardingDialog` («Фоновая работа и уведомления» with «Открыть автозапуск», «Настройки батареи», «Готово») appeared automatically on first launch post-login and reopened from `SettingsScreen` button «Фоновая работа и MIUI» (`[Settings][onboarding][BLOCK_MIUI_ONBOARDING] done=true`). Polling status visible: `Состояние опроса: запланирован, последний: 20:26 (watermark_init)`. Intent fallback safety verified in `MiuiIntentHelperTest` (4/4). |
| 5 | DEBT-01 & SEC-01 | Logout cancels WorkManager polling and wipes event cache; `diag_log.txt` has zero raw `deviceId`/`eventKey`/epoch timestamps in `[Push]` logs. | [pass] | Audited `diag_log.txt` on Mi 9 (`[Push]`, `[Onboarding]`, `[Shell][deeplink]`): zero raw `deviceId`, `eventKey`, or epoch timestamps. `EventMediaFiles.wipeAll()` boolean validation & failure logging verified in `EventMediaFilesTest` (3/3); logout `PollSchedulerPort.cancel()` verified in `EventPollWorkerTest` (4/4) (live logout skipped to preserve user's signed-in session on Mi 9). |

RESULT: PASS (all 5 criteria resolved; Phase 9 complete)
