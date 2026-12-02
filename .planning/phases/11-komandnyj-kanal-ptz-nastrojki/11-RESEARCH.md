# Phase 11: Командный канал (RE) + PTZ и настройки камеры - Research

**Researched:** 2026-12-02
**Domain:** Yi Home / Yi Dome P2P IOCTRL & Cloud Command Channel Reverse Engineering, PTZ Joystick Overlay, IR Night Vision & Status LED Settings
**Confidence:** MEDIUM (codebase plumbing & RE toolchain HIGH; wire IOCTRL IDs/payloads & cloud command endpoint UNKNOWN until live/DEX capture)

---

## Phase Requirements

| ID | Description | Research Support |
|----|-------------|------------------|
| **CTRL-03** | User can pan/tilt a PTZ-capable camera with a tap-hold-move joystick overlay on live view; releasing the joystick stops the movement. Joystick скрыт для камер без PTZ | `LiveViewScreen` (`BLOCK_OVERLAYS` / `BLOCK_GESTURES`), `PtzNormalizer` / `PtzController`, capability detection from `/v5/devices/list` or IOCTRL `817` + `CameraEntity` |
| **CTRL-04** | User can switch IR night-vision mode (`auto` / `on` / `off`) from the live-view settings sheet | `LiveViewScreen` settings `ModalBottomSheet` + `LiveSessionSupervisor` command port (`sendIoCtrl` / `ioCtrlReplies`) + captured IR IOCTRL/cloud endpoint |
| **CTRL-05** | User can toggle the camera status LED from the live-view settings sheet | `LiveViewScreen` settings `ModalBottomSheet` + `LiveSessionSupervisor` command port + captured LED IOCTRL/cloud endpoint |
| **CTRL-06** | Команды PTZ/IR/LED идут по захваченному реальному каналу (in-session IOCTRL при подключении; захваченный cloud-эндпоинт удалённо). Временный эндпоинт `POST v8/device/control` подтверждается захватом или удаляется | Audit of `YiCloudCommandApi.kt`, `CameraCommandService.kt`, `CameraModule.kt`; dual-path routing (in-session `CameraLink.sendIoCtrl` when `Live`, captured cloud endpoint or explicit error/removal of `v8/device/control` if absent) |
| **Cross-phase (Phase 12)** | Capture talk-back speaker-start IOCTRL / handshake metadata & outgoing audio codec per transport (TNP/TUTK) during Phase 11 RE session | Included in Step-by-Step RE Capture Protocol (Section 4) so Phase 12 consumes it without duplicating RE setup |

---

## Summary

YiCamAlt already has a complete, production-tested in-session IOCTRL transport in `M-STREAM-CORE`, `M-TNP-LINK`, `M-TUTK-LINK`, and `M-LIVE-SESSION`. Both `TnpCameraLink` (big-endian) and `TutkCameraLink` (little-endian) implement non-blocking `sendIoCtrl(type, payload)` via their single writer queues (`txQueue`) and emit all non-consumed replies on `ioCtrlReplies: SharedFlow<LinkIoCtrlReply>`, which `LiveSessionSupervisor` already forwards to `supervisor.ioCtrlReplies`.

By contrast, the existing `M-CAMERA-CMD` module (`YiCloudCommandApi.kt`, `CameraCommandService.kt`, `CommandModels.kt`, `CameraModule.kt`) is an **unused provisional stub** from Phase 1/2 that hardcodes an unconfirmed `@POST("v8/device/control")` endpoint and has **zero callers** in `app/src/main/`. Furthermore, `CameraEntity` and `DeviceRecordParser` do not yet store a PTZ capability flag, and `CameraCommandService.supportsPtz(model)` relies on a fragile substring heuristic (`"dome"`, `"360"`, `"ptz"`).

**Primary recommendation:** Structure Phase 11 into a **mandatory Wave 0 RE Capture & Verification gate** (selective DEX/jadx extraction from `_apk/extracted/base.apk` + mitmproxy/pcap verification on a physical device or VT-x-enabled emulator) to lock exact PTZ, IR, LED, and talk-back IOCTRL IDs/payloads and confirm or delete `POST v8/device/control`, followed by Wave 1 (protocol codec, capability model, `LiveSessionSupervisor` command port, `CameraCommandService` update/cleanup) and Wave 2 (`PtzJoystickOverlay` + `CameraSettingsSheet` in `LiveViewScreen`).

---

## Architectural Responsibility Map

| Capability | Primary Tier | Secondary Tier | Rationale |
|------------|-------------|----------------|-----------|
| PTZ / IR / LED wire encoding & reply parsing | Core Protocol (`M-STREAM-CORE` / `M-CAMERA-CMD`) | P2P Links (`M-TNP-LINK`, `M-TUTK-LINK`) | Pure byte-order-aware codecs (`bigEndian` for TNP, little-endian for TUTK); links only queue/forward `ByteArray`s |
| In-session command dispatch & state sync | Session Owner (`M-LIVE-SESSION`) | `M-CAMERA-CMD` | `LiveSessionSupervisor` owns the active `CameraLink` and `ioCtrlReplies`; exposes a `CommandPort` analogous to `SupervisorArchivePort` |
| Remote / offline cloud command fallback (if any) | Cloud Data (`M-CAMERA-CMD` / `M-HTTP`) | — | Only if RE capture confirms a cloud HTTP endpoint; otherwise `POST v8/device/control` is deleted per CTRL-06 |
| PTZ capability detection | Camera Registry (`M-CAMERA-LIST` + `M-LOCAL-DB`) | `M-LIVE-SESSION` (IOCTRL `817` / `LinkCapabilities`) | Static/device-list capability from `/v5/devices/list` (`CameraEntity`), optionally refined by live `817` `DEVICE_INFO_RESP` |
| Joystick overlay & Settings bottom sheet | UI (`M-UI-LIVEVIEW`) | — | `LiveViewScreen` renders joystick (only when `ptzSupported`) and settings sheet; `LiveViewModel` throttles PTZ drag events and dispatches commands |

---

## 1. Current Codebase Audit

### 1.1 `M-CAMERA-CMD` (Provisional Stub & `v8/device/control`)

All findings below are `[VERIFIED]` from reading the source files in this session:

- **`app/src/main/java/com/yicamalt/camera/YiCloudCommandApi.kt:30-33`** `[VERIFIED: app/src/main/java/com/yicamalt/camera/YiCloudCommandApi.kt:30-33]`:
  ```kotlin
  interface YiCloudCommandApi {
      @POST("v8/device/control")
      suspend fun control(@Body payload: CommandPayload): CommandEnvelope
  }
  ```
  - Provisional endpoint `@POST("v8/device/control")` with `CommandEnvelope.code == "20000"` ack check.
  - Note in `docs/reference/yi-cloud-endpoints.md` (static DEX string-pool scan of `_apk/extracted/base.apk`, 210 paths): `/v8/device/control` was **not** listed among the recovered paths.
- **`app/src/main/java/com/yicamalt/camera/CameraCommandService.kt:62-115`** `[VERIFIED: app/src/main/java/com/yicamalt/camera/CameraCommandService.kt:62-115]`:
  - Constructor: `CameraCommandService(cameraDao: CameraDao, transport: CommandTransport)`.
  - Methods: `sendPTZ(deviceId, joystickDx, joystickDy)`, `toggleIR(deviceId, on: Boolean)`, `toggleSound(deviceId, on: Boolean)`, `capturePhoto(deviceId)`, `setRecordingMode(deviceId, on: Boolean)`.
  - **Gaps vs Phase 11 requirements:**
    - `toggleIR` takes `on: Boolean`, whereas **CTRL-04** requires 3 states: `auto` / `on` / `off`.
    - No status LED method (**CTRL-05**).
    - No `stopPTZ` method (**CTRL-03** requires releasing joystick stops movement).
    - `supportsPtz(model)` (`CameraCommandService.kt:113-114`): `model.contains("dome", ignoreCase = true) || model.contains("360", ignoreCase = true) || model.contains("ptz", ignoreCase = true)`.
  - **Callers:** `rg` across `app/` confirms **zero** callers in `app/src/main/`; only `CameraModule.kt` provides it via Hilt and `app/src/test/java/com/yicamalt/camera/CameraCommandModuleTest.kt` tests it with `FakeTransport`.
- **`app/src/main/java/com/yicamalt/camera/CommandModels.kt:21-51`** `[VERIFIED: app/src/main/java/com/yicamalt/camera/CommandModels.kt:21-51]`:
  - `enum class CameraCommandType { PTZ, IR, SOUND, CAPTURE, RECORDING_MODE }`
  - `object PtzNormalizer` maps `joystickDx`/`joystickDy` in `[-1f, 1f]` to degrees `[-90, 90]`.

### 1.2 In-Session IOCTRL Plumbing

- **`CameraLink` (`app/src/main/java/com/yicamalt/stream/CameraLink.kt:85, 106-120`)** `[VERIFIED: app/src/main/java/com/yicamalt/stream/CameraLink.kt:85,106-120]`:
  - `data class LinkCapabilities(val resolutionSwitch: Boolean? = null)`
  - `fun sendIoCtrl(type: Int, payload: ByteArray): Boolean = false`
  - `val ioCtrlReplies: SharedFlow<LinkIoCtrlReply> get() = LinkIoCtrlReply.NONE`
  - `fun nextUseCount(): Int? = null`
  - `val transportBigEndian: Boolean get() = true`
- **`TnpCameraLink` (`app/src/main/java/com/yicamalt/p2p/tnp/TnpCameraLink.kt:263-279, 540-549`)** `[VERIFIED: app/src/main/java/com/yicamalt/p2p/tnp/TnpCameraLink.kt:263-279,540-549]`:
  - `sendIoCtrl(type, payload)` checks `canSend()` (Connected/Streaming, `burstQueued`, not closing) and offers `TxItem(buildCommand(type, payload))` to `txQueue` without blocking.
  - All `authResult == 0` ch0 replies except `SET_RESOLUTION_RESP` (`4882`) and `KICK` (`9033`) are emitted to `_ioCtrlReplies` (`MutableSharedFlow`, buffer 16, drop-oldest).
- **`TutkCameraLink` (`app/src/main/java/com/yicamalt/p2p/tutk/TutkCameraLink.kt:230-240, 460-469`)** `[VERIFIED: app/src/main/java/com/yicamalt/p2p/tutk/TutkCameraLink.kt:230-240,460-469]`:
  - `sendIoCtrl(type, payload)` checks `txRunning.get() && !stopping && !closing.get()` and offers `TxCmd(type, payload.copyOf())` to `txQueue`.
  - `ioCtrlLoop()` emits all replies except `SET_RESOLUTION_RESP` (`4882`) to `_ioCtrlReplies`.
- **`LiveSessionSupervisor` (`app/src/main/java/com/yicamalt/live/LiveSessionSupervisor.kt:133-134, 281-284, 553`)** `[VERIFIED: app/src/main/java/com/yicamalt/live/LiveSessionSupervisor.kt:133-134,281-284,553]`:
  - Collects `link.ioCtrlReplies` into `_replies` (`ioCtrlReplies: SharedFlow<LinkIoCtrlReply>`).
  - Exposes `internal fun liveLinkOrNull(): CameraLink? = liveLink` and `fun archivePort(transport: TransportType, encrypted: Boolean): ArchiveLinkPort`.
  - `SupervisorArchivePort` (`app/src/main/java/com/yicamalt/live/SupervisorArchivePort.kt:33-57`) is the exact pattern to mirror for a `CommandLinkPort` (delegating `sendIoCtrl`, `ioCtrlReplies`, `nextUseCount`, `bigEndian`, `isLive`).
- **`IoCtrlMessages` (`app/src/main/java/com/yicamalt/stream/IoCtrlMessages.kt:36-46`)** `[VERIFIED: app/src/main/java/com/yicamalt/stream/IoCtrlMessages.kt:36-46]`:
  - Known constants: `SET_RESOLUTION = 4881`, `SET_RESOLUTION_RESP = 4882`, `START_REALTIME = 9029`, `AUDIO_START = 768`, `AUDIO_STOP = 769`, `STOP = 767`, `KICK = 9033`, `TUTK_START_ENC = 8190`, `TUTK_START_PLAIN = 511`.
- **`SdArchiveCodec` (`app/src/main/java/com/yicamalt/archive/SdArchiveCodec.kt:55-66`)** `[VERIFIED: app/src/main/java/com/yicamalt/archive/SdArchiveCodec.kt:55-66]`:
  - Known archive/info constants: `DEVICE_INFO_REQ = 816`, `DEVICE_INFO_RESP = 817`, `TNP_START_RECORD = 9030`, `TNP_LIST_EVENTS_REQ = 9031`, `TNP_LIST_EVENTS_RESP = 9032`, `TUTK_LIST_EVENTS_REQ = 792`, `TUTK_LIST_EVENTS_RESP = 793`, `RECORD_PLAYCONTROL = 794`, `RECORD_PLAYCONTROL2 = 12718`.

### 1.3 Camera Capabilities & Device List Parsing

- **`CameraEntity` (`app/src/main/java/com/yicamalt/database/CameraEntity.kt:28-38`)** `[VERIFIED: app/src/main/java/com/yicamalt/database/CameraEntity.kt:28-38]`:
  - Columns: `device_id`, `name`, `model`, `online`, `stream_url`, `last_seen`, `cached_at`, `transport`, `shared`.
  - Currently at Room schema v2 (`AppDatabase`). Adding a capability field (e.g., `ptz_supported: Boolean? = null` or bitmask) will require a Room migration (v2 -> v3 or current version -> +1).
- **`DeviceRecordParser` (`app/src/main/java/com/yicamalt/camera/DeviceRecordParser.kt:72-85`)** `[VERIFIED: app/src/main/java/com/yicamalt/camera/DeviceRecordParser.kt:72-85]`:
  - Parses `/v5/devices/list` keys: `uid`, `did`, `type`, `password`, `name`, `model`, `online`, `hasPincode`, `ipcParam` (`p2p_encrypt`, `wakeup`), `category`, `share`.
  - **Gap:** Does not yet extract PTZ capability from `ipcParam` or device-list fields (to be verified in RE).

### 1.4 Live View UI (`LiveViewScreen` & `LiveViewModel`)

- **`LiveViewScreen.kt:449-610`** `[VERIFIED: app/src/main/java/com/yicamalt/ui/live/LiveViewScreen.kt:449-610]`:
  - `Box` contains:
    1. `AndroidView(TextureView)` (`BLOCK_RENDER_VIDEO_SURFACE`)
    2. Gesture layer (`BLOCK_GESTURES`: `detectTransformGestures` + `detectTapGestures`)
    3. Overlay layer (`BLOCK_OVERLAYS`):
       - `TopStart` `Column`: status badge, debug line, archive label, `REC` indicator chip, saved-recording chip.
       - `Center`: Connect / Retry buttons.
       - `BottomCenter` `Row` (visible when `controlsVisible || !fullscreen`): Sound, Quality (`HD`/`SD`), Fullscreen Archive Pause/Live, `REC`, Snapshot, Fullscreen toggle.
  - **Integration points:**
    - Add a **Settings** `IconButton` (`Icons.Filled.Settings` / `Tune`) in the `BottomCenter` `Row` to open `CameraSettingsSheet` (`ModalBottomSheet`) with IR mode (`Auto` / `On` / `Off`) and Status LED toggle.
    - Add a **PTZ Joystick** overlay (`PtzJoystickOverlay`) inside `BLOCK_OVERLAYS` (e.g., `BottomStart` or `CenterEnd` above the bottom bar, visible only when `ui.ptzSupported && ui.isLive && !archive.inArchive`). Because `BLOCK_GESTURES` is a sibling `Box` *below* `BLOCK_OVERLAYS` in Z-order, a joystick `Box` with `.pointerInput(...)` in `BLOCK_OVERLAYS` will intercept touch events before `detectTransformGestures`, preventing accidental video pan/zoom while dragging the joystick.

---

## 2. Known vs Unknown Protocol Items

| Item | Status | Current Knowledge / What Must Be Captured |
|------|--------|-------------------------------------------|
| **In-session transport** | **KNOWN** `[VERIFIED]` | TNP = big-endian via `TnpCameraLink.sendIoCtrl`; TUTK = little-endian via `TutkCameraLink.sendIoCtrl`; replies arrive on `ioCtrlReplies`. |
| **PTZ IOCTRL ID & payload** | **UNKNOWN** `[ASSUMED]` | Need exact `IOTYPE` int(s) for TNP and TUTK (e.g., TUTK standard `IOTYPE_USER_IPCAM_PTZ_COMMAND = 0x1001` = 4097 vs Yi custom `90xx`/`48xx`), direction codes (`STOP=0`, `UP`, `DOWN`, `LEFT`, `RIGHT`, diagonals), speed/step byte, and whether `STOP` must be sent on finger release. |
| **IR Night-Vision IOCTRL (get/set)** | **UNKNOWN** `[ASSUMED]` | Need exact `IOTYPE` int(s) for setting and querying IR mode (`auto` / `on` / `off`) on TNP & TUTK, and whether `817` (`DEVICE_INFO_RESP`) or a dedicated `GET` IOCTRL returns current IR state. |
| **Status LED IOCTRL (get/set)** | **UNKNOWN** `[ASSUMED]` | Need exact `IOTYPE` int(s) for toggling and querying status LED (`on` / `off`) on TNP & TUTK. |
| **PTZ Capability Flag** | **UNKNOWN** `[ASSUMED]` | Need exact field in `/v5/devices/list` (`ipcParam` or root JSON) or `817` (`DEVICE_INFO_RESP`) or vendor model table that determines whether a camera supports PTZ. |
| **Cloud Command Endpoint (`CTRL-06`)** | **UNKNOWN** `[ASSUMED]` | Must confirm via DEX + mitmproxy whether Yi Home uses any cloud HTTP endpoint for PTZ/IR/LED (or remote settings), or if all three are purely P2P IOCTRL. If `POST v8/device/control` does not exist in `base.apk` / traffic, it **must be deleted**. |
| **Talk-back Metadata (Phase 12)** | **UNKNOWN** `[ASSUMED]` | Need speaker-start / speaker-stop IOCTRL IDs & payloads (`TNP` & `TUTK`) and outgoing audio codec/sample-rate/framing from DEX while inspecting the same IOCTRL class. |

---

## 3. Environment Availability (RE & Build Tools)

| Dependency | Required By | Available | Version / Path | Fallback / Notes |
|------------|------------|-----------|----------------|------------------|
| Vendor APK (Yi Home 6.9.8) | DEX RE & native `.so` extraction | **YES** | `_apk/extracted/base.apk` (+ splits) | Already on disk |
| `mitmproxy` (`mitmdump`) | HTTPS traffic capture | **YES** | `11.0.2` at `%USERPROFILE%\venvs\mitm\Scripts\mitmdump.exe` | Use Python 3.11; do not use system Python 3.14 |
| `adb` | Device/emulator control & logcat | **YES** | `37.0.0` at `%LOCALAPPDATA%\Android\Sdk\platform-tools\adb.exe` | Call by full path |
| Android Emulator (`yicap`) | Rooted AVD for system CA mitmproxy | **BLOCKED** | Emulator `37.1.11` | **VT-x / AMD SVM disabled in BIOS** (`PROJECT_STATUS.md §0.2`). Fallback: enable SVM in BIOS, OR use physical device + Wi-Fi proxy / `apk-mitm` / DEX static analysis |
| `jadx` / `jadx-cli` | Selective DEX decompilation | **NO** | Not on `PATH` | Install `jadx` release; note `PROJECT_STATUS.md` warns full-APK decompile hangs (85k classes) — use targeted class/package decompile or Python DEX string/xref scan |
| `apk-mitm` (Node.js) | Patching APK for user CA on unrooted phone | **NO** | Not checked / optional | Only needed if emulator stays blocked and HTTPS pinning blocks physical phone mitmproxy |
| `tools/gradle.ps1` | Building & running JVM tests | **YES** | Gradle 8.5 wrapper | Always invoke via `.\tools\gradle.ps1` |

---

## 4. Step-by-Step RE Capture Protocol (Wave 0)

Because `base.apk` has ~85,973 classes, **do not run full-APK `jadx` decompilation**. Instead, execute this targeted 2-stage protocol:

### Stage A: Targeted DEX / `jadx` Static Extraction (Offline, Fast)

1. **Locate IOCTRL & Command classes in `base.apk`:**
   - First, run a lightweight Python DEX string/class-name scan (extending `tools/apk_endpoints.py` or using `zipfile` + DEX string table) on `_apk/extracted/base.apk` (`classes*.dex`) for:
     - `AVIOCTRL`, `PTZ`, `ptz`, `IOTYPE_USER_IPCAM_PTZ`, `SET_IR`, `IR_LIGHT`, `LED`, `STATUS_LED`, `SPEAKERSTART`, `SPEAKERSTOP`, `TnpCamera`, `TutkCamera`.
     - Any cloud path containing `control`, `ptz`, `led`, `ir`, `setting`, `device/set`, `ipcParam`.
   - Use `jadx` (CLI) with `--no-res --threads-count 2` or GUI/single-class export **only on the matched classes** (e.g., `com.ants360.yicamera.*` camera/IOCTRL/PTZ/settings classes and `com.tutk.IOTC.AVIOCTRLDEFs`).
2. **Extract exact protocol tables:**
   - **PTZ:** IOCTRL type ID(s) for TNP & TUTK, struct/byte layout (direction, speed, step/continuous, `STOP` command on release).
   - **IR:** IOCTRL type ID(s) for get & set (`auto` / `on` / `off` enum values), plus check `817` (`DEVICE_INFO_RESP`) fields.
   - **LED:** IOCTRL type ID(s) for get & set (`on` / `off` enum values).
   - **PTZ Capability:** Exact field in `/v5/devices/list` (`ipcParam` JSON keys or device fields) or `817` response or model-prefix table.
   - **Cloud endpoints:** Confirm whether any HTTP endpoint exists for PTZ, IR, LED, or camera settings; confirm `POST v8/device/control` is absent.
   - **Phase 12 Talk-back (piggyback):** Extract `SPEAKERSTART` / `SPEAKERSTOP` IOCTRL IDs, payload bytes, and outgoing audio codec (G.726 / PCM / AAC, sample rate, channel count) for TNP and TUTK.

### Stage B: Live Verification (mitmproxy + Device/Emulator)

1. **HTTP/Cloud check (mitmproxy per `INSTRUCTIONS.md`):**
   - Start `mitmdump --listen-host 0.0.0.0 --listen-port 8080 --set block_global=false --save-stream-file captures\yi-home-phase11.flows`.
   - On Yi Home app (emulator with SVM enabled, or physical phone): open live view of PTZ camera (`Спальня` TNP and/or `YI Home Camera` TUTK), pan/tilt, toggle IR (`auto`/`on`/`off`), toggle status LED, and tap talk-back.
   - Inspect `captures\yi-home-phase11.flows` (never commit `captures/`): record any cloud HTTP calls triggered by PTZ/IR/LED, or confirm **zero** cloud HTTP calls (pure P2P IOCTRL).
2. **In-session IOCTRL verification:**
   - Verify the extracted IOCTRL IDs & payloads against real cameras on Xiaomi Mi 9 (either via `SdProbe`-style debug send or Phase 11 implementation).
3. **Document findings:**
   - Record the verified IOCTRL payload tables and cloud endpoint verdict in `docs/PROJECT_STATUS.md` (and `docs/reference/` if appropriate), redacting any device IDs/tokens.

---

## 5. Proposed Architecture

### 5.1 Protocol & Capability Layer (`M-STREAM-CORE`, `M-CAMERA-LIST`, `M-LOCAL-DB`)

- **`CameraCommandCodec` (or extension of `IoCtrlMessages` / new file in `com.yicamalt.camera` or `com.yicamalt.stream`):**
  - Pure, byte-order-aware (`bigEndian: Boolean`) builders & parsers for:
    - `ptzCommand(direction, speed, bigEndian)` / `ptzStop(bigEndian)` (exact layout from Wave 0)
    - `setIrMode(mode: IrMode, bigEndian)` / `getIrMode(...)` (`IrMode { AUTO, ON, OFF }`)
    - `setStatusLed(enabled: Boolean, bigEndian)` / `getStatusLed(...)`
  - **No** hardcoded provisional values before Wave 0 completes.
- **Capability Detection (`CameraEntity`, `DeviceRecordParser`, `LinkCapabilities`):**
  - Update `DeviceRecord` & `CameraEntity` (with Room migration) to persist `ptzSupported: Boolean` (or `Boolean?`) parsed from `/v5/devices/list` per Wave 0 findings, with model-name fallback only if the cloud field is absent.
  - Extend `LinkCapabilities` if `817` (`DEVICE_INFO_RESP`) or initial IOCTRL query also reports PTZ / IR / LED state.

### 5.2 Session Command Port (`M-LIVE-SESSION`)

- **`CommandLinkPort` + `SupervisorCommandPort` (mirroring `ArchiveLinkPort` / `SupervisorArchivePort`):**
  - Exposes `isLive(): Boolean`, `bigEndian: Boolean`, `sendIoCtrl(type, payload): Boolean`, `ioCtrlReplies: Flow<LinkIoCtrlReply>`, `nextUseCount(): Int?` on `LiveSessionSupervisor.commandPort(transport)`.
  - Keeps `LiveSessionSupervisor` decoupled from specific PTZ/IR/LED domain types while routing commands through the active `CameraLink`.

### 5.3 `M-CAMERA-CMD` & `v8/device/control` Resolution (`CTRL-06`)

- **If Wave 0 confirms NO cloud endpoint (pure IOCTRL):**
  - Delete `YiCloudCommandApi.kt`, `CommandTransportRetrofit`, `CommandPayload`, and the `provideYiCloudCommandApi` / `provideCommandTransport` bindings in `CameraModule.kt` (satisfying CTRL-06: *"Временный эндпоинт `POST v8/device/control` подтверждается захватом или удаляется"*).
  - Refactor `CameraCommandService` (or `CameraCommandController`) to dispatch via `CommandLinkPort` when in-session, returning a clear typed error (`NotConnected` / `UnsupportedModel`) if not connected.
- **If Wave 0 discovers a real cloud endpoint for remote IR/LED/PTZ:**
  - Replace `POST v8/device/control` in `YiCloudCommandApi.kt` with the exact captured endpoint, signing, and payload; route in-session via `CommandLinkPort` when `Live` and via cloud API when disconnected.

### 5.4 UI Layer (`M-UI-LIVEVIEW`)

- **`PtzController` / `LiveViewModel`:**
  - `onPtzDrag(dx: Float, dy: Float)`: maps normalized `(dx, dy)` to discrete direction/speed, **throttles** outgoing IOCTRLs (e.g., 100–150 ms interval or on direction change) so `txQueue` is never flooded during 60fps Compose pointer drags.
  - `onPtzRelease()`: immediately sends `PTZ_STOP` (canceling any pending throttle/repeat job so `STOP` is always the final command on the wire).
  - `setIrMode(mode: IrMode)` and `setStatusLed(enabled: Boolean)`: updates optimistic/confirmed UI state in `LiveViewUi` and dispatches via `CommandLinkPort` (or cloud fallback).
- **`LiveViewScreen.kt`:**
  - **`PtzJoystickOverlay`:** Rendered in `BLOCK_OVERLAYS` only when `ui.ptzSupported && ui.isLive && !archive.inArchive`. Uses `pointerInput(Unit)` with `detectDragGestures` (or `awaitPointerEventScope` for immediate press-and-hold + release/cancel handling) — sends direction on move/hold and `onPtzRelease()` on `onDragEnd` / `onDragCancel` / pointer up.
  - **`CameraSettingsSheet` (`ModalBottomSheet`):** Opened from a `Settings` (`Icons.Filled.Settings`) `IconButton` in the bottom-center overlay `Row`. Contains:
    - IR Night Vision segmented control / radio row: `Авто` / `Вкл` / `Выкл` (**CTRL-04**).
    - Status LED `Switch`: `Индикатор камеры` (**CTRL-05**).

---

## 6. Common Pitfalls

1. **Flooding `txQueue` on pointer drag:** Compose `detectDragGestures` fires on every frame (~16 ms). Sending an IOCTRL per drag event will saturate the P2P writer queue and cause multi-second PTZ lag after release. **Mitigation:** Throttle/quantize direction updates (e.g., 100–150 ms or direction-bucket change) and always send `PTZ_STOP` immediately on `up`/`cancel` outside the throttle.
2. **Gesture conflict with `ZoomMath`:** `LiveViewScreen` has `detectTransformGestures` on `BLOCK_GESTURES`. If the joystick is not placed in `BLOCK_OVERLAYS` above `BLOCK_GESTURES` with its own `pointerInput`, dragging the joystick will pan the video. **Mitigation:** Place `PtzJoystickOverlay` as a sibling *after* `BLOCK_GESTURES` inside the video `Box`.
3. **Byte-order mismatch (TNP vs TUTK):** TNP uses **big-endian**, TUTK uses **little-endian** (`IoCtrlMessages.setResolution` vs `SdArchiveCodec`). Sending wrong-endian PTZ/IR/LED payloads will silently fail or misbehave on one of the two transports. **Mitigation:** Parameterize every builder with `bigEndian: Boolean` and test both endiannesses in JVM unit tests.
4. **Full-APK `jadx` hang:** Running `jadx` on the entire 85,973-class `base.apk` hangs/aborts on this machine (`PROJECT_STATUS.md`). **Mitigation:** Scan DEX string pools with Python first, then decompile only targeted classes.
5. **Forgetting `PTZ_STOP` on lifecycle pause/disconnect:** If the user backgrounds the app or the link drops while holding the joystick, the camera could keep panning. **Mitigation:** Trigger `onPtzRelease()` on `DisposableEffect` dispose and `ON_STOP`.

---

## 7. Security Domain

- **Applicable ASVS Categories:**
  - **V5 Input Validation:** Validate and clamp joystick `(dx, dy)` in `[-1f, 1f]`; validate `IrMode` enum and `deviceId` before building IOCTRL byte arrays or cloud payloads.
  - **SEC-01 / Log Redaction:** Never log `device_id`, `did`, `uid`, `token`, or camera serial numbers in `[CameraCmd]` / `[LiveView]` / `[P2P]` logs. Log only command type, direction/mode, and boolean/status outcomes.
  - **SEC-03 / Git Hygiene:** Never commit `captures/*.flows`, `captures/*.pcap`, or extracted credentials to Git (`tools/git-hooks/pre-commit` enforces this).

---

## 8. Recommended Plan Breakdown & Verification Strategy

1. **Plan 11-01 (Wave 0 — RE Capture & Protocol Lock):**
   - Execute Stage A (targeted DEX/jadx scan of `_apk/extracted/base.apk`) + Stage B (mitmproxy/device verification).
   - Deliverable: Verified IOCTRL tables (PTZ, IR, LED, capability flag, + Phase 12 talk-back metadata) and `v8/device/control` verdict documented in `docs/PROJECT_STATUS.md`.
   - *Gate:* Hard stop until exact IOCTRL IDs, byte layouts, and cloud endpoint verdict are confirmed.
2. **Plan 11-02 (Wave 1 — Protocol Codec, Capabilities, Supervisor Port & `M-CAMERA-CMD` Cleanup):**
   - Implement `CameraCommandCodec` (TNP BE + TUTK LE), update `CameraEntity` + Room migration + `DeviceRecordParser` for PTZ capability, add `SupervisorCommandPort` to `LiveSessionSupervisor`, and update/delete `POST v8/device/control` per CTRL-06.
   - Unit tests: byte-exact TNP & TUTK payload tests, `CameraCommandService` / `LiveViewModel` dispatch tests, Room migration test, `RedactionScanner`.
3. **Plan 11-03 (Wave 2 — PTZ Joystick Overlay, Camera Settings Sheet & Device UAT):**
   - Implement `PtzJoystickOverlay` (hidden when `!ptzSupported`) and `CameraSettingsSheet` (IR `auto`/`on`/`off` + Status LED toggle) in `LiveViewScreen` + `LiveViewModel`.
   - Sync GRACE docs (`development-plan.xml`, `knowledge-graph.xml`, `verification-plan.xml`, `PROJECT_STATUS.md`).
   - Run `.\tools\gradle.ps1 :app:testDebugUnitTest :app:assembleDebug` + physical device UAT on Xiaomi Mi 9 (PTZ pan/tilt/stop, non-PTZ camera hides joystick, IR `auto`/`on`/`off`, Status LED toggle, log redaction sweep).

---

## Metadata

**Confidence breakdown:**
- Codebase & IOCTRL plumbing: **HIGH** (all files read and verified directly in session)
- RE toolchain & environment constraints: **HIGH** (verified against `INSTRUCTIONS.md`, `PROJECT_STATUS.md`, and local `_apk/` + `mitmdump` check)
- Wire IOCTRL IDs, payloads & cloud endpoint: **LOW / UNKNOWN** (pending Wave 0 capture by design)

**Research date:** 2026-12-02
**Valid until:** Until Wave 0 RE capture completes (Wave 1/2 plans depend on Wave 0 outputs).
