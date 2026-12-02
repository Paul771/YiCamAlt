---
phase: 11-komandnyj-kanal-ptz-nastrojki
plan: 02
subsystem: camera-command
tags: [ioctrl, tnp, tutk, ptz, ir, status-led, ctrl-06, room-v4, live-viewmodel]
requires:
  - 11-01 (11-CAPTURE-FINDINGS.md locked IOCTRL tables & CTRL-06 verdict)
provides:
  - CameraControlCodec (TNP BE / TUTK LE builders for PTZ 16402/16403, IR 4897, Status LED 4869, and 817 offsets 10 & 49 parser)
  - CommandLinkPort & SupervisorCommandPort wired into LiveSessionSupervisor.commandPort(transport)
  - ptzSupported persistence across DeviceRecordParser, CameraInfo, P2pCredentials, CameraEntity (YiDatabase v4), and LiveViewUi
  - CTRL-06 deletion of YiCloudCommandApi.kt (POST v8/device/control), CommandTransportRetrofit, CommandPayload, and DI bindings
  - LiveViewModel throttled onPtzDrag, guaranteed onPtzRelease() (including onStop/closeScreen), setIrMode, setStatusLed, and 817/4898/4877 sync
affects:
  - 11-03 (Compose PTZ joystick overlay, IR/LED settings sheet, GRACE XML sync, Mi 9 UAT)
tech-stack:
  added: []
  patterns:
    - Byte-order-aware IOCTRL framing (TNP Big-Endian vs TUTK Little-Endian) in CameraControlCodec
    - Narrow port delegation (CommandLinkPort / SupervisorCommandPort) mirroring ArchiveLinkPort
    - Leading-edge + direction-bucket PTZ drag throttling with out-of-throttle PTZ_STOP guarantee
key-files:
  created:
    - app/src/main/java/com/yicamalt/camera/CameraControlCodec.kt
    - app/src/main/java/com/yicamalt/live/CommandLinkPort.kt
    - app/src/main/java/com/yicamalt/live/SupervisorCommandPort.kt
    - app/src/test/java/com/yicamalt/camera/CameraControlCodecTest.kt
    - app/src/test/java/com/yicamalt/camera/CameraCommandCleanupTest.kt
    - .planning/phases/11-komandnyj-kanal-ptz-nastrojki/11-02-SUMMARY.md
  modified:
    - app/src/main/java/com/yicamalt/live/LiveSessionSupervisor.kt
    - app/src/main/java/com/yicamalt/ui/live/LiveViewModel.kt
    - app/src/main/java/com/yicamalt/camera/CameraInfo.kt
    - app/src/main/java/com/yicamalt/camera/DeviceRecordParser.kt
    - app/src/main/java/com/yicamalt/camera/P2pCredentials.kt
    - app/src/main/java/com/yicamalt/camera/P2pCredentialStore.kt
    - app/src/main/java/com/yicamalt/camera/CameraRegistry.kt
    - app/src/main/java/com/yicamalt/camera/CameraCommandService.kt
    - app/src/main/java/com/yicamalt/camera/CommandModels.kt
    - app/src/main/java/com/yicamalt/camera/CameraModule.kt
    - app/src/main/java/com/yicamalt/database/CameraEntity.kt
    - app/src/main/java/com/yicamalt/database/YiDatabase.kt
    - app/src/test/java/com/yicamalt/camera/CameraCommandModuleTest.kt
    - app/src/test/java/com/yicamalt/database/YiDatabaseTest.kt
    - app/src/test/java/com/yicamalt/ui/live/LiveViewModelTest.kt
  deleted:
    - app/src/main/java/com/yicamalt/camera/YiCloudCommandApi.kt
decisions:
  - Deleted YiCloudCommandApi.kt, CommandTransport, CommandTransportRetrofit, CommandPayload, and Retrofit command DI providers per 11-CAPTURE-FINDINGS.md CTRL-06 verdict; CameraCommandService now routes exclusively through CommandLinkPort + CameraControlCodec.
  - Propagated ptzSupported through P2pCredentials/EncryptedP2pCredentialStore as well as CameraInfo/CameraEntity (YiDatabase v4) so LiveViewModel reads ptzSupported on open() without adding a Room DAO dependency.
  - LiveViewModel passively observes 817 (DEVINFO_RESP) and 4898/4877 ack replies on CommandLinkPort.ioCtrlReplies rather than emitting an extra 816 on Streaming start, preserving ArchiveCoordinator IOCTRL sequencing.
status: complete
commits: 0
plan_head_before: e2647ee19ec1271116f6e42663501f88588e042c
plan_head_after: e2647ee19ec1271116f6e42663501f88588e042c
actuals:
  tasks: 3
  commits: 0
---

# Phase 11 Plan 02: Wave 1 Command Codec, Supervisor Port, Capability Persistence & CTRL-06 Cleanup Summary

Implemented the byte-exact TNP (big-endian) and TUTK (little-endian) IOCTRL command codec (`CameraControlCodec`), `CommandLinkPort` / `SupervisorCommandPort`, `ptzSupported` persistence (`DeviceRecordParser` -> `CameraEntity` v4 / `P2pCredentials` -> `LiveViewUi`), `CTRL-06` deletion of `YiCloudCommandApi.kt` (`v8/device/control`), and `LiveViewModel` PTZ/IR/Status-LED control logic with 175 passing JVM unit tests.

## What Was Built

1. **Task 1 (Tracer) — `CameraControlCodec`, `CommandLinkPort`, `SupervisorCommandPort`, and `LiveViewModel` PTZ move/stop**
   - Created `app/src/main/java/com/yicamalt/camera/CameraControlCodec.kt` with `IrMode` (`AUTO=1, OFF=2, ON=3`), `PtzDirection` (`STOP=0, UP=1..DOWN_RIGHT=8`), `IoCtrlFrame`, `DevInfoControlState`, clamped joystick direction mapping (`PTZ_DEADZONE = 0.2f`, NaN-safe), TNP BE / TUTK LE builders for PTZ move (`16402`), PTZ stop (`16403`), IR mode (`4897`, 32 B with 1970 GMT `STimeDay`), Status LED (`4869`, 4 B `0=ON, 1=OFF`), `817` DevInfo parser (offsets `10` & `49`), and `4898`/`4877` ack parser.
   - Created `CommandLinkPort.kt` and `SupervisorCommandPort.kt` in `com.yicamalt.live`, and added `commandPort(transport: TransportType)` to `LiveSessionSupervisor.kt`.
   - Wired `LiveViewModel.kt` with `onPtzDrag(dx, dy)` (120 ms throttle + immediate dispatch on direction-bucket change) and `onPtzRelease()` (cancels pending throttle job and immediately sends `16403` outside the throttle; also invoked from `onStop()` and `closeScreen()` when PTZ is active).
   - Created `CameraControlCodecTest.kt` (9 tests).

2. **Task 2 — `ptzSupported` Persistence, `CTRL-06` Cleanup, and IR/LED `LiveViewModel` Wiring**
   - Updated `DeviceRecordParser.kt`, `CameraInfo.kt`, `P2pCredentials.kt`, `P2pCredentialStore.kt`, `CameraRegistry.kt`, `CameraEntity.kt` (`ptz_supported: Boolean = false`), `YiDatabase.kt` (bumped to `version = 4`), and `YiDatabaseTest.kt` (`scenario_4` v4, `scenario_6` & `scenario_8` `ptz_supported`).
   - Enforced `CTRL-06`: deleted `YiCloudCommandApi.kt`, removed `CommandPayload` from `CommandModels.kt`, removed `provideYiCloudCommandApi` / `provideCommandTransport` from `CameraModule.kt`, and refactored `CameraCommandService.kt` to dispatch via `CommandLinkPort` + `CameraControlCodec` (returning `CameraCommandError.NotConnected` / `Unsupported`).
   - Added `ptzSupported`, `irMode`, `statusLedEnabled`, `settingsBusy`, `setIrMode(IrMode)`, `setStatusLed(Boolean)`, and `817`/`4898`/`4877` reply handling to `LiveViewModel.kt` with value-free `[LiveView][ctrl][BLOCK_*]` logs.

3. **Task 3 — JVM Unit Tests & Verification**
   - Created `CameraCommandCleanupTest.kt` (3 tests: classpath absence of deleted `CTRL-06` classes, `DeviceRecordParser` `move_control` + model fallback, TUTK LE & `NotConnected` routing).
   - Updated `CameraCommandModuleTest.kt` (9 tests over `FakeCommandPort`).
   - Extended `LiveViewModelTest.kt` with `START_BLOCK_CAMERA_CONTROL_TESTS` (4 new tests: `ptzSupported` gating, PTZ drag throttling & release `PTZ_STOP`, `onStop()` `PTZ_STOP`, IR/LED dispatch + `817`/ack sync + `RedactionScanner`).

## Deviations from Plan

- **Uncommitted working tree:** Changes were left uncommitted on `master` for the parent orchestrator to commit atomically per the subagent instruction ("commit atomically if git succeeds, or report for parent commit") and `master` branch commit guard.

## Verification

- `.\tools\gradle.ps1 :app:testDebugUnitTest --tests 'com.yicamalt.camera.*' --tests 'com.yicamalt.database.YiDatabaseTest' --tests 'com.yicamalt.ui.live.LiveViewModelTest'` — **PASSED** (`175` tests, `0` failures, `0` errors, `0` skipped):
  - `CameraCommandCleanupTest`: 3/3
  - `CameraCommandModuleTest`: 9/9
  - `CameraControlCodecTest`: 9/9
  - `CameraPasswordCipherTest`: 7/7
  - `CameraRegistryCredentialsTest`: 24/24
  - `CameraRegistryModuleTest`: 24/24
  - `DeviceRecordParserTest`: 14/14
  - `P2pCredentialStoreTest`: 10/10
  - `P2pCredentialsTest`: 11/11
  - `YiDatabaseTest`: 14/14
  - `LiveViewModelTest`: 50/50
- `rg -c "v8/device/control" app/src/main/java/com/yicamalt` — **0 matches** (exit code 1, empty output).

## Self-Check: PASSED

- All created/modified files exist on disk; `YiCloudCommandApi.kt` deleted.
- All 175 targeted unit tests passed after the final edit.
