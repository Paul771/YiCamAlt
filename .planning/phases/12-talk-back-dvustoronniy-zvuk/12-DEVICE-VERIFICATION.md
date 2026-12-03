# Phase 12 Device Verification — Xiaomi Mi 9 (TB-01, TB-02)

> **Device:** Physical Xiaomi Mi 9 (Android 11 / MIUI) over USB
> **Target APK:** `app/build/outputs/apk/debug/app-debug.apk`
> **Requirements:** `TB-01` (Half-duplex Push-to-Talk on TNP & TUTK), `TB-02` (`RECORD_AUDIO` runtime permission + denied-state recovery)

---

## Pre-flight Setup

1. Install `app/build/outputs/apk/debug/app-debug.apk` on Xiaomi Mi 9.
2. Ensure `RECORD_AUDIO` permission is **not** pre-granted (fresh install or `adb shell pm revoke com.yicamalt android.permission.RECORD_AUDIO`).
3. Clear logcat before drills: `adb logcat -c`.

---

## Drills Checklist

### Drill 1 — `TB-02`: `RECORD_AUDIO` Permission Prompt & Denied Recovery

| Step | Action | Expected Result | Status |
|---|---|---|---|
| 1.1 | Open live view of a camera, wait for `Live` badge. Press the Push-to-Talk mic button for the first time. | System `RECORD_AUDIO` permission dialog appears; `AudioRecord` is NOT started (`[LiveView][talk][BLOCK_TALK_START]` absent). | PENDING |
| 1.2 | Tap **Deny** on the system dialog. | Inline denied banner appears in `BLOCK_OVERLAYS` explaining microphone access is required, with **"Повторить"** and **"Закрыть"** buttons. | PENDING |
| 1.3 | Tap **"Повторить"** (or deny twice to trigger **"Настройки"** -> `ACTION_APPLICATION_DETAILS_SETTINGS`), grant `RECORD_AUDIO`. | Banner dismisses (`talkPermissionDenied = false`) without restarting the app; next press-and-hold speaks immediately. | PENDING |

### Drill 2 — `TB-01`: TNP Camera Half-Duplex Push-to-Talk («Спальня»)

| Step | Action | Expected Result | Status |
|---|---|---|---|
| 2.1 | Unmute downlink audio on the TNP camera (`ui.muted == false`) and confirm camera audio is heard. | Downlink audio plays normally. | PENDING |
| 2.2 | Press and hold the Push-to-Talk button and speak into the phone mic. | Pill turns red with `"Говорите..."`; downlink audio mutes immediately (no echo/feedback loop); voice is heard clearly from the TNP camera speaker. | PENDING |
| 2.3 | Release the Push-to-Talk button. | Pill returns to idle; downlink audio resumes cleanly without AudioTrack drop/stutter. | PENDING |
| 2.4 | Mute downlink audio manually (`ui.muted == true`), press-and-hold PTT, speak, and release. | Voice is heard from camera speaker; after release, downlink stays muted (`ui.muted == true`). | PENDING |

### Drill 3 — `TB-01`: TUTK Camera Half-Duplex Push-to-Talk («YI Home Camera»)

| Step | Action | Expected Result | Status |
|---|---|---|---|
| 3.1 | Open the TUTK camera live view with downlink unmuted, press-and-hold PTT, and speak. | Downlink mutes immediately; voice is heard clearly from the TUTK camera speaker (`avServStart2` ch=4 + `avSendAudioData`). | PENDING |
| 3.2 | Release PTT. | Downlink audio restores cleanly. | PENDING |

### Drill 4 — `TB-01`: Repeated Cycles & Lifecycle / Background Safety

| Step | Action | Expected Result | Status |
|---|---|---|---|
| 4.1 | Perform 5+ consecutive press-hold-release PTT cycles on both TNP and TUTK cameras. | Zero vendor kicks, zero frozen video, no `AudioRecord` / `MediaCodec` resource leaks. | PENDING |
| 4.2 | While holding PTT, press Home (background the app). | `onStop()` stops PTT immediately (`SPEAKERSTOP` 849 sent); Android green microphone privacy indicator turns off. | PENDING |

### Drill 5 — Logcat & Redaction Sweep

Run:
```powershell
adb logcat -d | Select-String -Pattern "BLOCK_TALK|BLOCK_TALKBACK"
```
Confirm:
- `[LiveView][talk][BLOCK_TALK_START]`, `[LiveView][talk][BLOCK_TALK_STOP]`, `[LiveView][talk][BLOCK_TALK_PERM]`
- `[Media][talkback][BLOCK_TALKBACK_START]`, `[Media][talkback][BLOCK_TALKBACK_STOP]`
- `[P2P][tnp][BLOCK_TALKBACK_*]` and `[P2P][tutk][BLOCK_TALKBACK_*]`
- **Zero** raw `deviceId`, `uid`, `did`, `password`, `token`, or audio bytes in any log line.

| Check | Result |
|---|---|
| Redaction sweep clean | PENDING |
