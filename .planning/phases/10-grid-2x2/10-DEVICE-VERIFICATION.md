# Phase 10 Device Verification — Grid 2×2 (Xiaomi Mi 9)

**Date:** 2026-12-02  
**Device:** Xiaomi Mi 9 (Snapdragon 855, Android / MIUI)  
**Plan:** `10-03-PLAN.md` (Task 2 — Concurrent-session / VPU spike & Phase 10 UAT)  
**Status:** PENDING (ready for Mi 9 execution)

---

## 1. Build & Pre-Device Gate

- **JVM Test Suite (`:app:testDebugUnitTest`):** **87 suites, 1177 tests, 0 failures, 0 errors, 2 skipped** (`gradle-72648.log`, exit 0)
- **Debug APK (`:app:assembleDebug`):**
  - **Path:** `E:\Dev\YiCamAlt\app\build\outputs\apk\debug\app-debug.apk`
  - **Size:** `32000955` bytes (~30.52 MiB)
  - **SHA256:** `B3E0DD0F1EA7025A8ADBDC477E89800B08FBC4A23EC7AAF3AAC9A8194D6AB311`
  - **Vendor natives:** `OK (8 libs, manifest match)`

---

## 2. Mi 9 Concurrent-Session / VPU Spike & UAT Drills

### Pre-flight
1. Install `app/build/outputs/apk/debug/app-debug.apk` on Xiaomi Mi 9 (install from Downloads if MIUI blocks `adb install`).
2. Log in and navigate to the `Камеры` tab.
3. Tap the Grid icon (`Сетка 2×2`) in the `TopAppBar`.
4. Capture logcat after running the drills:
   ```powershell
   adb logcat -d | Select-String "BLOCK_PROBE_CAPS|Grid|BLOCK_HANDOFF_DRAIN"
   ```

---

### Drill 1 — Hardware Caps Probe (`DeviceCapsProbe` / Snapdragon 855)
- **Objective:** Observe `MediaCodecList` H.264 `maxSupportedInstances` and resulting `GridCaps` on Snapdragon 855.
- **Expected:** `[Grid][caps][BLOCK_PROBE_CAPS]` logs `maxTiles` (`1..4`) and `forceSd` (`true` when `maxTiles >= 2`), with zero secrets/serials.
- **Status:** `[ ] PENDING`
- **Observed `maxTiles` / `forceSd` / `reason`:** _TBD_

---

### Drill 2 — `GRID-01`: 2×2 Live Streaming & Muted Default
- **Objective:** Verify 2+ cameras stream simultaneously in the 2×2 grid and all tiles start muted by default.
- **Steps:**
  1. Open `Сетка 2×2` from `Камеры`.
  2. Observe video rendering in multiple `TextureView` tiles (`Column` + `Row` 2×2 layout).
  3. Confirm all tile speaker icons show muted state and no audio plays initially.
- **Expected:** Concurrent live video renders cleanly in 2×2 tiles; all tiles start muted.
- **Status:** `[ ] PENDING`
- **Observed:** _TBD_

---

### Drill 3 — `GRID-02`: Single Active Audio Tile & Degradation Banner
- **Objective:** Verify single-active-audio mutex and degradation banner behavior.
- **Steps:**
  1. Tap unmute on Tile 1 -> verify audio plays from Tile 1.
  2. Tap unmute on Tile 2 -> verify Tile 1 mutes immediately and audio switches to Tile 2.
  3. Check degradation banner visibility when `forceSd == true` (`"Сетка работает в SD-режиме для стабильности"`) or `maxTiles < cameras.size` (`"Устройство поддерживает до X из Y камер одновременно"`).
- **Expected:** At most one tile plays audio at any time; degradation banner matches `GridCaps`.
- **Status:** `[ ] PENDING`
- **Observed:** _TBD_

---

### Drill 4 — Concurrent P2P (`TNP + TUTK`), `IOTYPE_WATCH_COUNT` & VPU Stability
- **Objective:** Verify concurrent TNP + TUTK P2P sessions and multiple hardware H.264 decoders remain stable on Mi 9.
- **Steps:**
  1. Keep 2+ cameras (TNP + TUTK) streaming concurrently in the grid for 1–2 minutes.
  2. Inspect logcat for `CODE_KICK_MAX_SESSION` (`-3101`), `IOTYPE_WATCH_COUNT`, or `DecoderStatus.Failed` / `BLOCK_GRID_DECODER_FAIL`.
- **Expected:** TNP + TUTK concurrent sessions stay stable without kick loops or VPU decoder failures (or if a tile fails, only that tile degrades without crashing others).
- **Status:** `[ ] PENDING`
- **Observed:** _TBD_

---

### Drill 5 — Fullscreen Handoff (`GridScreen` -> `LiveViewScreen` -> Back)
- **Objective:** Verify `prepareHandoff()` drains all grid P2P links and releases decoders before opening `LiveViewScreen`.
- **Steps:**
  1. Tap any streaming tile in the 2×2 grid.
  2. Verify `LiveViewScreen` opens cleanly for that camera without `ALREADY_OPEN` or decoder contention errors.
  3. Press Back -> verify return to `Камеры` tab cleanly without orphaned background streams.
- **Expected:** `[Grid][handoff][BLOCK_HANDOFF_DRAIN]` completes cleanly; `LiveViewScreen` streams normally; Back returns cleanly to camera list.
- **Status:** `[ ] PENDING`
- **Observed:** _TBD_
