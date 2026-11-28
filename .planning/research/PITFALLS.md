# Pitfalls Research — v1.1 Feature Additions (PTZ, Talk-back, MP4 Recording, Grid, Notifications, RTSP Phone-as-Camera)

**Domain:** Adding six features to the existing YiCamAlt Android client (vendor TNP/PPPP + TUTK P2P transport, single-HandlerThread MediaCodec pipeline, fail-open FramePipeline, GRACE-governed brownfield)
**Researched:** 2026-11-28
**Confidence:** MIXED — facts about the existing codebase are HIGH (read from source); Android platform constraints are HIGH/MEDIUM (official docs, cross-checked); vendor protocol specifics (talk-back audio format, PTZ command channel on TNP) are MEDIUM/LOW and marked per item

> Evidence base: `app/src/main/java/com/yicamalt/{stream,live,media,camera,event,ui}/` read directly (FramePipeline, VideoDecoder, IoCtrlMessages, CameraLink, LiveSessionSupervisor, CameraCommandService, AudioPipeline/AacDecoder/AudioFrameQueue); `.planning/PROJECT.md` and `.planning/codebase/ARCHITECTURE.md`; the v1.0 `PITFALLS.md` binary findings (PPPP/TUTK JNI surfaces — preserved in Git history before this overwrite). Web claims are sourced at the bottom. Anything vendor-protocol-shaped that is not yet captured on device is flagged **MEDIUM/LOW — confirm via mitm/dex/pcap before building on it**.

---

## Critical Pitfalls

### Pitfall 1: MP4 recording tap back-pressures the frame pipeline and re-triggers the decoder reset storm

**What goes wrong:** The recorder is inserted synchronously into the `FramePipeline → VideoDecoder` chain (e.g. a second `DecodableFrameSink` that muxes inline, or the pipeline sink swapped to fan out serially). One slow `MediaMuxer.writeSampleData` (disk stall, ENOSPC retry) delays `sink.onFrame(...)` in `FramePipeline.forward` (`stream/FramePipeline.kt:96`), the `FrameQueue` (cap 128, hold 256 in `media/VideoDecoder.kt`) fills, and the decoder self-resets with `reason=queue-overflow` — the exact regression the v0.3.2 capacity bump (H-R10) was paid to fix.

**Why it happens:** `onFrame` is a synchronous callback on the producer thread; today it only does `FrameQueue.offer`, which is O(1). A recorder looks like "just another consumer", but muxing is file I/O with unbounded latency, and the pipeline's invariant is fail-open *forward progress*, never wait.

**How to avoid:**
- Tee with a copy: the recorder receives `frame.annexB.copyOf()` plus `csd`/`ptsUs` into its **own** bounded channel with `DROP_OLDEST` semantics (the same policy `VideoDecoder.resetEvents` uses). Never block, never propagate backpressure.
- Muxing runs on its own dedicated thread (its own `HandlerThread` or a plain writer thread). **Never** share the `media-decoder` HandlerThread with MediaMuxer I/O, and never mux on the P2P reader threads.
- The recorder is a *passive observer*: subscribe to `expectGeneration(useCount)` transitions and decoder reset events so it closes the current MP4 exactly when the decoder does.
- Keep the fail-open invariant explicit in the recorder's MODULE_CONTRACT: dropped frames in a recording are logged via `stats()`, never surfaced as decoder resets.

**Warning signs:** With recording ON: `stats().dropped` grows only while recording; decoder reset logs `reason=queue-overflow` appear; live-view stutters in a periodic pattern matching muxer flush cadence. With recording OFF: behavior identical to v1.0 — if it is not, the tap is not passive.

**Phase to address:** Recording phase, task 1 — build the tee + writer thread as the first plan item, before any MediaMuxer code. Add a JVM unit test asserting the tap never blocks the emitting thread (bounded channel + artificial slow consumer).

**Confidence:** HIGH — direct reading of the existing contract (`CHANGE_SUMMARY` in `FramePipeline.kt`: "Fail-open … forwarded (vendor behaviour)") plus `VideoDecoder` reset reasons.

---

### Pitfall 2: MediaMuxer dies on timestamp/order violations and mid-recording stream surgery

**What goes wrong:** Four concrete crashes produce a corrupt or empty MP4:
1. `writeSampleData` throws / MPEG4Writer aborts when per-track presentation times go backwards or duplicate (`MPEG4Writer: do not support out of order frames`).
2. `MediaMuxer.stop()` crashes (`IllegalStateException`) when too many samples were dropped between `start()` and `stop()` or audio/video time bases diverge — the classic "crash at stop" failure.
3. The stream changes identity mid-recording: the existing decoder resets on `format-change` (mime/size/csd differs on a key frame — SD↔HD switch), codec error, surface loss, and generation change (`expectGeneration`). The muxer keeps writing samples of a new stream identity into a track configured for the old format → corrupt file.
4. Disk full surfaces as `writeSampleData returned an error` (ENOSPC), not a convenient exception.

**Why it happens:** MediaMuxer is a strict consumer with none of the tolerance the app's pipeline has. The pipeline's `ptsUs` is app-generated (`maxOf(lastPtsUs + 1, elapsed)`, `FramePipeline.kt:134`) — monotonic *within one armed pipeline*, but `startNs` restarts per arm, and reset()/new link produce a new baseline. Feeding arm-2 timestamps into an open file's track violates the ordering rule silently.

**How to avoid:**
- One file per *generation*: `start()` only when the first key frame with non-empty `csd` arrives for the current generation; on any `expectGeneration` change, decoder reset, or format change → `stop()`+`release()` inside `runCatching` (a stop crash on a partial file is expected), then start a new file on the next generation's first key frame. Never mux across resolutions.
- Re-baseline timestamps per file: subtract the first sample's `ptsUs` so every file starts at 0 and stays monotonic (microseconds).
- Annex-B is what `FramePipeline` already emits — that is exactly what MediaMuxer wants for H.264/HEVC sample data; do not convert to length-prefixed.
- H.265 (`codecId 81`) is supported by MediaMuxer since API 24 (minSdk 26 OK), but verify on the Mi 9 during UAT — do not assume the HEVC muxer path works just because the decoder path does.
- Pre-flight disk space before `start()` and monitor during recording; on low space, stop cleanly and notify rather than crashing.
- Write to an app-specific directory or MediaStore with `RELATIVE_PATH` — no `WRITE_EXTERNAL_STORAGE` needed at target 34.

**Warning signs:** Short recordings work but every >1 min recording fails at stop; recordings break exactly at quality switches; `MediaMuxer` `IllegalStateException` at `writeSampleData` after leaving and returning to the live screen (a new pipeline arm wrote into the old file).

**Phase to address:** Recording phase — the "one file per generation" rule must be in the recorder's MODULE_CONTRACT before MediaMuxer integration; UAT must include an HD↔SD switch mid-recording on the physical device.

**Confidence:** HIGH on ordering/stop/ENOSPC behavior (SO #33095850, RootEncoder #1880, Google issue 360158412, androidx/media #2967); HIGH on format-change mid-stream (it is a coded reset reason in `VideoDecoder.kt`).

---

### Pitfall 3: Talk-back built on a guessed audio format and a guessed speak handshake — silent no-op at the camera

**What goes wrong:** The client encodes mic audio in the wrong codec (AAC vs G.711 µ-law vs G.726 vs PCM), wrong sample rate (48 kHz device default vs camera's 8 kHz), or wrong chunking/framing, and sends it over the session. Everything "works" locally — no exceptions, the vendor send returns OK — but the camera speaker stays silent or emits noise. Debugging drags on because there is no error surface: a wrong-format audio stream is indistinguishable from silence at the transport level.

**Why it happens:** The speak path is vendor-specific and undocumented. The stock TUTK AVAPIs flow (`IOTYPE_USER_IPCAM_SPEAK_START 0x0310` / `SPEAK_STOP 0x0311` IOCTRL, then audio frames on the session) is a *reference*, not a Yi spec; the existing `IoCtrlMessages.kt` proves Yi deviates from stock codes elsewhere (custom 4881/9029, 8190/511 handshake variants, BE vs LE per transport). TNP and TUTK links may need different speak paths. Community precedent (Wyze, also TUTK-based): cameras expect fixed-size PCM/G.711 chunks (1600-byte blocks in wyze-bridge), and each camera generation differs.

**How to avoid:**
- Reverse the speak path from evidence before writing the encoder: grep the Yi Home dex for speak/talk IOCTRL constants and audio-format enums, and capture the official app's talk traffic on the physical device (P2P UDP path → pcap, not mitmproxy; v1.0 Pitfall 2). Byte-exact unit test of the encoder against one captured frame — the same pattern that cracked HMAC signing in Phase 1.
- Gate the feature behind `LinkCapabilities`-style discovery: until the format is confirmed per transport (TNP vs TUTK), talk-back is a no-op with a stable error code (`LinkErrorKind.PROTOCOL`), not a half-working path.
- Mirror the existing audio scaffolding: `AudioPipeline`/`AacDecoder`/`AdtsParser` decode downlink; talk-back needs the *encode* counterpart (PCM 16-bit mono → camera format). Test raw PCM first if the capture shows the camera accepts it.
- One speak session per camera at a time; speaking while the official app is connected collides with vendor per-camera client limits (`CODE_KICK_MAX_SESSION -3101` in `IoCtrlMessages.kt`).

**Warning signs:** Camera acks the speak IOCTRL but never plays audio; audio passes a phone-side loopback test but not the camera; camera plays garbage instead of silence (rate/format mismatch).

**Phase to address:** Talk-back phase step 0 — a capture+reverse sub-plan before any capture/encode code; `LinkCapabilities` extended so the UI knows talk is unsupported per link.

**Confidence:** MEDIUM that Yi uses a standard-ish SPEAK_START flow (cnping/TUTK AVAPIs.java shows the stock client flow; kroo/wyzecam documents TUTK constants), LOW on the exact Yi audio format — must be captured.

---

### Pitfall 4: Echo and audio-focus chaos — talk-back over an open live-audio session

**What goes wrong:** Two feedback loops at once: (a) phone speaker plays camera audio → phone mic picks it up → sent back to camera speaker → re-picked-up by camera mic → full howling loop; (b) camera speaker plays your voice → camera mic picks it up → the camera keeps streaming "live" audio containing your own voice, delayed. AudioRecord + AudioTrack on the same device without an AEC reference is the classic intercom howl (`AcousticEchoCanceler` engages reliably only with `AudioSource.VOICE_COMMUNICATION` + `MODE_IN_COMMUNICATION` and a playback reference on the same audio session).

**Why it happens:** Both directions of the vendor P2P session stay open during talk (the session is bidirectional), and Android has no automatic AEC across arbitrary app streams.

**How to avoid:**
- Ship **half-duplex press-to-talk** like the official Yi app: while the talk button is held, mute the downlink audio path locally (Phase 3 mute precedent: never send vendor `AUDIO_STOP` 769 — keep that convention per `IoCtrlMessages.kt`). This kills loop (a) and most of (b) without depending on fragile device AEC.
- Capture with `AudioSource.VOICE_COMMUNICATION`; attach `AcousticEchoCanceler`/`NoiseSuppressor` to the shared session id as best-effort, never as the primary defense.
- Respect `AudioManager` audio focus and route changes; record the mic on its own thread with a bounded queue (mirror of `AudioFrameQueue`), and declare in the contract which thread feeds the vendor send (not the decoder thread, not the P2P reader thread).
- `RECORD_AUDIO` runtime permission is a hard gate; the UI state machine needs a denied-permission outcome, not a crash.

**Warning signs:** Squeal or echo on the very first device test; your own voice arrives seconds later from the camera; talk works only with headphones.

**Phase to address:** Talk-back phase — half-duplex mute is the v1 UX decision (record it in the contract); AEC is an enhancement behind a flag.

**Confidence:** HIGH on the feedback mechanics and AEC conditions (Android docs + webrtc/AEC issues); MEDIUM that the official app is effectively half-duplex (behavioral observation).

---

### Pitfall 5: PTZ built on the invented `POST v8/device/control` endpoint ships a dead feature

**What goes wrong:** The joystick UI is wired to `YiCloudCommandApi` (`POST v8/device/control`, `code == "20000"` = ack), which PROJECT.md explicitly lists as invented tech debt ("выдуманные пути … v8/device/control"). The model layer (`M-CAMERA-CMD`, `PtzNormalizer`) is ready, so the path of least resistance is: keep the provisional transport, build the screen on top. Result: a feature that passes unit tests and sends requests into the void.

**Why it happens:** The provisional endpoint was *deliberately* made swappable (`EventPaths`-style one-object edit), but nothing forces the swap before UI work starts. Meanwhile the real PTZ path likely differs per network position: vendor apps send PTZ over the live P2P IOCTRL channel when connected (same channel as the confirmed 4881/768 commands) and via cloud control when remote — building only one path leaves half the UX broken.

**How to avoid:**
- PTZ phase step 0 = capture: mitm the official app driving PTZ (HTTPS cloud path on the physical Mi 9 — the v1.0 apk-mitm methodology, Windows 10 without admin, Python 3.11) + pcap of the P2P path. Only after endpoint/IOCTRL id + payload + ack semantics are captured do `CommandTransport` implementations change; `PtzNormalizer` stays.
- Design for a hybrid transport from day one: PTZ while live-viewing = IOCTRL on the open session (low latency); PTZ without a session = cloud endpoint (to be confirmed). `CameraCommandService`'s validate-then-dispatch shape already supports a second `CommandTransport`.
- Add rate limiting + explicit stop semantics before UI: press-and-hold generates a start command and a stop command (community Yi-dome implementations use ~0.3 s step presses; a flooded camera can ignore or misorder commands).
- Keep the model-vs-transport boundary: `M-CAMERA-CMD` models must not grow endpoint-shaped assumptions.

**Warning signs:** A PTZ PR that touches only UI + `YiCloudCommandApi`; no capture evidence in `docs/PROJECT_STATUS.md` for the real endpoint; joystick sends commands continuously while held with no stop-on-release.

**Phase to address:** PTZ phase — capture sub-plan first; the provisional endpoint may only be deleted after the captured one is verified on device (same exit condition as `EventPaths`).

**Confidence:** HIGH that `v8/device/control` is unverified tech debt (PROJECT.md + ARCHITECTURE.md "provisional"); MEDIUM on the P2P-first hypothesis — must be proven by capture.

---

### Pitfall 6: Grid 2×2 breaks hardware-decoder instance limits, per-camera session invariants, and Compose surface rules

**What goes wrong:** Four simultaneous failure classes:
1. **Codec exhaustion.** Real-world hw decoders support ~2–4 concurrent H.264 instances and fewer at 1080p; `maxSupportedInstances` is an upper-bound *hint*, and actual usable count is resolution/vendor-HAL dependent. Four HD decoders fail to create (or silently fall back to slow SW decoders), surfacing as `NoDecoder`/`Failed` statuses at the worst moment (4th cell).
2. **Session invariants.** `CameraLinkFactory` is documented "one session per camera" and `LiveSessionSupervisor` owns "one link at a time" with its reconnect/backoff/stall state machine — naively instantiating four supervisors shares singleton module state (`LiveModule` bindings) or creates four independent retry storms.
3. **Compose surface behavior.** `SurfaceView` punch-through breaks z-order, clipping, and animations in grids/pagers (videos render over dialogs, neighboring cells disappear, green flash on surface recreation — androidx/media #2101, ExoPlayer #7999/#5384/#2321).
4. **Audio contention.** Four `AudioFrameQueue` consumers opening four AudioTracks → focus fights and mixer overload.

**Why it happens:** The v1.0 stack was designed around exactly one live session; the grid multiplies every singleton assumption.

**How to avoid:**
- Probe first, degrade gracefully: at grid entry, read `MediaCodecInfo` caps for the actual mime and start at SD per cell (the `QualityController` SD-on-relay policy already exists); downgrade to "2 visible + 2 paused" or "1 active HD cell + SD others" when caps are tight. Log the probed instance count.
- One coordinator owns N sessions: a `MultiSessionCoordinator` reusing `classify`/`ResumePolicy`/stall logic per link but centralizing retry budget and lifecycle — do not fork four supervisors. Links stay per-camera (invariant intact); never open two sessions to the same camera.
- Grid cells render via `TextureView` (`AndroidView` wrapper) — accepts clipping/animation and avoids punch-through z-order bugs; keep the single-camera fullscreen path on its existing `SurfaceView`.
- Audio: exactly one active cell's `AudioTrack` at a time (tap-to-listen), others muted.
- Bandwidth awareness: 4 streams over relay can exceed cellular throughput; default SD on relay is already house policy — enforce it for grid rather than trusting per-camera defaults.

**Warning signs:** The 4th tile shows `NoDecoder` or reconnect loops while 3 are fine; grid cells black after rotation or after returning from background; a dialog renders *under* video; audio from two cameras simultaneously.

**Phase to address:** Grid phase — a decoder-caps probe + degradation matrix is the first verification-plan entry; physical-device UAT includes a 4-camera mix (2 LAN + 2 relay), rotation, and background/foreground cycles.

**Confidence:** HIGH on instance limits being resolution/vendor-dependent (official MediaCodecInfo docs, practical gists, SO #36356193); HIGH on Compose SurfaceView issues (androidx/media #2101, ExoPlayer issues); HIGH on the codebase invariants (`CameraLink.kt`/`LiveSessionSupervisor.kt` contracts).

---

### Pitfall 7: Local event polling built on WorkManager alone — silent 15-minute floor plus MIUI kills on the very test device

**What goes wrong:** Notifications are implemented as WorkManager periodic work at a "5-minute" cadence (silently bumped to 15 min, then delayed further by Doze/battery optimization — the floor is not a promise), and on the Xiaomi Mi 9 (the UAT device!) MIUI disables background autostart by default and battery saver kills the process outright, so notifications never fire for the primary test user. The team then wastes cycles "fixing" WorkManager, which is working as designed.

**Why it happens:** WorkManager is the correct *tool* but the wrong *promise*; and MIUI/HyperOS is the most aggressive OEM killer (dontkillmyapp) — autostart off by default, battery-saver restriction, recents-lock needed.

**How to avoid:**
- Two-tier design: WorkManager periodic (15–30 min) as the background fallback, plus in-app foreground observation while the app is alive (the v1.0 event service already has polling-shaped fetch, a 5-min gate, and an offline cache — extend it instead of adding a parallel fetch path). Document the UX expectation: "within minutes of app use, eventually otherwise".
- Use the confirmed `/v2/alert/list` endpoint (validated in v1.0 Phase 5) — do not invent a new poll endpoint; incremental polling with a `since` watermark persisted in Room, never re-fetching the full 24 h window each tick.
- MIUI setup must be a first-run UX step (autostart + battery "No restrictions"), with a settings link and a diagnostics probe ("last successful poll at …"). The same guidance applies to the old-phone donor device in the RTSP variant B phase.
- Target 33+ requires the `POST_NOTIFICATIONS` runtime permission — request contextually (when enabling notifications), handle "denied twice" by deep-linking to app notification settings; create channels before the first post.

**Warning signs:** Notifications work only while the app is foreground; WorkManager jobs run at 15+ min regardless of the requested interval; on the Mi 9 nothing fires after app swipe-away; unit tests pass but UAT shows a stale "last poll".

**Phase to address:** Notifications phase — MIUI onboarding + permission request are v1 scope, not polish; verify with a real 30-minute background soak on the Mi 9 (airplane on/off, swipe-away, battery saver on).

**Confidence:** HIGH (official Doze/WorkManager docs; dontkillmyapp.com/xiaomi; Mi.com autostart FAQ); HIGH on `POST_NOTIFICATIONS` (official behavior-changes docs).

---

### Pitfall 8: RTSP phone-as-camera shoehorned into the wrong layer — two decode paths, two pipeline semantics

**What goes wrong:** Two opposite mistakes:
- **Variant A (RTSP source):** implement RTSP by decoding via Media3/ExoPlayer's RTSP module (or another playback library) into its own renderer — bypassing `FramePipeline`/`VideoDecoder` entirely — creating a second decode path that duplicates decoder catalog, recording, snapshot, and grid logic. Or the inverse: map RTSP frames into `VideoUnit` with guessed fields (codecId, keyframe flags, csd) that violate the pipeline's contract, silently feeding garbage into `NalUtils`/`IFrameDecryptor` assumptions.
- **Variant B (camera mode FGS):** start the camera foreground service from boot or from background — with targetSdk 34, `camera`/`microphone` FGS types throw `ForegroundServiceStartNotAllowedException`/`SecurityException` unless the app is visible — so "auto-start camera mode on boot" is not achievable on API 34, and a headline requirement fails in testing.

**Why it happens:** RTSP looks like "just another link", and FGS looks like "just a service" — both ignore platform rules that only bite at target 34.

**How to avoid:**
- **Variant A:** define RTSP as a new `CameraLink` implementation that *emits into the same `VideoUnit`/`FramePipeline` contract* (codecId mapped to `VideoCodec` wire ids, key-frame flag from NAL type, csd via `NalUtils.parameterSets` — the pipeline already handles both in-band and SDP-provided parameter sets). Implement a minimal RTSP-over-TCP-interleaved client in-house (DESCRIBE/SETUP/PLAY, `$` framing with correct full-write handling, RTP depacketization for H.264 FU-A), keeping the vendor-agnostic link abstraction and fail-open semantics; use `alexeyvasilyev/rtsp-client-android` as a *reference* rather than a hard dependency (its decode path does not fit the contract). Map RTP 90 kHz timestamps to `ptsUs` with 32-bit wraparound handling and re-baselining per link arm — do not trust RTP timestamps as wall clock. Handle RTSP digest auth (common on real cameras), UDP-loss → wait-for-IDR (the pipeline's keyframe gate already implements that — reuse), and reconnects via the supervisor's classify semantics.
- **Variant B:** declare `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_CAMERA` (+`FOREGROUND_SERVICE_MICROPHONE` when audio) as normal permissions, declare the FGS `type` in the manifest, and start the service only while the app is visible (user taps "Start camera mode"). Boot persistence must be honest: on API 34 there is no background start — the user opens the app; MIUI battery exemption is needed on the donor phone (same dontkillmyapp guidance as Pitfall 7). Donor phone floor: Android 8.0+ (minSdk 26) for CameraX — document it.
- Keep variant B behind its own phase (PROJECT.md already marks it optional) — do not let it block variant A or the Yi-camera features.

**Warning signs:** RTSP camera shows picture but snapshot/recording/grid do not work for it (second decode path); RTSP streams garble after a camera reboot (no IDR wait); variant B crashes with `ForegroundServiceStartNotAllowedException` on a boot-receiver test; variant B works in the lab but dies on a Xiaomi donor phone overnight.

**Phase to address:** RTSP phase — contract mapping (`RTSPLink → VideoUnit`) is the first plan item; variant B has its own pre-plan listing FGS/permission/battery constraints as acceptance criteria.

**Confidence:** HIGH on target-34 FGS rules (official docs, behavior-changes page); MEDIUM/HIGH on RTSP client mechanics (Media3 RTSP docs, RTP timestamp references, SO #12089414); MEDIUM on the in-house-client recommendation (opinionated; a proven reference lib exists).

---

### Pitfall 9: New features re-architect the threading the fail-open pipeline depends on

**What goes wrong:** New audio capture threads, muxer threads, and per-cell decoder threads are added without honoring the existing thread topology: the `media-decoder` HandlerThread owns all codec state ("Decoder-thread state (touched only on the HandlerThread)" — `VideoDecoder.kt`), `FramePipeline.onVideoUnit` is `@Synchronized` because units arrive from two reader threads (ch2 I, ch3 P), and the supervisor mutates state on its scope's dispatcher only. The classic accidents: an AudioTrack created on the decoder thread (couples audio lifecycle to codec resets), muxer `release()` called from a coroutine cancellation path while the writer thread is mid-`writeSampleData`, a second pipeline consumer added without synchronization, or the vendor `.so` de-initialized while a talk upload is in flight (crash inside native code, no stack trace).

**Why it happens:** v1.1 features multiply concurrency by design, and the invariants live in CHANGE_SUMMARY comments, not the type system.

**How to avoid:**
- Every new module's MODULE_CONTRACT names its threads explicitly (who owns what, what is `@Synchronized`, what never runs on which thread) — mirroring `VideoDecoder`/`LiveSessionSupervisor` contract style.
- Codec state stays on the decoder HandlerThread; recorder/audio/grid coordinators own their own threads and communicate via bounded queues and `StateFlow`s.
- Teardown is ordered and idempotent: stop talk upload → close audio track → release pipeline sink → release link (the supervisor's "close is bounded, links never retry" rules already model this — reuse, don't bypass). Wrap vendor `.so` calls so a crash-in-native is contained.
- Any new `@Synchronized` surface on the pipeline must be justified against the two-reader-thread invariant, not added reflexively.

**Warning signs:** `SIGSEGV` in vendor `.so` during screen-off/teardown tests; intermittent `IllegalStateException` from MediaCodec or MediaMuxer at stop; deadlocks only after several start/stop cycles (thread leak); a diff that touches `VideoDecoder` thread fields from outside the HandlerThread.

**Phase to address:** Every v1.1 phase, but the shared threading rules should be written once (a short addendum to `docs/development-plan.xml` or a `media/threading` contract) before the first v1.1 implementation phase.

**Confidence:** HIGH (direct reading of the existing contracts).

---

### Pitfall 10: Vendor `.so` build-extraction and ABI rules regress while adding v1.1 dependencies

**What goes wrong:** Adding the first external native/asset-heavy dependency (RTSP reference code, an FFmpeg-based encoder, a new JNI wrapper) collides with the v1.0 packaging: `.so` extraction from the split APKs at build time, arm64-v8a + armeabi-v7a-only ABIs, the pre-commit guard against vendor binaries in Git, and x86 hosts that cannot run live-view. Symptoms: a dependency ships an x86 `.so` → `UnsatisfiedLinkError` on device; a local `.so` gets committed and trips the guard; debug builds package unused libs and break the extraction step's assumptions.

**Why it happens:** The extraction step is load-bearing but invisible during feature work; new dependencies are evaluated only for API fit, not packaging fit.

**How to avoid:**
- Rule for v1.1: **no new native dependencies** unless packaging is part of the plan. Prefer pure-Kotlin implementations (the RTSP client; G.711 encode is ~50 lines of table-driven code) over FFmpeg-class libraries; if a library is unavoidable, filter its `jniLibs` to the two supported ABIs and add the exclusion to the packaging test.
- Re-run the v1.0-style signed-release packaging verification after every dependency change (8 vendor libs, debuggable=false, correct ABIs).
- Keep the pre-commit guard intact; if it false-positives, adjust its patterns deliberately, not by bypassing.

**Warning signs:** A dependency's README mentions `.so`/NDK; unexpected `.so` files in build output; `UnsatisfiedLinkError` only on device (never in Robolectric).

**Phase to address:** Standing constraint for all v1.1 phases; specifically verified in the RTSP phase (first likely dependency) and talk-back phase (first likely encoder).

**Confidence:** HIGH (PROJECT.md constraints + v1.0 release checklist).

---

## Technical Debt Patterns

| Shortcut | Immediate Benefit | Long-term Cost | When Acceptable |
|----------|-------------------|----------------|-----------------|
| Record by re-encoding the *decoded* stream instead of muxing raw Annex-B | No csd/keyframe edge cases; simpler API | Doubles battery/CPU, quality loss, conflicts with fail-open pipeline | Never — raw muxing is strictly cheaper here because csd is already extracted |
| Talk-back sends raw PCM "and let the camera figure it out" | No reverse-engineering of codec | Camera may silently ignore or emit noise; unreliable across firmware | Never — format must be captured; but raw PCM is the *first candidate* to test |
| Grid as four parallel `LiveSessionSupervisor`s | No refactor of the supervisor | Four retry storms, shared-singleton races, unpredictable reconnects | Never — one coordinator owning N links |
| Notifications via foreground-service polling every minute | Fast notifications in the lab | Battery drain, MIUI kills anyway, worse UX | Never; WorkManager fallback + in-app polling is the design |
| PTZ through the provisional cloud endpoint "temporarily" | UI work starts immediately | Ships a dead feature; the provisional path becomes load-bearing (the exact v1.0 debt pattern repeated) | Only for ViewModel tests with a fake transport |
| RTSP handled by a second decode stack (Media3 player) | Fast picture-on-screen demo | Recording/snapshot/grid/archive all fork; two decoder catalogs drift | Never as final design; acceptable as a one-day feasibility spike, deleted after |
| Logging camera serials/PTZ positions for debugging | Quick debugging | RedactionScanner regression; serials in logs (v1.0 redaction rule) | Never — use deviceId index and `██` masking conventions |

## Integration Gotchas

| Integration | Common Mistake | Correct Approach |
|-------------|----------------|------------------|
| Vendor P2P session (TNP/TUTK) | Opening a second session to the same camera for talk-back or recording | One session per camera; speak/record multiplex over the single open link; `-3101` kick is the failure signature |
| PPPP/TUTK IOCTRL channel | Assuming stock TUTK ids (`0x0310/0x0311`) apply verbatim to the TNP path | Mirror the *pattern* of confirmed codes (768/769 audio, 4881 resolution) and confirm Yi-specific ids by capture before dispatch |
| MediaMuxer | Treating `stop()` as safe cleanup | `runCatching { stop() }` + validate file; stop-crash on partial/dropped-sample files is expected — handle before `release()` |
| Mi 9 / MIUI | Assuming WorkManager semantics apply uniformly | Autostart + battery-saver "No restrictions" are user-visible setup steps with diagnostics |
| RTSP camera servers | Ignoring digest auth and server quirks (UDP-only transport, missing `sprop-parameter-sets`) | TCP-interleaved default, digest-auth support, tolerate in-band parameter sets (NalUtils already does), reconnects follow supervisor classify semantics |
| CameraX (variant B) | Releasing the camera on backgrounding; missing camera+mic FGS types | Capture inside a typed foreground service started while visible; screen-off capture verified on the donor phone |
| Room cache vs. polling | Re-fetching the whole window each poll; wiping cache on an empty page | Incremental `since` watermark; the "empty page never writes" invariant from `EventServiceModule` carries into the poller |
| EncryptedAuthStore in background work | Passing tokens through WorkManager `Data` or re-reading the session unsynchronized | Work reads the session via existing `AuthProvider`/`SessionSource` seams; the 401 single-flight refresh path already exists |

## Performance Traps

| Trap | Symptoms | Prevention | When It Breaks |
|------|----------|------------|----------------|
| 4 concurrent HD hw decoders | `NoDecoder`/`Failed` on later cells; thermal throttle | Probe instance caps; grid defaults SD; active-cell-only HD | At 3–4 concurrent 1080p streams on mid-range hw (typical limit 2–4 instances) |
| Muxer I/O on producer/decoder thread | Stutters + queue-overflow resets during recording | Dedicated writer thread + bounded drop-oldest tap | Immediately on any disk stall |
| Talk-back send loop too fast/too slow | Camera plays garbage or choppy audio | Pace chunks to the captured format's frame size/rate (e.g. fixed-size blocks at 8 kHz cadence) | Immediately — wrong pacing mimics wrong format |
| Poll re-fetching the 24 h window per tick | Battery drain, API rate limiting, cache churn | `since` watermark + Room dedupe via the existing 5-min gate | From the first background day |
| One AudioTrack per grid cell | Focus fights, audible overlap, mixer load | Single active-cell audio | Immediately with >1 unmuted cell |
| New `@Synchronized` on the pipeline hot path | Throughput drop, live-view jank | Keep the synchronized surface (`onVideoUnit`/`reset`/`expectGeneration`) minimal; new consumers get their own locks | At high-frame-rate HD streams |

## Security Mistakes

| Mistake | Risk | Prevention |
|---------|------|------------|
| Recorded MP4s written to a shared/public dir | Home video exposed to other apps/backups | App-specific or MediaStore private storage + a designed retention/wipe path (learn from the deferred `EventMediaFiles.wipeAll` debt) |
| Talk-back PCM buffered in logs or crash reports | Home audio snippets leak | Audio buffers never enter Timber; extend redaction scanning to new log paths |
| RTSP camera credentials stored in plain prefs | Credentials readable on rooted donor/collector phones | EncryptedSharedPreferences (the `P2pCredentials` pattern) |
| Notification content embedding camera serials or tokened deep links | Serial/token leakage into system UI and notification backups | Minimal content (`"Движение: Камера 1"` + timestamp); deeplink carries an id resolved in-app, never a token |
| Poll worker embedding auth material in work `Data` | Tokens persist in WorkManager's database | Session read via `SessionSource` at execution time |
| PTZ/IR commands sent without capability validation | Non-Dome cameras receive commands; shared-device surprises | Reuse `CameraCommandService` validation (model/online/PTZ capability) before any transport |

## UX Pitfalls

| Pitfall | User Impact | Better Approach |
|---------|-------------|-----------------|
| Full-duplex talk-back with open live audio | Howling/echo makes the feature unusable on speaker | Press-to-talk with downlink mute (official-app behavior) |
| PTZ joystick with cloud round-trip latency | Camera lags behind the joystick, feels broken | IOCTRL-over-P2P when connected; cloud only when remote; step-move UX (~0.3 s presses) instead of analog streaming |
| Grid defaults to per-camera saved quality | Cellular users hit a bandwidth wall with 4 HD streams | Grid-specific default (SD) + per-cell override; warn on relay |
| Notifications without setup guidance | "It doesn't work" on MIUI devices | First-run checklist (autostart, battery, permission) + diagnostics probe |
| Recording indicator absent | Privacy concern, accidental recordings | Persistent in-screen REC state; documented stop-on-screen-exit policy |
| RTSP camera added with no capability feedback | User expects archive/PTZ/talk to work on an RTSP source | `LinkCapabilities`-style per-source feature matrix on the camera card |

## "Looks Done But Isn't" Checklist

- [ ] **MP4 recording:** plays in VLC *after app kill* (finalized file); survives an HD↔SD switch mid-recording (file splits); recording over relay; disk-full path stops cleanly; no queue-overflow resets in logs with recording on.
- [ ] **Talk-back:** audible through the camera speaker on the Mi 9, on both TNP and TUTK links; permission-denied path shows UI; concurrent official-app session → no kick storm; echo test at max speaker volume (half-duplex mute works); talk while SD archive plays.
- [ ] **PTZ:** real captured endpoint/IOCTRL documented in `docs/PROJECT_STATUS.md`; stop-on-release verified; non-Dome model gets `UnsupportedModel`; camera-offline path; rapid repeated taps do not desync pan/tilt.
- [ ] **Grid 2×2:** 2 LAN + 2 relay mix; rotation; background→foreground (no black/green cells); 4th-cell degradation matches the caps probe; single active audio; back navigation closes all four sessions (no orphan P2P traffic).
- [ ] **Notifications:** 30-minute background soak on the Mi 9 with the app swiped away; POST_NOTIFICATIONS denied path; dedupe across the 5-min event gate; airplane off/on.
- [ ] **RTSP phone-as-camera:** source camera with digest auth; camera reboot mid-stream → reconnect + wait-for-IDR; grid cell shows the RTSP source; recording works through the same pipeline (variant A); variant B: FGS started only while visible, screen-off capture on the donor phone, MIUI exemption steps documented.

## Recovery Strategies

| Pitfall | Recovery Cost | Recovery Steps |
|---------|---------------|----------------|
| Recorder back-pressure regression | MEDIUM | Revert tap to passive copy + bounded queue; re-run H-R10 regression tests (queue-overflow counters back to v1.0 baseline) |
| Corrupt MP4 files in the wild | LOW | Files are throwaway; fix muxer lifecycle; add stop-crash tolerance; no data migration |
| Wrong talk-back format | MEDIUM | Isolated encoder module swap; handshake layer stays; re-test per captured frame — bounded if the encoder is behind an interface |
| PTZ on dead endpoint | LOW | Transport swap behind `CommandTransport`; UI unchanged; delete the provisional endpoint after capture (the designed exit condition) |
| Grid codec exhaustion found in UAT | MEDIUM | Caps-probe degradation matrix; no re-architecture if the coordinator owns sessions |
| MIUI kills notifications | LOW | UX onboarding steps; no code change; diagnostics probe helps users self-serve |
| RTSP second decode path discovered late | HIGH | Fork cost paid twice — prevention (contract mapping first) is the only cheap path; recovery = delete the second stack and re-map to `VideoUnit` |
| FGS start crash on API 34 | LOW | Move the start behind a visible UI action; no manifest rework if types were declared |

## Pitfall-to-Phase Mapping

| Pitfall | Prevention Phase (v1.1 roadmap area) | Verification |
|---------|--------------------------------------|--------------|
| 1. Recorder back-pressure | Recording phase, first plan item | JVM test: slow consumer never blocks the emitter; on-device: `stats().dropped` baseline with recording on/off |
| 2. MediaMuxer order/format-change | Recording phase (contract) | UAT: HD↔SD switch mid-recording; VLC playback of the killed-app file; disk-full drill |
| 3. Talk-back format/handshake | Talk-back phase step 0 (capture) | Byte-exact encoder test vs captured frame; audible playback through the camera on both transports |
| 4. Echo/howling | Talk-back phase (UX decision) | Half-duplex mute verified at max speaker volume; AEC path optional behind a flag |
| 5. PTZ dead endpoint | PTZ phase step 0 (mitm) | Captured endpoint recorded in PROJECT_STATUS; provisional endpoint deleted; joystick stop-on-release trace |
| 6. Grid limits (codec/session/surface/audio) | Grid phase (caps probe first) | 4-camera mixed-transport UAT; degradation matrix exercised; rotation + backgrounding |
| 7. Polling floor + MIUI kills | Notifications phase (UX + design) | 30-min soak on the Mi 9, app swiped away; diagnostics probe shows last poll time |
| 8. RTSP mapping + FGS rules | RTSP phase (contract mapping first; variant B pre-plan) | RTSP source flows through one pipeline (recording/snapshot work); FGS start rules tested on the donor phone |
| 9. Threading invariants | Shared addendum before the first v1.1 phase; enforced per phase | Review gate: thread ownership named in each new MODULE_CONTRACT; teardown soak (start/stop × 20) clean of native crashes |
| 10. Packaging/ABI regression | Standing constraint; checked in RTSP + talk-back phases | Signed-release packaging check after each dependency change; pre-commit guard intact |

**Ordering implication for the roadmap:** the capture-dependent features (PTZ, talk-back) each need a reverse-engineering step *before* implementation; recording and grid are pure integration but touch the same pipeline invariants (tap + caps), so their shared threading addendum should precede both; notifications and RTSP variant A are lower-risk and can interleave; variant B stays optional and last.

## Sources

- Codebase (HIGH): `app/src/main/java/com/yicamalt/stream/{FramePipeline,IoCtrlMessages,CameraLink}.kt`, `media/{VideoDecoder,AudioPipeline,AacDecoder}.kt`, `live/{LiveSessionSupervisor,LiveModule}.kt`, `camera/CameraCommandService.kt`; `.planning/PROJECT.md`, `.planning/codebase/ARCHITECTURE.md`; v1.0 `.planning/research/PITFALLS.md` (binary ground truth for PPPP/TUTK JNI surfaces)
- MediaMuxer ordering/stop/ENOSPC: [SO #33095850](https://stackoverflow.com/questions/33095850/mediamuxer-writesampledata-error), [RootEncoder #1880](https://github.com/pedroSG94/RootEncoder/issues/1880), [Google issue 360158412](https://issuetracker.google.com/issues/360158412), [androidx/media #2967](https://github.com/androidx/media/issues/2967), [MediaMuxer pitfalls (Medium)](https://medium.com/@sandeepraghuraman/pitfalls-when-using-mediamuxer-with-mediacodec-and-camera-4b6b08b5a109)
- Codec instance limits: [MediaCodecInfo maxSupportedInstances (hint semantics)](https://learn.microsoft.com/en-us/dotnet/api/android.media.mediacodecinfo.codeccapabilities.maxsupportedinstances?view=net-android-37.0), [SO #36356193](https://stackoverflow.com/questions/36356193/android-mediacodec-how-many-simultaneous-video-decoding-threads-are-supported), [instance-count gist](https://gist.github.com/8c8fe2697d9131fd683e3fe9aa59dd4b)
- Compose/SurfaceView grid issues: [androidx/media #2101](https://github.com/androidx/media/issues/2101), [ExoPlayer #7999](https://github.com/google/ExoPlayer/issues/7999), [ExoPlayer #5384](https://github.com/google/ExoPlayer/issues/5384), [ExoPlayer #2321](https://github.com/google/ExoPlayer/issues/2321), [Media3 surface types](https://developer.android.com/media/media3/ui/surface)
- Talk-back mechanics: [TUTK AVAPIs.java (cnping/TUTK)](https://github.com/cnping/TUTK/blob/master/TUTK_IOTC_Platform_14W36/Lib/Android/AVAPIs/src/com/tutk/IOTC/AVAPIs.java), [wyzecam TUTK reference](https://kroo.github.io/wyzecam/reference/tutk/tutk), [docker-wyze-bridge audio wiki](https://github.com/mrlt8/docker-wyze-bridge/wiki/Camera-Audio); echo/AEC: [AEC session gist](https://gist.github.com/AkashShahriar55/4565ee61333ab0993fcc6fa81e309243), [Mumble-Unity #23](https://github.com/Bananahavoc/Mumble-Unity/issues/23), [SO AEC applicability](https://stackoverflow.com/questions/73581079/android-echo-cancellation-with-libaudiopreprocessing)
- PTZ precedents: [zsgx1hacks ptz.md](https://github.com/ant-thomas/zsgx1hacks/blob/master/ptz/ptz.md), [nosoop/pppp_api](https://github.com/nosoop/pppp_api), [yi-hack-MStar PTZ issues](https://github.com/roleoroleo/yi-hack-MStar/issues/71)
- Background/polling/notification: [Doze and App Standby](https://developer.android.com/training/monitoring-device-state/doze-standby), [WorkManager 15-min minimum discussion](https://stackoverflow.com/questions/72236143/ways-to-work-around-the-android-workmanager-15-minute-minimum-interval), [dontkillmyapp.com/xiaomi](https://dontkillmyapp.com/xiaomi), [Mi.com autostart FAQ](https://www.mi.com/global/support/faq/details/KA-507611), [POST_NOTIFICATIONS (Compose guide)](https://developer.android.com/develop/ui/compose/notifications/notification-permission), [Android 13 behavior changes](https://developer.android.com/about/versions/13/behavior-changes-all)
- FGS / target 34: [Foreground service types](https://developer.android.com/develop/background-work/services/fgs/service-types), [FGS types required (Android 14)](https://developer.android.com/about/versions/14/changes/fgs-types-required), [background-start exception](https://stackoverflow.com/questions/77919718/android-14-exception-while-starting-foreground-service-with-foreground-types)
- RTSP: [Media3 RTSP docs](https://developer.android.com/media/media3/exoplayer/rtsp), [forcing RTP over TCP interleaved](https://stackoverflow.com/questions/15288527/forcing-android-to-use-rtsp-avp-tcp-interleaved), [UDP loss handling](https://stackoverflow.com/questions/12089414/coping-with-data-loss-for-rtsp-via-udp), [RTP 90 kHz timestamps](https://stackoverflow.com/questions/2439096/h264-rtp-timestamp), [rtsp-client-android reference](https://github.com/alexeyvasilyev/rtsp-client-android), [interleaved framing short-write bug (Luckfox)](https://github.com/LuckfoxTECH/luckfox-pico/issues/381)
- Phone-as-camera: [DigitallyRefined/android-ip-camera](https://github.com/DigitallyRefined/android-ip-camera), [tobi01001/IP_Cam](https://github.com/tobi01001/IP_Cam), [old-phone-as-IP-camera walkthrough](https://medium.com/geekculture/use-your-old-android-phone-as-an-ip-camera-6080d20e7ebb)

---
*Pitfalls research for: YiCamAlt v1.1 — PTZ, talk-back, MP4 recording, grid 2×2, notifications, RTSP phone-as-camera*
*Researched: 2026-11-28*
