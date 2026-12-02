---
phase: 10-grid-2x2
plan: 01
subsystem: grid
tags: [grid, mediacodec, caps-probe, live-session, audio-mutex, handoff]
requires:
  - M-LIVE-SESSION
  - M-MEDIA-RENDER
  - M-MEDIA-AUDIO
  - M-UI-LIVEVIEW
provides:
  - M-GRID-CAPS (DeviceCapsProbe, GridCaps, CodecCapsSource, DeviceCapsModule)
  - M-GRID-COORD (GridCoordinator, GridSlotSnapshot, GridTileSlotState)
affects:
  - M-UI-GRID (Plan 10-02)
tech-stack:
  added: []
  patterns:
    - Hardware decoder concurrency probing via MediaCodecList.getMaxSupportedInstances() with conservative 1..4 clamping and fallback=2
    - Single-active-audio mutex (GridAudioSwitch) releasing previous LiveAudioOutput before allocating a new one
    - Clean fullscreen handoff drain awaiting terminal LinkState on target LiveSessionSupervisor
key-files:
  created:
    - app/src/main/java/com/yicamalt/media/DeviceCapsProbe.kt
    - app/src/main/java/com/yicamalt/grid/GridCoordinator.kt
    - app/src/test/java/com/yicamalt/media/DeviceCapsProbeTest.kt
    - app/src/test/java/com/yicamalt/grid/GridCoordinatorTest.kt
  modified:
    - app/src/main/java/com/yicamalt/live/LiveSessionSupervisor.kt
decisions:
  - Updated LiveSessionSupervisor.stop() to publish terminal target.state.value to _linkState after target.close(reason) completes on closer, so prepareHandoff() can reliably await currentLinkState reaching Closed/Idle/Failed.
  - Bound AndroidCodecCapsSource to CodecCapsSource in DeviceCapsModule (@SingletonComponent).
status: complete
---

# Phase 10 Plan 01: Hardware Caps Probe & GridCoordinator Summary

Implemented the multi-camera 2x2 grid session engine (`DeviceCapsProbe` + `GridCoordinator`) with hardware decoder concurrency budgeting, SD quality forcing, single-active-audio mutex, per-tile decoder failure degradation, background lifecycle handling, and clean fullscreen handoff link drain.

## What Was Built

1. **Hardware Decoder Concurrency Probe (`app/src/main/java/com/yicamalt/media/DeviceCapsProbe.kt`)**
   - `GridCaps(maxTiles, forceSd, reason)` and `CodecCapsSource` port.
   - `AndroidCodecCapsSource` querying `MediaCodecList(REGULAR_CODECS)` and `getCapabilitiesForType(mime).maxSupportedInstances` (with API 29+ `isHardwareAccelerated` check and software-decoder fallback to `1`).
   - `DeviceCapsProbe.probe()` clamping `maxTiles` to `1..4`, falling back to `maxTiles = 2, forceSd = true, reason = "fallback"` on `null` / `<= 0` / exception, and setting `forceSd = true` whenever `maxTiles >= 2`.
   - `DeviceCapsModule` Hilt `@Binds` binding `AndroidCodecCapsSource -> CodecCapsSource`.
   - Value-free structured log: `[Grid][caps][BLOCK_PROBE_CAPS]`.

2. **Multi-Camera Grid Coordinator (`app/src/main/java/com/yicamalt/grid/GridCoordinator.kt`)**
   - `open(cameras, scope)`: probes `DeviceCapsProbe`, opens up to `caps.maxTiles` distinct `LiveSessionSupervisor` slots with per-slot `LiveVideoOutput` and `QualityController` (`setManual(Quality.SD)` when `caps.forceSd`).
   - `toggleAudio(slotIndex)`: enforces at most one `LiveAudioOutput` across the grid via `GridAudioSwitch`, releasing any previously active `LiveAudioOutput` before allocating a new one via `env.audio()`.
   - Per-tile decoder failure isolation: observes `videoOutput.status` for `DecoderStatus.Failed` / `DecoderStatus.NoDecoder`, marking only the affected slot `decoderDegraded = true` (`GridTileSlotState.DECODER_FAILED`) without affecting other tiles.
   - Lifecycle: `onStop()` mutes & releases active audio and calls `supervisor.stop("background")` on all slots; `onStart()` calls `supervisor.onForeground()` on all slots; `closeAll()` idempotently tears down all slots and releases all outputs.
   - `prepareHandoff(slotIndex, timeoutMs)`: stops all slots, releases all outputs, and awaits terminal `LinkState` (`Closed` / `Idle` / `Failed`) on the target slot's `currentLinkState` bounded by `timeoutMs` (2500 ms default).
   - Value-free `GridSlotSnapshot` (no `deviceId` in snapshot or logs) and GRACE anchors (`MODULE_CONTRACT`, `MODULE_MAP`, `CHANGE_SUMMARY`, `START_CONTRACT:`, `START_BLOCK_*`).

## Deviations from Plan

### Auto-fixed Issues

**1. [Rule 1 - Bug] `LiveSessionSupervisor.stop()` did not update `currentLinkState` after `target.close()`**
- **Found during:** Task 2 (`prepareHandoff` terminal `LinkState` drain)
- **Issue:** `LiveSessionSupervisor.stop(reason)` cancelled `job` (which hosted `watch()`'s `link.state.collect` updating `_linkState`) before `closer.launch { target.close(reason) }` ran, leaving `currentLinkState` stuck at `LinkState.Streaming` instead of `LinkState.Closed`.
- **Fix:** Updated `LiveSessionSupervisor.stop()` in `app/src/main/java/com/yicamalt/live/LiveSessionSupervisor.kt` to await terminal `target.state` inside `closer.launch` and publish it to `_linkState` if the supervisor token is still current.
- **Files modified:** `app/src/main/java/com/yicamalt/live/LiveSessionSupervisor.kt`

## Verification & Test Counts

- `powershell -NoProfile -ExecutionPolicy Bypass -File tools/gradle.ps1 :app:testDebugUnitTest --tests "com.yicamalt.media.DeviceCapsProbeTest" --tests "com.yicamalt.grid.GridCoordinatorTest"`: **PASSED** (exit 0)
  - `DeviceCapsProbeTest`: **5 tests, 0 failures, 0 errors, 0 skipped**
  - `GridCoordinatorTest`: **7 tests, 0 failures, 0 errors, 0 skipped** (includes 20x start/stop soak test and `RedactionScanner` check against `LIVE_SECRETS` + synthetic camera IDs)
  - **Total:** **12 tests, 0 failures, 0 errors, 0 skipped**
- `powershell -NoProfile -ExecutionPolicy Bypass -File tools/gradle.ps1 :app:assembleDebug`: **PASSED** (exit 0, `vendor natives: OK (8 libs, manifest match)`)
- GRACE anchor count (`START_MODULE_CONTRACT|START_MODULE_MAP|START_CHANGE_SUMMARY|START_BLOCK_`) across `DeviceCapsProbe.kt` and `GridCoordinator.kt`: **13** (>= 8 required)

## Self-Check: PASSED
