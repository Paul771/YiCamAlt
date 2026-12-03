---
phase: 11-komandnyj-kanal-ptz-nastrojki
plan: 03
subsystem: ui-live-control
tags: [ptz, ir, status-led, compose, uat]
requires:
  - phase: 11-02
    provides: CameraControlCodec, CommandLinkPort, ptzSupported DB v4, LiveViewModel PTZ/IR/LED
provides:
  - PtzJoystickOverlay and CameraSettingsSheet wired into LiveViewScreen
  - Numeric PTZ model ("5") detection and 344B DeviceInfoResp ack parsing
  - Mi 9 UAT PASS for CTRL-03..CTRL-06
affects: [phase-12-talk-back]
tech-stack:
  added: []
  patterns:
    - PointerInput drag joystick with guaranteed onRelease() stop on up/cancel/dispose
    - 344-byte SMsgAVIoctrlDeviceInfoResp ack parsing for TNP 4898/4877 replies
key-files:
  created:
    - app/src/main/java/com/yicamalt/ui/live/PtzJoystickOverlay.kt
    - app/src/main/java/com/yicamalt/ui/live/CameraSettingsSheet.kt
    - .planning/phases/11-komandnyj-kanal-ptz-nastrojki/11-DEVICE-VERIFICATION.md
  modified:
    - app/src/main/java/com/yicamalt/ui/live/LiveViewScreen.kt
    - app/src/main/java/com/yicamalt/ui/live/LiveViewModel.kt
    - app/src/main/java/com/yicamalt/camera/DeviceRecordParser.kt
    - app/src/main/java/com/yicamalt/camera/CameraControlCodec.kt
    - app/src/test/java/com/yicamalt/camera/CameraCommandCleanupTest.kt
    - app/src/test/java/com/yicamalt/camera/CameraControlCodecTest.kt
    - app/src/test/java/com/yicamalt/ui/live/LiveViewModelTest.kt
    - docs/development-plan.xml
    - docs/knowledge-graph.xml
    - docs/verification-plan.xml
    - docs/PROJECT_STATUS.md
key-decisions:
  - "Recognize numeric Yi Dome model ID \"5\" in DeviceRecordParser.supportsPtzModel()"
  - "Treat >=52-byte DeviceInfoResp payloads on 4898/4877 as valid acks and sync IR/LED state"
requirements-completed: [CTRL-03, CTRL-04, CTRL-05, CTRL-06]
duration: ~25min
completed: 2026-12-03
---

# Phase 11 Plan 03: UI, GRACE Sync & Xiaomi Mi 9 UAT Summary

**Completed `PtzJoystickOverlay`, `CameraSettingsSheet`, GRACE documentation sync, and live Xiaomi Mi 9 verification of PTZ, IR, Status LED, and P2P-only routing (`CTRL-03..CTRL-06`).**

## Accomplishments
- Implemented `PtzJoystickOverlay` (rendered when `ui.ptzSupported && ui.isLive && !archive.inArchive`) and `CameraSettingsSheet` (`ModalBottomSheet` for IR `Авто`/`Вкл`/`Выкл` and Status LED switch) in `LiveViewScreen`.
- Fixed two live-device issues discovered during Mi 9 UAT on TNP PTZ camera «Спальня»:
  1. Added numeric Yi Dome model ID `"5"` to `DeviceRecordParser.supportsPtzModel(model)`.
  2. Updated `CameraControlCodec.parseAckSuccess` and `LiveViewModel.onCommandReply` to accept 344-byte `SMsgAVIoctrlDeviceInfoResp` replies on `4898`/`4877` and sync updated IR/LED state.
- Verified full JVM test suite (**89 suites, 1192 tests, 0 failures, 2 skipped**) and `:app:assembleDebug`.
- Verified all 4 drills on Xiaomi Mi 9 (`16cc09bd`) against «Спальня» (`11-DEVICE-VERIFICATION.md`: `PASS`).

## Deviations from Plan
- Added numeric model ID `"5"` fallback and 344B `DeviceInfoResp` ack handling after live Mi 9 UAT surfaced both differences on TNP hardware.

## Next Phase Readiness
- Phase 11 is complete; Phase 12 (`Talk-back`) can consume the DEX-locked `848`/`849` and `PPPP_Write(ch=1)` framing findings from `11-CAPTURE-FINDINGS.md`.
