# Phase 8: Запись live-стрима в MP4 - Pattern Map

**Mapped:** 2026-11-28
**Files analyzed:** 12 code files (7 new / 5 modified) + 3 doc artifacts
**Analogs found:** 11 / 12 (no codebase analog: MediaMuxer feeding logic itself)

**Scope source:** `08-CONTEXT.md` (D-01..D-08), milestone research `.planning/research/ARCHITECTURE.md` F1 (integration points read from shipped source), `.planning/research/PITFALLS.md` 1-2-9-10, `.planning/research/STACK.md`. All analog paths below verified git-tracked (`git ls-files`).

---

## File Classification

| New/Modified File | Role | Data Flow | Closest Analog | Match Quality |
|---|---|---|---|---|
| `app/src/main/java/com/yicamalt/media/Mp4Recorder.kt` (new) | service (platform-API owner, own HandlerThread) | streaming → file-I/O transform | `app/src/main/java/com/yicamalt/media/VideoDecoder.kt` (thread model) + `media/AudioFrameQueue.kt` (bounded queue) | strong structural analog; MediaMuxer API itself = no analog |
| `app/src/main/java/com/yicamalt/media/RecordingStore.kt` (new) | service (port + MediaStore impl + spec) | file-I/O CRUD | `app/src/main/java/com/yicamalt/media/SnapshotSaver.kt` | exact |
| `app/src/main/java/com/yicamalt/media/RecordingTap.kt` (new) | utility (sink decorators / tee) | event-driven streaming | `app/src/main/java/com/yicamalt/live/DefaultMediaSession.kt` (key-frame tee) + `ui/live/LiveViewModel.kt` (`AudioSwitch`) | exact |
| `app/src/main/java/com/yicamalt/stream/NalUtils.kt` (modify: `+toAvcc`) | utility (pure transform) | transform | same file (`toAnnexB`, `u32`) | exact (self) |
| `app/src/main/java/com/yicamalt/live/RecordingCoordinator.kt` (new) | service (session-scoped lifecycle port) | event-driven lifecycle | `app/src/main/java/com/yicamalt/live/SupervisorArchivePort.kt` + `ui/live/LiveViewModel.kt` lifecycle hooks | role-match |
| `app/src/main/java/com/yicamalt/ui/live/LiveViewModel.kt` (modify) | view model (state + actions + events) | event-driven UI | self (`saveSnapshot`, `LiveEnvironment`, `LiveEvent`, `LiveViewUi`) | exact (self) |
| `app/src/main/java/com/yicamalt/ui/live/LiveViewScreen.kt` (modify) | component (Compose overlay) | event-driven UI | self (buttons row, badge overlay, toast collector, permission launcher) | exact (self) |
| `app/src/test/java/com/yicamalt/media/RecordingStoreTest.kt` (new) | test (spec vectors) | — | `app/src/test/java/com/yicamalt/media/SnapshotSaverTest.kt` | exact |
| `app/src/test/java/com/yicamalt/media/Mp4RecorderTest.kt` (+ tap tests, new) | test | — | `app/src/test/java/com/yicamalt/media/AudioFrameQueueTest.kt` + `stream/FramePipelineTest.kt` helpers + `live/LiveFakes.kt` synth units | partial (muxer behaviors device-verified per Pitfall 2) |
| `app/src/test/java/com/yicamalt/stream/NalUtilsTest.kt` (modify: `+toAvcc` vectors) | test | — | self | exact (self) |
| `app/src/test/java/com/yicamalt/ui/live/LiveViewModelTest.kt` (modify) | test | — | self (`FakeLiveEnvironment`) | exact (self) |
| `docs/development-plan.xml` (threading addendum, Pitfall 9), `docs/knowledge-graph.xml`, `docs/verification-plan.xml` | config/docs | — | convention-only (AGENTS.md unique-tag rules) | convention |

No manifest change expected: MediaStore `Movies/YiCamAlt` needs no new permission on API 29+; the API 26-28 legacy `WRITE_EXTERNAL_STORAGE` gate is already handled by the snapshot permission flow (D-08 note below).

---

## Pattern Assignments

### 1. `app/src/main/java/com/yicamalt/media/Mp4Recorder.kt` (new) — service, streaming → file-I/O

**Analog:** `app/src/main/java/com/yicamalt/media/VideoDecoder.kt` (thread ownership, bounded queue, idempotent teardown, log anchors) + `app/src/main/java/com/yicamalt/media/AudioFrameQueue.kt` (drop-oldest hand-off).

**Named-thread HandlerThread pattern** (VideoDecoder.kt:488-494; AacDecoder.kt:364-369 uses the sibling name `media-audio` — the recorder thread should follow this naming family, e.g. `media-recorder`):

```kotlin
private fun ensureThread(): Handler = synchronized(threadLock) {
    handler ?: HandlerThread("media-decoder").let { t ->
        t.start()
        thread = t
        Handler(t.looper).also { handler = it }
    }
}
```

**Thread-state isolation declaration** — copy this contract comment style verbatim; the Pitfall 9 addendum makes it mandatory for every new module (VideoDecoder.kt:99-121):

```kotlin
private val threadLock = Any()
private var thread: HandlerThread? = null
@Volatile private var handler: Handler? = null
@Volatile private var released = false
...
// Decoder-thread state (touched only on the HandlerThread).
private var codec: MediaCodec? = null
```

**Idempotent release with ordered teardown** (VideoDecoder.kt:214-231) — the shape for `stop()+release()` of the muxer and thread quit:

```kotlin
fun release() {
    if (released) return
    released = true
    surface = null
    val h = handler
    if (h != null) {
        runOnDecoder(h) { queue.clear(); pending = null; releaseCodec("release") }
    }
    synchronized(threadLock) {
        thread?.quitSafely()
        thread = null
        handler = null
    }
}
```

**Never-throw platform teardown** (VideoDecoder.kt:476-485) — `runCatching` around stop/release is exactly the Pitfall 2 rule for `MediaMuxer.stop()` ("a stop crash on a partial file is expected"), applied before `release()`:

```kotlin
private fun releaseCodec(why: String) {
    queue.codecRunning = false
    val c = codec ?: return
    codec = null
    ready = null
    freeInputs.clear()
    runCatching { c.stop() }
    runCatching { c.release() }
    Timber.d("[Media][decoder][releaseCodec] why=%s rendered=%d", why, rendered)
}
```

**Bounded drop-oldest queue** (AudioFrameQueue.kt:33-54) — pure Kotlin, JVM-tested; the tap→recorder hand-off must copy this (Pitfall 1: never block the emitter):

```kotlin
class AudioFrameQueue<T : Any>(private val capacity: Int = DEFAULT_CAPACITY) {
    private val items = ArrayDeque<T>(capacity)
    private var droppedCount = 0L

    // START_BLOCK_AUDIO_QUEUE_OFFER
    @Synchronized
    fun offer(item: T): Boolean {
        var droppedOne = false
        while (items.size >= capacity) {
            items.removeFirst()
            droppedCount += 1
            droppedOne = true
        }
        items.addLast(item)
        return droppedOne
    }
    // END_BLOCK_AUDIO_QUEUE_OFFER
```

Alternative for event signaling (recorder state changes to UI): `MutableSharedFlow` with `DROP_OLDEST` (VideoDecoder.kt:93-94):

```kotlin
private val _resetEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 8, onBufferOverflow = BufferOverflow.DROP_OLDEST)
```

**Log anchors + counted resets** (VideoDecoder.kt:470-473) — structured, value-free, reason-string style the recorder's muxer-failure paths must copy:

```kotlin
private fun logReset(reason: String) {
    totalResets += 1
    Timber.w("[Media][decoder][BLOCK_DECODER_RESET] reason=%s resets=%d", reason, totalResets)
}
```

**`RecordingError` shape** — the codebase has no `XxxError` class hierarchy; the established patterns are kind-enum + data class (`CameraLink.kt:56-62`) and named sealed outcomes (`SnapshotSaver.kt:51-56`). Follow one of these two; do not invent exceptions crossing module boundaries:

```kotlin
// CameraLink.kt:56-62
enum class LinkErrorKind {
    NATIVE_UNAVAILABLE, NO_CREDENTIALS, UNSUPPORTED_TRANSPORT, ALREADY_OPEN, OFFLINE, CREDENTIALS,
    NETWORK, BUSY, WRONG_PASSWORD, REMOTE_CLOSED, KICKED, TIMEOUT, PROTOCOL, INTERNAL,
}
data class LinkError(val kind: LinkErrorKind, val code: Int)
```

**Muxer rules that have no codebase analog** (use STACK.md + PITFALLS.md as the contract): one file per generation (start on first key frame with non-empty csd of the current generation; on `expectGeneration` change / decoder reset / format change → `runCatching { stop() }` + `release()`, then a new file on the next generation's first key frame); re-baseline pts per file (subtract first sample's ptsUs — pipeline pts is app-generated per arm, `FramePipeline.kt:131-138`, so arm-2 timestamps must never enter an open file); disk pre-flight before `start()`; ENOSPC surfaces as `writeSampleData` error, not an exception.

**No analog found:** MediaMuxer feeding (`writeSampleData`, `addTrack` with `MediaFormat`, csd-0/csd-1 from `DecodableFrame.csd` / `AacConfig.csd0`). Zero MediaMuxer usage exists in the codebase.

---

### 2. `app/src/main/java/com/yicamalt/media/RecordingStore.kt` (new) — service (port + MediaStore impl), file-I/O

**Analog:** `app/src/main/java/com/yicamalt/media/SnapshotSaver.kt` — copy the whole file structure: sealed result, pure spec object, port interface, MediaStore impl, Hilt `@Binds` module, counting stream.

**Named sealed outcome** (SnapshotSaver.kt:51-56):

```kotlin
sealed interface SnapshotResult {
    object Saved : SnapshotResult
    object NotReady : SnapshotResult
    object PermissionDenied : SnapshotResult
    data class WriteFailed(val errorClass: String) : SnapshotResult
}
```

**Pure spec object** (SnapshotSaver.kt:58-90) — per-API target rules kept pure so JVM tests never load MediaStore. Note the `fileName` contract: **never camera name or id** (redaction rule; D-08 file naming discretion must respect it):

```kotlin
object SnapshotSpec {
    const val RELATIVE_PATH = "Pictures/YiCamAlt"
    const val MIME = "image/jpeg"
    private const val SCOPED_STORAGE_SDK = 29
    private val NAME_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss", Locale.ROOT)

    data class Target(val relativePath: String?, val usePending: Boolean, val needsLegacyPermission: Boolean)

    fun fileName(time: LocalDateTime): String = "YiCamAlt_" + NAME_FORMAT.format(time) + ".jpg"

    fun target(sdkInt: Int): Target =
        if (sdkInt >= SCOPED_STORAGE_SDK) {
            Target(relativePath = RELATIVE_PATH, usePending = true, needsLegacyPermission = false)
        } else {
            Target(relativePath = null, usePending = false, needsLegacyPermission = true)
        }
}
```

**Port + impl + Hilt binding** (SnapshotSaver.kt:92-98, 189-196):

```kotlin
interface SnapshotStore {
    suspend fun save(bitmap: Bitmap): SnapshotResult
}

class MediaStoreSnapshotStore @Inject constructor(
    @ApplicationContext private val context: Context,
) : SnapshotStore { ... }

@Module
@InstallIn(SingletonComponent::class)
abstract class SnapshotModule {
    @Binds
    @Singleton
    abstract fun bindSnapshotStore(impl: MediaStoreSnapshotStore): SnapshotStore
}
```

**MediaStore insert → write → finalize / delete-row-on-failure** (SnapshotSaver.kt:119-156) — `IS_PENDING` flip, exception class names only in results (no exception text/URI in logs), delete the row on any failed write:

```kotlin
val values = ContentValues().apply {
    put(MediaStore.Images.Media.DISPLAY_NAME, SnapshotSpec.fileName(LocalDateTime.now()))
    put(MediaStore.Images.Media.MIME_TYPE, SnapshotSpec.MIME)
    if (t.relativePath != null) {
        put(MediaStore.Images.Media.RELATIVE_PATH, t.relativePath)
        if (t.usePending) put(MediaStore.Images.Media.IS_PENDING, 1)
    }
}
var insertError: String? = null
val uri: Uri? = try {
    resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
} catch (e: Exception) {
    insertError = e.javaClass.simpleName
    null
}
...
} catch (e: Exception) {
    runCatching { resolver.delete(uri, null, null) }
    SnapshotResult.WriteFailed(e.javaClass.simpleName)
}
```

**CountingOutputStream** (SnapshotSaver.kt:173-186) — for bytes counters in the result log.

**Structural inversion the planner must design around:** a snapshot is one atomic `save()` call (insert → write → IS_PENDING=0). An MP4 recording is a **two-phase lifecycle**: insert row + `IS_PENDING=1` + open the output FD **at recording start** (the muxer writes into it for minutes), flip `IS_PENDING=0` **at stop**, delete the row on any failure (abort, disk-full, stop crash). Keep the delete-row-on-failure and value-free-log semantics; split the single `save()` into `open(...)` / `finalize(uri)` / `abort(uri)` shaped members on the port. Use `MediaStore.Video.Media.EXTERNAL_CONTENT_URI`, `RELATIVE_PATH = "Movies/YiCamAlt"`, `MIME = "video/mp4"`.

---

### 3. `app/src/main/java/com/yicamalt/media/RecordingTap.kt` (new) — utility, event-driven streaming tee

**Analogs:** `app/src/main/java/com/yicamalt/live/DefaultMediaSession.kt:63-77` (passive observation tee in front of the pipeline) and `app/src/main/java/com/yicamalt/ui/live/LiveViewModel.kt:226-231` (`AudioSwitch` — a forwarding sink with a nullable `@Volatile` target).

**Key-frame observation tee precedent** (DefaultMediaSession.kt:63-77) — the only existing sink-tee in the codebase; never blocks, observes then forwards:

```kotlin
// START_BLOCK_KEYFRAME_TEE
override val videoSink: VideoUnitSink = VideoUnitSink { unit ->
    if (released) return@VideoUnitSink
    val info = unit.info
    synchronized(obsLock) { ... }
    if (info.isKeyFrame) lastKey = KeyFrameObservation(info.useCount, info.width, info.height)
    pipeline.onVideoUnit(unit)
}
// END_BLOCK_KEYFRAME_TEE
```

**Forwarding sink with volatile target** (LiveViewModel.kt:226-231) — the exact shape for a recording tap that gates on recording state and forwards to the decoder:

```kotlin
// Forwards AAC frames (reader thread) to the current audio output; null target while muted.
private class AudioSwitch : AacFrameSink {
    @Volatile var target: LiveAudioOutput? = null
    override fun onAacFrame(config: AacConfig, frame: ByteArray, ptsUs: Long) {
        target?.onAacFrame(config, frame, ptsUs)
    }
}
```

**The tap's input types already exist** — do not create new frame types (`stream/StreamTypes.kt:78-98`, `stream/AudioPipeline.kt:33-45`):

```kotlin
// stream/StreamTypes.kt:78-98
class DecodableFrame(
    val codec: VideoCodec,
    val isKeyFrame: Boolean,
    val annexB: ByteArray,
    val csd: List<ByteArray>,
    val ptsUs: Long,
    val width: Int,
    val height: Int,
)
interface DecodableFrameSink {
    fun onFrame(frame: DecodableFrame)
    fun onUnsupportedCodec(codecId: Int)
}

// stream/AudioPipeline.kt:43-45 — raw AAC AU + csd-0, the direct MediaMuxer AAC track input (D-01)
fun interface AacFrameSink {
    fun onAacFrame(config: AacConfig, frame: ByteArray, ptsUs: Long)
}
```

**Pitfall 1 rules to encode in the tap's MODULE_CONTRACT:** copy `frame.annexB` (`copyOf()`) into the tap's own bounded drop-oldest queue before returning; muxing happens on `Mp4Recorder`'s thread; a `@Volatile` recording flag keeps the off path zero-cost; dropped-frames counted via `stats()`-style readout, never surfaced as decoder resets. Audio availability context for D-02 (start instantly without the audio track; ~6 s probe): `AudioPipeline.AUDIO_PROBE_MS = 6_000L` and `availability()` at AudioPipeline.kt:156-163, 191.

**Integration point:** the VM currently passes the decoder output straight into the session — `DefaultMediaSession(creds, v, audioSwitch, muted)` (LiveViewModel.kt:295-297). The tap is a decorator at this call site (or behind `LiveEnvironment` factories); the pipeline and session stay untouched (ARCHITECTURE F1).

---

### 4. `app/src/main/java/com/yicamalt/stream/NalUtils.kt` (modify: `+toAvcc`) — utility, pure transform

**Analog:** the same file's `toAnnexB` (NalUtils.kt:62-80) — `toAvcc` is its inverse (start codes → 4-byte big-endian length prefixes) and must follow the same contract style (pure, returns new array or the same instance):

```kotlin
// START_CONTRACT: toAnnexB
//   PURPOSE: Rewrite a length-prefixed access unit with 4-byte start codes.
//   INPUTS: { bytes: ByteArray }
//   OUTPUTS: { ByteArray - new array for LENGTH_PREFIXED input; the same instance for Annex-B or unknown input }
//   SIDE_EFFECTS: none
//   LINKS: M-STREAM-CORE
// END_CONTRACT: toAnnexB
fun toAnnexB(bytes: ByteArray): ByteArray {
    if (detectFraming(bytes) != Framing.LENGTH_PREFIXED) return bytes
    val out = ByteArrayOutputStream(bytes.size)
    var pos = 0
    while (pos + 4 <= bytes.size) {
        val len = u32(bytes, pos).toInt()
        out.write(START_CODE)
        out.write(bytes, pos + 4, len)
        pos += 4 + len
    }
    return out.toByteArray()
}
```

Helpers to reuse: `splitAnnexB` (NalUtils.kt:89-109) to locate NAL bodies, and `u32` (NalUtils.kt:185-187) for the big-endian length prefix writer.

**Format decision (planner input):** the research files disagree deliberately — PITFALLS.md Pitfall 2 says "Annex-B is what FramePipeline already emits — that is exactly what MediaMuxer wants … do not convert"; ARCHITECTURE.md headline 4 says MediaMuxer needs AVCC length-prefixed samples → `NalUtils.toAvcc`. `08-CONTEXT.md` resolves this as a device-probe with `NalUtils.toAvcc` as the fallback (research SUMMARY gap). Build `toAvcc` (cheap, pure, JVM-testable) and let the device probe decide which path the recorder feeds by default.

---

### 5. `app/src/main/java/com/yicamalt/live/RecordingCoordinator.kt` (new) — service, session-scoped lifecycle port (D-03)

**Analogs:** `app/src/main/java/com/yicamalt/live/SupervisorArchivePort.kt` (delegation-only port over the supervisor) and the lifecycle hooks the VM already owns.

**Delegation-only port precedent** (SupervisorArchivePort.kt:33-57) — no state of its own, resolves the supervisor's current session per call, returns safe no-ops without a live link. Note `liveLinkOrNull()` / `sessionOrNull()` are `internal` (LiveSessionSupervisor.kt:274-278) — a coordinator in the same `live/` package can use them:

```kotlin
class SupervisorArchivePort internal constructor(
    private val supervisor: LiveSessionSupervisor,
    override val transport: TransportType,
    override val encrypted: Boolean,
) : ArchiveLinkPort {
    override fun isLive(): Boolean = supervisor.liveLinkOrNull() != null
    override fun expectGeneration(useCount: Int?) {
        supervisor.sessionOrNull()?.expectGeneration(useCount)
    }
    override fun resetPipeline() {
        supervisor.sessionOrNull()?.resetPipeline()
    }
}
```

**Lifecycle hooks the coordinator must register alongside** (LiveViewModel.kt:353-371 closeScreen, 385-392 onStop) — D-03: auto-stop + finalize on screen close / camera change (`closeScreen` and the same-camera re-open guard in `open`, 274-281) and on session death after retries; backgrounding with a live session does NOT stop (D-03/D-05):

```kotlin
fun closeScreen() {
    // START_BLOCK_LIFECYCLE
    val sup = supervisor ?: return
    Timber.d("[LiveView][vm][BLOCK_LIFECYCLE] event=screen-left")
    supervisor = null
    coordinator?.close()
    coordinator = null
    sup.stop(REASON_SCREEN_LEFT)
    ...
}
```

**Session-death signal** — the supervisor state machine (`LiveSessionTypes.kt:101-138`) drives the auto-stop: any transition out of `Live` (`Waiting`/`Exhausted`/`AuthFailed`/`Kicked`/`Fatal`/`Stopped`) after retries means the stream is gone; `Stopped(reason)` carries `user | screen-left | background` (LiveSessionSupervisor.kt:188-200, 656-658). `liveEpoch` (LiveSessionSupervisor.kt:130) is the re-bind signal the port pattern uses.

**One-file-per-generation signal (REC-02):** `expectGeneration` passthrough and decoder `resetEvents` — the session already forwards both (`DefaultMediaSession.kt:97-105`); the coordinator subscribes to the same `resetEvents` flow the VM collects (`v.resetEvents.collect { current?.resetPipeline() }`, LiveViewModel.kt:316) so it closes the current file exactly when the decoder does.

---

### 6. `app/src/main/java/com/yicamalt/ui/live/LiveViewModel.kt` (modify) — view model (REC state + action + toast)

**Analog:** self — `saveSnapshot` is the template for a record action (outcome → `LiveEvent.Toast`), and the port layer (`LiveVideoOutput`/`LiveAudioOutput` + `LiveEnvironment`) is where the recording output gets injected.

**Outcome → toast action pattern** (LiveViewModel.kt:534-554):

```kotlin
// START_CONTRACT: saveSnapshot
//   PURPOSE: Save the current frame (LIVE-08); every outcome becomes a short Toast.
// ...
fun saveSnapshot(bitmap: Bitmap?) {
    // START_BLOCK_SNAPSHOT
    val rendering = video?.status?.value is DecoderStatus.Rendering
    if (bitmap == null || !rendering) {
        Timber.d("[LiveView][vm][BLOCK_SNAPSHOT] result=not-ready")
        _events.tryEmit(LiveEvent.Toast(LiveViewTexts.SNAPSHOT_NOT_READY))
        return
    }
    viewModelScope.launch {
        val r = withContext(env.io) { snapshots.save(bitmap) }
        val (name, text) = when (r) { ... }
        Timber.d("[LiveView][vm][BLOCK_SNAPSHOT] result=%s", name)
        _events.tryEmit(LiveEvent.Toast(text))
    }
    // END_BLOCK_SNAPSHOT
}
```

**Supporting shapes to extend:** `LiveEvent` sealed interface with a single `Toast` variant (LiveViewModel.kt:166-168); Russian text constants in `LiveViewTexts` (LiveViewModel.kt:170-184 — add `REC_*` entries here); `LiveViewUi` value-free snapshot + `refresh()` rebuild (LiveViewModel.kt:147-164, 556-599 — add `recState` / duration fields); injectable `open class LiveEnvironment` (LiveViewModel.kt:134-141) gains the recording-output factory for JVM-test fakes:

```kotlin
open class LiveEnvironment @Inject constructor() {
    open val io: CoroutineDispatcher get() = Dispatchers.IO
    open fun now(): Long = SystemClock.elapsedRealtime()
    open fun video(): LiveVideoOutput = VideoDecoderOutput(VideoDecoder())
    open fun audio(): LiveAudioOutput = AacDecoderOutput(AacDecoder())
    open fun wallNow(): Long = System.currentTimeMillis()
    open fun zone(): ZoneId = ZoneId.systemDefault()
}
```

State conventions to keep: `@Volatile` for fields read by reader threads (LiveViewModel.kt:259-260), `MutableStateFlow` + `asStateFlow` for UI state, one-shot `MutableSharedFlow<LiveEvent>(extraBufferCapacity = 8)` (LiveViewModel.kt:247), per-open scope `CoroutineScope(viewModelScope.coroutineContext + SupervisorJob(...))` (LiveViewModel.kt:293) — the recording coordinator belongs in this per-open scope, created in `open()` next to `ArchiveCoordinator` (LiveViewModel.kt:300-308).

---

### 7. `app/src/main/java/com/yicamalt/ui/live/LiveViewScreen.kt` (modify) — component (REC button, indicator, toast)

**Analog:** self — three ready-made precedents:

**Buttons row (D-06)** — REC `IconButton` joins the existing row (LiveViewScreen.kt:445-492; snapshot/fullscreen are the direct neighbors at 482-491):

```kotlin
if (controlsVisible || !fullscreen) {
    Row(
        modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(OverlayBg)
            .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.End,
    ) {
        if (ui.soundVisible) { IconButton(onClick = { viewModel.toggleMute() }) { ... } }
        if (ui.qualityVisible) { TextButton(...) }
        IconButton(onClick = onSnapshot) { Icon(Icons.Filled.PhotoCamera, contentDescription = "Снимок", tint = Color.White) }
        IconButton(onClick = { if (fullscreen) exitFullscreen() else enterFullscreen() }) { ... }
    }
}
```

**Overlay label precedent (D-07)** — the archive already renders a timed label chip over the video; the REC dot + duration counter is the same shape (LiveViewScreen.kt:128 formatter, 429-438 label; the badge overlay `Column` at 406-439 is where it goes):

```kotlin
private val RecordingLabel: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss")
...
val recAt = archive.cursorMs
if (archive.inArchive && recAt != null) {
    Text(
        "Запись " + RecordingLabel.format(Instant.ofEpochMilli(recAt).atZone(zone)),
        color = Color.White,
        style = MaterialTheme.typography.labelMedium,
        modifier = Modifier.background(OverlayBg, RoundedCornerShape(12.dp))
            .padding(horizontal = 10.dp, vertical = 4.dp),
    )
}
```

**Toast + permission patterns** — one-shot toast collector is declared first so it subscribes before open (LiveViewScreen.kt:183-189); the API 26-28 legacy-write permission gate + launcher (LiveViewScreen.kt:303-315) is reusable if recording on old devices needs the same gate:

```kotlin
LaunchedEffect(viewModel) {
    viewModel.events.collect { e ->
        when (e) {
            is LiveEvent.Toast -> Toast.makeText(context, e.text, Toast.LENGTH_SHORT).show()
        }
    }
}
```

Duration ticking precedent for the counter: the screen already runs a `LaunchedEffect(Unit)` tick loop (`nowMs`, LiveViewScreen.kt:172-178) and the VM runs a 1-second `TICK_MS` refresh loop (LiveViewModel.kt:317-322) — the REC counter rides either.

---

### 8. Tests

**`app/src/test/java/com/yicamalt/media/RecordingStoreTest.kt`** — analog: `app/src/test/java/com/yicamalt/media/SnapshotSaverTest.kt` (pure JUnit 5 spec vectors, no Robolectric; note the project uses `org.junit.jupiter`):

```kotlin
// SnapshotSaverTest.kt:31-46
@Test
fun `file name is local time with zero padding and no camera data`() {
    assertEquals("YiCamAlt_20261022_090507.jpg", SnapshotSpec.fileName(LocalDateTime.of(2026, 10, 22, 9, 5, 7)))
}

@Test
fun `api 29 and later use the scoped relative path with IS_PENDING`() {
    assertEquals(scoped, SnapshotSpec.target(29))
}
```

Keep the recording spec (Movies/YiCamAlt path, `video/mp4`, file-name format, per-API target) in a pure `RecordingSpec` object so this test stays JVM-only.

**Tap / recorder JVM tests** — analog: `app/src/test/java/com/yicamalt/stream/FramePipelineTest.kt:43-78` (fake sink + synthetic Annex-B builders) and `app/src/test/java/com/yicamalt/live/LiveFakes.kt:208-247` (synth H.264 units + ADTS AAC frame builders):

```kotlin
// FramePipelineTest.kt:43-48 — fake sink shape
private class RecordingSink : DecodableFrameSink {
    val frames = mutableListOf<DecodableFrame>()
    val unsupported = mutableListOf<Int>()
    override fun onFrame(frame: DecodableFrame) { frames += frame }
    override fun onUnsupportedCodec(codecId: Int) { unsupported += codecId }
}

// FramePipelineTest.kt:65-78 — synthetic NALs
private fun nal(vararg header: Int, size: Int): ByteArray =
    ByteArray(size) { i -> if (i < header.size) header[i].toByte() else (0x21 + i % 90).toByte() }
private fun annexB(vararg nals: ByteArray) = nals.fold(ByteArray(0)) { acc, n -> acc + sc4 + n }

// LiveFakes.kt:215-217 — prebuilt Annex-B I/P access units
val SYNTH_I264: ByteArray = SC4 + synthNal(0x67, 0x4D, 0x00, 0x28, size = 20) + ... 
fun aacUnit(payload: ByteArray = adtsFrame(), codecId: Int = 138) = AudioUnit(1, FrameInfo(...), payload, encrypted = false)
```

Conventions from these tests: JUnit Jupiter, `TraceRecorder` plant/unplant for log-marker assertions, `RedactionScanner`/`RedactionFixtures` for value-free log checks (FramePipelineTest.kt:14-26, 51-58). The Pitfall 1 mandatory test (tap never blocks the emitter: bounded queue + artificial slow consumer) mirrors `AudioFrameQueueTest.kt`. Muxer lifecycle behaviors (ordering, HD↔SD split, disk-full, VLC-after-kill) are device/UAT items per Pitfall 2 — not JVM-testable with MediaMuxer.

**VM recording tests** — analog: `app/src/test/java/com/yicamalt/ui/live/LiveViewModelTest.kt:135-141` (`FakeLiveEnvironment` override shape; fakes in `live/LiveFakes.kt`):

```kotlin
private class FakeLiveEnvironment(...) : LiveEnvironment() {
    override val io: CoroutineDispatcher get() = dispatcher
    ...
}
```

**`app/src/test/java/com/yicamalt/stream/NalUtilsTest.kt`** — extend with `toAvcc` round-trip vectors (`toAvcc(toAnnexB(x)) == x` for the synthetic units above).

---

## Shared Patterns

### GRACE markup
**Source:** `app/src/main/java/com/yicamalt/media/SnapshotSaver.kt:1-49` (cleanest full-file example: FILE header, MODULE_CONTRACT with PURPOSE/SCOPE/DEPENDS/LINKS/ROLE/MAP_MODE, MODULE_MAP, CHANGE_SUMMARY, per-function START_CONTRACT/END_CONTRACT, START_BLOCK/END_BLOCK).
**Apply to:** every new file (`Mp4Recorder`, `RecordingStore`, `RecordingTap`, `RecordingCoordinator`) and modified files (append CHANGE_SUMMARY entries; extend MODULE_MAP). `//` comments only, no block comments (StreamTypes.kt:37).

### Structured value-free logs
**Source:** `SnapshotSaver.kt:162` (`Timber.i("[Media][snapshot][BLOCK_SAVE_SNAPSHOT] result=%s sdk=%d bytes=%d", ...)`), `VideoDecoder.kt:470-473`, `LiveViewModel.kt:353-371` (`[LiveView][vm][BLOCK_LIFECYCLE]`).
**Apply to:** all recorder/coordinator branches — `[Media][recorder][BLOCK_...]`, `[LiveView][vm][BLOCK_REC...]`; machine-readable fields only (reason strings, counts, booleans, mime names); never frame bytes, payload, URI, path or camera name (SnapshotSaver CHANGE_SUMMARY: "Log never carries URI, path, file or camera name").

### Redaction
**Source:** `SnapshotSaver.kt:68-75` (fileName contract: "never camera name or id"), `test/RedactionScanner.kt` (log scans in tests).
**Apply to:** MP4 file naming (D-08 discretion: `YiCamAlt_yyyyMMdd_HHmmss.mp4`-style, camera name excluded or redacted), recorder logs, toasts.

### Sealed outcome/state hierarchies per module
**Source:** `SnapshotSaver.kt:51-56` (named outcomes), `CameraLink.kt:56-80` (kind enum + data + sealed state), `LiveSessionTypes.kt:101-138` (supervisor machine), `LiveViewModel.kt:166-168` (one-shot events).
**Apply to:** `RecordingError`/`RecordingState` (Idle/Recording/Failed/…) — ARCHITECTURE Pattern 2: recording state as a StateFlow on the coordinator, not the store.

### Thread ownership (Pitfall 9 addendum — this phase writes it)
**Source:** `VideoDecoder.kt:108-121, 488-494` (named thread + isolated state + contract comment), `AacDecoder.kt:364-369` (`media-audio`), supervisor contract style.
**Apply to:** `Mp4Recorder` MODULE_CONTRACT names its thread (`media-recorder`), what is `@Volatile`, what never runs on the reader/decoder threads; the addendum lands in `docs/development-plan.xml` (or a media/threading contract) before other v1.1 phases consume it.

### Bounded drop-oldest hand-off
**Source:** `AudioFrameQueue.kt:33-68`, `VideoDecoder.kt:93-94` (SharedFlow DROP_OLDEST).
**Apply to:** tap→recorder queue and recorder event signaling. Never `@Synchronized` on the pipeline hot path beyond what exists (`FramePipeline.onVideoUnit/reset/expectGeneration` are the only synchronized surfaces — do not add more, PITFALLS.md Performance Traps).

### Port-over-VM dependency injection
**Source:** `LiveViewModel.kt:103-141` (`LiveVideoOutput`/`LiveAudioOutput` interfaces + `LiveEnvironment`), `SnapshotSaver.kt:92-98` (store port), `SupervisorArchivePort.kt:33-57` (session port).
**Apply to:** `RecordingStore` port injected into the VM like `SnapshotStore`; recorder behind `LiveEnvironment`; coordinator as a port over the supervisor.

### JVM-testable pure rules
**Source:** `SnapshotSaver.kt:58-90` (`SnapshotSpec`), `VideoDecoder.kt:64-81` (top-level pure `visibleSize` "so JVM tests never load MediaCodec").
**Apply to:** `RecordingSpec`, `NalUtils.toAvcc`, tap queue, generation/time re-baseline math — all pure; Android APIs (MediaMuxer, MediaStore) isolated behind them.

---

## No Analog Found

| File / concern | Role | Data Flow | Reason |
|---|---|---|---|
| `Mp4Recorder` muxer feeding (`addTrack`/`writeSampleData`/`stop`/`release`) | service | streaming → file-I/O | No MediaMuxer usage anywhere in the codebase. Use `STACK.md` (platform MediaMuxer; ffmpeg-kit and vendor mp4v2 rejected) + PITFALLS.md Pitfall 2 rules; copy only the structural shape from VideoDecoder. |
| Annex-B vs AVCC feed decision | utility | transform | No precedent; research files disagree deliberately, CONTEXT resolves as device-probe with `NalUtils.toAvcc` fallback. Build both paths; excerpt for `toAvcc` = `toAnnexB` inverted. |
| Two-phase MediaStore lifecycle (FD held for minutes, finalize at stop) | service | file-I/O | `SnapshotSaver.save()` is single-phase; the pattern source is solid but the split into open/finalize/abort is new design, informed by the delete-row-on-failure + IS_PENDING excerpts above. |

---

## Metadata

**Analog search scope:** `app/src/main/java/com/yicamalt/{media,stream,live,ui/live}/`, `app/src/test/java/com/yicamalt/{media,stream,live,ui/live,test}/`
**Files scanned (read in full or targeted):** 19 source + 4 test files
**Git-tracked check:** all named analog paths verified via `git ls-files` (non-empty)
**Pattern extraction date:** 2026-11-28
