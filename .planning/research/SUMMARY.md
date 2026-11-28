# Project Research Summary

**Project:** YiCamAlt — alternative Android client for Yi Home / Yi Dome cameras (milestone v1.1)
**Domain:** Android media/streaming client (brownfield) — vendor P2P camera control, media recording, multi-camera UI, RTSP sources
**Researched:** 2026-11-28
**Confidence:** MEDIUM-HIGH (HIGH for existing codebase and Android platform facts; MEDIUM/LOW for vendor wire formats, which are explicitly pending capture)

## Executive Summary

YiCamAlt v1.0 shipped 2026-11-21; v1.1 extends the working replacement client with PTZ control + camera settings, talk-back two-way audio, MP4 recording of live view, a 2×2 multi-camera grid, local event notifications, and RTSP sources (old phone / external camera), with an optional built-in "phone-as-camera" mode. Expert practice for exactly this feature set is well established by the closest competitors (TinyCam, Wyze, Reolink, Alfred, IP Webcam) and the research confirms it: mux pre-decode H.264 directly to MP4 with platform `MediaMuxer` (nobody re-encodes post-decode), ship half-duplex push-to-talk with downlink mute (echo complaints dominate full-duplex), generate notifications by local polling because third-party apps cannot receive vendor push (TinyCam's FAQ states this explicitly), and treat RTSP sources as just another camera link. Critically, almost nothing new is needed dependency-wise: `MediaMuxer`, `AudioRecord` + `VOICE_COMMUNICATION`, the `MediaCodec` AAC encoder, Compose grid, and `NotificationManager` cover the feature set. The only genuinely new artifacts are WorkManager 2.9.1 (2.10+ requires compileSdk 35; the project pins 34) and one RTSP client for the receive path; ffmpeg-kit is retired (binaries removed 2025-04) and must not be added.

Architecturally the brownfield absorbs the features with minimal structural change: `CameraLink`'s generic IOCTRL members (`sendIoCtrl`/`ioCtrlReplies`/`nextUseCount`/`transportBigEndian`), the `SupervisorArchivePort` precedent, the `SnapshotSaver` MediaStore port, the `TransportLinkFactory` dispatch, and the existing sink-tee pattern each have a direct v1.1 counterpart. The dominant risk is not the features but the vendor protocol: PTZ commands, IR/LED/settings payloads, and the talk-back speaker handshake/outbound codec are uncaptured — DEX shows the vocabulary exists (`IOTYPE_USER_PTZ_*`, `IOTYPE_USER_IPCAM_SPEAKERSTART`) and the vendor ELF confirms `EncG726` JNI exports, but the vendored wrapper packages contain no IOCTRL constant tables, so nothing in-tree answers the payloads. The mitigation is structural: one mitm/pcap/dex capture effort closes PTZ + settings + talk-back together before those UI features are built, while the zero-RE features (recording, notifications, grid) land first and de-risk the release cadence.

Secondary risks are pipeline and environment invariants, not novelty: a recording tap that back-pressures the frame pipeline re-triggers the decoder reset storm v0.3.2 paid to fix; the grid multiplies every single-session assumption (hardware decoder instance caps, the one-session-per-camera invariant, vendor viewer-count kicks via `IOTYPE_WATCH_COUNT`); and the MIUI environment on the Mi 9 (the UAT device) silently kills background polling — MIUI onboarding is v1 scope, not polish. Packaging discipline (no new native dependencies, two-ABI filter, pre-commit vendor-binary guard) is a standing constraint for every phase; adding the vendor G.726 lib for talk-back is the one planned exception, and only if capture confirms G.726 upstream.

## Key Findings

### Recommended Stack

The v1.1 stack delta is deliberately small and platform-first. The full validated v1.0 stack (Kotlin 1.9.22, Compose BOM 2024.02.00, Hilt 2.51, Retrofit/OkHttp, Room 2.6.1, AGP 8.2.2, minSdk 26/target 34, vendor TNP/PPPP + TUTK natives, MediaCodec pipeline) is not re-researched — see `.planning/codebase/STACK.md`. Details in [STACK.md](STACK.md).

**Core technologies (new for this milestone):**
- **`MediaMuxer` (platform)** — MP4 recording from pre-decode frames; csd via `addTrack` never `writeSampleData`, chronological per-track writes; zero dependency and replaces the vendor mp4v2 recorders outright.
- **`AudioRecord` + `AudioSource.VOICE_COMMUNICATION` (platform)** — push-to-talk mic capture with platform AEC; rejects the vendor WebRTC APM (~1 MB, 20+ JNI methods) unless device echo proves unacceptable.
- **`MediaCodec` AAC encoder (platform)** — AAC upstream candidate and G.711→AAC transcode for MP4 audio tracks; vendor `libVoAACEncoder.so` is redundant.
- **Vendor `EncG726` JNI (`libG726Android.so`, exports verified in both ABIs)** — G.726 upstream encode only if dex/mitm confirms it; alternative is a ~300-line pure-Kotlin G.726 encoder. No maintained Maven G.726 artifact exists.
- **`com.github.alexeyvasilyev:rtsp-client-android:7.1.1` (JitPack, Apache-2.0)** — RTSP receive with an explicitly documented no-decode mode (raw NAL/sample callbacks "e.g. for muxing to MP4"), feeding the existing pipeline unchanged. Note: ARCHITECTURE/PITFALLS lean toward an in-house minimal client instead — see Gaps.
- **`androidx.work:work-runtime-ktx` 2.9.1** — background event polling; the last release compatible with compileSdk 34; `PeriodicWorkRequest` floor is 15 minutes.
- **Compose `LazyVerticalGrid` (already in BOM)** — 2×2 tiles = 4 independent supervisor+decoder stacks; no new dependency.

**Critical version requirements:** WorkManager ≤ 2.9.1 on this build; JitPack repo added under `dependencyResolutionManagement` (FAIL_ON_PROJECT_REPOS retained); `com.arthenica:ffmpeg-kit-*` forbidden (retired); no media3 on the live/RTSP path (no raw-sample tap, kills recording-from-source); never FCM; MediaMTX v1.21.4 as the dev-only RTSP test server; the RE toolchain is unchanged and validated (mitmproxy 11.0.2 / apk-mitm 1.3.0 / Apktool 2.12.1 / jadx 1.5.6).

### Expected Features

Detail in [FEATURES.md](FEATURES.md).

**Must have (table stakes, v1.1):**
- PTZ joystick (tap-hold-move, release-stop), gated to PTZ-capable cameras — flagship replacement feature
- Camera settings: IR night vision (auto/on/off) + status LED — cheap wins on the same reversed command path
- Talk-back push-to-talk on vendor-cam live view — highest complexity/risk item; UAT-heavy
- Manual MP4 record of live view (button + REC indicator + saved file) — video-only acceptable for the first cut
- 2×2 grid of up to 4 Yi cameras, tap-through to fullscreen, muted tiles — contingent on the concurrent-session spike
- Local event notifications: polling service, per-camera toggles, quiet hours, tap-to-open — no vendor dependency
- RTSP source (Variant A): add by URL/credentials, live view, snapshot, grid participation — opens the old-phone use case

**Should have (differentiators):**
- No-subscription feature parity with Yi Home (the project thesis — table stakes without paywalls/ads)
- Mixed-brand grid: Yi P2P cameras + RTSP sources in one view (TinyCam proves the demand)
- Notifications without vendor push, thumbnails from the already-local events cache (more reliable than Wyze's)
- Event history beyond the cloud window (natural by-product of the existing Room cache)

**Defer (v1.2+ / v2+):** PTZ presets + patrol; audio track in MP4 recording; ONVIF Profile T talk-back for RTSP cams; recording quota/retention; offline/battery alerts for RTSP sources; sub-stream grid tiles; Variant B camera mode (optional, separate phase); PTZ auto-tracking; on-device AI detection; ONVIF discovery.

**Anti-features (explicitly rejected):** 24/7 DVR recording; vendor push/FCM (never call `/v5/alert/push_prop` — could hijack the official app's notifications); full-duplex talk; simultaneous grid audio; aggressive polling (Wyze ban precedent); on-device detection; touching Yi payment/entitlement endpoints.

### Architecture Approach

Brownfield port-extension, not redesign (detail in [ARCHITECTURE.md](ARCHITECTURE.md)). Every feature becomes a port, sink, or third factory delegate over unchanged v1.0 invariants (fail-open pipeline, one session per camera, single-writer IOCTRL, redaction). ARCHITECTURE.md's headline: "the port layer already anticipates these features" — `PpppNative.write` + `TnpCodec.CH_AUDIO` make talk-back TNP-send-capable today; `AlertSyncService`'s 5-minute gate is reusable as-is; `TransportLinkFactory` already returns `FailedLink(UNSUPPORTED_TRANSPORT)` for unknown transports, so RTSP slots in as a third delegate.

**Major components:**
1. **Feature ports over the live session** (`SupervisorPtzPort`, `SupervisorTalkBackPort`) — mirror `SupervisorArchivePort`; features never own links, so the one-session invariant and kick budget stay intact. Never a second P2P session per feature.
2. **Recording stack** (`RecordingCoordinator`, `Mp4Recorder`, `RecordingTap`, `RecordingStore`) — passive drop-oldest tee behind the pipeline, `MediaMuxer` on its own HandlerThread, one file per generation; storage mirrors `SnapshotSaver` (Movies/YiCamAlt).
3. **RTSP slice** (`rtsp/`: `RtspCameraLink`, `RtspLinkFactory`, client, `RtpDepacketizer`) — new `TransportType.RTSP` emitting into the same `VideoUnit`/`FramePipeline`; user sources live in a **separate** `rtsp_sources` Room table + explicit `Migration(3,4)` (the `cameras` table is wiped by every cloud refresh and migrations are destructive today).
4. **Notification slice** (`push/`: `EventPollWorker`, `EventNotifier`) — WorkManager periodic 15-min calling `AlertSyncService.refresh()`; last-notified key in `app_meta`; channels + `POST_NOTIFICATIONS` runtime request. No foreground service.
5. **Grid UI** (`ui/grid` + `PtzOverlay`) — per-tile supervisor+decoder stacks in one ViewModel scope, caps-probe degradation matrix, SD-only tiles, single active audio cell, TextureView for grid cells (SurfaceView punch-through).

### Critical Pitfalls

Full list in [PITFALLS.md](PITFALLS.md).

1. **Recorder back-pressures the frame pipeline → decoder reset storm** (Pitfall 1, HIGH) — the tap must be a passive observer with copy + bounded drop-oldest queue; muxing never runs on the decoder or P2P reader threads; first plan item of the recording phase, with a JVM test asserting the emitter never blocks.
2. **MediaMuxer dies on timestamp/order violations and mid-recording stream surgery** (Pitfall 2, HIGH) — one file per generation (stop+release inside `runCatching` on any decoder reset/format change), re-baseline pts per file, disk pre-flight; UAT must include an HD↔SD switch mid-recording.
3. **Talk-back built on a guessed codec/handshake — silent no-op at the camera** (Pitfall 3, MEDIUM/LOW until captured) — reverse the speak path from dex + pcap *before* writing the encoder; wrong-format audio is indistinguishable from silence at the transport level; keep the encoder behind a port so the codec choice is one binding.
4. **PTZ wired to the invented `POST v8/device/control` ships a dead feature** (Pitfall 5, HIGH on the debt) — capture first (mitm + P2P pcap); the joystick rides in-session IOCTRL for latency; the provisional endpoint may only be deleted after the captured one is verified on device.
5. **Grid breaks codec instance limits, session invariants, and Compose surface rules** (Pitfall 6, HIGH) — caps probe + degradation matrix first; one coordinator owning N sessions (not four supervisors); TextureView cells; single audio cell; vendor viewer-count kick risk (`IOTYPE_WATCH_COUNT`) spike-tested before UX commitment.

Also load-bearing: **MIUI kills background notifications on the very UAT device** (Pitfall 7) — two-tier design (WorkManager fallback + in-app polling) and first-run MIUI setup are v1 scope; **FGS camera mode cannot start from background on targetSdk 34** (Pitfall 8) — Variant B starts only while visible; **threading invariants** (Pitfall 9) — a shared threading addendum must precede the first v1.1 implementation phase; **packaging/ABI regression** (Pitfall 10) — no new native dependencies unless packaging is part of the plan.

## Implications for Roadmap

Build order is driven by unknowns, not feature value (ARCHITECTURE.md finding 8; PITFALLS ordering implication agrees). Zero-RE features first, capture-dependent features only after the shared capture lands, independent transport last, optional variant last of all.

### Phase 1: MP4 recording of live view
**Rationale:** Zero RE risk; exercises the pipeline tap and threading invariants every later feature inherits; fast device win that de-risks the release cadence.
**Delivers:** `RecordingTap`/`Mp4Recorder`/`RecordingStore`/`RecordingCoordinator`, `NalUtils` Annex-B/AVCC device check, one-file-per-generation contract; the shared threading addendum lands here before any other v1.1 code.
**Addresses:** MP4 manual recording (P1 priority matrix).
**Uses:** `MediaMuxer`, `SnapshotSaver` MediaStore precedent, existing `DecodableFrameSink`/`AacFrameSink`/`AacConfig.csd0`.
**Avoids:** Pitfalls 1, 2, 9, 10.

### Phase 2: Local event notifications
**Rationale:** Zero RE; reuses `AlertSyncService` untouched; the new dependency (WorkManager 2.9.1) is isolated; highest value/cost ratio in the matrix (HIGH value, LOW-MEDIUM cost).
**Delivers:** `push/` slice (worker, notifier, Hilt module), notification channels + `POST_NOTIFICATIONS` runtime request, MIUI onboarding + diagnostics probe, `EventMediaFiles.wipeAll` tech debt.
**Uses:** WorkManager 2.9.1 + `work-testing`, `app_meta` watermark, existing 5-minute refresh gate.
**Avoids:** Pitfall 7 (two-tier design; no foreground-service polling; no invented endpoints).

### Phase 3: Grid 2×2
**Rationale:** Pure composition of proven supervisor stacks; stress-tests multi-session resources before RTSP multi-source arrives (RTSP tiles are judged against TNP/TUTK behavior in the same screens).
**Delivers:** `GridScreen`/`GridViewModel`, decoder-caps probe + degradation matrix, SD-in-grid policy, single-active-audio, Robolectric ViewModel tests tech debt.
**Uses:** Compose foundation grid, per-tile `LiveSessionSupervisor` + `DefaultMediaSession` + `VideoDecoder`.
**Avoids:** Pitfall 6 (caps probe first; one coordinator owning N sessions; TextureView cells); gated by the concurrent-session spike.

### Phase 4: Command-channel RE + PTZ + camera settings
**Rationale:** One mitm/pcap/dex capture closes PTZ IOCTRL, IR/LED payloads, and the talk-back handshake evidence together — splitting them would duplicate setup. PTZ and settings ship only after capture; the provisional `v8/device/control` endpoint is confirmed or deleted.
**Delivers:** captured IOCTRL/payload tables recorded in `docs/PROJECT_STATUS.md`, `SupervisorPtzPort`, joystick overlay + settings sheet, hybrid transport routing (in-session IOCTRL for the joystick; cloud for rare toggles).
**Uses:** validated RE toolchain (mitmproxy/apk-mitm/jadx `--single-class com.tnp.TnpCamera`, `AVIOCTRLDEFs`), `PtzNormalizer`, `CameraCommandService`'s second-`CommandTransport` shape.
**Avoids:** Pitfall 5 (dead endpoint), rate/kick abuse patterns.

### Phase 5: Talk-back
**Rationale:** Depends on Phase 4's capture (speaker-start IOCTRL, outbound codec); heaviest native change (TUTK `avSendAudioData`; TNP ch1 write already exists).
**Delivers:** `SupervisorTalkBackPort`, `BackchannelRecorder`, encoder port with one binding (G.726 / AAC / PCM per capture), half-duplex press-to-talk with downlink mute, `RECORD_AUDIO` flow with denied-permission state.
**Uses:** `PpppNative.write` (TNP, existing), `AudioSource.VOICE_COMMUNICATION`, vendor `EncG726` JNI or pure-Kotlin G.726 (decision follows capture).
**Avoids:** Pitfalls 3 (guessed format) and 4 (echo); one speak session per camera to avoid `-3101` kicks.

### Phase 6: RTSP sources (Variant A)
**Rationale:** The most independent v1.1 feature — no vendor RE, no P2P involvement; unblocks the old-phone use case and feeds the grid built in Phase 3.
**Delivers:** `rtsp/` slice (`RtspCameraLink`, `RtspLinkFactory`, client, `RtpDepacketizer`), `TransportType.RTSP`, separate `rtsp_sources` Room table + explicit `Migration(3,4)`, add/edit screen with encrypted credentials, grid/snapshot/recording participation via `LinkCapabilities` refusals elsewhere.
**Uses:** rtsp-client-android no-decode mode or in-house minimal client (decision at phase entry — see Gaps), MediaMTX for CI-style testing.
**Avoids:** Pitfall 8 (no second decode path — everything emits into the same `VideoUnit` pipeline; digest auth; wait-for-IDR on UDP loss; RTP timestamp re-baselining).

### Phase 7 (optional): Phone-as-camera mode (Variant B)
**Rationale:** PROJECT.md marks it optional and separate; largest new surface (CameraX + encoder + RTSP-server FGS) competing head-on with Alfred; only attempted if Variant A leaves demand unmet.
**Delivers:** `cameramode/` foreground service (`type="camera"`, started only while visible), RTSP server publish — consumed by Variant A with **zero new client code**.
**Uses:** CameraX + `MediaCodec` + chosen server artifact (coordinates unresolved — decide at phase entry).
**Avoids:** Pitfall 8's FGS/target-34 rules; MIUI donor-phone battery guidance.

### Phase Ordering Rationale

- **Zero-RE before capture-dependent:** Phases 1–3 carry no vendor-protocol unknowns and keep the release cadence moving while RE evidence for Phases 4–5 accumulates in parallel.
- **One capture, two phases:** PTZ/settings and talk-back share the same mitm/pcap/dex session; Phase 4 delivers the capture, Phase 5 consumes it — immediate adjacency prevents duplicated setup.
- **Recording before grid:** both touch the pipeline invariants (tap back-pressure, codec concurrency); the shared threading addendum precedes both (Pitfall 9).
- **Grid before RTSP:** grid establishes the multi-session composition that RTSP tiles then plug into, and its caps-probe experience informs the RTSP degradation story.
- **Variant B last/optional:** it reuses Variant A's consumption path entirely and PROJECT.md explicitly scopes it as optional.
- Tech-debt placement: `EventMediaFiles.wipeAll` lands in Phase 2 (same files); Robolectric ViewModel tests in Phase 3 (first phase that grows ViewModels).

### Research Flags

Phases likely needing deeper research during planning (`--research-phase`):
- **Phase 4:** RE capture plan is the deliverable — endpoint/IOCTRL discovery, payload derivation, byte-exact tests against captured frames.
- **Phase 5:** byte-exact backchannel frame capture per transport; codec decision with vendor-lib packaging implications (`vendor-natives.sha256` re-pin).
- **Phase 6 (lite):** client-vs-library decision spike; RTP/SDP/digest-auth edge cases; cleartext policy for user-entered hosts.
- **Phase 7 (if scheduled):** server artifact coordinates verification; FGS/target-34 and donor-phone constraints as acceptance criteria.

Phases with standard patterns (skip research-phase):
- **Phase 1:** MediaMuxer + tee patterns are well documented (device verification of Annex-B/AVCC is a task, not research).
- **Phase 2:** WorkManager + channels are standard AndroidX patterns; MIUI onboarding is documented UX work.
- **Phase 3:** Compose grid UI is commodity; the caps probe is device verification inside the phase plan.

## Confidence Assessment

| Area | Confidence | Notes |
|------|------------|-------|
| Stack | MEDIUM-HIGH | Vendor ELF/dex facts, Maven metadata, and developer.android.com references are HIGH; variant-B server artifact unresolved (MEDIUM); talk-back codec acceptance MEDIUM until captured |
| Features | HIGH | UX patterns and competitor behavior cross-referenced from official support docs, manuals, store listings, forums; vendor-channel feasibility MEDIUM (wire formats not yet captured) |
| Architecture | HIGH | Every integration claim read directly from the shipped source; platform patterns MEDIUM (not yet device-verified); vendor wire payloads LOW (the RE gap Phases 4–5 close) |
| Pitfalls | HIGH | Codebase contracts and platform constraints verified from source and official docs; vendor-protocol specifics flagged MEDIUM/LOW per item with capture-first prevention |

**Overall confidence:** MEDIUM-HIGH — high where planning needs it (architecture fit, platform APIs, feature shape, risk map); LOW only in the three vendor-protocol unknowns that Phases 4–5 exist to close.

### Gaps to Address

- **Talk-back outbound codec + speaker handshake per transport (TNP vs TUTK):** candidates are codecId 140 PCM / 143 G.726 / G.711; nothing in-tree answers it. Close in Phase 4/5 capture; encoder behind a port so the choice is one binding. The vendor-lib addition (5th `.so`, extraction task + `vendor-natives.sha256` re-pin) vs pure-Kotlin G.726 decision follows from it.
- **PTZ IOCTRL id/payload + IR/LED/settings payloads:** same capture; `PtzNormalizer`'s ±90° mapping is a placeholder until real payload semantics are known.
- **MediaMuxer sample format (Annex-B vs AVCC):** the research files disagree — ARCHITECTURE.md recommends converting Annex-B → AVCC; STACK.md and PITFALLS.md say Annex-B by default and convert only if the device rejects it. Resolve in Phase 1's first device task: one code path, `NalUtils.toAvcc` kept as the fallback.
- **RTSP client: dependency vs in-house:** STACK.md recommends `rtsp-client-android:7.1.1` no-decode mode (capability verified from the README); ARCHITECTURE.md/PITFALLS.md recommend a hand-rolled pure-Kotlin client (JVM-testability, packaging discipline) and cite the library only as reference. All three agree the link must emit into the same `VideoUnit` pipeline. Resolve at Phase 6 entry with a short spike; the library's no-decode mode makes it the pragmatic default if the spike confirms the wrap is thin.
- **Grid concurrency on Mi 9:** whether the vendor libs hold 2–4 simultaneous P2P sessions (viewer-count/kick risk) — spike before committing grid UX; decoder instance caps are resolution/vendor-HAL-dependent.
- **Variant B server artifact:** StreamPack 3.0-RC coordinates contradict Maven Central listings; RootEncoder 2.8.2 confirmed but multi-module — verify exact coordinates at phase entry; hand-rolled Camera2+MediaCodec+RTP server is the fallback.
- **WorkManager 2.9.1 pins compileSdk 34:** any 2.10+ upgrade is bundled with a deliberate compileSdk/AGP bump decision, not this milestone.
- **H.265 (HEVC) MP4 muxing on Mi 9:** supported since API 24 on paper; verify during UAT — do not assume the muxer path works just because the decoder path does.

## Sources

### Primary (HIGH confidence)
- **YiCamAlt shipped source (read directly):** `stream/CameraLink.kt`, `FramePipeline.kt`, `IoCtrlMessages.kt`, `AudioPipeline.kt`, `AdtsParser.kt`, `media/VideoDecoder.kt`, `AacDecoder.kt`, `SnapshotSaver.kt`, `live/LiveSessionSupervisor.kt`, `DefaultMediaSession.kt`, `p2p/PpppNative.kt`, `TransportLinkFactory.kt`, `tnp/TnpCameraLink.kt`, `tutk/TutkNative.kt`, `camera/CameraCommandService.kt`, `event/AlertSyncService.kt`, `database/YiDatabase.kt`, `ui/` shell/live; `.planning/PROJECT.md`, `.planning/codebase/ARCHITECTURE.md`, `docs/PROJECT_STATUS.md`
- **Vendor APK ground truth:** `_apk/extracted/` — ELF `Java_*` export scans of `libG726Android.so`, `libVoAACEncoder.so`, `libMp4RecorderNative.so`, `libmp4recorder.so`, `libmi_aec.so`, `libwebrtc_apm.so` (both ABIs); Yi Home 6.9.8 DEX string pool (`IOTYPE_USER_PTZ_*`, `IOTYPE_USER_IPCAM_SPEAKERSTART`, `audio/g711-*`, `mp4a-latm`, `IOTYPE_WATCH_COUNT`, `TNP_IPCAM_KICK`)
- **developer.android.com:** MediaMuxer reference + supported formats table, WorkManager release notes + periodic floor, Doze/App Standby, FGS types (Android 14 changes), `POST_NOTIFICATIONS` behavior
- **Maven metadata:** Google Maven (WorkManager 2.9.1/2.12.0, media3 1.11.1), JitPack (rtsp-client-android 7.1.1, RootEncoder 2.8.2), Maven Central (ffmpeg-kit retirement; StreamPack/RootEncoder listing contradiction)

### Secondary (MEDIUM confidence)
- TinyCam Pro manual/FAQ — H.264-direct-to-MP4 recording pattern, no-vendor-push precedent, per-camera quotas
- Wyze support/forums — multi-camera grid UX, notification thumbnail failure modes to avoid
- Reolink support — two-way audio settings, per-camera notification sounds
- AlfredCamera / IP Webcam — phone-as-camera UX shapes and hardware reality (heat/battery)
- yi-hack issues + Throughtek AVAPIs docs — PTZ verbs, backchannel G.711-family evidence, `SPEAKERSTART = 0x0350` stock flow
- dontkillmyapp.com/xiaomi + Mi.com autostart FAQ — MIUI background-kill behavior
- Stack Overflow / issue trackers — MediaMuxer ordering/stop/ENOSPC, codec instance limits, Compose SurfaceView punch-through

### Tertiary (LOW confidence — needs validation)
- Talk-back outbound codecId candidates (140 PCM / 143 G726 / G711), Yi speaker-start IOCTRL variants, PTZ IOCTRL payload layout, `PtzNormalizer` degree semantics — pending Phase 4/5 capture
- StreamPack `streampack-rtsp` artifact existence — Maven Central listing contradicts project docs
- Whether Yi cameras accept AAC upstream on the talk channel — vendor ships `libVoAACEncoder.so`, suggesting some paths do, but unconfirmed

---
*Research completed: 2026-11-28*
*Ready for roadmap: yes*
