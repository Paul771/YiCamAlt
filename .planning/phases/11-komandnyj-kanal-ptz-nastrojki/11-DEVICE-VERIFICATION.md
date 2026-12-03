# Phase 11 Device Verification — Командный канал (PTZ, IR, Status LED, CTRL-06)

**Date:** 2026-12-03  
**Device:** Xiaomi Mi 9 (`16cc09bd`, physical USB device)  
**Plan:** `11-03-PLAN.md` (Task 3 — Physical Xiaomi Mi 9 UAT)  
**Status:** PASS (all 4 drills verified on Xiaomi Mi 9 with live TNP PTZ camera «Спальня» + JVM/APK gate)

---

## 1. Build & Pre-Device Gate

- **JVM Test Suite (`:app:testDebugUnitTest`):** **89 suites, 1192 tests, 0 failures, 0 errors, 2 skipped** (exit 0)
- **Debug APK (`:app:assembleDebug`):**
  - **Path:** `E:\Dev\YiCamAlt\app\build\outputs\apk\debug\app-debug.apk`
  - **Vendor natives:** `OK (8 libs, manifest match)`
- **Install:** `adb -s 16cc09bd install -r app/build/outputs/apk/debug/app-debug.apk` (`Success`)

---

## 2. UAT Fixes Applied During Mi 9 Testing

1. **Numeric PTZ model detection (`DeviceRecordParser.supportsPtzModel`):**
   - `/v5/devices/list` returned `model = "5"` for «Спальня» (Yi Dome TNP) and `model = "1"` for «YI Home Camera» (fixed TUTK).
   - Added `"5"` to `PTZ_NUMERIC_MODELS` in `DeviceRecordParser.kt` + unit tests in `CameraCommandCleanupTest.kt`.
2. **344-byte `SMsgAVIoctrlDeviceInfoResp` ACK handling (`CameraControlCodec.parseAckSuccess` & `LiveViewModel.onCommandReply`):**
   - Live TNP camera «Спальня» replies to `4897` (IR) and `4869` (Status LED) with a 344-byte `SMsgAVIoctrlDeviceInfoResp` (`4898`/`4877`) whose first 4 bytes are non-zero `hardware_version`.
   - Updated `parseAckSuccess` to accept `payload.size >= 52 && parseDevInfoControlState(payload) != null` and sync `irMode`/`statusLedEnabled` in `LiveViewModel`, with unit tests in `CameraControlCodecTest.kt` and `LiveViewModelTest.kt`.

---

## 3. Mi 9 UAT Drills (`CTRL-03` .. `CTRL-06`)

### Drill 1 — `CTRL-03`: PTZ Joystick Overlay & Non-PTZ Capability Gating
- **Status:** `[x] PASS`
- **Observed:**
  - On «Спальня» (`model = "5"`, `ptzSupported = true`, TNP LAN), `PtzJoystickOverlay` rendered in the bottom-left overlay above the bottom bar.
  - Dragging joystick right/left sent `IOCTRL 16402` (`bytes=8`, `[LiveView][ctrl][BLOCK_PTZ_MOVE] dir=RIGHT/LEFT sent=true`), visibly panning the camera between bookshelf and monitors.
  - Releasing finger immediately sent `IOCTRL 16403` (`bytes=4`, `[LiveView][ctrl][BLOCK_PTZ_STOP] sent=true`).

### Drill 2 — `CTRL-04`: IR Night-Vision 3-State Mode (`Авто` / `Вкл` / `Выкл`)
- **Status:** `[x] PASS`
- **Observed:**
  - Tapping Settings gear opened `CameraSettingsSheet` (`ModalBottomSheet`) with `ИК-подсветка` (`Авто`, `Вкл`, `Выкл`).
  - Switching `Авто` -> `Вкл` -> `Авто` sent `IOCTRL 4897` (`bytes=32`, `[LiveView][ctrl][BLOCK_SET_IR_MODE] mode=ON/AUTO sent=true`) and received `4898` ack (`[LiveView][ctrl][BLOCK_CTRL_ACK] ioType=4898 ok=true`).

### Drill 3 — `CTRL-05`: Status LED Toggle (`Индикатор камеры`)
- **Status:** `[x] PASS`
- **Observed:**
  - Toggling `Индикатор камеры` OFF and back ON sent `IOCTRL 4869` (`bytes=4`, `[LiveView][ctrl][BLOCK_SET_STATUS_LED] enabled=false/true sent=true`) and received `4877` ack (`[LiveView][ctrl][BLOCK_CTRL_ACK] ioType=4877 ok=true`).

### Drill 4 — `CTRL-06`: In-Session P2P Channel & Logcat Redaction Audit
- **Status:** `[x] PASS`
- **Observed:**
  - All PTZ, IR, and Status LED commands executed over the active P2P session (`CommandLinkPort` -> `IOCTRL`); `YiCloudCommandApi.kt` (`v8/device/control`) is deleted (0 matches in `app/src/main/java/com/yicamalt`).
  - `diag_log.txt` audit confirmed value-free structured markers (`[LiveView][ctrl][BLOCK_*]`, `[P2P][tnp][BLOCK_SEND_IOCTRL] cam=1`) with **zero** raw `deviceId`, `uid`, `did`, `password`, or `token` values.
