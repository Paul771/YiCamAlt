# Stack Research — Milestone v1.1 additions

**Domain:** Alternative Android client for Yi cameras — v1.1 features: PTZ + camera settings, talk-back (two-way audio), MP4 recording of live stream, grid 2×2, local event notifications, RTSP sources (old phone / external camera), optional phone-as-camera mode
**Researched:** 2026-11-28
**Confidence:** MEDIUM-HIGH overall. Facts read directly from the vendor APK ELF/dex (HIGH), official Maven metadata and developer.android.com reference pages (HIGH), GitHub README reads (MEDIUM-HIGH), single-source or absence claims (MEDIUM).

> Scope: only what the v1.1 milestone adds. The validated stack (Kotlin 1.9.22, Compose BOM 2024.02.00, Hilt 2.51, Retrofit 2.9.0/OkHttp 4.12.0, Room 2.6.1, minSdk 26/target 34/compileSdk 34, AGP 8.2.2, MediaCodec hw-decode pipeline, vendor TNP/PPPP + TUTK `.so` natives, EncryptedSharedPreferences, Retrofit event feed, gradle.ps1/Windows-10-no-admin tooling) is NOT re-researched — see `.planning/codebase/STACK.md` and the v1.0 research retained in Git history.

---

## 0. Findings that change the plan (read first)

1. **Almost nothing new is needed for PTZ, MP4 recording, talk-back capture, grid, and notifications.** Platform APIs cover all of them: `MediaMuxer` (MP4 muxing), `AudioRecord` + `VOICE_COMMUNICATION` (mic capture with platform AEC), `MediaCodec` AAC encoder, Compose foundation grid, `NotificationManager`. The only *new external artifacts* for the main app are one RTSP client library (JitPack) and WorkManager. (HIGH)
2. **MP4 recording = platform `MediaMuxer`, not the vendor's own recorders.** The vendor APK ships mp4v2-based recorders — `libMp4RecorderNative.so` (`com.xiaoyi.yicamera.mp4recorder2.Mp4V2Native`) and `libmp4recorder.so` (`com.ants360.yicamera.mp4recorder.MP4Recorder`, verified JNI exports in both ABIs). We do not need them: MediaMuxer MP4 supports H.264 (API 16+), HEVC (API 24+), AAC/AMR audio; our live audio is already AAC (ADTS, `AdtsParser` builds csd-0). Hard rules from the reference: csd (SPS/PPS for video, AudioSpecificConfig for audio) goes to `addTrack` and **never** via `writeSampleData`; samples are written per-track in chronological order. (HIGH)
3. **Talk-back upstream codec is G.726 in the vendor app, and the exact encoder is identified.** `libG726Android.so` (present in **both** arm64-v8a and armeabi-v7a splits) exports `Java_com_encoder_util_EncG726_g726_enc_state_create` / `_destroy` / `g726_encode` → Java binding class `com.encoder.util.EncG726`. The vendor also ships `libVoAACEncoder.so` (`com.sinaapp.bashell.VoAACEncoder`, Init/Enc/Uninit) — a second candidate suggests some paths accept AAC upstream. **No maintained G.726 artifact exists on Maven Central** (codec-named search returned nothing). Which codec the camera accepts upstream is a protocol-research question (dex/mitm), so the stack keeps three ready options (AAC via MediaCodec, vendor EncG726 via JNI, pure-Kotlin G.726). (HIGH for the libs; MEDIUM for what the camera accepts)
4. **WorkManager 2.10.0+ requires compileSdk 35; this project pins compileSdk 34.** Google Maven metadata confirms 2.9.1 exists (last of the 2.9.x line); the 2.10+ line is compiled against SDK 35. Pin **2.9.1** now; treat any compileSdk/AGP bump as a separate deliberate decision. (HIGH)
5. **RTSP receive: `com.github.alexeyvasilyev:rtsp-client-android:7.1.1` (Apache-2.0, min API 24, JitPack).** The README explicitly documents a no-decode mode: "you can still use library without any decoding (just for obtaining raw frames from RTSP source)" — raw H.264/H.265 NAL units and audio samples via `RtspClientListener` callbacks, "e.g. for muxing to MP4". Also RTSP/RTSPS over TCP/UDP, AAC LC / G.711 audio, Basic/Digest auth. This integrates with the existing `CameraLink` → `FramePipeline` → MediaCodec/MediaMuxer design instead of replacing it. (MEDIUM-HIGH: README read directly; JitPack metadata confirms the version)
6. **ffmpeg-kit is retired — do not add it.** Arthenica retired FFmpegKit in January 2025 and removed all binaries from Maven Central in April 2025; `com.arthenica:ffmpeg-kit-*` no longer resolves. A maintained fork (`dev.ffmpegkit-maintained:ffmpeg-kit-*`) exists, but recording/RTSP need none of it. (HIGH)
7. **Variant B (phone-as-camera RTSP server) artifact choice is genuinely unresolved — defer it.** StreamPack restructured at 3.0: the RTSP-server module is `streampack-rtsp` per project docs, but the current Maven Central query for group `io.github.thibaultbee.streampack` (3.0.0-RC) lists only core/ui/services/rtmp/srt artifacts, and the legacy group (`io.github.thibaultbee`, 2.6.1) lists no rtsp extension either. RootEncoder (`com.github.pedroSG94:RootEncoder`, root artifact 2.8.2 on JitPack) is the more certain alternative. Variant B is optional scope — decide at phase entry after verifying the actual published coordinates. (MEDIUM)
8. **The reverse-engineering toolchain for PTZ/settings/talk-back is unchanged and validated.** mitmproxy 11.0.2 on Python 3.11 (or 12.2.3 on 3.12), apk-mitm 1.3.0 + Apktool 2.12.1, jadx 1.5.6 per-dex / `--single-class` — all already set up in v1.0. No new capture tooling is needed. (HIGH — carried from validated v1.0 research)

---

## Recommended Stack

### Core technologies (new for this milestone)

| Technology | Version | Purpose | Why recommended | Conf. |
|---|---|---|---|---|
| Android `MediaMuxer` (MP4) | platform API, available at minSdk 26 | Record live stream to MP4 from the existing pre-decode frames | Zero dependency, no vendor surface. MP4 + H.264/H.265 + AAC is exactly our stream. Docs are explicit: MP4 supported since API 18; HEVC in MP4 since API 24 (fine at minSdk 26); B-frames in MP4 since API 24; csd via `addTrack`; chronological per-track writes. Vendor's own mp4v2 recorders add a proprietary JNI surface + LGPL mp4v2 for no benefit. | HIGH |
| Android `MediaCodec` AAC encoder (`audio/mp4a-latm`) | platform | Talk-back upstream AAC encode (if the camera accepts AAC); G.711→AAC transcode when a recorded MP4 needs audio on TUTK-path cameras | Platform encoder is required anyway to put AAC in the MP4 when the source audio is G.711 (MediaMuxer MP4 accepts only AAC/AMR audio). No third-party AAC encoder needed — vendor `libVoAACEncoder.so` is redundant. | HIGH |
| Android `AudioRecord` + `MediaRecorder.AudioSource.VOICE_COMMUNICATION` | platform, minSdk 26 | Talk-back microphone capture | `VOICE_COMMUNICATION` engages the platform AEC path (`AcousticEchoCanceler`), which suppresses the camera-speaker echo for push-to-talk. The vendor instead runs WebRTC APM (`libwebrtc_apm.so`/`libmi_aec.so`, `com.xiaoyi.p2pservertest.audio.MobileAEC` JNI) — rejected for us: heavy, unknown JNI contracts, platform AEC suffices for push-to-talk; revisit only if on-device echo is unacceptable. | HIGH |
| Vendor `libG726Android.so` + Java binding `com.encoder.util.EncG726` | from the user's own Yi Home APK (extract task) | G.726 upstream encode for talk-back **only if** dex/mitm research confirms G.726 | JNI FQCN verified from ELF exports in both ABIs (`g726_enc_state_create`, `g726_enc_state_destroy`, `g726_encode`). Adding it is a 3-line change to the existing vendor-extraction task (`vendorLibs` + `keepDebugSymbols` + re-pin `vendor-natives.sha256`) plus one plain-Java static-native class — same convention as the four P2P libs. | HIGH (libs) |
| `com.github.alexeyvasilyev:rtsp-client-android` | 7.1.1 (JitPack) | RTSP sources as a new `CameraLink` (variant A); feeds the existing decode/record pipeline | Apache-2.0; min API 24 (compatible with minSdk 26); RTSP/RTSPS over TCP/UDP incl. multicast; H.264/H.265/AV1 video; AAC LC / G.711 audio; Basic/Digest auth; SRTP via SDES. Decisive feature: no-decode raw NAL/sample callbacks, so frames flow through the existing `FramePipeline` (decode + MediaMuxer recording work unchanged). Active project (450★, releases through 7.x). | MEDIUM-HIGH |
| `androidx.work:work-runtime-ktx` | **2.9.1** (Google Maven) | Background polling of the cloud event feed for notifications | Standard AndroidX answer for periodic background work without vendor push. 2.9.1 is the last release compatible with compileSdk 34 (2.10.0 is compiled against SDK 35). `PeriodicWorkRequest` floor is 15 minutes (`MIN_PERIODIC_INTERVAL_MILLIS = 900_000`) — acceptable for background notifications since the in-app foreground poller gives live updates. | HIGH |
| Jetpack Compose `LazyVerticalGrid` / `foundation` | already in BOM 2024.02.00 | Grid 2×2 multi-camera view | No dependency: 4 tiles = 4 independent `SurfaceView` + `MediaCodec` sessions. The only real constraint is device decode concurrency (verify `MediaCodecList` max instances on the Mi 9 early; drop audio on non-focused tiles, reuse the existing audio policy). | HIGH |

### Supporting libraries

| Library | Version | Purpose | When to Use |
|---|---|---|---|
| `androidx.work:work-testing` | 2.9.1 | WorkManager unit tests (`TestListenableWorkerBuilder`) | For Robolectric tests of the poll worker (Robolectric 4.11.1 already on classpath) |
| `androidx.core` NotificationManager/channels | existing (core-ktx 1.12.0) | Notification channel + posting | No addition. `POST_NOTIFICATIONS` is already declared in the manifest but unused — v1.1 adds the runtime request and the channel |
| Variant B RTSP server: `io.github.thibaultbee.streampack:streampack-rtsp` **or** `com.github.pedroSG94:RootEncoder` | 3.0.0-RC (StreamPack, Maven Central) / 2.8.2 (RootEncoder, JitPack) | Serve RTSP from the old phone in "camera mode" | **Deferred** — optional scope. Verify actual published coordinates at phase entry (finding 7). If neither fits, hand-rolled Camera2+MediaCodec+RTP server (~1–2k lines) is the fallback, matching the codebase's no-magic style |
| `androidx.hilt:hilt-work` | 1.2.0 (optional) | Hilt-injected workers | Optional convenience; same androidx.hilt version family already used (`hilt-navigation-compose` 1.2.0). Alternative: default WorkManager init + `EntryPointAccessors`, zero new deps |
| Existing reuse (no new libs): `AdtsParser.audioSpecificConfig`, `NalUtils`, `CameraLink.sendIoCtrl/ioCtrlReplies/transportBigEndian`, vendor extraction task, `SnapshotSaver` pattern | — | csd-0 for MP4, SPS/PPS csd for video, PTZ-over-P2P send path, vendor lib packaging, file-writing conventions | Always |

### Development tools

| Tool | Purpose | Notes |
|---|---|---|
| mitmproxy 11.0.2 (Python 3.11) + apk-mitm 1.3.0 + Apktool 2.12.1 + jadx 1.5.6 | Reverse the PTZ/settings cloud endpoints and the talk-back upstream framing from the vendor app | Unchanged from v1.0, already validated on this PC. jadx `--single-class com.tnp.TnpCamera` (classes7.dex) and the `AVIOCTRLDEFs` class are the first targets for PTZ IOCTRL ids and the audio-upload direction |
| Python 3.11 probe scripts (`tools/`, `-I`) | Probe candidate control endpoints (`v8/device/control` and mitm-discovered variants) before writing Kotlin | Reuse the M-HTTP signer pattern; value-free logging (GRACE redaction) |
| MediaMTX | **v1.21.4** (single static binary, no admin, MIT) | Local RTSP test server on the PC for JVM/device testing of the RTSP `CameraLink` and later of variant B (publish from a file or a second source; no real RTSP camera needed in CI-style checks) |
| Physical Mi 9 over adb | Device-only verification (no emulator on this host) | MediaMuxer Annex-B acceptance, concurrent decoder count, AEC quality, talk-back round-trip — all physical-device checks |

## Installation

```kotlin
// settings.gradle.kts — JitPack is needed ONLY for the RTSP client (variant A).
// FAIL_ON_PROJECT_REPOS stays; add the repo in dependencyResolutionManagement.
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        maven { url = uri("https://jitpack.io") } // com.github.alexeyvasilyev:rtsp-client-android
    }
}

// app/build.gradle.kts — new dependencies for v1.1
dependencies {
    implementation("androidx.work:work-runtime-ktx:2.9.1")                 // event notifications (polling)
    implementation("com.github.alexeyvasilyev:rtsp-client-android:7.1.1")  // RTSP CameraLink (variant A)
    testImplementation("androidx.work:work-testing:2.9.1")                 // worker unit tests
    // Optional: implementation("androidx.hilt:hilt-work:1.2.0") + ksp androidx.hilt:hilt-compiler
}
```

```kotlin
// app/build.gradle.kts — ONLY if dex/mitm research confirms G.726 talk-back upstream:
// 1) vendorLibs += "libG726Android.so"  (and add it to jniLibs.keepDebugSymbols)
// 2) re-pin app/vendor-natives.sha256 (hashes change per source APK; use -PvendorNativesAccept=true after review)
// 3) write a plain-Java binding (GRACE JNI convention, static native, exact FQCN):
//    package com.encoder.util;
//    public final class EncG726 {
//        public static native long g726_enc_state_create(int rate, int mode);   // verify param shapes in dex
//        public static native void g726_enc_state_destroy(long state);
//        public static native byte[] g726_encode(long state, byte[] pcm);       // verify param shapes in dex
//    }
```

```xml
<!-- AndroidManifest.xml additions -->
<uses-permission android:name="android.permission.RECORD_AUDIO"/>                <!-- talk-back; runtime request -->
<uses-permission android:name="android.permission.FOREGROUND_SERVICE"/>          <!-- variant B only -->
<uses-permission android:name="android.permission.FOREGROUND_SERVICE_CAMERA"/>   <!-- variant B FGS type -->
<uses-permission android:name="android.permission.CAMERA"/>                      <!-- variant B only -->
<!-- POST_NOTIFICATIONS is already declared; v1.1 adds the channel + runtime request (API 33+).
     RTSP cleartext: a raw-socket RTSP client is outside Network Security Config's HTTP-stack scope;
     if the chosen library routes via OkHttp/HttpURLConnection, allow cleartext for user-entered hosts then. -->
```

Permissions summary by feature: talk-back = `RECORD_AUDIO`; notifications = none new (runtime request for the existing `POST_NOTIFICATIONS`); MP4 to app-specific dirs = none (scoped storage); grid = none; PTZ = none; variant A RTSP = none; variant B camera mode = `CAMERA` + FGS camera type.

## Alternatives Considered

| Recommended | Alternative | When to Use Alternative |
|---|---|---|
| `MediaMuxer` for MP4 | Vendor mp4v2 recorders (`MP4Recorder` / `Mp4V2Native` / `libFFMuxing.so`) | Never — proprietary JNI surface, LGPL mp4v2, zero added capability |
| `MediaMuxer` | ffmpeg-kit (`com.arthenica:*`) or its fork (`dev.ffmpegkit-maintained:*`) | Only if a later milestone needs real transcoding/post-processing; the original is dead (binaries removed 2025-04) |
| rtsp-client-android 7.1.1 | `androidx.media3:media3-exoplayer-rtsp:1.11.1` | Only if you accept ExoPlayer's own rendering pipeline: no raw-sample access (MP4 recording from the RTSP source becomes impossible), extra buffering latency, and a likely compileSdk bump (media3 1.11.x era targets SDK 35). Keep media3 off the live path |
| rtsp-client-android | Hand-rolled RTSP/RTP client (raw sockets, DESCRIBE/SETUP/PLAY, RTP interleaved/FU-A depacketizer) | Only if JitPack is unacceptable. Realistic cost: 1.5–2k lines plus RTCP/NTP/sprop edge cases; rtsp-client-android's Apache-2.0 license poses no conflict |
| WorkManager 2.9.1 | WorkManager 2.12.0 | Only together with a deliberate compileSdk→35 (+ likely AGP bump) decision |
| WorkManager periodic | Always-on foreground `dataSync` service polling every N seconds | Never for v1.1: battery/Doze hostile, and `dataSync` FGS gets a 6-hour daily cap on newer Android versions. In-app foreground polling while the app is visible + 15-min WorkManager polls in background is the intended shape |
| StreamPack / RootEncoder (variant B) | Hand-rolled Camera2+MediaCodec+RTP RTSP server | When the published artifacts don't fit (see finding 7) or when variant B is scheduled and full control of the FGS lifecycle is wanted |
| Platform AEC (`VOICE_COMMUNICATION`) | Vendor WebRTC APM (`libwebrtc_apm.so`, `libmi_aec.so`) | Only if device-verified echo remains unacceptable with push-to-talk; adds AECM/AGC/NS/VAD JNI surface |
| Pure-Kotlin G.726 encoder (~300 lines) | Vendor `EncG726` JNI | If G.726 is confirmed but adding a 5th vendor lib to the extraction pipeline is rejected; ITU G.726 (ADPCM) is small and well-documented, and only encode is needed |
| MediaCodec AAC encoder | Vendor `libVoAACEncoder.so` (`com.sinaapp.bashell.VoAACEncoder`) | Never — platform encoder covers AAC and is required for MP4 muxing anyway |

## What NOT to Use

| Avoid | Why | Use Instead |
|---|---|---|
| `com.arthenica:ffmpeg-kit-*` | Retired Jan 2025; all binaries removed from Maven Central Apr 2025 — dependency stops resolving | `MediaMuxer` (+ platform codecs); fork `dev.ffmpegkit-maintained` only for future heavy post-processing |
| Firebase Cloud Messaging / `google-services` plugin | The feature explicitly excludes vendor push; FCM also drags a Firebase project and Play-services surface into a vendor-independent client | WorkManager polling + `NotificationManager` channels |
| `media3-exoplayer(-rtsp)` on the live/RTSP path | Renders internally with no public raw-ES tap — MP4 recording from the source stream can't share the pipeline; adds buffering latency | rtsp-client-android callbacks → existing `FramePipeline` |
| Vendor mp4 recorders (`libmp4recorder.so`, `libMp4RecorderNative.so`, `libmp4v2.so`, `libFFMuxing.so`) | Proprietary JNI contracts, LGPL mp4v2, functionality duplicated by platform API | `MediaMuxer` |
| Vendor WebRTC APM libs for talk-back | ~1 MB+ native surface, 20+ JNI methods across `MobileAEC/AGC/NS/VAD`, `GenKey/VerifyKey` license-key calls to reverse | `AudioSource.VOICE_COMMUNICATION` platform AEC |
| WorkManager 2.10.0+ on this build | AAR requires compileSdk 35; build fails or forces a compileSdk bump under AGP 8.2.2 | WorkManager 2.9.1 |
| Random GitHub G.726 "libraries" | No maintained Maven Central artifact exists (codec-named search returned none) — vendoring unmaintained code into a security-sensitive path is worse than the vendor lib | `EncG726` JNI (verified) or a small pure-Kotlin encoder with unit tests |
| G.711/G.726 audio track in MP4 | MediaMuxer MP4 supports only AAC and AMR audio | Record video-only, or decode→`MediaCodec` AAC→mux (only when audio in the file is required) |
| Sending PTZ through the unconfirmed `POST v8/device/control` without capture | The path is provisional; blind probing was the v1.0 failure mode | Mitm-first: capture what the official app sends (cloud HTTP vs P2P IOCTRL), then wire `CameraCommandService` / `CameraLink.sendIoCtrl` to the confirmed surface |

## Stack Patterns by Variant

**PTZ & camera settings (per camera):**
- If mitm shows the official app sending commands as signed cloud HTTP: extend `CameraCommandService` + its `CommandTransport` (Retrofit) — zero new deps.
- If commands ride the P2P session: use the existing generic `CameraLink.sendIoCtrl(type, payload)` / `ioCtrlReplies` / `transportBigEndian` (TNP big-endian, TUTK little-endian). The IOCTRL ids and payload layouts come from dex research (`com.tnp.TnpCamera`, `AVIOCTRLDEFs`) + capture — the stack provides the transport, not the ids.
- Joystick UX: batch deltas at ~2–4 Hz, explicit stop on release; expect unknown reply types to be silently dropped (existing `authOutcome`/`Unknown` semantics).

**Talk-back codec (decide after dex/mitm; all three options are pre-validated above):**
- Upstream AAC → `MediaCodec` `audio/mp4a-latm` encoder (16 kHz mono to start), csd-0 in `MediaFormat`, chunks to a new `CameraLink` audio-source member (none exists today — downstream `setAudioSink` is receive-only).
- Upstream G.726 → `EncG726` JNI (add vendor lib) or pure Kotlin; frame into the link's audio channel.
- Upstream raw PCM (classic PPPP) → straight `AudioRecord` bytes, rate/channels from protocol research.
- Always: `VOICE_COMMUNICATION` source; mic runtime permission; echo check on the physical device with speaker at max.

**MP4 recording:**
- AAC audio → two-track MP4: csd-0 from `AdtsParser.audioSpecificConfig`, strip the ADTS header (`headerLen` is already computed), samples to the muxer.
- G.711 audio (TUTK legacy ids) → video-only MP4 by default; decode→AAC-encode→mux only if audio-in-file is required.
- Video: feed Annex-B access units in MediaCodec-encoder-shaped samples; extract SPS/PPS (`NalUtils`) as csd-0/csd-1. If the Mi 9 rejects start-code samples (device-dependent MediaMuxer behavior), convert to 4-byte length-prefixed AVCC — verify early, one code path.
- H.265 (wire codec id 81) → `MIMETYPE_VIDEO_HEVC` in MP4 (API 24+, safe at minSdk 26).
- Timestamps: `TNPFrameHead` ts ms → `presentationTimeUs`; strictly per-track chronological order (docs requirement).
- File splitting: MediaMuxer is write-once — split on I-frame boundaries every N minutes into new files instead of stitching.

**Grid 2×2:**
- No new dependency. Per-tile `CameraLink` + `VideoDecoder` + `SurfaceView`; battery/resolution policy: SD per tile at count 4 (existing `ResolutionPolicy` per link), audio muted except the focused tile.
- Early device check: maximum concurrent hardware decoder instances on the Mi 9 (`MediaCodecList`/create-and-release probe) — this decides whether 4 tiles degrade gracefully (2 live + 2 snapshot tiles) instead of failing.

**Notifications (local polling, no vendor push):**
- `PeriodicWorkRequest` (15-min floor) with network constraint + backoff; store last-seen event id in the existing Room `app_meta` (no schema change) or worker input Data.
- Foreground: the app already owns a 5-minute refresh gate on the event feed — reuse it for in-app live updates; background polls compare newest id and post through one `NotificationChannel` (`POST_NOTIFICATIONS` runtime on 33+; permission already declared, nothing consumes it yet).
- Deep-tap navigation: notification intent → existing `when`-based shell (no nav-graph dependency introduced).

**RTSP (variant A):**
- rtsp-client-android in no-decode mode: wrap it in a new `RtspCameraLink : CameraLink` (start/close/state flow/`LinkMode.LAN`-like mapping) so `FramePipeline`, decode, snapshot, and recording are transport-agnostic as designed.
- Audio: AAC LC → existing `AudioPipeline`; G.711 → table decode (v1.0 plan) or video-only.
- TCP/RTSPS first; UDP only on trusted LAN (inbound ports). Credentials: Basic/Digest — store via the existing encrypted-store conventions, never in logs (redaction tests cover it).

**Variant B (phone-as-camera, deferred):**
- Old phone serves RTSP → the main app consumes it through variant A with **zero new client code** — this is the strongest argument for making the old phone speak RTSP.
- Server artifact: verify at phase entry — `io.github.thibaultbee.streampack:streampack-rtsp` (3.0.0-RC, Maven Central, Apache-2.0; RC status + artifact naming uncertainty per finding 7) or RootEncoder 2.8.2 (JitPack; multi-module — confirm the exact module coordinate, e.g. `com.github.pedroSG94.RootEncoder:rtsp`). Last resort: hand-rolled Camera2 + MediaCodec + RTP interleaved server.
- The camera-mode foreground service on targetSdk 34 must declare `android:foregroundServiceType="camera"` with `FOREGROUND_SERVICE_CAMERA` and runtime `CAMERA`/`RECORD_AUDIO`.

**GRACE constraints for all of the above:** every new module carries `START_MODULE_CONTRACT`/`START_MODULE_MAP`/`START_BLOCK_*` + `START_CHANGE_SUMMARY`; module IDs and knowledge-graph/verification-plan entries follow `M-<TOKEN>` (`M-RECORD`, `M-TALKBACK`, `M-RTSP-LINK`, `M-NOTIFY`, `M-GRID-UI` as suggested tokens — final IDs per development-plan conventions). Log markers must be redaction-safe (DIDs, RTSP credentials, serials).

## Version Compatibility

| Package A | Compatible With | Notes |
|---|---|---|
| WorkManager 2.9.1 | compileSdk 34, AGP 8.2.2, Kotlin 1.9.22, Robolectric 4.11.1 tests | 2.10.0+ requires compileSdk 35 (androidx release notes); upgrade only as part of a compileSdk/AGP bump decision |
| rtsp-client-android 7.1.1 | minSdk 26 (needs API 24), JitPack repo addition, Apache-2.0 | Kotlin consumer compatible with 1.9.22; it is an Android lib — JVM unit tests need Robolectric seams or a thin port layer around `RtspClient` |
| `MediaMuxer` MP4 + HEVC | API 24+ at runtime | Safe at minSdk 26; H.264 MP4 since API 16; B-frames MP4 API 24+; AV1-in-MP4 (API 34) irrelevant here |
| Vendor `libG726Android.so` | arm64-v8a **and** armeabi-v7a (both verified in the extracted APK) | Adding a 5th vendor lib re-pins `app/vendor-natives.sha256` and extends the extraction task's `vendorLibs` |
| StreamPack 3.0.0-RC | Maven Central, Apache-2.0, Kotlin | Release candidate; RTSP artifact coordinates unverified in this research — re-check at variant-B entry |
| RootEncoder 2.8.2 | JitPack, Apache-2.0 | Root artifact confirmed; multi-module coordinates to confirm at integration |
| MediaMTX v1.21.4 | Windows x64 static binary, no admin | Dev-only test server for RTSP link and variant-B verification |
| mitmproxy 11.0.2 / apk-mitm 1.3.0 / Apktool 2.12.1 / jadx 1.5.6 | Python 3.11 / Node ≥14 / Java 8+ / Java 11+ | Unchanged from v1.0 validated toolchain — no re-verification needed |

## Sources

- `_apk/extracted/split_config.arm64_v8a.apk` / `split_config.armeabi_v7a.apk` — ELF `Java_*` export scans of `libG726Android.so`, `libVoAACEncoder.so`, `libMp4RecorderNative.so`, `libmp4recorder.so`, `libmi_aec.so`, `libwebrtc_apm.so`. **HIGH**
- Google Maven metadata: `androidx.work/work-runtime-ktx` (2.9.1 exists; latest 2.12.0), `androidx.media3/media3-exoplayer-rtsp` (1.11.1 stable, 1.12.0-rc01). **HIGH**
- developer.android.com Media supported formats (MP4 muxer codec table: AAC/AMR audio only; HEVC MP4 API 24+; no G.711/Opus in MP4). **HIGH**
- developer.android.com `MediaMuxer` reference (MP4/WebM/3GP; csd via `addTrack`, never `writeSampleData`; chronological per-track writes; codec support table). **HIGH**
- developer.android.com Jetpack WorkManager release notes (2.10.0 compiled against SDK 35) + `PeriodicWorkRequest` 15-minute floor (`MIN_PERIODIC_INTERVAL_MILLIS = 900_000`). **HIGH**
- JitPack metadata: `com.github.alexeyvasilyev:rtsp-client-android` (latest 7.1.1), `com.github.pedroSG94/RootEncoder` (latest 2.8.2). **HIGH**
- GitHub `alexeyvasilyev/rtsp-client-android` README (raw-frame no-decode mode, RTSP/RTSPS TCP/UDP, codec list, min API 24, Apache-2.0). **MEDIUM-HIGH**
- Maven Central search (`streampack` artifacts: legacy `io.github.thibaultbee` 2.6.1 line; `io.github.thibaultbee.streampack` 3.0.0-RC line; **no rtsp artifact in either group's listing**) + project README/docs claim of `streampack-rtsp`. Contradiction left open. **MEDIUM**
- FFmpegKit retirement: Arthenica retirement announcement (2025-01) and downstream build-breakage reports (binaries removed 2025-04); maintained fork `ffmpegkit-maintained/ffmpeg-kit`. **HIGH**
- Maven Central search for `g726` — no codec artifact found. **MEDIUM** (absence claim, one search method)
- MediaMTX releases v1.21.4 (2026-11-15). **HIGH**
- Local project facts: `app/build.gradle.kts` (vendor extraction task, ABI filters, packaging), `app/src/main/java/com/yicamalt/stream/CameraLink.kt` (`sendIoCtrl`, `ioCtrlReplies`, `transportBigEndian`), `AdtsParser.kt` (csd-0 builder), `IoCtrlMessages.kt`, `docs/knowledge-graph.xml` (M-CAMERA-CMD provisional status), `docs/PROJECT_STATUS.md` (ADTS AAC live audio on TNP). **HIGH**

---
*Stack research for: YiCamAlt milestone v1.1 (PTZ, talk-back, MP4 recording, grid, notifications, RTSP sources)*
*Researched: 2026-11-28*
