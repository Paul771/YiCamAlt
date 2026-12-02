# Phase 11 Device Verification — Командный канал (PTZ, IR, Status LED, CTRL-06)

**Date:** 2026-12-02  
**Device:** Xiaomi Mi 9 (physical USB device)  
**Plan:** `11-03-PLAN.md` (Task 3 — Physical Xiaomi Mi 9 UAT)  
**Status:** READY FOR UAT (JVM gate & debug APK build passed; physical Mi 9 drills pending)

---

## 1. Build & Pre-Device Gate

- **JVM Test Suite (`:app:testDebugUnitTest`):** **89 suites, 1192 tests, 0 failures, 0 errors, 2 skipped** (exit 0)
- **Debug APK (`:app:assembleDebug`):**
  - **Path:** `E:\Dev\YiCamAlt\app\build\outputs\apk\debug\app-debug.apk`
  - **Size:** `32000955` bytes (~30.52 MiB)
  - **SHA256:** `845945EA05A3EDC5219395F19024261113AC03BC6A0E34DF2D87CA64C0E1D903`
  - **Vendor natives:** `OK (8 libs, manifest match)`
- **Install:** `adb install -r app/build/outputs/apk/debug/app-debug.apk`

---

## 2. Mi 9 UAT Drills (`CTRL-03` .. `CTRL-06`)

### Drill 1 — `CTRL-03`: PTZ Joystick Overlay & Non-PTZ Capability Gating
- **Status:** `[ ] PENDING`
- **Steps (PTZ camera):**
  1. Open live view of a PTZ-capable camera (`ui.ptzSupported == true`).
  2. Confirm `PtzJoystickOverlay` renders in the bottom-left overlay above the bottom bar (`ui.ptzSupported && ui.isLive && !archive.inArchive`).
  3. Tap-hold-move the joystick in multiple directions (up, down, left, right, diagonal); confirm the camera physically pans/tilts and `ZoomMath` does **not** pan or zoom the video surface.
  4. Release finger (and also test lifecycle pause / archive toggle while holding); confirm camera movement stops immediately (`IOCTRL 16403`).
- **Steps (Non-PTZ camera):**
  1. Open live view of a non-PTZ camera (`ui.ptzSupported == false`).
  2. Confirm `PtzJoystickOverlay` is **not** rendered.
- **Observed:** _TBD on Mi 9_

### Drill 2 — `CTRL-04`: IR Night-Vision 3-State Mode (`Авто` / `Вкл` / `Выкл`)
- **Status:** `[ ] PENDING`
- **Steps:**
  1. Tap the Settings (`Icons.Filled.Settings`) icon in the bottom-center overlay row of `LiveViewScreen`.
  2. Confirm `CameraSettingsSheet` (`ModalBottomSheet`) opens with `ИК-подсветка` (`Авто`, `Вкл`, `Выкл`).
  3. Switch between `Авто` (`IrMode.AUTO`), `Вкл` (`IrMode.ON`), and `Выкл` (`IrMode.OFF`); confirm the camera physically switches IR LEDs / night-vision filter (`IOCTRL 4897`) and state syncs with `817` / `4898`.
- **Observed:** _TBD on Mi 9_

### Drill 3 — `CTRL-05`: Status LED Toggle (`Индикатор камеры`)
- **Status:** `[ ] PENDING`
- **Steps:**
  1. In `CameraSettingsSheet`, toggle `Индикатор камеры` (`Switch`) OFF and ON.
  2. Confirm the physical status LED on the camera turns off and back on (`IOCTRL 4869`: `1 = OFF`, `0 = ON`) and state syncs with `817` / `4877`.
- **Observed:** _TBD on Mi 9_

### Drill 4 — `CTRL-06`: In-Session P2P Channel & Logcat Redaction Audit
- **Status:** `[ ] PENDING`
- **Steps:**
  1. Confirm PTZ, IR, and Status LED commands execute over the active P2P session (`IOCTRL` via `CommandLinkPort`) with zero `v8/device/control` HTTP calls (`YiCloudCommandApi.kt` deleted).
  2. Inspect `adb logcat` for `[LiveView][ctrl][BLOCK_*]` and `[P2P][ctrl][BLOCK_*]` lines:
     - `[LiveView][ctrl][BLOCK_PTZ_MOVE] dir=... sent=...`
     - `[LiveView][ctrl][BLOCK_PTZ_STOP] sent=...`
     - `[LiveView][ctrl][BLOCK_SET_IR_MODE] mode=... sent=...`
     - `[LiveView][ctrl][BLOCK_SET_STATUS_LED] enabled=... sent=...`
     - `[LiveView][ctrl][BLOCK_CAMERA_SETTINGS_SHEET] action=...`
     - `[LiveView][ctrl][BLOCK_DEVINFO_SYNC] ...`
  3. Verify **zero** raw `deviceId`, `uid`, `did`, `password`, or `token` values appear in logcat.
- **Observed:** _TBD on Mi 9_
