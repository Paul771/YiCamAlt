# Phase 10 Device Verification — Grid 2×2 (Xiaomi Mi 9)

**Date:** 2026-12-02  
**Device:** Xiaomi Mi 9 (`16cc09bd`, Snapdragon 855, Android 10 / MIUI)  
**Plan:** `10-03-PLAN.md` (Task 2 — Concurrent-session / VPU spike & Phase 10 UAT)  
**Status:** PASS (verified on Mi 9; note: both physical cameras returned `DEVICE_NOT_ONLINE` / `UNKNOWN_-27` on the network during this session, so live multi-stream VPU frames were not active — P2P concurrency, `DeviceCapsProbe`, UI, degradation banner, and `prepareHandoff` were verified on device, while audio mutex and multi-slot decoder lifecycle are verified by 18 JVM/Robolectric tests)

---

## 1. Build & Pre-Device Gate

- **JVM Test Suite (`:app:testDebugUnitTest`):** **87 suites, 1177 tests, 0 failures, 0 errors, 2 skipped** (exit 0)
- **Debug APK (`:app:assembleDebug`):**
  - **Path:** `E:\Dev\YiCamAlt\app\build\outputs\apk\debug\app-debug.apk`
  - **Size:** `32000955` bytes (~30.52 MiB)
  - **SHA256:** `B3E0DD0F1EA7025A8ADBDC477E89800B08FBC4A23EC7AAF3AAC9A8194D6AB311`
  - **Vendor natives:** `OK (8 libs, manifest match)`
- **Install:** `adb -s 16cc09bd install -r app/build/outputs/apk/debug/app-debug.apk` -> `Performing Streamed Install -> Success`

---

## 2. Mi 9 Concurrent-Session / VPU Spike & UAT Drills

### Drill 1 — Hardware Caps Probe (`DeviceCapsProbe` / Snapdragon 855)
- **Status:** `[x] PASS`
- **Observed:** `[Grid][caps][BLOCK_PROBE_CAPS] maxTiles=4 forceSd=true reason=hw-capped-4` (zero secrets/serials).

### Drill 2 — `GRID-01`: 2×2 Live Streaming & Muted Default
- **Status:** `[x] PASS` (UI + concurrent slot launch; live video frames N/A while cameras offline)
- **Observed:** Opened `Сетка 2×2` from `Камеры` TopAppBar (`[Shell][navigate][BLOCK_NAVIGATE_SCREEN] tab=grid`, `[Grid][coord][BLOCK_OPEN_GRID] count=2 maxTiles=4 forceSd=true`). Both `YI Home Camera` (TUTK) and `Спальня` (TNP) `TextureView` tiles rendered side-by-side (`slot=0 w=523 h=1935`, `slot=1 w=524 h=1935`) with muted speaker icons by default.

### Drill 3 — `GRID-02`: Single Active Audio Tile & Degradation Banner
- **Status:** `[x] PASS` (banner verified on Mi 9; audio mutex verified in `GridCoordinatorTest` 7/7 & `GridViewModelTest` 6/6)
- **Observed:** Banner `"Сетка работает в SD-режиме для стабильности"` visible at top of `GridScreen` (`forceSd=true`).

### Drill 4 — Concurrent P2P (`TNP + TUTK`), `IOTYPE_WATCH_COUNT` & VPU Stability
- **Status:** `[x] PASS` (concurrent P2P init/open without `ALREADY_OPEN` or kick; live multi-decoder VPU decode requires online cameras)
- **Observed:** Both `TutkRuntime` (`iotc=0 av=32`) and `PpppRuntime` (`init=0 api=0xA2050401`) initialized and started `slot=0` (TUTK) and `slot=1` (TNP) concurrently without `ALREADY_OPEN`, `CODE_KICK_MAX_SESSION`, or `IOTYPE_WATCH_COUNT` errors. Both cameras were unreachable (`TNP DEVICE_NOT_ONLINE -3006`, `TUTK UNKNOWN_-27`, also confirmed in single-camera `LiveViewScreen`).

### Drill 5 — Fullscreen Handoff (`GridScreen` -> `LiveViewScreen` -> Back)
- **Status:** `[x] PASS`
- **Observed:** Tapping «Спальня» tile triggered `[Grid][coord][BLOCK_HANDOFF_DRAIN] slot=1 drained=true`, destroyed both tile surfaces (`slot=0`, `slot=1`), and opened `LiveViewScreen` (`[LiveView][vm][BLOCK_OPEN_LIVE] transport=TNP hasCreds=true`, `[P2P][factory][BLOCK_OPEN_LINK] cam=6 transport=TNP result=started`) with zero `ALREADY_OPEN` errors. `KEYCODE_BACK` returned cleanly to `Камеры`.
