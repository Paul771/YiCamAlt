# Phase 10: Grid 2×2 (мультикамерный обзор) — Research

**Researched:** 2026-12-02
**Domain:** Multi-camera concurrent P2P streaming, hardware `MediaCodec` instance budgeting, Compose `TextureView` 2×2 grid, Robolectric ViewModel testing
**Confidence:** HIGH (codebase contracts & Android SDK APIs verified; Mi 9 concurrent P2P/VPU limits flagged for in-phase device spike)

<phase_requirements>
## Phase Requirements

| ID | Description | Research Support |
|----|-------------|------------------|
| GRID-01 | User can view up to 4 cameras simultaneously in a 2×2 grid; tiles are muted by default; tapping a tile opens fullscreen live view | `GridCoordinator` owns up to `N` (`<= 4`) `LiveSessionSupervisor` + `VideoDecoder` + `TextureView` slots; all tiles start muted (`AudioSwitch.target = null`); tapping a tile tears down grid sessions cleanly before opening `LiveViewScreen` to prevent `ALREADY_OPEN` / `IOTYPE_WATCH_COUNT` conflicts |
| GRID-02 | Grid degrades gracefully per a device caps probe (fewer tiles / SD-only streams) instead of failing P2P sessions; one active audio tile | `DeviceCapsProbe` queries `MediaCodecList(MediaCodecList.REGULAR_CODECS)` + `CodecCapabilities.getMaxSupportedInstances()` (API 23+, minSdk 26) and derives a `GridCaps(maxTiles, forceSd, reason)`; `QualityController.setManual(Quality.SD)` forces `4881` SD streams; `GridCoordinator` enforces a single `activeAudioDeviceId` so unmuting one tile mutes and releases `AacDecoder` on all others |
| DEBT-02 | Grid/ViewModel logic carries Robolectric unit tests, green in the JVM suite without a physical device | `robolectric:4.11.1` + `junit-vintage-engine:5.10.2` already configured in `app/build.gradle.kts`; use `@RunWith(RobolectricTestRunner::class)` + `@Config(application = Application::class, sdk = [33])` (Phase 9 pattern) with `LiveFakes` (`FakeLinkFactory`, `FakeNetworkMonitor`, `FakeCredentialsSource`, fake `LiveVideoOutput`/`LiveAudioOutput`, fake `DeviceCapsProbe`) |
</phase_requirements>

## Project Constraints (from AGENTS.md & DevelopmentPlan)

1. **GRACE Contracts & Markup (`AGENTS.md`):**
   - Every new file must carry `START_MODULE_CONTRACT` / `END_MODULE_CONTRACT`, `START_MODULE_MAP` / `END_MODULE_MAP`, `START_CHANGE_SUMMARY` / `END_CHANGE_SUMMARY`, `START_CONTRACT:<fn>`, and `START_BLOCK_<NAME>` anchors.
   - Update `docs/knowledge-graph.xml`, `docs/development-plan.xml`, and `docs/verification-plan.xml` when adding new modules (`M-GRID-SESSION` / `M-UI-GRID`).
   - Value-free logging (`Timber.d("[Grid][...][BLOCK_...] ...")`): never log `deviceId`, cloud UID, DID, password, or session keys (`SEC-01`).
   - Never put `CameraInfo` / `deviceId` / `P2pCredentials` in `rememberSaveable` or Android `Bundle` (`AppShellScreen.kt:99`).
2. **Phase 8 Threading Addendum (`docs/development-plan.xml:11-18`):**
   - `[VERIFIED: docs/development-plan.xml:12-16]`
     - `<rule-1>`: Every new `MODULE_CONTRACT` names its threads explicitly: who owns what state, what is `@Volatile`, what never runs on P2P reader threads or media pipeline threads.
     - `<rule-2>`: `MediaCodec` / `AudioTrack` state lives only on its own `HandlerThread` (`media-decoder`, `media-audio`).
     - `<rule-3>`: Coordinators communicate via bounded drop-oldest queues and `StateFlow` / `SharedFlow`; emitters never block.
     - `<rule-4>`: Teardown is ordered and idempotent: stop emission -> close audio/track -> release sink -> release link (`runCatching` around platform stop/release); never `release()` concurrently with a running writer from coroutine cancellation.
     - `<rule-5>`: New `@Synchronized` surfaces on the hot pipeline path are only allowed with two-reader justification.
   - `<enforcement>`: Soak test `start/stop x20` clean of native crashes.

## Summary

Phase 10 adds a 2×2 multi-camera grid view (`GRID-01`, `GRID-02`) and closes `DEBT-02` by covering the Grid/ViewModel layer with Robolectric JVM tests. The existing v1.0/v1.1 architecture is already well-prepared for multi-session concurrency: `PpppRuntime` initializes `PPPP_Initialize` with `MAX_SESSIONS = 12` `[VERIFIED: app/src/main/java/com/yicamalt/p2p/PpppRuntime.kt:120]`, `TutkRuntime` initializes `avInitialize` with `MAX_AV_CHANNELS = 32` `[VERIFIED: app/src/main/java/com/yicamalt/p2p/tutk/TutkRuntime.kt:141]`, and both `TnpLinkFactory` and `TutkLinkFactory` store active links in a `ConcurrentHashMap<String, ...>` keyed by `deviceId` `[VERIFIED: app/src/main/java/com/yicamalt/p2p/tnp/TnpLinkFactory.kt:54, app/src/main/java/com/yicamalt/p2p/tutk/TutkCameraLink.kt:872]`. Different cameras (`deviceId`s) can therefore run concurrently across both TNP and TUTK transports, while opening the *same* `deviceId` twice is blocked by `ALREADY_OPEN` `[VERIFIED: app/src/main/java/com/yicamalt/p2p/tnp/TnpLinkFactory.kt:94]`.

The primary technical risks are (1) **device hardware decoder concurrency** (Qualcomm/MediaTek VPU macroblock budgets drop when decoding 4× 1080p streams simultaneously, whereas 4× SD streams fit comfortably), (2) **session handoff** between `GridScreen` and `LiveViewScreen` (tapping a grid tile must stop/drain all grid links before `LiveViewScreen` opens the target camera, otherwise `TnpLinkFactory`/`TutkLinkFactory` will reject the open with `ALREADY_OPEN` or the camera will kick with `CODE_KICK_MAX_SESSION = -3101`), and (3) **Compose `TextureView` slot stability** (each tile needs its own `TextureView` and `VideoDecoder`, never `SurfaceView` which breaks Compose clipping/overlays).

**Primary recommendation:** Build a dedicated `GridCoordinator` (owning up to 4 `GridTileSlot`s, each wrapping a `LiveSessionSupervisor`, `VideoDecoder`, and optional single-active `AacDecoder`) gated by a `DeviceCapsProbe` that inspects `MediaCodecList` `getMaxSupportedInstances()` and enforces SD-only streams (`Quality.SD`) for 3–4 tiles, and run an early Mi 9 concurrent-session spike (2+ cameras, TNP + TUTK) before finalizing the UX.

## Architectural Responsibility Map

| Capability | Primary Tier | Secondary Tier | Rationale |
|------------|-------------|----------------|-----------|
| Hardware decoder capability probing (`DeviceCapsProbe`) | Media / Platform (`media/`) | Grid Coordinator (`grid/`) | Queries `MediaCodecList` / `CodecCapabilities`; pure policy mapping `maxInstances -> GridCaps(maxTiles, forceSd)` |
| Multi-camera P2P session lifecycle (`GridCoordinator`) | Session / Domain (`grid/`) | `LiveSessionSupervisor` (`live/`) | Owns `0..N` `LiveSessionSupervisor` instances, enforces single active audio tile, coordinates clean teardown on navigation/background |
| Per-tile video/audio decoding | Media (`media/VideoDecoder`, `AacDecoder`) | `DefaultMediaSession` (`live/`) | Each active tile has its own `VideoDecoder` (`media-decoder` thread); at most ONE `AacDecoder` (`media-audio` thread) exists across the entire grid |
| 2×2 Grid UI, `TextureView` slots, tap-to-fullscreen | UI (`ui/grid/`, `ui/shell/`) | `GridViewModel` (`ui/grid/`) | `GridViewModel` projects value-free `GridUiState`; `GridScreen` hosts `TextureView` per tile via `AndroidView`; `AppShellScreen` handles Grid ↔ `LiveViewScreen` transitions |

## Standard Stack

No new external libraries are required for Phase 10. All capabilities are covered by the existing stack in `app/build.gradle.kts`:

### Core (Existing in Repo)
| Library | Version | Purpose | Reference |
|---------|---------|---------|-----------|
| Android `MediaCodecList` / `CodecCapabilities` | Android SDK 26–34 (`minSdk = 26`) | Probe hardware H.264/H.265 decoder `getMaxSupportedInstances()` | `[CITED: developer.android.com/reference/android/media/MediaCodecInfo.CodecCapabilities]` |
| `TextureView` + `VideoDecoder` + `AacDecoder` | In-repo (`M-MEDIA-RENDER`, `M-MEDIA-AUDIO`) | Per-tile hardware video decode to Compose-compatible texture; single-tile AAC audio | `[VERIFIED: app/src/main/java/com/yicamalt/ui/live/LiveViewScreen.kt:418-435]` |
| `LiveSessionSupervisor` + `DefaultMediaSession` | In-repo (`M-LIVE-SESSION`) | Per-tile P2P reconnect, stall watchdog, `QualityController` SD forcing | `[VERIFIED: app/src/main/java/com/yicamalt/live/LiveSessionSupervisor.kt:80-92]` |
| Jetpack Compose Material3 + Hilt | Compose BOM `2024.02.00` | 2×2 grid layout, `AppShellScreen` integration, `GridViewModel` | `[VERIFIED: app/build.gradle.kts:363]` |
| Robolectric + JUnit5 Vintage + MockK | `robolectric:4.11.1`, `junit-vintage-engine:5.10.2`, `mockk:1.13.9` | `DEBT-02` JVM unit tests for `GridViewModel`, `GridCoordinator`, `DeviceCapsProbe` | `[VERIFIED: app/build.gradle.kts:345-359]` |

## Package Legitimacy Audit

No new external packages are installed in Phase 10. All dependencies are already present in `app/build.gradle.kts`.

## Architecture Patterns

### 1. P2P Native & Link Concurrency

Verified in-repo facts:
- **TNP (`PPPP_API`):** `PpppRuntime` initializes the vendor library once per process with:
  ```kotlin
  // [VERIFIED: app/src/main/java/com/yicamalt/p2p/PpppRuntime.kt:106, 120]
  val init = native.initialize(INIT_STRING.copyOf(), MAX_SESSIONS)
  const val MAX_SESSIONS = 12
  ```
  `TnpLinkFactory` maintains `private val registry = ConcurrentHashMap<String, TnpCameraLink>()` `[VERIFIED: app/src/main/java/com/yicamalt/p2p/tnp/TnpLinkFactory.kt:54]` keyed by `credentials.deviceId`.
- **TUTK (`IOTCAPIs` + `AVAPIs`):** `TutkRuntime` initializes with:
  ```kotlin
  // [VERIFIED: app/src/main/java/com/yicamalt/p2p/tutk/TutkRuntime.kt:123, 140-141]
  val av = native.avInitialize(MAX_AV_CHANNELS)
  // Vendor value: maxCameras (2) * 16.
  const val MAX_AV_CHANNELS = 32
  ```
  `TutkLinkFactory` maintains `private val registry = ConcurrentHashMap<String, TutkCameraLink>()` `[VERIFIED: app/src/main/java/com/yicamalt/p2p/tutk/TutkCameraLink.kt:872]` keyed by `credentials.deviceId`.
- **Cross-transport concurrency:** TNP and TUTK use completely separate `.so` libraries (`libPPPP_API.so` vs `libIOTCAPIs.so` + `libAVAPIs.so` + `libsCHL.so`) and separate runtime singletons (`p2p-runtime` vs `tutk-runtime`), so TNP + TUTK sessions can run concurrently without native state collision.
- **Same-camera conflict (`ALREADY_OPEN`):** Both `TnpLinkFactory` and `TutkLinkFactory` return `Failed(LinkErrorKind.ALREADY_OPEN, 0)` if `registry[deviceId]` is still present `[VERIFIED: app/src/main/java/com/yicamalt/p2p/tnp/TnpLinkFactory.kt:94]`, `[VERIFIED: app/src/main/java/com/yicamalt/p2p/tutk/TutkCameraLink.kt:911]`. Crucially, `onClosed` removes the entry from `registry` **only after all link threads exit** `[VERIFIED: app/src/main/java/com/yicamalt/p2p/tnp/TnpCameraLink.kt:93]`, `[VERIFIED: app/src/main/java/com/yicamalt/p2p/tutk/TutkCameraLink.kt:101]`.
- **Watch count / camera-side kicks:**
  - `IoCtrlMessages` defines `const val KICK = 9033`, `const val CODE_KICKED = -3100`, `const val CODE_KICK_MAX_SESSION = -3101` `[VERIFIED: app/src/main/java/com/yicamalt/stream/IoCtrlMessages.kt:43, 49-50]`.
  - `TnpCameraLink` handles `9033` by terminating with `REASON_KICKED = "kicked"` `[VERIFIED: app/src/main/java/com/yicamalt/p2p/tnp/TnpCameraLink.kt:532-537]`.
  - `PpppCodes` also maps `MAX_SESSION (-3017)` and `DEVICE_MAX_SESSION (-3029)` to `LinkErrorKind.BUSY` `[VERIFIED: app/src/main/java/com/yicamalt/p2p/PpppNative.kt:63, 68, 127]`.
  - `LiveSessionSupervisor` allows **1 automatic kick retry** after `kickDelayMs = 10_000L` before publishing `SupervisorState.Kicked` `[VERIFIED: app/src/main/java/com/yicamalt/live/LiveSessionSupervisor.kt:97, 374-382]`.
  - In a 2×2 grid, each tile connects to a **distinct** `deviceId`, so camera-side `CODE_KICK_MAX_SESSION` only triggers if another client (e.g. official Yi Home app) is watching that same camera, or if Grid failed to close a previous session before `LiveViewScreen` opened the same camera.

### 2. Reusing `LiveSessionSupervisor` inside `GridCoordinator`

Do **not** duplicate reconnect, stall watchdog, or `QualityController` logic. Instead, `GridCoordinator` owns a fixed list of `GridTileSlot`s (up to `caps.maxTiles`), where each slot owns:
- One `LiveSessionSupervisor` (scoped to a per-grid `CoroutineScope` or per-slot `SupervisorJob`),
- One `LiveVideoOutput` (`VideoDecoder`),
- One `DefaultMediaSession` factory (wired to `v` and an `AudioSwitch` gated by `GridCoordinator.activeAudioDeviceId`),
- A `QualityController` pre-configured with `manual = Quality.SD` when `caps.forceSd == true` (or `supervisor.setQuality(Quality.SD)` called right after creation, before `sup.start()`).

**Important detail on `QualityController`:**
`LiveSessionSupervisor` accepts `quality: QualityController = QualityController(timing.qualitySwitchMs)` in its constructor `[VERIFIED: app/src/main/java/com/yicamalt/live/LiveSessionSupervisor.kt:90]`. Calling `setManual(Quality.SD)` on that `QualityController` before passing it to `LiveSessionSupervisor` ensures that as soon as the first keyframe arrives, `needsAutoRequest(mode)` triggers `4881` (`IoCtrlMessages.RESOLUTION_SD = 2`) if the camera started in HD `[VERIFIED: app/src/main/java/com/yicamalt/live/QualityController.kt:48, 73-74]`. On Relay connections, `Quality.forMode(LinkMode.RELAY)` already defaults to `Quality.SD`.

### 3. Single Active Audio Tile (`GRID-02`)

`GridCoordinator` maintains `activeAudioDeviceId: String?` (initially `null` — all tiles muted by default per `GRID-01`).
- Across the entire grid, `GridCoordinator` creates **at most one** `LiveAudioOutput` (`AacDecoder`) at any time (lazy-created on unmute, released immediately on mute or when switching audio to another tile).
- When the user taps audio on tile `B` while tile `A` is unmuted:
  1. Tile `A`'s `AudioSwitch.target` is set to `null` and `A.current?.setMuted(true)` is called.
  2. The single `LiveAudioOutput` is released (`out.release()`) and a fresh `env.audio()` is assigned to tile `B` (or the existing `AacDecoder` is released so tile `B` starts clean with its own `AacConfig` and no stale AudioTrack/buffer bleed). Releasing and recreating on tile switch is safer because two cameras may have different AAC sample rates / channel counts.
  3. `activeAudioDeviceId` updates to `B` and `GridUiState` reflects `muted = false` only on `B`.

### 4. Device Caps Probe (`DeviceCapsProbe`)

`VideoDecoder` creates one `MediaCodec` instance per active tile on its own `"media-decoder"` `HandlerThread` `[VERIFIED: app/src/main/java/com/yicamalt/media/VideoDecoder.kt:37, 292]`.
`DecoderCatalog.find(mime, width, height)` already queries `MediaCodecList(MediaCodecList.REGULAR_CODECS)` `[VERIFIED: app/src/main/java/com/yicamalt/media/DecoderCatalog.kt:44-55]`.

We should add a sibling `DeviceCapsProbe` (or extend `DecoderCatalog` with an injectable `CodecCapsSource` interface for JVM/Robolectric testing):
1. Query `MediaCodecList(MediaCodecList.REGULAR_CODECS)` for `video/avc` (and `video/hevc` if needed) hardware decoders (`!isEncoder`, `isHardwareAccelerated` on API 29+ or not `OMX.google.`/`c2.android.`).
2. Read `info.getCapabilitiesForType(mime).maxSupportedInstances` (API 23+, available unconditionally at `minSdk = 26`).
3. **Budgeting rule (conservative because Qualcomm VPU shares MPS across instances):**
   - `rawMax = maxSupportedInstances` (if lookup fails or returns `<= 0`, fall back to safe default `2` `[ASSUMED]`).
   - `maxTiles = rawMax.coerceIn(1, 4)` — never exceed 4 tiles.
   - `forceSd`: If `maxTiles >= 3` (e.g., 3 or 4 concurrent tiles), set `forceSd = true` by default to stay within Snapdragon/MediaTek VPU macroblock-per-second (MPS) budgets and P2P bandwidth `[CITED: developer.android.com/reference/android/media/MediaCodecInfo.CodecCapabilities]`. If `maxTiles <= 2`, `forceSd = false` (or `true` if `rawMax <= 2` to avoid `OMX_ErrorInsufficientResources`).
   - **Runtime fallback:** If a tile's `VideoDecoder.status` transitions to `DecoderStatus.Failed` or `DecoderStatus.NoDecoder` while other tiles are rendering, `GridCoordinator` should surface a clear tile-level degraded state (e.g. `"Нет ресурсов декодера"`) rather than crashing or looping `MediaCodec.createByCodecName`.

### 5. UI & Navigation Integration (`AppShellScreen` ↔ `GridScreen` ↔ `LiveViewScreen`)

Currently, `AppShellScreen` has 3 tabs in `ShellTab`: `Cameras`, `Settings`, `Events`, and uses plain `remember` state `liveCamera: CameraInfo?` to render `LiveViewScreen` as a full-screen overlay `[VERIFIED: app/src/main/java/com/yicamalt/ui/shell/AppShellScreen.kt:83-87, 100, 126-138]`.

**Recommended Grid entry & handoff:**
- **Entry point:** Either add a 4th `ShellTab.Grid("Сетка", Icons.Filled.GridView)` OR add a Grid icon button in `TopAppBar` / `CameraListScreen` header that opens `GridScreen` as a shell mode/overlay.
  - Adding a TopAppBar action on `ShellTab.Cameras` (or a 4th tab `ShellTab.Grid`) — **a 4th tab or TopAppBar button**: note `AppShellScreen.kt:6` says `Tabs in order Камеры, Настройки, События (D-01; indices 0 / 1 unchanged)`. Keeping indices 0 (`Камеры`), 1 (`Настройки`), 2 (`События`) unchanged and either:
    - Adding `Grid` as a **TopAppBar action button** on the `Камеры` tab (visible when `selected == ShellTab.Cameras.ordinal` and cameras exist), OR
    - Adding `ShellTab.Grid` at index 3 (appended at the end so indices 0/1/2 don't shift).
    - **Recommendation:** TopAppBar action icon (`Icons.Filled.GridView`, contentDescription `"Сетка 2×2"`) on `Камеры` tab + plain `remember { mutableStateOf(false) }` `showGrid` in `AppShellScreen` (just like `liveCamera` / `probeCamera`), OR `ShellTab.Grid` at index 3. Using `showGrid` overlay (with `BackHandler` returning to `Cameras`) keeps the 3-tab bottom bar intact and makes lifecycle/teardown explicit when leaving Grid!
- **Critical Handoff Rule (`GridScreen` -> `LiveViewScreen`):**
  When the user taps a tile for `camera` in `GridScreen`:
  1. `GridViewModel.closeGrid()` / `DisposableEffect` stops all `LiveSessionSupervisor`s in `GridCoordinator` (`sup.stop("screen-left")`) and releases all `VideoDecoder` + `AacDecoder` instances.
  2. **Wait for link teardown or rely on `LiveSessionSupervisor.drainPrevious()`?** Wait: `LiveSessionSupervisor.drainPrevious()` only drains *its own* `previousLink`! If `GridCoordinator`'s `TnpCameraLink` / `TutkCameraLink` is still closing on `ioDispatcher` when `LiveViewModel.open(deviceId)` calls `sup.start()`, `TnpLinkFactory.open()` will check `registry[deviceId]` and immediately return `Failed(ALREADY_OPEN, 0)` `[VERIFIED: app/src/main/java/com/yicamalt/p2p/tnp/TnpLinkFactory.kt:94]`!
  3. **Solution:** `GridCoordinator.stopAllAndAwait(timeoutMs = 2_500L)` (or `onOpenTile` suspends / waits briefly for `currentLinkState` of the tapped tile to reach `LinkState.Closed` or `LinkState.Idle`/`Failed` before invoking `onOpenCamera(camera)`), **AND** `LiveSessionSupervisor` already retries `ALREADY_OPEN`? Wait — let's check if `ALREADY_OPEN` is `ErrorClass.FATAL` or `NETWORK`! Let's keep that in mind: if `GridCoordinator` awaits `LinkState.Closed` (bounded by ~2.5s, since `TnpCameraLink`/`TutkCameraLink` `joinMs` is 2000ms) on the tapped tile before navigating to `LiveViewScreen`, `LiveViewScreen` will open cleanly on attempt 1 with zero `ALREADY_OPEN` race!

### 6. `TextureView` in 2×2 Compose Grid

In `LiveViewScreen.kt:418-446`, `TextureView` is hosted inside `AndroidView` with `SurfaceTextureListener` (`onSurfaceTextureAvailable` -> `attachSurface(Surface(st))`, `onSurfaceTextureDestroyed` -> `detachSurface(); return true`).
For `GridScreen`:
- Render a 2×2 layout (`Column` of 2 `Row`s, or `LazyVerticalGrid(GridCells.Fixed(2))` — `Column`+`Row` is better for fixed 1–4 tiles so tiles don't recycle/destroy `TextureView`s on scroll!).
- Key each tile composable with `key(tile.deviceId)` so recomposition (e.g., mute toggle or badge update) never recreates the `TextureView`.
- Apply `Modifier.clipToBounds()` on each tile `Box` so `TextureView` never bleeds outside its cell.
- Overlay compact badge (connection state), camera title, and mute/unmute icon button on top of the `TextureView` (works cleanly because `TextureView` is a regular View in the Compose tree, unlike `SurfaceView`).

## Don't Hand-Roll

| Problem | Don't Build | Use Instead | Why |
|---------|-------------|-------------|-----|
| Per-camera P2P reconnect, stall watchdog, kick/auth handling | Custom P2P loop in `GridCoordinator` | `LiveSessionSupervisor` | Already handles backoff (2/5/10/20s), network change debounce, 10s stall watchdog, kick retry, and `QualityController` |
| SD resolution forcing | Custom `4881` packet sender | `QualityController` (`setManual(Quality.SD)`) | Already tracks observed keyframe width, `useCount`, 8s timeout, and `switchSupported` |
| H.264/H.265 hardware decoding | Custom `MediaCodec` wrapper | `VideoDecoder` + `DecoderCatalog` | Already handles `media-decoder` `HandlerThread`, keyframe gating, format change reset, and `NoDecoder` |
| AAC audio playback | Custom `AudioTrack` loop | `AacDecoder` | Already includes Phase 7 MIUI `CONTENT_TYPE_MUSIC` + `KEY_IS_ADTS=1` fixes |

## Common Pitfalls

### Pitfall 1: `ALREADY_OPEN` Race on Tile Tap -> `LiveViewScreen`
- **What goes wrong:** User taps a tile in Grid; `AppShellScreen` swaps `GridScreen` out and `LiveViewScreen` in immediately. `GridScreen`'s `onDispose` calls `sup.stop("screen-left")` asynchronously on `ioDispatcher`, while `LiveViewModel.open()` calls `factory.open()` immediately. `TnpLinkFactory` / `TutkLinkFactory` still has the old link in `registry` (waiting up to `2000ms` for `rx` thread join) and returns `Failed(ALREADY_OPEN, 0)`.
- **How to avoid:** On tile tap, trigger `gridViewModel.prepareHandoff(deviceId)` which stops all grid sessions and awaits the tapped slot's `currentLinkState` reaching terminal (`Closed`/`Idle`/`Failed`, bounded `2500ms`) before calling `onOpenCamera(camera)`.

### Pitfall 2: Simultaneous `AacDecoder` / `AudioTrack` Instances
- **What goes wrong:** Creating 4 `AacDecoder` instances (even muted) wastes 4 `media-audio` `HandlerThread`s and 4 `MediaCodec` AAC slots.
- **How to avoid:** Keep `AudioSwitch.target = null` on all muted tiles; instantiate `AacDecoder` lazily only for the single `activeAudioDeviceId` tile, and `release()` it immediately when muted or switched.

### Pitfall 3: `SurfaceView` Z-Order Clipping in Compose
- **What goes wrong:** `SurfaceView` punches a hole through the window and ignores Compose `clipToBounds()` / overlays.
- **How to avoid:** Always use `TextureView` inside `AndroidView` (as established in `LiveViewScreen.kt` and `STATE.md`).

### Pitfall 4: Robolectric `YiCamAltApp` / Hilt Crash (`DEBT-02`)
- **What goes wrong:** Running `@RunWith(RobolectricTestRunner::class)` without `@Config(application = Application::class)` instantiates `YiCamAltApp` (Hilt `@HiltAndroidApp` + WorkManager), which fails in isolated JVM unit tests.
- **How to avoid:** Always annotate Robolectric tests with `@RunWith(RobolectricTestRunner::class)` and `@Config(application = Application::class, sdk = [33])`, matching `EventPollWorkerTest.kt:68-69` and `YiDatabaseTest.kt:38-39`.

### Pitfall 5: `LiveViewModel` / `GridViewModel` `Main` Dispatcher in JVM Tests
- **What goes wrong:** `viewModelScope` uses `Dispatchers.Main`.
- **How to avoid:** Use `Dispatchers.setMain(dispatcher)` / `Dispatchers.resetMain()` in `@Before` / `@After` (note: Robolectric tests use JUnit4 `@RunWith(RobolectricTestRunner::class)` + `org.junit.Before`/`@Test` via `junit-vintage-engine`, whereas pure JVM tests use JUnit5 `org.junit.jupiter.api.Test`).

## Code Examples

### Probing `MediaCodecList` Max Supported Instances
```kotlin
// Source: Android SDK MediaCodecList / CodecCapabilities (API 23+, minSdk 26)
fun probeMaxInstances(mime: String): Int? = try {
    val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
    val format = MediaFormat.createVideoFormat(mime, 1920, 1080)
    val name = list.findDecoderForFormat(format) ?: return null
    val info = list.codecInfos.firstOrNull { it.name == name } ?: return null
    val hw = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        info.isHardwareAccelerated
    } else {
        !name.startsWith("OMX.google.") && !name.startsWith("c2.android.")
    }
    if (!hw) return 1
    info.getCapabilitiesForType(mime).maxSupportedInstances
} catch (_: Exception) {
    null
}
```

### Robolectric Test Skeleton (`DEBT-02`)
```kotlin
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class GridViewModelTest {
    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }
    // ...
}
```

## Environment Availability

| Dependency | Required By | Available | Version | Fallback |
|------------|------------|-----------|---------|----------|
| JDK 17 + Gradle | JVM build & Robolectric tests | ✓ | JDK 17 | — |
| Robolectric 4.11.1 | `DEBT-02` unit tests | ✓ | `4.11.1` (in `app/build.gradle.kts:353`) | — |
| Physical Xiaomi Mi 9 (USB) | Concurrent P2P + VPU spike & UAT | User-local | — | None for real P2P/MediaCodec hardware verification |
| Local Yi Home APK (`_apk/`) | `:app:assembleDebug` vendor `.so` extraction | User-local | — | `:app:testDebugUnitTest` runs without APK |

## Security Domain

| ASVS Category | Applies | Standard Control |
|---------------|---------|-----------------|
| V2 Authentication | No | Uses existing `P2pCredentialsSource` |
| V3 Session Management | Yes | `GridCoordinator` stops all sessions on logout / background (`ON_STOP`) / screen exit |
| V4 Access Control | Yes | Only cameras in `CameraListPort.cachedCameras()` are opened |
| V5 Input Validation | Yes | `maxTiles` clamped to `1..4`; `deviceId` never placed in `Bundle` / `rememberSaveable` |
| V6 Cryptography | No | Existing `FramePipeline` / `AudioPipeline` AES-ECB/HMAC unchanged |

**Threat patterns:**
- **Information disclosure (`SEC-01`):** Grid tile badges, debug text, and `Timber` logs must never contain `deviceId`, cloud UID, DID, or camera passwords; log only tile index (`slot=0..3`), transport, and state.

## Assumptions Log

| # | Claim | Section | Risk if Wrong |
|---|-------|---------|---------------|
| A1 | Xiaomi Mi 9 (Snapdragon 855 `OMX.qcom.video.decoder.avc`) supports 4 concurrent SD H.264 decoder instances without `OMX_ErrorInsufficientResources` | Device Caps Probe / Standard Stack | If VPU caps at 2–3 instances, `DeviceCapsProbe` or runtime `DecoderStatus.Failed` fallback reduces `maxTiles` accordingly; verified by Mi 9 spike |
| A2 | Opening concurrent TNP + TUTK sessions (e.g. 1 TNP + 1 TUTK, or 2+ TNP) on Mi 9 does not trigger native `libPPPP_API` / `libIOTCAPIs` thread-safety crashes | P2P Concurrency | Verified by Mi 9 concurrent-session spike (Plan 10-03 / device check) |
| A3 | Default `maxTiles = 2` when `MediaCodecList` lookup fails or returns `<= 0` | Device Caps Probe | Conservative safe fallback; avoids crashing low-end devices |

## Recommended Plan Breakdown (Coarse Granularity, 3 Plans)

1. **Plan 10-01 (Wave 1): `DeviceCapsProbe` + `GridCoordinator` (`M-GRID-SESSION`)**
   - Implement `DeviceCapsProbe` (`MediaCodecList` `getMaxSupportedInstances()` behind an injectable interface for JVM tests) -> `GridCaps(maxTiles, forceSd)`.
   - Implement `GridCoordinator` managing `0..maxTiles` `LiveSessionSupervisor` slots, SD-only `QualityController` forcing when `forceSd = true`, single-active `AudioSwitch` + `AacDecoder` lifecycle, `onStop`/`onStart` backgrounding, and `prepareHandoff(deviceId)` clean link teardown.
   - Add pure JVM / Robolectric unit tests for `DeviceCapsProbe` and `GridCoordinator` (using `LiveFakes`).

2. **Plan 10-02 (Wave 2): `GridViewModel` + `GridScreen` + `AppShellScreen` wiring + `DEBT-02` Robolectric Suite (`M-UI-GRID`)**
   - Implement `GridViewModel` (`GridUiState`, `GridTileUi`, `toggleAudio(slot)`, `onTileTap(slot)` handoff, `onStop`/`onStart`, `retryTile(slot)`).
   - Implement `GridScreen` (2×2 Compose layout with stable `TextureView` slots, `clipToBounds()`, compact badge, mute/unmute icon, degraded-caps banner when `maxTiles < cameras.size`).
   - Wire Grid entry point in `AppShellScreen` (TopAppBar action on Cameras tab) and clean tile -> `LiveViewScreen` handoff.
   - Write comprehensive Robolectric tests in `GridViewModelTest` (`@RunWith(RobolectricTestRunner::class)`, `@Config(application = Application::class, sdk = [33])`) satisfying `DEBT-02`.

3. **Plan 10-03 (Wave 3): GRACE Docs Sync + Mi 9 Concurrent-Session Spike & Device Verification**
   - Update `docs/knowledge-graph.xml`, `docs/development-plan.xml`, `docs/verification-plan.xml`, `docs/PROJECT_STATUS.md`.
   - Run `:app:testDebugUnitTest` and `:app:assembleDebug`.
   - Execute Mi 9 device verification (`10-DEVICE-VERIFICATION.md`): `DeviceCapsProbe` output on Snapdragon 855, concurrent TNP + TUTK streaming in 2×2 grid, single active audio tile switching, tap-to-fullscreen `LiveViewScreen` handoff without `ALREADY_OPEN` or `IOTYPE_WATCH_COUNT` kicks, and `start/stop` soak stability.

## Metadata

**Confidence breakdown:**
- Standard stack & codebase wiring: **HIGH** — all factories, supervisors, decoders, and shell navigation read directly from source.
- P2P & VPU concurrency on physical Mi 9: **MEDIUM** — runtime constants (`MAX_SESSIONS = 12`, `MAX_AV_CHANNELS = 32`) verified in code, actual hardware VPU + multi-camera P2P behavior requires the planned Mi 9 device spike.
- Robolectric test setup (`DEBT-02`): **HIGH** — verified `robolectric:4.11.1` and `@Config(application = Application::class, sdk = [33])` pattern from Phase 9 tests.

**Research date:** 2026-12-02
**Valid until:** 2027-01-01 (stable internal Android/P2P architecture)
