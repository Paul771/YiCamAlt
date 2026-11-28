# Architecture Research — v1.1 feature integration

**Domain:** Adding PTZ control, talk-back two-way audio, MP4 live recording, 2×2 multi-camera grid, event notifications, and RTSP phone-as-camera to the existing YiCamAlt Android app (Kotlin + Compose + Hilt + Room + vendor P2P pipeline), governed by GRACE.
**Researched:** 2026-11-28
**Confidence:** HIGH for existing-code integration facts (every claim below was read directly from the shipped source); MEDIUM for standard Android platform practice (MediaMuxer/WorkManager/foreground-service patterns, not yet device-verified); LOW for unverified vendor wire payloads (PTZ IOCTRL type, talk-back backchannel codec, IR/settings IOCTRL) — these are reverse-engineering gaps that the PTZ/talk-back phase must close with mitm + dex evidence, exactly like Phase 2/4 did.

---

## 0. Headline findings (read first — they change the plan)

1. **The port layer already anticipates these features.** `CameraLink` (stream/CameraLink.kt v0.4.0) grew generic members in Phase 4 exactly for this: `sendIoCtrl(type, payload)`, `ioCtrlReplies` SharedFlow, link-wide `nextUseCount()`, `transportBigEndian`, `setStreamMode`. PTZ, talk-back speaker-start and IR settings ride these defaults — no `CameraLink` redesign is needed, only new payload builders in `IoCtrlMessages` and (for talk-back) a new audio-write member on the two link implementations.
2. **Talk-back is native-send-capable today on TNP.** `PpppNative.write(handle, channel, buf, size)` already exists and `TnpCodec.CH_AUDIO = 1` is defined; `TnpCameraLink` has a single-writer architecture whose sibling readers already consume ch1 audio — adding an outbound audio queue on ch1 is an extension of an existing pattern. On TUTK the missing primitive is `avSendAudioData` (plus the standard `IOTYPE_USER_IPCAM_SPEAKERSTART = 0x0350/848` IOCTRL; confirmed in Throughtek's public AVAPIs talk-back docs, but Yi's own variant is unverified). The unknown is the outbound codec the camera expects (candidates: codecId 140 PCM, 143 G726, or G711 — the vendored shim `com/tutk/IOTC/` and `com/tnp/` packages contain no `AVIOCTRLDEFs` constants, so nothing in-tree answers this).
3. **PTZ must ride the live session, not the provisional cloud endpoint.** A joystick pan/tilt cannot round-trip HTTP (`POST v8/device/control` in `YiCloudCommandApi` is unconfirmed and too slow); the vendor app sends PTZ as IOCTRL on the P2P link like every other in-session command (resolution 4881, archive 9029/9030...). Keep `CameraCommandService` for low-frequency settings/toggles and route PTZ through a new in-session port over the supervisor's current link — the same pattern `SupervisorArchivePort` already established. The exact PTZ IOCTRL type/payload is a RE gap.
4. **MP4 recording has zero reverse-engineering risk.** The recording hook is a tee at the `DecodableFrameSink`/`AacFrameSink` boundary (the key-frame tee in `DefaultMediaSession` is the precedent). `MediaMuxer` needs AVCC length-prefixed H.264 samples while the pipeline emits Annex-B → one new pure function `NalUtils.toAvcc` plus a muxer adapter. The AAC side is already right: `AudioPipeline` strips the ADTS header and delivers raw access units with `AacConfig.csd0` (verified at AudioPipeline.kt:130) — exactly the AAC sample format MediaMuxer expects. Storage mirrors `SnapshotSaver`'s MediaStore port (Movies/YiCamAlt).
5. **Grid 2×2 needs no supervisor changes.** `LiveSessionSupervisor` is instantiated per-screen today by `LiveViewModel.open()`; a grid host instantiates up to 4 (each tile = supervisor + `DefaultMediaSession` + `VideoDecoder` on its own `media-decoder` HandlerThread + own Surface). Real constraints are resources (4 concurrent hw decoders, relay bandwidth, thermal), audio (one focused tile), and the per-camera single-session rule (`FailedLink(ALREADY_OPEN)` when a tile is also opened fullscreen).
6. **Notifications reuse `AlertSyncService` untouched.** It already implements the 5-minute gate, single-flight, account-safe paging and `app_meta` marks. Add WorkManager periodic (15-min floor) calling `refresh()`, persist a last-notified `event_key` in `app_meta`, and post via a NotificationChannel; `POST_NOTIFICATIONS` is already declared in the manifest, only the runtime request is missing.
7. **RTSP variant A is a new `TransportType` + new Room table, not a CameraLink redesign.** `TransportLinkFactory` dispatches by `P2pCredentials.transport` and already returns `FailedLink(UNSUPPORTED_TRANSPORT)` for unknown types — an `RtspCameraLink` slots in as a third delegate. Critically, RTSP sources must live in a **separate** Room table: `cameras` is wiped and rebuilt by every cloud refresh (`CameraRegistry.cacheCameraList` does `deleteAll()` + insert) and `DatabaseModule` still uses `fallbackToDestructiveMigration()`, so user-entered RTSP sources need an explicit `Migration(3, 4)` or they die on every schema bump.
8. **Build order is driven by unknowns, not by feature value:** zero-RE features first (MP4 recording, notifications), pure composition next (grid), then one mitm/RE phase that closes PTZ + talk-back + settings payloads together, then the new transport (RTSP), with variant B (phone as RTSP server) as an optional separate phase.

---

## Standard Architecture

### System Overview

```text
┌───────────────────────────────────────────────────────────────────────────────────┐
│ PRESENTATION  ui/shell, ui/cameras, ui/live, ui/events, ui/settings               │
│  ┌─────────────┐ ┌───────────────┐ ┌────────────────────┐ ┌────────────────────┐  │
│  │ GridScreen  │ │ PTZ joystick  │ │ talk-back button   │ │ record button +    │  │
│  │ [NEW] 2x2   │ │ overlay [NEW] │ │ press-to-talk[NEW] │ │ notif prefs [NEW]  │  │
│  └──────┬──────┘ └───────┬───────┘ └─────────┬──────────┘ └─────────┬──────────┘  │
│         │  1..4 × LiveViewModel-like hosts   │                       │            │
├─────────┴───────────┴───────────┴───────────┴───────────────────────┴────────────┤
│ SESSION / PORTS (live/)                                                            │
│  LiveSessionSupervisor (one link at a time, retry/stall)  ← unchanged core         │
│  SupervisorArchivePort (existing precedent)                                        │
│  ┌──────────────────┐ ┌───────────────┐ ┌──────────────────────────────────────┐  │
│  │ SupervisorPtzPort│ │TalkBackPort   │ │ RecordingCoordinator [NEW]           │  │
│  │ [NEW] ioCtrl ride│ │[NEW] audio    │ │ start/stop, muxer lifecycle          │  │
│  └──────────────────┘ └───────────────┘ └──────────────────────────────────────┘  │
├───────────────────────────────────────────────────────────────────────────────────┤
│ MEDIA PIPELINE (media/, stream/)                                                   │
│  FramePipeline → DecodableFrameSink ──┬── VideoDecoder (MediaCodec, 1 HandlerThread)│
│                                       └── RecordingTee [NEW] ── MediaMuxer [NEW]  │
│  AudioPipeline → AacFrameSink ────────┬── AacDecoder (AudioTrack)                  │
│                                       └── RecordingTee [NEW] (raw AU + csd-0)     │
│  AudioBackchannel [NEW]: AudioRecord → encoder → link write (ch1 / avSendAudioData)│
├───────────────────────────────────────────────────────────────────────────────────┤
│ TRANSPORTS (stream/, p2p/)                                                         │
│  CameraLinkFactory = TransportLinkFactory ──► TnpLinkFactory | TutkLinkFactory     │
│                                            └─► RtspLinkFactory [NEW, variant A]    │
│  CameraLink defaults: sendIoCtrl / ioCtrlReplies / nextUseCount / setStreamMode    │
├───────────────────────────────────────────────────────────────────────────────────┤
│ DOMAIN / DATA                                                                      │
│  CameraCommandService (settings/toggles; cloud transport provisional)              │
│  AlertSyncService (refresh gate, cache) ──► EventPollWorker [NEW, WorkManager]     │
│  EventNotifier [NEW] (app_meta last-notified key → NotificationChannel)            │
│  Room v3 → v4: + rtsp_sources [NEW] (Migration! not destructive)                  │
│  P2pCredentialStore: + RTSP credentials (encrypted, SEC-04)                        │
└───────────────────────────────────────────────────────────────────────────────────┘
```

### Component Responsibilities

| Component | Responsibility | New / Modified |
|-----------|----------------|----------------|
| `LiveSessionSupervisor` (live/) | one link at a time, bounded reconnect, stall watchdog, `archivePort()` | **unchanged**; gains sibling accessors only if a port needs them |
| `SupervisorArchivePort` (live/) | transport-agnostic archive port over the current session | **precedent** for `SupervisorPtzPort` and `TalkBackPort` |
| `CameraLink` (stream/CameraLink.kt) | session port: `sendIoCtrl`, `ioCtrlReplies`, `nextUseCount`, `setAudioSink` | **modified**: new default member `sendAudioFrame(unit)` + new IoCtrl payload builders |
| `TnpCameraLink` / `TutkCameraLink` (p2p/) | TNP single-writer / TUTK native session | **modified**: outbound audio write path (TNP: ch1 via `PpppNative.write`; TUTK: `avSendAudioData` added to `TutkNative`) |
| `PpppNative` / `TutkNative` (p2p/) | the only seam to vendor .so | **modified**: TUTK gains `avSendAudioData`/speaker IOCTRL support; TNP `write` already exists |
| `FramePipeline`, `AudioPipeline` (stream/) | decrypt/framing → decodable sinks | **unchanged** (recording taps *after* them, as sinks) |
| `VideoDecoder`, `AacDecoder` (media/) | render/playback outputs | **unchanged**; instantiated per grid tile |
| `SnapshotSaver` / `SnapshotStore` (media/) | JPEG → MediaStore port | **precedent** for `RecordingStore` (MP4 → Movies/YiCamAlt) |
| `CameraCommandService` (camera/) | validate + dispatch settings commands | **modified**: routing decision (cloud vs in-session), new command types once RE lands |
| `AlertSyncService` (event/) | gated feed sync into Room | **unchanged**; called from a background worker |
| `YiDatabase` (database/, v3) | Room schema | **modified**: v4 + `RtspSourceEntity` + explicit `Migration(3,4)` |
| `TransportLinkFactory` (p2p/) | dispatch by transport | **modified**: third delegate `RtspLinkFactory` |
| `P2pCredentials` / `TransportType` (camera/) | per-camera link credentials | **modified**: `TransportType.RTSP`, `rtspUrl` field (RTSP credentials stay in the encrypted store, SEC-04) |
| `ConfigModule` (config/) | flags | **modified**: flip `MULTI_CAMERA_VIEW`; new flags `TALKBACK`, `EVENT_NOTIFICATIONS`, `RTSP_SOURCES` |

## Recommended Project Structure (new files only)

```text
app/src/main/java/com/yicamalt/
├── live/
│   ├── SupervisorPtzPort.kt        # PTZ port over the current link (mirror of SupervisorArchivePort)
│   ├── SupervisorTalkBackPort.kt   # press-to-talk port over the current link
│   └── RecordingCoordinator.kt     # session-scoped MP4 recording lifecycle (start/stop/fail-safe)
├── media/
│   ├── Mp4Recorder.kt              # MediaMuxer owner: AVCC+AAC sample feeding, own HandlerThread
│   ├── RecordingStore.kt           # port + MediaStore impl (Movies/YiCamAlt), mirrors SnapshotSaver
│   ├── RecordingTap.kt             # DecodableFrameSink + AacFrameSink tee wrappers
│   └── BackchannelRecorder.kt      # AudioRecord → encoder port on its own thread
├── stream/
│   ├── BackchannelTypes.kt         # outbound audio frame values + encoder port
│   └── IoCtrlMessages.kt (+ PTZ/SPEAKER/AUDIO payload builders, RE-derived)
├── rtsp/
│   ├── RtspCameraLink.kt           # CameraLink impl: RTSP session → VideoUnit/AudioUnit
│   ├── RtspLinkFactory.kt          # CameraLinkFactory for TransportType.RTSP
│   ├── RtspClient.kt               # minimal RTSP/SDP/RTP client (pure Kotlin, JVM-testable)
│   ├── RtpDepacketizer.kt          # RTP → Annex-B H.264 / ADTS AAC fragments (pure Kotlin)
│   └── RtspModule.kt               # Hilt wiring into TransportLinkFactory
├── push/                            # M-PUSH (planned module id already exists in the graph)
│   ├── EventPollWorker.kt          # WorkManager periodic 15-min worker
│   ├── EventNotifier.kt            # diff vs last-notified key → notification + channel mgmt
│   └── PushModule.kt               # Hilt (androidx.hilt:hilt-work) + scheduling helper
├── camera/ or database/
│   └── RtspSourceEntity.kt + RtspSourceDao.kt   # user-entered RTSP camera definitions
└── ui/
    ├── grid/GridScreen.kt + GridViewModel.kt    # 2×2 host, tile state, focused tile
    ├── live/PtzOverlay.kt                       # joystick + settings sheet composables
    └── settings/ (notification prefs + RTSP source screens)
```

### Structure Rationale

- **`live/` keeps every feature port over the session**, exactly like `SupervisorArchivePort` — features never own links, so the one-session-per-camera invariant and the vendor kick budget stay intact.
- **`rtsp/` is a new vertical slice** because it adds a transport (matches the `p2p/` slice pattern) plus a new data source (Room table). Pure-Kotlin client code stays JVM-testable, which is the defining property of every protocol module so far.
- **`push/` finally implements the already-planned `M-PUSH` module** (it exists in docs/knowledge-graph.xml with STATUS planned) instead of inventing a new id.

## Architectural Patterns

### Pattern 1: Port over the live session (the `SupervisorArchivePort` precedent)

**What:** A feature that needs the *current* P2P session does not open its own link; it asks the supervisor for a scoped port bound to the link's live epoch, and re-binds whenever `liveEpoch` changes.
**When to use:** PTZ, talk-back — anything that must ride the same connection as live video.
**Trade-offs:** strict ordering through the single IOCTRL writer (good); the port is null when no link is live (UI must handle "unavailable").
**Example:**

```kotlin
// mirror of archivePort(): returns null while no link is live
suspend fun ptzPort(): SupervisorPtzPort?   // wraps sendIoCtrl + nextUseCount of the current link
```

### Pattern 2: Store port + MediaStore implementation (the `SnapshotSaver` precedent)

**What:** persistence of user media behind a small interface (`suspend save(...): Result`), implemented with MediaStore, a `SnapshotSpec`-style pure target helper per API level, delete-row-on-failure semantics.
**When to use:** `RecordingStore` (MP4 into `Movies/YiCamAlt`, `IS_PENDING` on 29+, legacy permission on 26–28 already handled by the snapshot code shape).
**Trade-offs:** none new — copy the structure; add recording state (Idle/Recording/Failed) as a StateFlow on the coordinator, not the store.

### Pattern 3: Transport-dispatch factory extension (the `TransportLinkFactory` shape)

**What:** a `@Singleton CameraLinkFactory` that `when(transport)` routes to per-transport factories and returns `FailedLink(UNSUPPORTED_TRANSPORT)` for the rest.
**When to use:** `RtspLinkFactory` becomes the third delegate; `FailedLink` gives RTSP-unsupported features (PTZ/talk-back/IR) a natural refusal path.
**Trade-offs:** `P2pCredentials` is vendor-P2P-shaped (p2pId/password/initString); either extend it with optional RTSP fields (smaller diff, but muddies the SEC-04 invariant story) or introduce a sibling `StreamEndpoint` value passed to a widened factory signature (cleaner, touches `CameraLinkFactory` + supervisor). Recommendation: extend `P2pCredentials` with `rtspUrl: String?` and keep the factory signature unchanged — RTSP secrets still go only into `P2pCredentialStore` (encrypted), never Room.

### Pattern 4: Sink tee inside the media session (the key-frame tee precedent)

**What:** `DefaultMediaSession.videoSink` already wraps the pipeline with an observation tee; recording adds a second tap *behind* the pipeline (on `DecodableFrame`/`AacFrame`, post-decrypt), not by touching transport units.
**When to use:** MP4 recording; also useful later for motion detection if ever wanted.
**Trade-offs:** copies of large I-frame payloads; acceptable at recording rates, gate the tap on recording state (`@Volatile` flag) so the zero-cost path stays zero-cost.

---

## Feature-by-Feature Integration

### F1. MP4 recording of the live stream

| Aspect | Decision |
|---|---|
| New | `Mp4Recorder`, `RecordingTap`, `RecordingStore`, `RecordingCoordinator` (live/), `NalUtils.toAvcc` |
| Modified | `LiveViewModel` (record button state + coordinator wiring), `LiveEnvironment` (port injection — the VM-level tap needs **no** pipeline/session change) |
| Integration | tap = decorator on `LiveVideoOutput`/`LiveAudioOutput` (already injectable via `LiveEnvironment`); MediaMuxer on its own HandlerThread; video track from the first key frame, audio track from the first AU; stop = muxer stop+release + MediaStore finalize |
| Format notes | video: Annex-B → AVCC (strip start codes, 4-byte BE length prefix), csd-0/1 from `DecodableFrame.csd`; audio: raw AAC AU + `AacConfig.csd0` (verified current sink payload, AudioPipeline.kt:130); H.265 (wire 81) supported by MediaMuxer with the same treatment |
| Risks | pts time-base differs between `FramePipeline` and `AudioPipeline` (each starts its own nanoTime origin) — the coordinator stamps samples on arrival with one shared clock so A/V drift stays small; video-only fallback when audio is muted/absent; file finalized on `onStop`/`closeScreen` (register in the same lifecycle hooks snapshot/archive use) |

### F2. Event notifications (local polling)

| Aspect | Decision |
|---|---|
| New | `push/EventPollWorker` (WorkManager, `PeriodicWorkRequest` min interval 15 min), `push/EventNotifier` (NotificationChannel + POST_NOTIFICATIONS runtime request), `push/PushModule` |
| Modified | `app/build.gradle.kts` (+`androidx.work:work-runtime-ktx`, `androidx.hilt:hilt-work`/`hilt-compiler`), `YiCamAltApp` (worker factory), `ui/settings` (toggle), `app_meta` keys (`events_last_notified_key` via `EventMetaKeys`) |
| Integration | worker → `AlertSyncService.refresh()` (the 5-min gate already protects the API) → compare newest `event_key`/`timeMs` against the stored last-notified key → post notification per new event (cap N per run), tap → open Events tab / live screen; **no foreground service** (PROJECT.md excludes vendor push; Doze-deferred polling is acceptable) |
| Risks | session in background: `SessionSource.currentSession()` reads EncryptedSharedPreferences without UI — works; 401 in worker → skip silently, next run retries; permission denied on 33+ → feature silently off until user enables |

### F3. Grid 2×2 multi-camera view

| Aspect | Decision |
|---|---|
| New | `ui/grid/GridScreen` + `GridViewModel` (owns up to 4 supervisor+decoder stacks in one scope), tile composable (`AndroidView(SurfaceView)` per tile) |
| Modified | `AppShellScreen` (a grid overlay state mirroring `liveCamera`, entry from camera-list toolbar), `ConfigModule` (`MULTI_CAMERA_VIEW` → true when shipped) |
| Integration | each tile = `LiveSessionSupervisor` + `DefaultMediaSession` + own `VideoDecoder` (own `media-decoder` HandlerThread — 4 threads is fine) + `AacDecoder` created **only** for the focused tile (all others muted); force `setQuality(SD)` on tiles (Relay already defaults SD); entering a tile fullscreen closes its grid session first (factory enforces one-session-per-camera via `FailedLink(ALREADY_OPEN)`) |
| Risks | relay bandwidth ×4, thermal on continuous HD — mitigation: SD-only in grid, HD only after fullscreen; `onStop` stops all supervisors (existing background rule D-10 per session); test on Mi 9 with 2 real cameras + 2 RTSP sources |

### F4. PTZ + camera settings

| Aspect | Decision |
|---|---|
| New | `SupervisorPtzPort`, `IoCtrlMessages` PTZ/settings payload builders (RE-derived), joystick overlay composable, settings sheet (IR mode, recording mode) |
| Modified | `CameraCommandService` (routing: PTZ → in-session port; toggles stay cloud or move in-session once RE confirms), `LiveViewModel`/`LiveViewScreen` (overlay + repeat-at-~200 ms joystick sampling) |
| Integration | joystick delta → `PtzNormalizer` (exists) → port over current link (`sendIoCtrl` on the single writer, `nextUseCount` for generation); works identically LAN/remote; `ioCtrlReplies` consumed for ack/error display |
| Unknowns (RE) | exact PTZ IOCTRL type + payload layout (both transports), IR/night-mode payload. Sources: vendor dex (`_apk/extracted/`, jadx per-dex), vendor app traffic via mitm. The vendored `com/tutk/IOTC/` and `com/tnp/` wrappers contain **no** IOCTRL constant tables, so this must come from capture/dex evidence. `PtzNormalizer`'s ±90° mapping is also a placeholder until the real payload semantics are known |

### F5. Talk-back (two-way audio)

| Aspect | Decision |
|---|---|
| New | `SupervisorTalkBackPort`, `stream/BackchannelTypes` + encoder port (PCM/G711/G726 impls), `media/BackchannelRecorder` (AudioRecord on own thread), speaker-start IOCTRL builders, mic runtime-permission flow |
| Modified | `CameraLink` (new `sendAudioFrame(unit)` default member), `TnpCameraLink` (outbound ch1 writer queue — reader already exists on ch1, `PpppNative.write` exists), `TutkNative` (+`avSendAudioData`, +speaker IOCTRL), manifest (+`RECORD_AUDIO`) |
| Integration | press-to-talk: mute local playback (`AudioPipeline.muted = true`, avoids echo; no platform AEC available here) → AudioRecord 8/16 kHz mono → encoder → frame units with the 24-byte head (codecId per RE finding, transport byte order via `transportBigEndian`) → link write; release-to-stop → AUDIO_STOP/SPEAKERSTOP IOCTRL + unmute |
| Unknowns (RE) | outbound codec (140 PCM / 143 G726 / G711 — yi-hack shows the Yi backchannel hardware is G.711-family on RTSP, but the PPPP wire format must be captured from the vendor app), speaker-start IOCTRL id/payload per transport, whether the camera requires an "audio out format" handshake (`IOTYPE_USER_IPCAM_GETAUDIOOUTFORMAT_REQ` exists in netcam firmware strings). Build the encoder behind a port so the codec choice is one binding, not a rewrite |
| Risks | G.726 needs a pure-Kotlin ADPCM codec (no platform encoder) — small, well-documented reference tables; MIUI audio routing quirks already known (CONTENT_TYPE precedent in AacDecoder) |

### F6. Old phone as camera — RTSP source (variant A), built-in camera mode (variant B)

| Aspect | Decision |
|---|---|
| New (A) | `rtsp/` slice (`RtspCameraLink`, `RtspLinkFactory`, `RtspClient`, `RtpDepacketizer`), `TransportType.RTSP`, `RtspSourceEntity/Dao` (**new Room table** + explicit `Migration(3,4)`), RTSP source add/edit screen, RTSP credentials in `P2pCredentialStore` (SEC-04: URL without credentials in Room) |
| New (B, optional phase) | `cameramode/` slice: CameraX capture → MediaCodec H.264 encoder → minimal RTSP server (push RTP to the connected client) as a **foreground service** (`FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_CAMERA`, type `camera`, ongoing notification), activated from a dedicated screen |
| Modified | `TransportLinkFactory` (+RTSP delegate), `P2pCredentials` (+rtsp field), `CameraRegistry`/`CameraListViewModel` (merge Yi + RTSP sources into one list model; keep cache writes scoped to the cloud table), `AndroidNetworkMonitor` (unchanged) |
| Integration | `RtspCameraLink` emits `VideoUnit(codecId 78/81)`/`AudioUnit` into the same `FramePipeline`/`AudioPipeline` (`password = null` → fail-open decrypt path already correct); `LinkState` machine maps RTSP phases (DESCRIBE/SETUP/PLAY → Connected/Streaming; teardown → Closed); archive/snapshot quality/PTZ/talk-back reported unsupported via `LinkCapabilities`/`sendIoCtrl` defaults |
| Risks | Media3/ExoPlayer RTSP exists but only H.264+AAC with strict SDP and it bypasses the whole pipeline (no CameraLink equivalence) → **hand-rolled minimal client recommended** (RTSP is small: OPTIONS/DESCRIBE/SETUP/PLAY + RTP; TCP-interleaved first, UDP optional); H.265-over-RTSP is a nice-to-have, H.264-only is an acceptable v1; credential parsing/redaction rules needed before the first log line |

---

## Data Flow

### Recording flow (new)

```text
P2P reader → MediaSession.videoSink (tee: observation) → FramePipeline → DecodableFrame
                                                              └→ [NEW] RecordingTap (when recording)
P2P reader → MediaSession.audioSink → AudioPipeline → raw AU   └→ [NEW] RecordingTap
                                                                    ↓
                                    Mp4Recorder (own HandlerThread): AVCC convert, queue sample,
                                    MediaMuxer.writeSampleData → RecordingStore (Movies/YiCamAlt)
```

### Talk-back flow (new)

```text
press-to-talk → mute local AudioPipeline → BackchannelRecorder (AudioRecord)
  → BackchannelEncoder port (PCM/G711/G726) → 24-byte head + payload
  → TalkBackPort (supervisor current link) → TNP ch1 write | TUTK avSendAudioData → camera speaker
release → SPEAKERSTOP/AUDIO_STOP IOCTRL → unmute
```

### Notification flow (new)

```text
WorkManager (15 min, network constraint) → EventPollWorker
  → AlertSyncService.refresh() (existing gate/single-flight)
  → EventNotifier: newest event_key vs app_meta last-notified → NotificationChannel post
  → user tap → Events tab / live screen (AppShellScreen already has the navigation seam)
```

### RTSP flow (new, variant A)

```text
GridViewModel/CameraListScreen → supervisor.start() → TransportLinkFactory
  → RtspLinkFactory → RtspCameraLink: TCP connect → OPTIONS/DESCRIBE/SETUP/PLAY
  → RtpDepacketizer (H.264 FU-A → Annex-B; AAC → ADTS units)
  → VideoUnit(codecId=78)/AudioUnit → same FramePipeline/AudioPipeline → existing render path
```

### State management (unchanged rule)

Every new screen/feature keeps the `sealed interface XxxUiState` + `MutableStateFlow` shape (`LiveViewModel` is the template); recording state, talk-back state, tile states and notification prefs are StateFlows on their ViewModels/coordinators — no new global mutable singletons.

---

## Suggested Build Order

```text
P1  MP4 recording          zero RE, taps existing pipeline, SnapshotSaver precedent, fast device win
P2  Event notifications    zero RE, AlertSyncService reusable, new WorkManager dep isolated
P3  Grid 2×2               pure composition of proven stacks; stress-tests resources; helps P6 testing
P4  PTZ + settings (RE)    one mitm/dex capture phase closes PTZ + IR + speaker-start + backchannel codec
P5  Talk-back              depends on P4's RE evidence; heaviest native change (TUTK avSendAudioData)
P6  RTSP sources (A)       independent; benefits from P3 grid for multi-source view
P7  Phone camera mode (B)  optional separate phase; fg service + RTSP server, largest new surface
```

**Ordering rationale:**
- P1/P2 first because they carry **no vendor-protocol unknowns** and each is a self-contained module — they de-risk the milestone's release cadence while RE evidence for P4/P5 is collected in parallel (one mitm session on the Mi 9 covers PTZ, IR and the talk-back codec together).
- P3 before P4 because grid has no RE dependency but exercises multi-session stability that P6 (and multi-camera RTSP) relies on.
- P5 after P4 because the talk-back wire format and the PTZ payloads come from the **same** capture; splitting them into two phases would duplicate the setup.
- P6 after the pipeline is stable because an `RtspCameraLink` is judged against TNP/TUTK behavior in the same screens; variant B last/optional per PROJECT.md.
- Tech-debt prerequisites: `EventMediaFiles.wipeAll` (on the v1.1 list) should land inside the P2 notifications phase (it touches the same files), and Robolectric ViewModel tests (on the v1.1 list) inside P3 (the first phase that grows ViewModels).

---

## Anti-Patterns

### Anti-Pattern 1: PTZ via the cloud HTTP endpoint for joystick input
**What people do:** keep `POST v8/device/control` (the provisional `CommandTransport`) as the joystick path.
**Why it's wrong:** HTTP round-trips (and an unverified path) cannot support continuous pan/tilt; the vendor app itself drives PTZ over the P2P session.
**Do this instead:** in-session `sendIoCtrl` port; keep the cloud transport only for rare toggles until RE proves otherwise.

### Anti-Pattern 2: Storing RTSP sources in the `cameras` Room table
**What people do:** add RTSP rows to the existing table with `transport="RTSP"`.
**Why it's wrong:** `CameraRegistry.cacheCameraList` does `deleteAll()` + reinsert on every cloud refresh — RTSP rows get wiped; and `fallbackToDestructiveMigration()` erases user data on any schema bump.
**Do this instead:** separate `rtsp_sources` table + an explicit `Migration(3, 4)`; merge the two lists only in the UI/domain layer.

### Anti-Pattern 3: Running MediaMuxer work on the decoder/reader threads
**What people do:** write sample data directly from the `DecodableFrameSink` callback (reader thread) or the `media-decoder` thread.
**Why it's wrong:** muxer I/O stalls the reader → P2P buffer growth and dropped frames; muxer lifecycle races with decoder resets.
**Do this instead:** tap queues frames (bounded, drop-oldest beyond a cap) into `Mp4Recorder` on its own HandlerThread; record only from a stable Streaming state; stop before session close.

### Anti-Pattern 4: A second P2P session per feature (talk-back/recording/PTZ each opening its own link)
**Why it's wrong:** vendor max-session kicks (`-3101`/`-3029`) and doubled relay bandwidth; the supervisor's retry/allowance logic would be duplicated.
**Do this instead:** every feature is a port over the supervisor's current link (Pattern 1).

### Anti-Pattern 5: Encoding talk-back audio with the AAC platform encoder by default
**Why it's wrong:** the camera's backchannel expects a narrowband format (G.711-family/G726/PCM per yi-hack evidence); AAC in is unverified and likely silent.
**Do this instead:** encoder behind a port; decide from the capture; the AAC encoder remains a candidate only if capture proves AAC in the outbound frame head.

### Anti-Pattern 6: Notification polling as a foreground service
**What people do:** a persistent service hitting the feed every minute.
**Why it's wrong:** battery, Doze workarounds, and PROJECT.md explicitly excludes vendor-push machinery; the 5-minute `RefreshGate` would refuse most requests anyway.
**Do this instead:** WorkManager periodic 15-min with network constraint; in-app refresh stays as-is.

---

## Scaling Considerations (device-local, not server)

| Scale | Adjustment |
|---|---|
| 1 camera (today) | current architecture unchanged |
| 2–4 cameras (grid) | 4 decoders/HandlerThreads OK on Mi 9-class hw; enforce SD in grid, audio only on focused tile; watch thermal/battery for long sessions; cap grid at 4 (vendor relay bandwidth, not app code, is the first bottleneck) |
| 4+ cameras / RTSP fleet | lazy tile connect (viewport-first), reconnect budget per tile reused from `Timing` (backoff list), thumbnails via snapshot tap instead of full sessions if the list grows |

**First bottleneck:** simultaneous relay streams (bandwidth + P2P server session limits), not local decode. **Second:** 4 concurrent hw decoders on low-RAM devices — the decoder-per-thread design already isolates failures; a shared-decoder pool is unnecessary at this scale.

---

## Integration Points

### External services

| Service | Integration pattern | Notes / gotchas |
|---|---|---|
| Yi Cloud `v2/alert/list` | existing `AlertSyncService` + `YiRequestSigner` | unchanged; worker must respect the 5-min gate |
| Yi Cloud `v8/device/control` (provisional) | `CameraCommandService`/`CommandTransport` | unconfirmed path — PTZ does NOT depend on it (in-session IOCTRL instead); keep for settings fallback |
| Vendor P2P link IOCTRL | `CameraLink.sendIoCtrl` / `ioCtrlReplies` / `nextUseCount` | the primary carrier for PTZ/settings/talk-back control; payload tables are the RE deliverable |
| Vendor P2P audio channel | TNP ch1 `PpppNative.write`; TUTK `avSendAudioData` (new native method) | TUTK speaker IOCTRL standard value 848 (Throughtek docs); Yi variant unverified |
| MediaStore | `RecordingStore` mirroring `SnapshotStore` | Movies/YiCamAlt; `IS_PENDING` on 29+, legacy permission on 26–28 |
| WorkManager | periodic worker + `hilt-work` | min interval 15 min; Doze may delay runs — acceptable for polling |
| RTSP source (any device/phone) | new `RtspCameraLink` | H.264+AAC(ADTS) first; TCP-interleaved RTP first; credentials encrypted-only |
| Android camera (variant B) | CameraX + MediaCodec encoder + RTSP server in fg service | needs `FOREGROUND_SERVICE` + `FOREGROUND_SERVICE_CAMERA` (targetSdk 34) + type `camera` |

### Internal boundaries

| Boundary | Communication | Notes |
|---|---|---|
| Feature ports ↔ supervisor | `suspend` accessors returning null when no link (archivePort precedent) | re-bind on `liveEpoch` change |
| Recorder/talk-back ↔ media session | sink decorators behind `LiveEnvironment` ports | keeps JVM tests fake-able (existing `LiveEnvironment` is `open`) |
| RTSP link ↔ pipeline | `VideoUnit`/`AudioUnit` with in-tree codec ids | no decrypt path (`password=null` fail-open verified) |
| push/ ↔ event/ | only via `AlertSyncService.refresh()` + Room/app_meta | never a second paging path; keep `EventCacheCleaner` generation semantics |
| Grid host ↔ per-tile sessions | one ViewModel scope, tile state holders or child ViewModels | no shared mutable decoder state |

## Sources

- Codebase (HIGH — read directly): stream/CameraLink.kt, StreamTypes.kt, FramePipeline.kt, IoCtrlMessages.kt, AudioPipeline.kt, AdtsParser.kt, media/VideoDecoder.kt, AacDecoder.kt, SnapshotSaver.kt, live/LiveSessionSupervisor.kt, LiveSessionTypes.kt, DefaultMediaSession.kt, LiveModule.kt, p2p/PpppNative.kt, TransportLinkFactory.kt, tnp/TnpCameraLink.kt (writer/channels), tutk/TutkNative.kt, camera/CameraCommandService.kt, CommandModels.kt, P2pCredentials.kt, event/AlertSyncService.kt, database/YiDatabase.kt, CameraEntity.kt, EventEntity.kt, config/ConfigModule.kt, ui/shell/AppShellScreen.kt, ui/live/LiveViewModel.kt, AndroidManifest.xml, app/build.gradle.kts, .planning/codebase/ARCHITECTURE.md, .planning/PROJECT.md, docs/PROJECT_STATUS.md
- Throughtek AVAPIs talk-back implementation and IO command tables (MEDIUM): `IOTYPE_USER_IPCAM_SPEAKERSTART = 0x0350`, app-side `avSendIOCtrl` → `avSendAudioData` flow — https://www.throughtek.cn/documentcenter/586.html, https://www.throughtek.cn/documentcenter/698.html
- yi-hack project backchannel evidence (MEDIUM): Yi camera backchannel hardware is G.711-family; RTSP backchannel codec/quality quirks — https://github.com/roleoroleo/yi-hack-Allwinner-v2/issues/907, https://github.com/roleoroleo/yi-hack-Allwinner-v2/issues/1083, https://github.com/roleoroleo/yi-hack-MStar/issues/344
- Media3/ExoPlayer RTSP client limitations (HIGH for capability scope): H.264 + AAC(ADTS) only, strict SDP, no HEVC — https://developer.android.com/media/media3/exoplayer/supported-formats, https://github.com/google/ExoPlayer/issues/9210
- Unverified (LOW, must be closed by the PTZ/talk-back RE phase): PTZ IOCTRL type/payload, IR/settings payload, outbound backchannel codecId and speaker-start IOCTRL variant for both TNP and TUTK, `PtzNormalizer` degree semantics

---
*Architecture research for: YiCamAlt milestone v1.1 (PTZ, talk-back, MP4 recording, grid, notifications, RTSP phone-as-camera)*
*Researched: 2026-11-28*
