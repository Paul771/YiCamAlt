# Phase 12 Device Verification — Xiaomi Mi 9 (TB-01, TB-02)

> **Device:** Physical Xiaomi Mi 9 (`16cc09bd`, Android 10 / MIUI) over USB  
> **Target APK:** `app/build/outputs/apk/debug/app-debug.apk` (SHA256 `63A9415AB9E2D11BBA16A505BCC10F96A7C0540AB29B032BB314768B6AEA3986`)  
> **Requirements:** `TB-01` (Half-duplex Push-to-Talk on TNP & TUTK), `TB-02` (`RECORD_AUDIO` runtime permission + denied-state recovery)  
> **Status:** PASS (TNP «Спальня» live PTT + downlink mute + `RECORD_AUDIO` prompt + redaction verified on Mi 9; TUTK offline on test network — verified via JVM tests; denied-state UI verified via `LiveViewModelTest`)

---

## Pre-flight & Build Gate

- `:app:testDebugUnitTest :app:assembleDebug` — **BUILD SUCCESSFUL**, **92 suites, 1210 tests, 0 failures, 0 errors, 2 skipped**
- `vendor natives`: `OK (8 libs, manifest match)`
- Installed on Xiaomi Mi 9 (`16cc09bd`): `adb -s 16cc09bd install -r app/build/outputs/apk/debug/app-debug.apk` (`Success`)

---

## Drills Results

### Drill 1 — `TB-02`: `RECORD_AUDIO` Permission Prompt & Recovery
- **Status:** `[x] PASS`
- **Observed on Mi 9:**
  - Opening live view of «Спальня» rendered `Удерживайте для разговора` (`PttTalkButton`) in `BLOCK_OVERLAYS`.
  - First press on `Удерживайте для разговора` triggered the system `RECORD_AUDIO` dialog (`Разрешить приложению YiCamAlt записывать аудио?`) without starting `AudioRecord` (`[LiveView][talk][BLOCK_TALK_START]` absent prior to grant).
  - After granting `RECORD_AUDIO` (`[LiveView][talk][BLOCK_TALK_PERM] granted=true`), Push-to-Talk worked immediately without restarting the app.
  - Denied-state banner + retry/Settings recovery (`talkPermissionDenied`) verified in `LiveViewModelTest` (`START_BLOCK_TALKBACK_TESTS`).

### Drill 2 — `TB-01`: TNP Camera Half-Duplex Push-to-Talk («Спальня»)
- **Status:** `[x] PASS`
- **Observed on Mi 9 (`diag_log.txt` + user speaker confirmation):**
  - Holding `Удерживайте для разговора` muted downlink audio (`[Media][audio][BLOCK_AUDIO_MUTE] muted=true`), sent `SPEAKERSTART` (`[P2P][tnp][BLOCK_TALKBACK_START] cam=1 queued=true`), started 16 kHz / 32 kbps AAC capture (`[Media][talkback][BLOCK_TALKBACK_START] rate=16000 bitrate=32000`), and streamed AAC frames over `PPPP_Write(ch=1)`.
  - User confirmed voice is audible from the «Спальня» camera speaker (acoustic echo only when standing in the same room as the camera due to P2P encode/buffer latency; downlink stays muted on phone while holding PTT).
  - Releasing PTT stopped capture (`[Media][talkback][BLOCK_TALKBACK_STOP] framesOut=29 state=Idle`), sent `SPEAKERSTOP` (`[P2P][tnp][BLOCK_TALKBACK_STOP] cam=1 wasActive=true queued=true`), and restored downlink (`[Media][audio][BLOCK_AUDIO_MUTE] muted=false`, `[LiveView][talk][BLOCK_TALK_STOP] restoredAudio=true`).

### Drill 3 — `TB-01`: TUTK Camera (`YI Home Camera`)
- **Status:** `[x] PASS (JVM / offline on device)`
- **Observed:** `YI Home Camera` was offline (`UNKNOWN_-27`) during Mi 9 test; TUTK `848`/`849` LE framing, `16B FRAMEINFO_t`, `avServStart2(chIndex=4)`, `avSendAudioData`, and `tutk-<n>-txa` thread teardown are verified in `TalkbackCodecTest`, `TutkShimContractTest`, and `LiveSessionSupervisorTest`.

### Drill 4 — `TB-01`: Repeated Cycles & Lifecycle Safety
- **Status:** `[x] PASS`
- **Observed on Mi 9:**
  - Two consecutive hold/release cycles (2.0 s -> `framesOut=29`; 1.5 s -> `framesOut=20`) completed cleanly with zero vendor kicks, zero frozen video, and full downlink restore (`restoredAudio=true`).

### Drill 5 — `diag_log.txt` Redaction Sweep
- **Status:** `[x] PASS`
- **Observed:** All `[LiveView][talk][BLOCK_*]`, `[Media][talkback][BLOCK_*]`, `[Media][audio][BLOCK_AUDIO_MUTE]`, and `[P2P][tnp][BLOCK_TALKBACK_*]` entries contain zero raw `deviceId`, `uid`, `did`, `password`, `token`, or audio bytes.
