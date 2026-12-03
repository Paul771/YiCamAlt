# Phase 12: Talk-back (двусторонний звук) - Research

**Researched:** 2026-12-03
**Domain:** Android AudioRecord + MediaCodec AAC-LC encoding, half-duplex P2P talk-back (TNP channel 1 & TUTK `avServStart2`/`avSendAudioData`), Compose PTT UX & `RECORD_AUDIO` permission
**Confidence:** HIGH (protocol & JNI exports verified directly in `_apk/extracted/base.apk` DEX and `app/build/generated/vendorJniLibs/*/libAVAPIs.so`; app wiring verified in YiCamAlt source files; live camera speaker playback deferred to Phase 12 device UAT)

<phase_requirements>
## Phase Requirements

| ID | Description | Research Support |
|----|-------------|------------------|
| **TB-01** | User can push-to-talk to the camera speaker from live view; downlink audio mutes while the talk button is held (half-duplex, echo-safe) | TNP/TUTK `SPEAKERSTART` (`848`, `talkMode = 1` BE/LE) & `SPEAKERSTOP` (`849`, 8 zero bytes); TNP `PPPP_Write(ch=1)` with `TNPHead` (8B) + `TNPFrameHead` (24B, codec `0x8a`) + `AntsUtil.encryptAudioFrame` (AES-ECB 16B blocks when `headerVersion >= 2`); TUTK `avServStart2(ch=4)` + `avSendAudioData` with 16B `SFrameInfo`; `AudioRecord` (16 kHz mono PCM16) + `MediaCodec` AAC-LC + 7B ADTS header on `media-talkback` `HandlerThread`; downlink mute via `AudioPipeline.muted = true` + `AudioTrack.setVolume(0f)` without tearing down `AacDecoder` |
| **TB-02** | App requests `RECORD_AUDIO` at first talk-back use and shows a clear denied-permission state with a retry path | `<uses-permission android:name="android.permission.RECORD_AUDIO" />` in `AndroidManifest.xml`; `ActivityResultContracts.RequestPermission()` in `LiveViewScreen` (mirroring existing `permissionLauncher` pattern); denied state with in-UI retry / `ACTION_APPLICATION_DETAILS_SETTINGS` fallback (mirroring `MiuiIntentHelper`); `onStop()` and `DisposableEffect.onDispose` cleanup |
</phase_requirements>

## Project Constraints (from AGENTS.md & docs/development-plan.xml)

- **GRACE Contract-First Protocol:** Never write or edit a module without creating/updating its `MODULE_CONTRACT`, `MODULE_MAP`, `START_CONTRACT:`/`END_CONTRACT:`, and `START_BLOCK_*`/`END_BLOCK_*` anchors, plus syncing `docs/knowledge-graph.xml`, `docs/development-plan.xml`, and `docs/verification-plan.xml` [VERIFIED: AGENTS.md:27-140].
- **Single-Owner `HandlerThread` Rule (`media-*`):** Codec / `MediaCodec` / `AudioRecord` state must live exclusively on its own named `HandlerThread` in the `media-*` family (`media-talkback` or `media-audio-tx`), never on P2P reader/writer threads or the main thread [VERIFIED: docs/development-plan.xml:13 — `<rule-2>Codec / MediaCodec / MediaMuxer / MediaStore-состояние живёт только на собственном HandlerThread своего модуля: media-decoder (M-MEDIA-RENDER), media-audio (M-MEDIA-AUDIO), media-recorder (M-MEDIA-RECORD); новые модули называют свои нити в этом же именном семействе (media-*).</rule-2>`].
- **Value-Free Logging & Redaction:** Never log raw `deviceId`, `uid`, `did`, `password`, `token`, or audio/PCM/AAC payload buffers. Log anchors must use `Timber` with `[ModuleName][functionName][BLOCK_NAME]` format [VERIFIED: AGENTS.md:145-155].
- **Vendor Native Libraries:** `app/vendor-natives.sha256` pins `libPPPP_API.so`, `libIOTCAPIs.so`, `libAVAPIs.so`, `libsCHL.so` for `arm64-v8a` and `armeabi-v7a` [VERIFIED: app/vendor-natives.sha256:5-12]. No `.so` modifications are permitted or needed.

## Summary

Reverse engineering of `_apk/extracted/base.apk` (Yi Home 6.9.8) and symbol inspection of `libAVAPIs.so` resolved all five Phase 12 design questions with high confidence:

1. **`talkMode` & IOCTRL `848`/`849`:** `CameraPlayerFragment.r9()` (push-to-talk, half-duplex with downlink muted) calls `AntsCamera.startSpeaking(1)` (`talkMode = 1`). `TnpCamera.startSpeaking(1)` and `TutkCamera.startSpeaking(1)` both send `IOTYPE_USER_IPCAM_SPEAKERSTART` (`848` / `0x350`) with a **4-byte** `i32` (`1`, Big-Endian for TNP, Little-Endian for TUTK) and **do not wait for an IOCTRL reply** (there is no `SPEAKERSTART_RESP` / `850` in `AVIOCTRLDEFs`). `talkMode = 1` selects `ThreadRecordAudioAAC` (no software AEC, matching our half-duplex requirement), whereas `talkMode = 0` selects `ThreadRecordAudioAACAEC` (full-duplex). Stopping sends `IOTYPE_USER_IPCAM_SPEAKERSTOP` (`849` / `0x351`) with **8 zero bytes**.
2. **Audio Format & TNP Channel 1 Framing:** The official app captures `16000 Hz`, mono (`CHANNEL_IN_MONO`), `ENCODING_PCM_16BIT` in `2048`-byte chunks (1024 samples = 64 ms) and encodes to **ADTS-wrapped AAC-LC** at `32000 bps` (`VoAACEncoder.Init(16000, 32000, 1, 1)`). Because Android's `MediaCodec` (`audio/mp4a-latm`) outputs raw AAC access units without ADTS, YiCamAlt must prepend the standard **7-byte ADTS header** (`0xFF 0xF1`, profile=AAC-LC, freqIdx=8 for 16 kHz, ch=1) to each output frame. On TNP, `PPPP_Write(handle, channel = 1, buf, 32 + dataLen)` writes: `8B TNPHead(version=headerVersion, ioType=2, dataSize=dataLen+24, BE)` + `24B TNPFrameHead(codecId=138, flags=2, timestamp=ts, BE)` + `dataLen` bytes. When `headerVersion >= 2`, `AntsUtil.encryptAudioFrame` encrypts every full 16-byte block of the audio payload using `AES/ECB/NoPadding` with key `ASCII(password + "0")` (exact inverse of `AudioPipeline.decryptFullBlocks`).
3. **TUTK `avSendAudioData` & JNI Readiness:** Both `arm64-v8a` and `armeabi-v7a` `libAVAPIs.so` **already export** `Java_com_tutk_IOTC_AVAPIs_avSendAudioData`, `avServStart2`, `avServStop`, and `avServExit` — no native binary or `vendor-natives.sha256` change is needed. `com.tutk.IOTC.AVAPIs` only needs those 4 `public static native` declarations added. On TUTK, `ThreadSendAudio` opens a reverse server channel (`chIndex = 4`) by sending `848` (`0x350`) with 8-byte `SMsgAVIoctrlAVStream(channel = 4)` LE and calling `AVAPIs.avServStart2(sid, "", "", 0, 0, 4)`, then streams via `AVAPIs.avSendAudioData(avSendIndex, adtsFrame, adtsFrame.size, frameInfo16, 16)` using a 16-byte `SFrameInfo` (`codecId=138` LE, `flags=2`, `timestamp` at `[12..15]`).
4. **Half-Duplex Mute & Android Permission/Encoder:** `LiveViewModel` already separates `current?.setMuted(true)` (`AudioPipeline.muted = true`, stops feeding new frames) from `muteAndReleaseAudio()` (destroys `AacDecoder` + `AudioTrack`). During a PTT hold, muting via `AudioPipeline.muted = true` + `AacDecoder.setVolume(0f)` (`AudioTrack.setVolume(0f)`) silences buffered PCM immediately without tearing down or recreating `AudioTrack`. `LiveViewScreen` should request `Manifest.permission.RECORD_AUDIO` on first PTT tap via `ActivityResultContracts.RequestPermission()`, with a clear denied-permission banner/snackbar offering a retry button or `ACTION_APPLICATION_DETAILS_SETTINGS` fallback.

**Primary recommendation:** Implement a dedicated `TalkbackEncoder` (`AudioRecord` + `MediaCodec` AAC-LC + 7B ADTS header on `media-talkback` `HandlerThread`) feeding a `TalkbackPort` on `CameraLink` / `LiveSessionSupervisor`, with `talkMode = 1` half-duplex gating in `LiveViewModel` and a press-and-hold PTT button in `LiveViewScreen`.

## Architectural Responsibility Map

| Capability | Primary Tier | Secondary Tier | Rationale |
|------------|-------------|----------------|-----------|
| Mic capture & AAC-LC + ADTS encoding | Media (`M-MEDIA-AUDIO` / `M-MEDIA-TALKBACK`) | — | Owns `AudioRecord`, `MediaCodec`, and `media-talkback` `HandlerThread` per `<rule-2>` |
| TNP ch=1 framing & AES-ECB encryption | P2P Transport (`M-TNP-LINK`, `M-STREAM-CORE`) | — | Knows `headerVersion`, `handle`, `password`, and `PPPP_Write(ch=1)` |
| TUTK `avServStart2` / `avSendAudioData` | P2P Transport (`M-TUTK-LINK`, `M-P2P-NATIVE`) | — | Knows `sid`, `AVAPIs` JNI shim, and 16B `SFrameInfo` |
| Half-duplex mute & PTT session lifecycle | Session / Presentation (`M-LIVE-SESSION`, `M-UI-LIVEVIEW`) | `M-MEDIA-AUDIO` | Coordinates `SPEAKERSTART`/`SPEAKERSTOP`, downlink mute, `onStop()` teardown |
| `RECORD_AUDIO` permission & PTT gesture | UI (`M-UI-LIVEVIEW`) | — | Compose `pointerInput` hold/release/dispose + `RequestPermission` launcher |

## Standard Stack

### Core
| Library | Version | Purpose | Why Standard |
|---------|---------|---------|--------------|
| `android.media.AudioRecord` | Android SDK (minSdk 26) | Capture 16 kHz mono 16-bit PCM | Built-in platform API; zero external deps |
| `android.media.MediaCodec` | Android SDK (minSdk 26) | Encode PCM to raw AAC-LC (`audio/mp4a-latm`) | Hardware/platform AAC encoder; avoids shipping native `libVoAACEncoder.so` |
| `android.media.AudioTrack` | Android SDK (minSdk 26) | Instant downlink `setVolume(0f)` / `setVolume(1f)` | Already used by `AacDecoder`; `setVolume` available since API 21 |
| `libAVAPIs.so` / `libPPPP_API.so` | Yi Home 6.9.8 (pinned) | `avServStart2`/`avSendAudioData` & `PPPP_Write` | Already extracted and verified by `vendor-natives.sha256` |

### Supporting
| Library | Version | Purpose | When to Use |
|---------|---------|---------|-------------|
| `javax.crypto.Cipher` | JDK 17 | `AES/ECB/NoPadding` for `encryptAudioFrame` | TNP `headerVersion >= 2` outgoing audio blocks |
| `ActivityResultContracts.RequestPermission` | `androidx.activity:activity-compose` | Runtime `RECORD_AUDIO` request | Already used in `LiveViewScreen.kt:383` |

### Alternatives Considered
| Instead of | Could Use | Tradeoff |
|------------|-----------|----------|
| `MediaCodec` + 7B ADTS | Bundling `libVoAACEncoder.so` from APK | `libVoAACEncoder.so` would require adding new native `.so` binaries to `vendor-natives.sha256` and JNI shims; `MediaCodec` AAC-LC is standard on Android 8+ (minSdk 26) |
| `AudioTrack.setVolume(0f)` during PTT | `muteAndReleaseAudio()` on PTT press | Destroying and recreating `MediaCodec` + `AudioTrack` on every short PTT press/release causes 100–300 ms audio gaps and clicks |

**Installation:** No new Gradle dependencies or native libraries required.

## Architecture Patterns

### System Architecture Diagram

```
[LiveViewScreen: PTT Button (pointerInput)]
   │ (press: check RECORD_AUDIO)
   ▼
[LiveViewModel.onTalkStart()]
   ├──► Downlink Mute: AudioPipeline.muted = true + AacDecoder.setVolume(0f)
   ├──► TalkbackPort.startTalk()
   │       ├── TNP: sendIoCtrl(848, i32(1) BE) -> immediate ch=1 streaming
   │       └── TUTK: sendIoCtrl(848, SMsgAVIoctrlAVStream(ch=4) LE) + avServStart2(sid, ch=4) + sendIoCtrl(848, i32(1) LE)
   └──► TalkbackEncoder.start()  [HandlerThread: "media-talkback"]
           │  AudioRecord (16kHz, mono, PCM16, 2048B)
           │    ──► MediaCodec ("audio/mp4a-latm", 32kbps)
           │    ──► prepend 7B ADTS header
           ▼
        TalkbackPort.sendAudio(adtsFrame, timestampMs)
           ├── TNP: 8B TNPHead(ver, type=2, len+24, BE) + 24B TNPFrameHead(0x8a, flags=2, ts, BE) + AES-ECB(if ver>=2) ──► PPPP_Write(ch=1)
           └── TUTK: 16B SFrameInfo(0x8a, flags=2, ts, LE) ──► avSendAudioData(avSendIdx, ...)
```

### Pattern 1: Exact Wire Framing (Verified from `base.apk` DEX)

#### 1A. IOCTRL `848` (`SPEAKERSTART`) and `849` (`SPEAKERSTOP`)
- **TNP:**
  - Start: `sendIoCtrl(848, intToBytes(1, bigEndian = true))` (**4 bytes**: `00 00 00 01`) [VERIFIED: `base.apk!/classes7.dex` `TnpCamera->startSpeaking(I)V`, `TNP` uses `isByteOrderBig = true`].
  - No IOCTRL reply is awaited; `AVIOCTRLDEFs` has no `SPEAKERSTART_RESP` (`850`) constant [VERIFIED: `base.apk!/classes6.dex` string pool].
  - Stop: `sendIoCtrl(849, ByteArray(8))` (**8 zero bytes**) [VERIFIED: `base.apk!/classes7.dex` `TnpCamera->stopSpeaking()V`].
- **TUTK:**
  - Channel open (once per session or on first talk): `sendIoCtrl(848, SMsgAVIoctrlAVStream(channel = 4))` (**8 bytes** LE: `04 00 00 00 00 00 00 00`) followed by `AVAPIs.avServStart2(sid, "", "", 0, 0, 4)` (retry up to 3 times if `< 0`) [VERIFIED: `base.apk!/classes6.dex` `TutkCamera$ThreadSendAudio->run()V`, `AVIOCTRLDEFs$SMsgAVIoctrlAVStream->parseContent(IZ)[B`].
  - Start talk: `sendIoCtrl(848, intToBytes(1, bigEndian = false))` (**4 bytes** LE: `01 00 00 00`) [VERIFIED: `base.apk!/classes6.dex` `TutkCamera->startSpeaking(I)V`].
  - Stop talk: `sendIoCtrl(849, ByteArray(8))` (**8 zero bytes**); on session stop, call `avServStop(avSendIndex)` (or `avServExit(sid, 4)` if `avSendIndex < 0`) [VERIFIED: `base.apk!/classes6.dex` `TutkCamera->stopAvServ`].

#### 1B. TNP Channel 1 Audio Packet (`32 + dataLen` bytes)
- `TNPHead` (8 bytes, `0..7`):
  - `[0]`: `headerVersion` (byte, `1..3`, matching `TnpCameraLink.headerVersion`)
  - `[1]`: `2` (`TnpCodec.IOTYPE_AUDIO`)
  - `[2..3]`: `0, 0` (reserved)
  - `[4..7]`: `dataLen + 24` (`i32` Big-Endian)
  [VERIFIED: `base.apk!/classes7.dex` `TNPHead;-><init>(BBIZ)V`, `TNPHead->toByteArray()[B`, `TnpCodec.kt:39-41` (`const val IOTYPE_AUDIO = 2`)]
- `TNPFrameHead` (24 bytes, `8..31`):
  - `[0..1]`: `138` (`0x008A`, `i16` BE, `AudioCodec.AAC.wireId`)
  - `[2]`: `2` (`flags`)
  - `[3..11]`: `0` (`liveFlag`, `onlineNum`, `useCount`, `seqNumber`, `videoWidth`, `videoHeight`)
  - `[12..15]`: `timestamp` (`i32` BE, monotonically increasing ms)
  - `[16..23]`: `0` (`isday`, `ref`, `outloss`, `inloss`, `timestamp_ms`)
  [VERIFIED: `base.apk!/classes7.dex` `TNPFrameHead;-><init>(SBBBIZ)V`, `TNPFrameHead->toByteArray()[B`, `FrameHeadCodec.kt:22-23`]
- Payload (`32..32+dataLen-1`):
  - When `headerVersion >= 2`, encrypt every full 16-byte block (`0 until (dataLen / 16) * 16`) in place with `AES/ECB/NoPadding`, key = `(password + "0").toByteArray(Charsets.US_ASCII)` (only if key length is `16`, `24`, or `32`; fail-open otherwise, matching `AudioPipeline.kt:196-212`) [VERIFIED: `base.apk!/classes8.dex` `AntsUtil->encryptAudioFrame([BLjava/lang/String;)V`; `AudioPipeline.kt:196-212`].
  - Tail bytes `dataLen % 16` remain unencrypted (exact match to `AudioPipeline.decryptFullBlocks`).
- Write via `PpppNative.write(handle, TnpCodec.CH_AUDIO /* 1 */, packet, packet.size)`.

#### 1C. TUTK `avSendAudioData` & 16-byte `SFrameInfo`
- `AVAPIs.java` additions (symbols already exported in `libAVAPIs.so` for both ABIs):
  - `public static native int avServStart2(int sid, String account, String password, int timeoutSec, int servType, int channel);`
  - `public static native void avServStop(int avIndex);`
  - `public static native void avServExit(int sid, int channel);`
  - `public static native int avSendAudioData(int avIndex, byte[] data, int dataSize, byte[] frameInfo, int frameInfoSize);`
- `SFrameInfo` (`16` bytes, Little-Endian):
  - `[0..1]`: `138` (`0x8A 0x00`, `i16` LE)
  - `[2]`: `2` (`flags`)
  - `[3..11]`: `0` (`cam_index`, `onlineNum`, `reserved[3]`, `reserved2`)
  - `[12..15]`: `timestamp` (`i32` LE)
  [VERIFIED: `base.apk!/classes6.dex` `AVIOCTRLDEFs$SFrameInfo->parseContent(SBBBJZ)[B`, `TutkCamera$ThreadSendAudio->run()V` passing `frameInfoSize = 16`]

### Pattern 2: Half-Duplex Downlink Mute Without AudioTrack Teardown
In `LiveViewModel.kt:554-575`:
- `toggleMute()` currently calls `muteAndReleaseAudio()` which sets `muted = true`, calls `current?.setMuted(true)`, and calls `out?.release()` (destroying `MediaCodec`, `AudioTrack`, and `HandlerThread`).
- For PTT half-duplex:
  1. On PTT press (`onTalkStart()`): remember `wasUnmutedBeforeTalk = !muted`. If `wasUnmutedBeforeTalk`, call `current?.setMuted(true)` (stops `AudioPipeline` from queuing new AAC frames) AND `audioSwitch.target?.setVolume(0f)` (silences any PCM already buffered in `AudioTrack`). Do **not** call `out?.release()` and do **not** flip the user's `ui.muted` speaker toggle state (or keep speaker icon showing muted-by-talkback while preserving restore on release).
  2. On PTT release (`onTalkStop()`): if `wasUnmutedBeforeTalk`, restore `audioSwitch.target?.setVolume(1f)` and `current?.setMuted(false)` (unless user toggled mute or `onStop()` happened in the meantime).

### Pattern 3: Compose PTT Button & `RECORD_AUDIO` Permission (TB-02)
- Mirror `PtzJoystickOverlay.kt:80-120` for press-and-hold safety:
  - Use `pointerInput` + `awaitEachGesture` (`awaitFirstDown` -> `onTalkStart()`, loop until `!change.pressed` -> `onTalkStop()`, `try/finally` guarantees `onTalkStop()` even on pointer cancel).
  - Use `DisposableEffect(Unit) { onDispose { onTalkStop() } }` so navigation/fullscreen toggle/backgrounding never leaves `ThreadRecordAudio` or `848` active.
- Permission flow:
  - Check `ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED` on tap/press.
  - If not granted, launch `rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission())`. Do **not** start recording inside the permission callback automatically (a tap that triggered the system dialog is no longer a held press); instead show a brief hint ("Разрешение получено — удерживайте кнопку для разговора") or let the user press-and-hold.
  - If denied, set `talkPermissionDenied = true` in `LiveViewModel` / UI state and show a clear inline banner/snackbar with **"Повторить"** (re-launches `RequestPermission` or opens `Settings.ACTION_APPLICATION_DETAILS_SETTINGS` if `shouldShowRequestPermissionRationale` is false — same fallback pattern as `MiuiIntentHelper.kt:75`).

### Anti-Patterns to Avoid
- **Never call `AudioRecord.read` or `MediaCodec` on P2P `tx` or main threads:** Always run `AudioRecord` + `MediaCodec` on `media-talkback` `HandlerThread` (per `docs/development-plan.xml` `<rule-2>`).
- **Never send `MediaCodec` `BUFFER_FLAG_CODEC_CONFIG` (`csd-0`) as an audio frame:** Skip config buffers (`(info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0`); only wrap actual AAC access units with the 7-byte ADTS header.
- **Never use `talkMode = 0` for PTT:** `talkMode = 0` is full-duplex and expects software AEC on the client; `talkMode = 1` is the official half-duplex PTT mode.
- **Never forget `avServExit(sid, 4)` on TUTK teardown:** If `avServStart2` is blocked waiting for the camera to connect to channel 4 when the user closes the screen, `avServExit(sid, 4)` unblocks it immediately (just like `avClientExit(sid, 0)`).

## Don't Hand-Roll

| Problem | Don't Build | Use Instead | Why |
|---------|-------------|-------------|-----|
| AAC encoding | Custom C/JNI `VoAACEncoder` wrapper | `android.media.MediaCodec` (`audio/mp4a-latm`) | Built into Android; avoids adding `.so` files to `vendor-natives.sha256` |
| AES-ECB frame encryption | Custom crypto | `javax.crypto.Cipher("AES/ECB/NoPadding")` | Already proven in `AudioPipeline.kt:193-212` and `IFrameDecryptor.kt` |
| App Settings fallback intent | Custom MIUI-only URI | `Settings.ACTION_APPLICATION_DETAILS_SETTINGS` | Already used in `MiuiIntentHelper.kt:75` |
| Hold/cancel gesture safety | `combinedClickable` / `onLongPress` | `awaitEachGesture` + `DisposableEffect.onDispose` | Proven in `PtzJoystickOverlay.kt:80-120` |

## Common Pitfalls

### Pitfall 1: Missing 7-byte ADTS Header on `MediaCodec` Output
**What goes wrong:** `MediaCodec` (`audio/mp4a-latm`) emits raw AAC-LC frames, whereas Yi cameras expect ADTS-framed AAC (because the official app uses `VoAACEncoder.Init(..., adtsUsed = 1)`). Sending raw AAC without ADTS causes silent speaker output or camera decoder errors.
**How to avoid:** Prepend a 7-byte ADTS header (`adtsHeader(frameLen = 7 + rawSize, freqIndex = 8, channels = 1)`) to every non-config `MediaCodec` output buffer.

### Pitfall 2: `avServStart2` Blocking on `tutk-<n>-tx` Thread
**What goes wrong:** `AVAPIs.avServStart2(sid, "", "", 0, 0, 4)` blocks until the camera connects to channel 4 (or times out). Calling it on `tutk-<n>-tx` would freeze PTZ, IR, LED, and resolution commands.
**How to avoid:** Run TUTK `avServStart2` and `avSendAudioData` on a dedicated `tutk-<n>-txa` thread (or lazy-start on first talk-back use) and unblock it on close with `AVAPIs.avServExit(sid, 4)`.

### Pitfall 3: Stale `AudioRecord` / `SPEAKERSTART` State on `onStop()` or Link Reconnect
**What goes wrong:** If the user backgrounds the app or the P2P link drops while holding PTT, `AudioRecord` keeps mic active (Android 11+ mic privacy indicator stays lit) and the camera stays in speaker-active mode.
**How to avoid:** Call `onTalkStop()` in `LiveViewModel.onStop()`, `closeScreen()`, `DisposableEffect.onDispose`, and when `CommandLinkPort.isLive()` transitions to `false`.

### Pitfall 4: Wrong `AudioTrack` Mute Strategy
**What goes wrong:** Calling `muteAndReleaseAudio()` on every PTT press destroys `MediaCodec` and `AudioTrack`, causing a 100–300 ms audio dropout/pop on release. Conversely, only setting `AudioPipeline.muted = true` leaves ~250 ms of buffered PCM playing in `AudioTrack`.
**How to avoid:** Set `AudioPipeline.muted = true` AND `AudioTrack.setVolume(0f)` on PTT press; restore `AudioTrack.setVolume(1f)` and `AudioPipeline.muted = false` on release.

## Code Examples

### 7-Byte ADTS Header Builder (16 kHz Mono AAC-LC)
```kotlin
// profile = 2 (AAC-LC -> profileIdx = 1), freqIndex = 8 (16000 Hz), channelConfig = 1 (mono)
fun wrapAdts(rawAac: ByteArray, freqIndex: Int = 8, channels: Int = 1): ByteArray {
    val frameLen = rawAac.size + 7
    val out = ByteArray(frameLen)
    val profileIdx = 1 // AAC-LC = 2 - 1
    out[0] = 0xFF.toByte()
    out[1] = 0xF1.toByte() // MPEG-4, Layer 0, no CRC
    out[2] = ((profileIdx shl 6) or (freqIndex shl 2) or (channels shr 2)).toByte()
    out[3] = (((channels and 3) shl 6) or (frameLen shr 11)).toByte()
    out[4] = ((frameLen shr 3) and 0xFF).toByte()
    out[5] = (((frameLen and 7) shl 5) or 0x1F).toByte()
    out[6] = 0xFC.toByte()
    System.arraycopy(rawAac, 0, out, 7, rawAac.size)
    return out
}
```

### TNP Channel 1 Audio Packet Builder
```kotlin
// 8B TNPHead + 24B TNPFrameHead + payload (AES-ECB 16B blocks if headerVersion >= 2)
fun encodeTnpAudioPacket(
    headerVersion: Int,
    timestampMs: Int,
    adtsFrame: ByteArray,
    cipher: Cipher?, // AES/ECB/NoPadding ENCRYPT_MODE with ASCII(password + "0")
): ByteArray {
    val dataLen = adtsFrame.size
    val out = ByteArray(8 + 24 + dataLen)
    val bb = ByteBuffer.wrap(out).order(ByteOrder.BIG_ENDIAN)
    // TNPHead (8B)
    out[0] = headerVersion.toByte()
    out[1] = TnpCodec.IOTYPE_AUDIO.toByte() // 2
    bb.putInt(4, dataLen + 24)
    // TNPFrameHead (24B at offset 8)
    bb.putShort(8, 138.toShort()) // AudioCodec.AAC.wireId
    out[10] = 2 // flags
    bb.putInt(20, timestampMs) // offset 8 + 12
    // Payload at offset 32
    System.arraycopy(adtsFrame, 0, out, 32, dataLen)
    if (headerVersion >= 2 && cipher != null) {
        val full = (dataLen / 16) * 16
        if (full > 0) cipher.doFinal(out, 32, full, out, 32)
    }
    return out
}
```

## State of the Art

| Old Approach | Current Approach | When Changed | Impact |
|--------------|------------------|--------------|--------|
| `VoAACEncoder` native `.so` (Yi Home 6.9.8) | Platform `MediaCodec` `audio/mp4a-latm` + 7B ADTS | Android 8+ (minSdk 26) | Zero new native `.so` binaries; works on both `arm64-v8a` and `armeabi-v7a` |

## Assumptions Log

| # | Claim | Section | Risk if Wrong |
|---|-------|---------|---------------|
| A1 | Live TNP & TUTK cameras accept `MediaCodec` 16 kHz mono AAC-LC + 7B ADTS (`32 kbps`) on `talkMode = 1` without needing `VoAACEncoder` or G.726 | Summary / Pattern 1 | If a legacy camera (`yunyi.camera.v1`) requires G.726, it won't play AAC; mitigated by testing on both Xiaomi Mi 9 cameras (TNP & TUTK) during Phase 12 UAT |
| A2 | `AacDecoder` + `AudioTrack.setVolume(0f)` silences buffered downlink audio cleanly without hardware echo or `AudioRecord` conflict on MIUI | Pattern 2 | If MIUI routes `USAGE_MEDIA` + `AudioRecord` weirdly, may need `AudioManager` mode check during Mi 9 UAT |

## Open Questions (RESOLVED)

1. **Legacy G.726 models (`yunyi.camera.v1`):**
   - What we know: `TnpCamera.startSpeaking` / `TutkCamera.startSpeaking` use `ThreadRecordAudioG726` only for legacy `yunyi.camera.v1` and a small list of old models. Modern Yi Home/Dome cameras use AAC (`0x8a`).
   - **RESOLVED:** Phase 12 is scoped to AAC-LC (`0x8a`) only; legacy G.726-only models (`yunyi.camera.v1`) are out of scope for Phase 12 (log a clear warning if encountered; G.726 encoder can be added in a future phase if needed).

## Environment Availability

| Dependency | Required By | Available | Version | Fallback |
|------------|------------|-----------|---------|----------|
| `_apk/extracted/base.apk` & `split_config.*.apk` | Vendor `.so` extraction (`libAVAPIs.so`, `libPPPP_API.so`) | ✓ | Yi Home 6.9.8 | — |
| `libAVAPIs.so` `avSendAudioData` / `avServStart2` | TUTK talk-back JNI | ✓ | Verified in `app/build/generated/vendorJniLibs/` | — |
| Physical Xiaomi Mi 9 + TNP/TUTK cameras | Phase 12 UAT (live mic -> camera speaker) | Pending UAT | — | JVM unit tests cover framing, ADTS, AES, state machine |

## Security Domain

### Applicable ASVS Categories

| ASVS Category | Applies | Standard Control |
|---------------|---------|-----------------|
| V2 Authentication | no | Reuses existing P2P session auth |
| V3 Session Management | yes | `TalkbackPort` gated on `isLive()`, stopped on `onStop()` / `onCleared()` / link loss |
| V4 Access Control | yes | Runtime `Manifest.permission.RECORD_AUDIO` check before starting `AudioRecord` |
| V5 Input Validation | yes | Bound `AudioRecord` read size and `MediaCodec` output buffer size; never log buffers |
| V6 Cryptography | yes | `AES/ECB/NoPadding` with `ASCII(password + "0")` via `javax.crypto.Cipher` (match vendor protocol) |

### Known Threat Patterns for Talk-Back

| Pattern | STRIDE | Standard Mitigation |
|---------|--------|---------------------|
| Mic stays hot after backgrounding / navigation | Privacy / Elevation | Guarantee `onTalkStop()` in `onStop()`, `closeScreen()`, `DisposableEffect.onDispose`, and `pointerInput` `finally` |
| Password / audio buffer leakage in logs | Information Disclosure | Zero `password`, `deviceId`, `uid`, `did`, or payload bytes in `Timber` logs |

## Sources

### Primary (HIGH confidence)
- `_apk/extracted/base.apk` (`classes6.dex`, `classes7.dex`, `classes8.dex`, `classes2.dex`) — `TnpCamera`, `TutkCamera`, `TNPHead`, `TNPFrameHead`, `AVIOCTRLDEFs$SFrameInfo`, `AVIOCTRLDEFs$SMsgAVIoctrlAVStream`, `AntsUtil.encryptAudioFrame`, `CameraPlayerFragment.r9()`
- `app/build/generated/vendorJniLibs/arm64-v8a/libAVAPIs.so` & `armeabi-v7a/libAVAPIs.so` — verified `Java_com_tutk_IOTC_AVAPIs_avSendAudioData`, `avServStart2`, `avServStop`, `avServExit` exports
- YiCamAlt codebase: `AVAPIs.java`, `TutkNative.kt`, `AndroidTutkNative.kt`, `PpppNative.kt`, `TnpCameraLink.kt`, `TutkCameraLink.kt`, `AudioPipeline.kt`, `AacDecoder.kt`, `LiveSessionSupervisor.kt`, `LiveViewModel.kt`, `LiveViewScreen.kt`, `PtzJoystickOverlay.kt`, `AndroidManifest.xml`, `docs/development-plan.xml`

## Metadata

**Confidence breakdown:**
- Wire protocol (848/849, TNP ch=1, TUTK `avSendAudioData`): HIGH — verified byte-for-byte in DEX and `.so` exports
- Audio encoding (`MediaCodec` AAC-LC + 7B ADTS) & half-duplex mute: HIGH (code) / MEDIUM (live camera speaker compatibility pending Mi 9 UAT)
- Permission & Compose PTT UX: HIGH — follows existing `LiveViewScreen` & `PtzJoystickOverlay` patterns

**Research date:** 2026-12-03
**Valid until:** 2027-01-03 (30 days; protocol & pinned APK 6.9.8 are static)
