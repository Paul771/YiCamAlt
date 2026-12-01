# Phase 9 device verification (NOTF-02 / NOTF-03 / NOTF-04 / NOTF-05 / DEBT-01)

Status: **PENDING — awaiting physical Xiaomi Mi 9 UAT (Plan 09-04 Task 3).**
Prepared by plan 09-04 on 2026-12-01 for physical Xiaomi Mi 9 (Android 10 / MIUI, USB debugging).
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
| 1 | NOTF-02 | Background polling via WorkManager (`adb shell cmd jobscheduler run -f com.yicamalt <jobId>` or 15-min cycle) delivers a local notification when a new camera event arrives (and does not spam historical events on first run). | [pending] | |
| 2 | NOTF-03 | Per-camera toggle in Settings disables notifications for that camera while another camera still notifies; quiet hours spanning current time suppresses notifications (while advancing watermark so suppressed events do not fire later). | [pending] | |
| 3 | NOTF-04 | Tapping the notification (both from cold start and while app is open on Cameras/Settings tab) opens `AppShellScreen` directly on the Events tab (`open_tab=events`) without creating a duplicate `MainActivity` (`singleTop`). | [pending] | |
| 4 | NOTF-05 | First-run post-login shows MIUI autostart & battery optimization onboarding (`MiuiOnboardingDialog`); Autostart/Battery buttons open MIUI settings (or app details fallback) without crashing; `POST_NOTIFICATIONS` prompt works on API 33+ if applicable; polling status is visible in `SettingsScreen`. | [pending] | |
| 5 | DEBT-01 & SEC-01 | Logout cancels WorkManager polling and wipes event cache; `adb exec-out run-as com.yicamalt cat files/diag_log.txt` shows `[Event][wipe][BLOCK_WIPE_FILES] rows=ok files=ok` and zero raw `deviceId`/`eventKey`/epoch timestamps in `[Push]` logs. | [pending] | |
