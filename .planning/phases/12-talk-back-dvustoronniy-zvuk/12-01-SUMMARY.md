---
phase: 12-talk-back-dvustoronniy-zvuk
plan: 01
subsystem: p2p-talkback
tags: [talkback, tnp, tutk, adts, aes-ecb, p2p]
requires:
  - M-STREAM-CORE
  - M-TNP-LINK
  - M-TUTK-LINK
  - M-LIVE-SESSION
provides:
  - TalkbackCodec (848/849 BE/LE, 7B ADTS, TNP ch=1 + AES-ECB, TUTK 16B SFrameInfo)
  - AVAPIs & TutkNative talk-back server JNI bindings (avServStart2, avServStop, avServExit, avSendAudioData)
  - TnpCameraLink & TutkCameraLink outgoing talk-back transport (tutk-<n>-txa in IO_THREADS)
  - TalkbackLinkPort & SupervisorTalkbackPort via LiveSessionSupervisor.talkbackPort(transport)
affects:
  - 12-02 (media-talkback AudioRecord + MediaCodec encoder)
  - 12-03 (LiveViewModel PTT half-duplex + LiveViewScreen UI)
tech-stack:
  added: []
  patterns:
    - "TNP ch=1 outgoing audio via TxItem(channel = TnpCodec.CH_AUDIO) on single txQueue writer"
    - "TUTK chIndex=4 outgoing audio on dedicated tutk-<n>-txa thread registered in IO_THREADS for reap"
key-files:
  created:
    - app/src/main/java/com/yicamalt/stream/TalkbackCodec.kt
    - app/src/test/java/com/yicamalt/stream/TalkbackCodecTest.kt
    - app/src/main/java/com/yicamalt/live/TalkbackLinkPort.kt
    - app/src/main/java/com/yicamalt/live/SupervisorTalkbackPort.kt
  modified:
    - app/src/main/java/com/tutk/IOTC/AVAPIs.java
    - app/src/main/java/com/yicamalt/p2p/tutk/TutkNative.kt
    - app/src/main/java/com/yicamalt/p2p/tutk/AndroidTutkNative.kt
    - app/src/main/java/com/yicamalt/stream/CameraLink.kt
    - app/src/main/java/com/yicamalt/p2p/tnp/TnpCameraLink.kt
    - app/src/main/java/com/yicamalt/p2p/tutk/TutkCameraLink.kt
    - app/src/main/java/com/yicamalt/live/LiveSessionSupervisor.kt
decisions:
  - "Reused TnpCameraLink.TxItem with channel parameter (default CH_COMMAND) so ch=1 audio shares the single p2p-<n>-tx writer without native race."
  - "TUTK avServStart2/avSendAudioData runs on dedicated tutk-<n>-txa thread with bounded ArrayBlockingQueue(64, drop-oldest) and IO_THREADS registration so tutk-<n>-tx never blocks."
metrics:
  duration: "~7 min"
  completed: "2026-12-03"
status: complete
commits: 2
plan_head_before: 6cf7c2bc4260da94d535a8f399e0298f2544d7ff
plan_head_after: e411ae10a5a1be7d111fd4cfc534272ab96bbfd8
actuals:
  tasks: 2
  commits: 2
---

# Phase 12 Plan 01: Talk-Back Protocol, Native Bindings & P2P Transport Summary

Byte-exact TNP/TUTK talk-back codec (`TalkbackCodec`), `libAVAPIs.so` server-channel JNI bindings, TNP ch=1 / TUTK `txa` outgoing audio transport, and `SupervisorTalkbackPort` implemented and unit-tested (`TB-01`).

## Accomplishments

1. **Task 1 — Protocol & Native Tracer (`4dcf8a9`):**
   - Implemented `TalkbackCodec.kt` (`com.yicamalt.stream`) with IOCTRL `848` (`SPEAKERSTART`, `talkMode = 1` BE/LE), `849` (`SPEAKERSTOP`, 8 zero bytes), `tutkAvStream(4)` (8-byte LE), 7-byte ADTS header wrapper (`16 kHz` mono AAC-LC), `buildAudioEncryptCipher(password)` (`ASCII(password + "0")`, 16/24/32-byte key gate with zero-fill), `encodeTnpAudioPacket` (`8B TNPHead` + `24B TNPFrameHead 0x8a` + `AES/ECB/NoPadding` on full 16-byte blocks for `headerVersion >= 2`), and `encodeTutkFrameInfo` (16-byte LE `SFrameInfo`).
   - Added `avServStart2`, `avServStop`, `avServExit`, and `avSendAudioData` native declarations to `AVAPIs.java` and `TutkNative` / `AndroidTutkNative` without touching any `.so` binaries or `app/vendor-natives.sha256`.
   - Created `TalkbackCodecTest.kt` (4 unit tests covering all 4 protocol vectors).

2. **Task 2 — Transport & Supervisor Port (`e411ae1`):**
   - Extended `CameraLink` with default `startTalk()`, `sendTalkAudio(adtsFrame, timestampMs)`, and `stopTalk()`.
   - Implemented TNP talk-back in `TnpCameraLink`: `startTalk()` queues `848` BE, `sendTalkAudio()` encodes and queues `TxItem(..., channel = TnpCodec.CH_AUDIO)` on `txQueue`, `stopTalk()` and `teardown()` clear `talkActive` and queue `849`.
   - Implemented TUTK talk-back in `TutkCameraLink`: registered `"txa"` in `IO_THREADS`, `startTalk()` queues `848` `avStream(4)` + `848` `speakerStart` LE and spawns `tutk-<n>-txa` (`avServStart2` with up to 3 retries + `ArrayBlockingQueue(64)` drain via `avSendAudioData`), `stopTalk()` drains and queues `849`, and `teardown()` / `releaseOnce()` unblock and stop via `avServExit(sid, 4)` + `avServStop(avSendIndex)`.
   - Created `TalkbackLinkPort` and `SupervisorTalkbackPort`, added `LiveSessionSupervisor.talkbackPort(transport)`, and ensured `stopTalk()` runs on link disconnect and supervisor `stop()`.

## Verification

- `powershell -NoProfile -Command ".\tools\gradle.ps1 :app:compileDebugKotlin :app:testDebugUnitTest --tests 'com.yicamalt.stream.TalkbackCodecTest'"` — **PASSED** (`4 tests, 0 failures, 0 skipped`).
- `git diff -- app/vendor-natives.sha256` — empty (no vendor binary edits).

## Deviations from Plan

None — plan executed as written.

## Known Stubs

None.

## Self-Check: PASSED

- All 4 created files and 7 modified files exist on disk.
- Task commits `4dcf8a9` and `e411ae1` exist on `master`.
