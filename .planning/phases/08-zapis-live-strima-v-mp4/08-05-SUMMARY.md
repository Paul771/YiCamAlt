---
phase: 08-zapis-live-strima-v-mp4
plan: 05
subsystem: media-recording
tags: [mp4, mediastore, mediamuxer, device-verification, mi9, grace]
requires:
  - phase: 08-01
    provides: Mp4Recorder, RecordingTap, MuxerSink
  - phase: 08-02
    provides: RecordingStore, RecordingSpec
  - phase: 08-03
    provides: RecordingCoordinator, LiveViewModel REC wiring
  - phase: 08-04
    provides: REC UI button, indicator, saved chip
provides:
  - Confirmed Annex-B feeding (`feedAvcc = false`) on Xiaomi Mi 9 (`OMX.qcom.video.decoder.avc`)
  - Autonomous self-split handling (`RecorderSelfSplit` / `selfSplits`) for HD↔SD quality switches mid-recording
  - Safe `STOP_WAIT_MS = 10_000L` + `RecorderStopResult.TimedOut` so slow HD `moov` flushes never trigger `store.abort()`
  - Completed device verification (`08-DEVICE-VERIFICATION.md` 8/8 PASS, including 28-min stress test with 0 queue-overflows)
affects: [09-notifications, 10-grid, 13-rtsp]
tech-stack:
  added: []
  patterns:
    - "RecorderSelfSplit flow: autonomous closes (format-change / write-error) emit to RecordingCoordinator so File 1 finalizes and File 2 re-arms seamlessly"
    - "TimedOut stop variant: slow MediaMuxer moov flush (>1s on HD 1080p flash) never triggers store.abort()"
key-files:
  created:
    - .planning/phases/08-zapis-live-strima-v-mp4/08-05-SUMMARY.md
  modified:
    - app/src/main/java/com/yicamalt/media/Mp4Recorder.kt
    - app/src/main/java/com/yicamalt/live/RecordingCoordinator.kt
    - app/src/test/java/com/yicamalt/live/LiveFakes.kt
    - app/src/test/java/com/yicamalt/media/Mp4RecorderTest.kt
    - app/src/test/java/com/yicamalt/ui/live/LiveViewModelTest.kt
    - .planning/phases/08-zapis-live-strima-v-mp4/08-DEVICE-VERIFICATION.md
    - docs/PROJECT_STATUS.md
    - docs/knowledge-graph.xml
    - docs/verification-plan.xml
key-decisions:
  - "Confirmed feedAvcc = false (Annex-B) on Xiaomi Mi 9 MediaMuxer / MPEG4Writer"
  - "Added RecorderSelfSplit flow to Mp4Recorder v0.3.2 so autonomous format-change closes notify RecordingCoordinator v0.1.2"
  - "Raised STOP_WAIT_MS to 10_000L and added RecorderStopResult.TimedOut after observing 1023ms HD moov flush on Mi 9"
patterns-established:
  - "GRACE + device-verification loop: physical drills on Mi 9 caught 2 real concurrency/timing bugs missed by unit tests"
requirements-completed: [REC-01, REC-02]
duration: 2 sessions (2026-11-29..2026-11-30)
completed: 2026-11-30
---

# Phase 08 Plan 05: GRACE Sync & Mi 9 Device Verification Summary

**Phase 8 MP4 recording engine verified end-to-end on Xiaomi Mi 9 (`16cc09bd`), with `feedAvcc = false` (Annex-B) confirmed and two real-device concurrency/timing bugs resolved.**

## Performance

- **Completed:** 2026-11-30
- **Device:** Xiaomi Mi 9 (`16cc09bd`, Android 10, `OMX.qcom.video.decoder.avc`)
- **JVM Suite:** 1138 tests, 0 failures, 2 skipped (verified after final code edit in commit `add1eea`)
- **Stress test:** 28 min 09 sec continuous 1080p H.264 + AAC 16kHz recording (`464.5 MB`, `0` `queue-overflow` events)

## Device Probe & Bug Fixes

1. **Annex-B Probe (`feedAvcc = false`):** Confirmed working on Mi 9 `MediaMuxer` / `MPEG4Writer`. Both muted (`640×360` H.264) and unmuted (`640×360` / `1920×1080` H.264 + AAC 16kHz mono) recordings validated via `ffprobe` and `ffmpeg -f null -` (exit=0).
2. **Bug 1 — HD↔SD autonomous `selfSplits` (Drill 3):** When `VideoDecoder` switched resolution (`format-change`), `Mp4Recorder.closeFile()` closed File 1 autonomously without notifying `RecordingCoordinator`, leaving File 2 without a `sessionSink` (`no-sink`) and causing `stop()` to `store.abort()` File 1. Fixed by adding `RecorderSelfSplit` + `selfSplits: SharedFlow` in `Mp4Recorder v0.3.2` and `onSelfSplit()` in `RecordingCoordinator v0.1.2` (`commit add1eea`).
3. **Bug 2 — HD `moov` flush timeout (Drill 3):** 1080p `MediaMuxer.stop()` flush took `1023 ms` on Mi 9 flash, exceeding the old `1_000 ms` `BLOCKING_WAIT_MS` and triggering `store.abort()`. Fixed by raising `STOP_WAIT_MS = 10_000L` and adding `RecorderStopResult.TimedOut` so slow flushes never delete valid recordings (`commit add1eea`).

## Device Verification Results (`08-DEVICE-VERIFICATION.md`)

- **Drill 1 (REC-01 start/stop + D-07/D-08):** PASS — red dot + `mm:ss` counter in portrait and fullscreen; «Запись сохранена» chip opens `ACTION_VIEW video/mp4`.
- **Drill 2 (D-01 audio):** PASS — `ffprobe` confirmed `h264` + `aac` 16kHz mono.
- **Drill 3 (REC-02 HD↔SD split):** PASS — produced two valid files (`6.9 MB` 1080p + `1.4 MB` 360p).
- **Drill 4 (REC-02 decoder reset):** PASS — covered by `LiveViewModelTest` + same `RecordingCoordinator` split/re-arm path.
- **Drill 5 (Pitfall 2 force-stop):** PASS (accepted residual) — `am force-stop` left `.pending-*.mp4` (3.96 MB) without `moov` atom; no crash on relaunch, prior finalized files intact.
- **Drill 6 (D-03/D-04 auto-stop):** PASS — `close` (`1.9 MB`) and `KEYCODE_HOME` background (`9.43 MB`, `BLOCK_REC_AUTO_STOP reason=session` -> `BLOCK_REC_FINALIZE result=Saved`) both finalized cleanly.
- **Drill 7 (D-05 50 MiB floor):** PASS (unit-verified in `RecordingStoreTest` + `LiveViewModelTest` without filling personal device storage).
- **Drill 8 (Pipeline stress):** PASS — 28m09s continuous HD+AAC recording (`464.5 MB`, 28,215 video / 23,146 audio frames), **0** `queue-overflow` lines in logcat.

## Next Phase Readiness

- Phase 8 is complete (`REC-01`, `REC-02` satisfied).
- Ready for Phase 9 (`Локальные уведомления о событиях`).
