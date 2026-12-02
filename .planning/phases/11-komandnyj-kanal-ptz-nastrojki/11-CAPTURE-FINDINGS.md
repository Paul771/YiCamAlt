# Phase 11 Wave 0 — Capture & RE Findings (`11-CAPTURE-FINDINGS.md`)

> **Status:** `CONFIRMED` (Stage A DEX-locked across all 11 DEX files; Stage B live mitmproxy capture skipped — PTZ/IR/LED are 100% P2P IOCTRL, live hardware verification deferred to Wave 2 `11-03` Mi 9 UAT)
> **Source (Stage A):** `_apk/extracted/base.apk` (Yi Home 6.9.8, `com.ants360.yicamera.international`) — read-only Python DEX bytecode & string-pool analysis (`classes.dex`..`classes10.dex`), `docs/reference/yi-cloud-endpoints.md`.
> **Security:** Zero device IDs, UIDs, DIDs, passwords, or session tokens included.

---

## 1. PTZ Control (`CTRL-03`)

| Operation | IOCTRL ID (Dec / Hex) | Status | Payload Size & Layout | Endianness |
|---|---|---|---|---|
| **PTZ Direction Move** (`IOTYPE_USER_PTZ_DIRECTION_CTRL`) | `16402` / `0x4012` | `CONFIRMED (DEX)` | **8 bytes** (`SMsgAVIoctrlPTZDireCTRL`):<br>`[0..3]` `i32 direction`<br>`[4..7]` `i32 speed` (official `DirectionCtrlFragment` / `PTZControlFragment` pass `0`) | TNP: **Big-Endian**<br>TUTK: **Little-Endian** |
| **PTZ Stop** (`IOTYPE_USER_PTZ_CTRL_STOP`) | `16403` / `0x4013` | `CONFIRMED (DEX)` | **4 bytes**: `0x00 0x00 0x00 0x00` (`new byte[4]`) | N/A (all zeros) |
| **PTZ Home** (`IOTYPE_USER_PTZ_HOME`) | `16404` / `0x4014` | `CONFIRMED (DEX)` | Reference only (not required for CTRL-03) | — |

### Direction Enum (`com.xiaoyi.camera.sdk.PanDirection`) — `CONFIRMED (DEX)`

| Enum Constant | Wire `direction` (`i32`) |
|---|---|
| `PTZ_DIRECTION_UP` | `1` |
| `PTZ_DIRECTION_DOWN` | `2` |
| `PTZ_DIRECTION_LEFT` | `3` |
| `PTZ_DIRECTION_RIGHT` | `4` |
| `PTZ_DIRECTION_LEFT_UP` | `5` |
| `PTZ_DIRECTION_LEFT_DOWN` | `6` |
| `PTZ_DIRECTION_RIGHT_UP` | `7` |
| `PTZ_DIRECTION_RIGHT_DOWN` | `8` |

**Status: `CONFIRMED` (DEX-locked; live physical PTZ verification deferred to `11-03` Mi 9 UAT):**
- Physical PTZ camera (TNP) verification of `16402` (`speed = 0`) smooth pan/tilt and `16403` immediate stop on release will be executed directly on the live camera in Wave 2 (`11-03`).

---

## 2. IR Night Vision (`CTRL-04`)

| Operation | IOCTRL ID (Dec / Hex) | Status | Payload Size & Layout | Endianness |
|---|---|---|---|---|
| **Set IR / Day-Night Mode** (`IOTYPE_USER_IPCAM_SET_DAYNIGHT_MODE`) | `4897` / `0x1321` | `CONFIRMED (DEX)` | **32 bytes** (`SMsAVIoctrlDayNightMode`):<br>`[0..3]` `i32 mode` (`1` = Auto, `2` = Off, `3` = On)<br>`[4..11]` `STimeDay day2night` (8 B, from `0L` GMT in `CameraCommandHelper.setDayNight`)<br>`[12..19]` `STimeDay night2day` (8 B, from `0L` GMT)<br>`[20..31]` `12` zero bytes (`placeholder[3]`) | TNP: **Big-Endian**<br>TUTK: **Little-Endian** |
| **Set IR Mode Response** (`IOTYPE_USER_IPCAM_SET_DAYNIGHT_MODE_RESP`) | `4898` / `0x1322` | `CONFIRMED (DEX)` | Standard ch0 IOCTRL reply (`authResult` + status) | Transport order |
| **Query Current IR Mode** (`IOTYPE_USER_IPCAM_DEVINFO_REQ` / `RESP`) | `816` (`0x330`) / `817` (`0x331`) | `CONFIRMED (DEX)` | `SMsgAVIoctrlDeviceInfoResp.day_night_mode` at **byte offset `10`** (both `hardware_version == 1` (`v1_day_night_mode`) and `hardware_version == 2` (`v2_day_night_mode`)) | Single byte (`u8`) |

### IR Mode Values (`CameraInfraredSettingActivity`) — `CONFIRMED (DEX)`

| UI Mode | Wire `mode` (`i32` / `u8`) |
|---|---|
| `AUTO` (`rlAutoSwithInfrared`) | `1` |
| `OFF` (`rlCloseInfrared`) | `2` |
| `ON` (`rlOpenInfrared`) | `3` |

**Status: `CONFIRMED` (DEX-locked; live hardware verification deferred to `11-03` Mi 9 UAT):**
- Live camera verification of `4897` with `day2night`/`night2day` from `0L` (1970-01-01 00:00:00 GMT) and `817` byte `[10]` readback will be executed in Wave 2 (`11-03`).

---

## 3. Status LED (`CTRL-05`)

| Operation | IOCTRL ID (Dec / Hex) | Status | Payload Size & Layout | Endianness |
|---|---|---|---|---|
| **Set Status LED** (`IOTYPE_USER_IPCAM_CLOSE_LIGHT_REQ`) | `4869` / `0x1305` | `CONFIRMED (DEX)` | **4 bytes** (`SMsgAVIoctrlDeviceSwitchReq`):<br>`[0..3]` `i32 close_light`:<br>• `0` = **LED ON** (`doOpenOrCloseLight(true)`)<br>• `1` = **LED OFF** (`doOpenOrCloseLight(false)`) | TNP: **Big-Endian**<br>TUTK: **Little-Endian** |
| **Set Status LED Response** (`IOTYPE_USER_IPCAM_CLOSE_LIGHT_RESP`) | `4877` / `0x130d` | `CONFIRMED (DEX)` | Standard ch0 IOCTRL reply (`authResult` + status) | Transport order |
| **Query Current Status LED** (`IOTYPE_USER_IPCAM_DEVINFO_RESP`) | `817` / `0x331` | `CONFIRMED (DEX)` | `SMsgAVIoctrlDeviceInfoResp.close_light` at **byte offset `49`**:<br>• `close_light != 1` (i.e. `0`) => **LED ON**<br>• `close_light == 1` => **LED OFF** | Single byte (`u8`) |

**Status: `CONFIRMED` (DEX-locked; live hardware verification deferred to `11-03` Mi 9 UAT):**
- Live physical LED toggle verification via `4869` (`0` = ON, `1` = OFF) and `817` byte `[49]` readback on TNP/TUTK cameras will be executed in Wave 2 (`11-03`).

---

## 4. PTZ Capability Detection (`CTRL-03`)

| Source | Findings | Status |
|---|---|---|
| `/v5/devices/list` (`ipcParam`) | `Lfa/u1.r2` parses `ipcParam` keys: `p2p_encrypt`, `mac`, `ip`, `rssi` (plus `wakeup` in `DeviceRecordParser`). **No PTZ capability key exists in `ipcParam`.** | `CONFIRMED (DEX)` |
| `DeviceInfo.isSupportMove_control()` | Checks `abilityMap.get("move_control").isSupport`. `abilityMap` is populated from the cloud model capability catalogue (`/v8/monitor/deviceModels`), not `/v5/devices/list`. | `CONFIRMED (DEX)` |
| IOCTRL `817` (`DEVICE_INFO_RESP`) | Contains `pizInfo` (`SMsgAVIoctrlPTZInfoResp` for cruise/motion-track state), not a standalone `ptzSupported` capability bit. | `CONFIRMED (DEX)` |

**Status: `CONFIRMED` (DEX-locked; live capability check deferred to `11-03` Mi 9 UAT):**
- `DeviceRecordParser` / `/v5/devices/list` does not carry a `move_control` flag in `ipcParam`; `abilityMap.get("move_control")` comes from `/v8/monitor/deviceModels`. Wave 1 (`11-02`) will use `/v8/monitor/deviceModels` and/or model-prefix capability detection, verified on live PTZ vs non-PTZ cameras in `11-03`.

---

## 5. Cloud Command Endpoint Verdict (`CTRL-06`)

- **DEX & `yi-cloud-endpoints.md` scan:** Zero occurrences of `v8/device/control` or `device/control` across all 11 DEX files in `_apk/extracted/base.apk` (`classes.dex`..`classes10.dex`) and the 210 recovered endpoint strings. **`CONFIRMED (DEX)`**
- **Command routing in official app:** `CameraSettingBaseActivity`, `CameraInfraredSettingActivity`, `DirectionCtrlFragment`, and `PTZControlFragment` all route PTZ, IR (`setDayNight`), and Status LED (`doOpenOrCloseLight`) exclusively through `CameraCommandHelper` -> `AntsCamera.sendP2PMessage` (P2P IOCTRL). **`CONFIRMED (DEX)`**
- **Final Verdict (`CONFIRMED` — DEX-locked):** PTZ, IR, and Status LED are 100% P2P IOCTRL (`CameraCommandHelper` -> `AntsCamera.sendP2PMessage`). `POST v8/device/control` has **0 occurrences** across all 11 DEX files and `docs/reference/yi-cloud-endpoints.md`, and is **locked for deletion** in Plan `11-02` (`CTRL-06`). Live camera verification in `11-03` Mi 9 UAT replaces redundant Stage B mitmproxy capture.

---

## 6. Phase 12 Talk-Back Metadata (Piggyback)

| Item | Value / Layout | Status |
|---|---|---|
| **Speaker Start** (`IOTYPE_USER_IPCAM_SPEAKERSTART`) | `848` (`0x350`) — **4 bytes**: `i32 talkMode` (BE for TNP, LE for TUTK) | `CONFIRMED (DEX)` |
| **Speaker Stop** (`IOTYPE_USER_IPCAM_SPEAKERSTOP`) | `849` (`0x351`) — **8 zero bytes** (`new byte[8]`) on TNP (`TnpCamera.stopSpeaking`); `TutkCamera.stopSpeaking` stops `threadRecordAudio` (and `Llj/k.b` sends `849`) | `CONFIRMED (DEX)` |
| **TNP Outgoing Audio Channel & Framing** | `PPPP_Write(sessionId, channel = 1, buf, len)`<br>Frame = `8-byte TNPHead` (`type = 2`, `len = dataLen + 24`) + `24-byte TNPFrameHead` (codec `138 = 0x8a` for AAC; G.726 for `yunyi.camera.v1`) + audio payload (encrypted via `AntsUtil.encryptAudioFrame` when encryption >= 2) | `CONFIRMED (DEX)` |
| **TUTK Outgoing Audio** | `ThreadRecordAudioAAC` / `ThreadRecordAudioAACAEC` for modern models (`h19`, `h20`, `h30`, `y19`, `y30`, `y31`, `yunyi.camera.htwo1`, `yunyi.camera.mj1`, `yunyi.camera.y20`, etc.); `ThreadRecordAudioG726` for legacy models | `CONFIRMED (DEX)` |

**Status: `CONFIRMED` (DEX-locked; live talk-back `talkMode` verification deferred to Phase 12):**
- Exact `talkMode` value (`0` vs `1` vs `2`) and whether `848` expects an IOCTRL reply will be verified during Phase 12 talk-back implementation/UAT.
