---
phase: 12-talk-back-dvustoronniy-zvuk
plan: 03
subsystem: ui-live-talkback
tags: [talkback, ptt, record_audio, compose, uat]
requires:
  - phase: 12-02
    provides: TalkbackAudioEngine, AacDecoder.setMuted, LiveAudioOutput.setMuted
provides:
  - RECORD_AUDIO manifest permission and LiveViewModel PTT state/lifecycle management
  - LiveViewScreen Push-to-Talk button and RECORD_AUDIO denied recovery UX
  - GRACE docs sync and Mi 9 UAT PASS for TB-01 and TB-02
affects: [phase-13-rtsp]
tech-stack:
  added: []
  patterns:
    - Half-duplex PTT with AudioTrack volume mute/unmute preserving manual mute state
    - PointerInput awaitEachGesture + DisposableEffect.onDispose + onStop/closeScreen/onCleared stopTalk cleanup
key-files:
  created:
    - .planning/phases/12-talk-back-dvustoronniy-zvuk/12-DEVICE-VERIFICATION.md
  modified:
    - app/src/main/AndroidManifest.xml
    - app/src/main/java/com/yicamalt/ui/live/LiveViewModel.kt
    - app/src/main/java/com/yicamalt/ui/live/LiveViewScreen.kt
    - app/src/test/java/com/yicamalt/ui/live/LiveViewModelTest.kt
    - app/src/test/java/com/yicamalt/p2p/tutk/TutkShimContractTest.kt
    - docs/development-plan.xml
    - docs/knowledge-graph.xml
    - docs/verification-plan.xml
    - docs/PROJECT_STATUS.md
key-decisions:
  - "Half-duplex downlink mute uses AudioTrack.setVolume(0f/1f) without tearing down AacDecoder"
  - "TutkShimContractTest updated with AVAPIs talk-back natives (avServStart2, avServStop, avServExit, avSendAudioData)"
requirements-completed: [TB-01, TB-02]
duration: ~30min
completed: 2026-12-03
---

# Phase 12 Plan 03: UI, RECORD_AUDIO UX, GRACE Sync & Mi 9 UAT Summary

**Completed Push-to-Talk UI, `RECORD_AUDIO` permission/recovery flow, GRACE documentation sync, and Xiaomi Mi 9 verification (`TB-01`, `TB-02`).**

## Accomplishments
- Added `RECORD_AUDIO` permission to `AndroidManifest.xml` and implemented `startTalk()`, `stopTalk()`, `onTalkPermissionResult()`, and `dismissTalkPermissionError()` in `LiveViewModel` with half-duplex downlink mute and lifecycle cleanup.
- Added Push-to-Talk mic pill in `LiveViewScreen` (`BLOCK_OVERLAYS`, `awaitEachGesture` + `DisposableEffect.onDispose`) and inline denied-permission recovery banner (`Повторить` / App Settings / `Закрыть`).
- Synced GRACE docs (`development-plan.xml`, `knowledge-graph.xml`, `verification-plan.xml`, `PROJECT_STATUS.md`) and verified **92 suites, 1210 tests, 0 failures, 2 skipped** + `:app:assembleDebug`.
- Verified `TB-01` and `TB-02` on Xiaomi Mi 9 (`16cc09bd`) with live TNP camera «Спальня» (`12-DEVICE-VERIFICATION.md`: `PASS`).

## Next Phase Readiness
- Phase 12 is complete; ready for **Phase 13 (`RTSP-источники`, `RTSP-01..04`)** (`/gsd-plan-phase 13`). Note: `YiDatabase` is currently `version = 4`, so `rtsp_sources` in Phase 13 will use non-destructive `Migration(4, 5)`.
