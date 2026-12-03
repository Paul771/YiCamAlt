---
phase: 12-talk-back-dvustoronniy-zvuk
plan: 02
subsystem: media-talkback
tags: [talkback, audiorecord, mediacodec, aac-lc, adts, audiotrack, mute, handlerthread]
requires:
  - M-STREAM-CORE (TalkbackCodec)
  - M-LIVE-SESSION (SupervisorTalkbackPort, LiveSessionSupervisor)
  - M-MEDIA-AUDIO (AacDecoder)
provides:
  - TalkbackAudioEngine on dedicated HandlerThread("media-talkback") with injectable test seams
  - AacDecoder.setMuted(Boolean) via AudioTrack.setVolume(0f/1f) without AudioTrack/MediaCodec teardown
  - LiveAudioOutput.setMuted(Boolean) & AacDecoderOutput delegation in LiveViewModel.kt
affects:
  - 12-03 (LiveViewModel PTT half-duplex state machine & Compose UI)
tech-stack:
  added: []
  patterns:
    - "media-talkback HandlerThread exclusively owns AudioRecord + MediaCodec encoder lifecycle with bounded <= 500 ms stop()"
    - "Half-duplex downlink mute via AudioTrack.setVolume(0f/1f) on media-audio thread without tearing down AudioTrack or MediaCodec"
key-files:
  created:
    - app/src/main/java/com/yicamalt/media/TalkbackAudioEngine.kt
    - app/src/test/java/com/yicamalt/media/TalkbackAudioEngineTest.kt
    - app/src/test/java/com/yicamalt/media/AacDecoderMuteTest.kt
  modified:
    - app/src/main/java/com/yicamalt/media/AacDecoder.kt
    - app/src/main/java/com/yicamalt/ui/live/LiveViewModel.kt
    - app/src/test/java/com/yicamalt/live/LiveFakes.kt
    - app/src/test/java/com/yicamalt/live/LiveSessionSupervisorTest.kt
decisions:
  - "TalkbackAudioEngine uses injectable TalkbackPoster, TalkbackCaptureSession, and TalkbackEncoderSession seams so lifecycle, ADTS wrapping, config-buffer skipping, and error release are verified on JVM without Robolectric."
  - "AacDecoder.setMuted(Boolean) uses trackVolumeSetter and optional audioPoster seam for deterministic JVM verification while preserving HandlerThread(\"media-audio\") ownership in production."
metrics:
  duration: "~6 min"
  completed: "2026-12-03"
status: complete
commits: 2
plan_head_before: 164c15672c85ed63251bbb38ab41237228edaf04
plan_head_after: ccbec3932e04fdefdb5337305f3ab94935e448e0
actuals:
  tasks: 2
  commits: 2
---

# Phase 12 Plan 02: TalkbackAudioEngine & Half-Duplex Downlink Mute Summary

`TalkbackAudioEngine` (`AudioRecord` 16 kHz mono + `MediaCodec` AAC-LC 32 kbps on `HandlerThread("media-talkback")`), `AacDecoder.setMuted` (`AudioTrack.setVolume(0f/1f)` without teardown), `LiveAudioOutput.setMuted`, and `LiveSessionSupervisorTest` talk-back + `RedactionScanner` coverage implemented and verified (`TB-01`).

## Accomplishments

1. **Task 1 — `TalkbackAudioEngine` on `media-talkback` `HandlerThread` (`84271d9`):**
   - Implemented `TalkbackAudioEngine.kt` (`com.yicamalt.media`) with `TalkbackEngineState` (`Idle`, `Active`, `Failed`), `TalkbackPoster` / `HandlerTalkbackPoster` (`HandlerThread("media-talkback")`), `TalkbackCaptureSession` / `AndroidTalkbackCaptureSession` (`AudioRecord` 16 kHz mono `PCM_16BIT`, 2048-byte chunks), and `TalkbackEncoderSession` / `AndroidTalkbackEncoderSession` (`MediaCodec` `audio/mp4a-latm`, `AACObjectLC`, `32_000` bps).
   - Skips `MediaCodec.BUFFER_FLAG_CODEC_CONFIG` (`csd-0`) buffers, wraps raw AAC access units via `TalkbackCodec.wrapAdts`, emits monotonically increasing `timestampMs`, and guarantees `runCatching` stop/release of capture + encoder on `stop()` (bounded `<= 500 ms` wait) and error paths.
   - Added `TalkbackAudioEngineTest` (4 tests, 0 failures) with `RedactionScanner` log hygiene check.

2. **Task 2 — Half-Duplex Downlink Mute & `LiveSessionSupervisorTest` Talk-Back (`ccbec39`):**
   - Added `AacDecoder.setMuted(Boolean)` (`@Volatile private var volumeMuted`, `trackVolumeSetter`, `[Media][audio][BLOCK_AUDIO_MUTE]`) updating `AudioTrack` volume (`0f`/`1f`) on the `media-audio` thread without releasing `AudioTrack` or `MediaCodec`, and applying `0f` if muted before `AudioTrack` creation.
   - Added `LiveAudioOutput.setMuted(muted: Boolean)` and `AacDecoderOutput.setMuted(muted: Boolean)` in `LiveViewModel.kt`.
   - Added `AacDecoderMuteTest` (3 tests, 0 failures) and extended `LiveFakes.kt` + `LiveSessionSupervisorTest` (3 new talk-back + `RedactionScanner` tests; 54 tests total in suite, 0 failures).

## Verification

- `.\tools\gradle.ps1 :app:testDebugUnitTest --tests 'com.yicamalt.media.TalkbackAudioEngineTest' --tests 'com.yicamalt.media.AacDecoderMuteTest' --tests 'com.yicamalt.live.LiveSessionSupervisorTest'`:
  - `TalkbackAudioEngineTest`: 4 tests, 0 failures, 0 errors, 0 skipped
  - `AacDecoderMuteTest`: 3 tests, 0 failures, 0 errors, 0 skipped
  - `LiveSessionSupervisorTest`: 54 tests, 0 failures, 0 errors, 0 skipped
  - Total: 61 tests, 0 failures, 0 errors, 0 skipped; `RedactionScanner` clean.

## Deviations from Plan

None - plan executed as written (added optional `audioPoster` + test-only `attachTrackForTest`/`isReleasedForTest` helpers on `AacDecoder` so `AacDecoderMuteTest` runs on pure JVM without Robolectric).

## Self-Check: PASSED

- All created/modified files exist on disk and are committed on `master` (`84271d9`, `ccbec39`).
