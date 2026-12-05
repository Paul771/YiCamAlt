// FILE: LiveViewModelTest.kt
// VERSION: 0.4.0
// START_MODULE_CONTRACT
//   PURPOSE: Executable contract of the live view model: badge table (D-04), auto-connect, retry / connect, sound
//     (D-05, D-07), HD/SD (D-06, D-07), snapshot messages, lifecycle stop / resume (D-10), debug line, video size;
//     Phase 4 archive state and actions (SD-01..SD-05, D-01..D-07); event -> SD jump openAt (EVT-04);
//     Phase 8 recording behaviors (REC-01/REC-02; D-02..D-05).
//   SCOPE: JVM only, virtual time; real LiveSessionSupervisor + DefaultMediaSession over LiveFakes (FakeLinkFactory,
//     FakeNetworkMonitor, FakeCredentialsSource), fake LiveEnvironment outputs, a fake SnapshotStore and phase-8
//     recording fakes (FakeRecordingStore, FakeMp4Recorder asMp4).
//   DEPENDS: M-UI-LIVEVIEW (LiveViewModel, badgeFor), M-LIVE-SESSION, M-LIVE-RECORD, LiveFakes, TraceRecorder,
//     RedactionScanner
//   LINKS: V-M-UI-LIVEVIEW, M-UI-LIVEVIEW
//   ROLE: TEST
//   MAP_MODE: LOCALS
// END_MODULE_CONTRACT
package com.yicamalt.ui.live

import android.graphics.Bitmap
import android.view.Surface
import com.yicamalt.archive.SdFixtures
import com.yicamalt.archive.SdFixtures.utc
import com.yicamalt.archive.SdTime
import com.yicamalt.camera.CameraControlCodec
import com.yicamalt.camera.IrMode
import com.yicamalt.camera.TransportType
import com.yicamalt.live.ErrorClass
import com.yicamalt.live.FAKE_REC_URI
import com.yicamalt.live.FakeCameraLink
import com.yicamalt.live.FakeCredentialsSource
import com.yicamalt.live.FakeLinkFactory
import com.yicamalt.live.FakeMp4Recorder
import com.yicamalt.live.FakeNetworkMonitor
import com.yicamalt.live.FakeRecordingStore
import com.yicamalt.live.LIVE_DEVICE_ID
import com.yicamalt.live.LIVE_SECRETS
import com.yicamalt.live.SupervisorState
import com.yicamalt.live.aacUnit
import com.yicamalt.live.keyUnit
import com.yicamalt.live.liveCreds
import com.yicamalt.live.pUnit
import com.yicamalt.media.AudioOutStatus
import com.yicamalt.media.DecoderStatus
import com.yicamalt.media.Mp4Recorder
import com.yicamalt.media.MuxerCloseResult
import com.yicamalt.media.RecorderSelfSplit
import com.yicamalt.media.RecorderStopResult
import com.yicamalt.media.RecordingAudioTap
import com.yicamalt.media.RecordingSpec
import com.yicamalt.media.RecordingVideoTap
import com.yicamalt.media.SnapshotResult
import com.yicamalt.media.SnapshotStore
import com.yicamalt.media.TalkbackAudioEngine
import com.yicamalt.media.TalkbackCaptureSession
import com.yicamalt.media.TalkbackEncoderSession
import com.yicamalt.media.TalkbackPoster
import com.yicamalt.media.VideoSize
import com.yicamalt.stream.AacConfig
import com.yicamalt.stream.DecodableFrame
import com.yicamalt.stream.IoCtrlMessages
import com.yicamalt.stream.LinkCapabilities
import com.yicamalt.stream.LinkError
import com.yicamalt.stream.LinkErrorKind
import com.yicamalt.stream.LinkInfo
import com.yicamalt.stream.LinkIoCtrlReply
import com.yicamalt.stream.LinkMode
import com.yicamalt.stream.LinkState
import com.yicamalt.stream.StreamMode
import com.yicamalt.test.RedactionFixtures
import com.yicamalt.test.RedactionScanner
import com.yicamalt.test.TraceRecorder
import io.mockk.mockk
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

// START_MODULE_MAP
//   FakeVideoOutput - LiveVideoOutput with MutableStateFlows for status / size, reset events, frame + release counts.
//   FakeAudioOutput - LiveAudioOutput counting frames and releases.
//   FakeLiveEnvironment - test dispatcher as io, scheduler clock, wall clock 2026-10-30T09:00Z + virtual time,
//     zone Europe/Moscow, records created outputs; Phase 8: fake recorder / taps / freeBytes recordings.
//   FakeSnapshotStore - scripted SnapshotResult, call counter.
//   LiveViewModelTest - badge table + one test per view-model behaviour bullet of plan 03-10 Task 2 and plan 04-06
//     Task 3 (archiveVm: link scripted to answer 816 / 9031; beforeLive hook runs between open and Streaming);
//     openAt forwarding and the hidden-archive Toast (plan 05-05); plan 08-03 recording suite in
//     START_BLOCK_RECORDING_TESTS (no-rendering guard, start with the per-file D-02 decision, user stop save,
//     closeScreen auto-stop, session-death auto-stop, D-05 pre-flight refusal, reset split + re-arm, audio
//     re-evaluation, value-free log scan).
// END_MODULE_MAP

// START_CHANGE_SUMMARY
//   LAST_CHANGE: v0.7.0 - GSD plan 13-05 Task 1 (RTSP-02/RTSP-04, D-11/D-12): START_BLOCK_RTSP_LIVE_TESTS —
//     RTSP transport gating (talk hidden, quality stays capability-gated, PTZ default-false), AuthFailed →
//     «логин/пароль» hint + one EditSourceRequested per transition edge (never for P2P cams), PROTOCOL(404)
//     URL hint on Fatal and after Exhausted retries, UNSUPPORTED_TRANSPORT codec refusal text.
//   PREVIOUS: v0.6.0 - GSD plan 12-03 Task 1: added START_BLOCK_TALKBACK_TESTS (PTT start/stop, downlink
//     mute/restore without AudioTrack teardown, onStop/closeScreen/onCleared cleanup, permission-denied state).
//   PREVIOUS: v0.5.0 - GSD plan 11-02 Task 3: added START_BLOCK_CAMERA_CONTROL_TESTS (ptzSupported gating,
//     PTZ drag throttling, guaranteed PTZ_STOP on release & onStop, IR 3-state, Status LED toggle, 817 sync, RedactionScanner).
//   PREVIOUS: v0.4.0 - GSD plan 08-03 Task 2: recording suite added (START_BLOCK_RECORDING_TESTS): the VM
//     constructor gained the RecordingStore (fake supplied by newVm), FakeLiveEnvironment overrides the recording
//     factories and freeBytes, and every test scans logs for the fake recording uri (FAKE_REC_URI, redaction).
//   PREVIOUS: v0.3.1 - GSD plan 07-04: update day actions test to verify future days are ignored and past days selectable.
//   PREVIOUS: v0.3.0 - GSD plan 05-05: openAt queued right after open fires once after the archive load; hidden
//     archive -> Toast «Архив SD на этой камере недоступен».
//   PREVIOUS: v0.2.1 - GSD plan 04-11: the archive state starts IDLE (no spinner before a fetch).
//   EARLIER: v0.2.0 - GSD plan 04-06: archive state, forced mute, quality hidden in archive, background marker
//     across auto-resume, closeScreen closes the coordinator.
//   EARLIER: v0.1.0 - GSD plan 03-10 RED.
// END_CHANGE_SUMMARY

private class FakeVideoOutput : LiveVideoOutput {
    override val status = MutableStateFlow<DecoderStatus>(DecoderStatus.Idle)
    override val videoSize = MutableStateFlow<VideoSize?>(null)
    override val resetEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 4)
    val frames = mutableListOf<DecodableFrame>()
    var releaseCalls = 0
    var attachCalls = 0
    override fun attachSurface(surface: Surface) {
        attachCalls++
    }
    override fun detachSurface() = Unit
    override fun release() {
        releaseCalls++
    }
    override fun onFrame(frame: DecodableFrame) {
        frames += frame
    }
    override fun onUnsupportedCodec(codecId: Int) = Unit
}

private class FakeAudioOutput : LiveAudioOutput {
    override val status = MutableStateFlow<AudioOutStatus>(AudioOutStatus.Idle)
    var frames = 0
    var releaseCalls = 0
    val mutedCalls = mutableListOf<Boolean>()
    override fun setMuted(muted: Boolean) {
        mutedCalls += muted
    }
    override fun release() {
        releaseCalls++
    }
    override fun onAacFrame(config: AacConfig, frame: ByteArray, ptsUs: Long) {
        frames++
    }
}

private class ImmediateTalkbackPoster : TalkbackPoster {
    var postCalls = 0
    var quitCalls = 0
    override fun post(block: () -> Unit): Boolean {
        postCalls++
        block()
        return true
    }
    override fun isCurrentThread(): Boolean = true
    override fun quit() {
        quitCalls++
    }
}

private class FakeTalkbackCapture : TalkbackCaptureSession {
    var startCalls = 0
    var stopCalls = 0
    var releaseCalls = 0
    private var reads = 0
    override fun start() {
        startCalls++
    }
    override fun read(buf: ByteArray, size: Int): Int {
        if (reads >= 1) return -1
        reads++
        buf.fill(0x22, 0, size)
        return size
    }
    override fun stop() {
        stopCalls++
    }
    override fun release() {
        releaseCalls++
    }
}

private class FakeTalkbackEncoder : TalkbackEncoderSession {
    var startCalls = 0
    var stopCalls = 0
    var releaseCalls = 0
    override fun start() {
        startCalls++
    }
    override fun encode(
        pcm: ByteArray,
        size: Int,
        ptsUs: Long,
        onFrame: (rawAac: ByteArray, isConfig: Boolean, ptsUs: Long) -> Unit,
    ) {
        onFrame(byteArrayOf(0x01, 0x02, 0x03), false, ptsUs)
    }
    override fun stop() {
        stopCalls++
    }
    override fun release() {
        releaseCalls++
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
private class FakeLiveEnvironment(
    private val dispatcher: CoroutineDispatcher,
    private val scheduler: TestCoroutineScheduler,
) : LiveEnvironment() {
    val videos = mutableListOf<FakeVideoOutput>()
    val audios = mutableListOf<FakeAudioOutput>()
    val videoTaps = mutableListOf<RecordingVideoTap>()
    val audioTaps = mutableListOf<RecordingAudioTap>()
    var rec: FakeMp4Recorder? = null
    var freeBytesValue: Long = 1L * 1024 * 1024 * 1024 // 1 GiB: the D-05 pre-flight passes by default.
    val talkbackPosters = mutableListOf<ImmediateTalkbackPoster>()
    val talkbackCaptures = mutableListOf<FakeTalkbackCapture>()
    val talkbackEncoders = mutableListOf<FakeTalkbackEncoder>()
    override val io: CoroutineDispatcher get() = dispatcher
    override fun now(): Long = scheduler.currentTime
    override fun wallNow(): Long = Instant.parse("2026-10-30T09:00:00Z").toEpochMilli() + scheduler.currentTime
    override fun zone(): ZoneId = ZoneId.of("Europe/Moscow")
    override fun video(): LiveVideoOutput = FakeVideoOutput().also { videos += it }
    override fun audio(): LiveAudioOutput = FakeAudioOutput().also { audios += it }

    // Phase 8 recording factories: the fake recorder is a MockK-backed Mp4Recorder (no real worker in tests).
    override fun recorder(): Mp4Recorder = FakeMp4Recorder().also { rec = it }.asMp4()
    override fun videoTap(recorder: Mp4Recorder): RecordingVideoTap = RecordingVideoTap(null, recorder).also { videoTaps += it }
    override fun audioTap(recorder: Mp4Recorder): RecordingAudioTap = RecordingAudioTap(null, recorder).also { audioTaps += it }
    override fun freeBytes(): Long = freeBytesValue
    override fun talkbackEngine(onAdtsFrame: (ByteArray, Int) -> Unit): TalkbackAudioEngine {
        val poster = ImmediateTalkbackPoster().also { talkbackPosters += it }
        val capture = FakeTalkbackCapture().also { talkbackCaptures += it }
        val encoder = FakeTalkbackEncoder().also { talkbackEncoders += it }
        return TalkbackAudioEngine(
            onAdtsFrame = onAdtsFrame,
            posterFactory = { poster },
            captureFactory = { capture },
            encoderFactory = { encoder },
        )
    }
}

private class FakeSnapshotStore : SnapshotStore {
    var result: SnapshotResult = SnapshotResult.Saved
    var calls = 0
    override suspend fun save(bitmap: Bitmap): SnapshotResult {
        calls++
        return result
    }
}

private val RENDERING = DecoderStatus.Rendering(
    DecoderStatus.Ready("video/avc", "c2.synth.avc.decoder", hw = true, lowLatency = true),
    framesRendered = 25,
    fps = 24.5,
)

@OptIn(ExperimentalCoroutinesApi::class)
class LiveViewModelTest {

    private val dispatcher = StandardTestDispatcher()
    private val recorder = TraceRecorder()
    private val scanner = RedactionScanner()
    private val net = FakeNetworkMonitor()
    private val creds = FakeCredentialsSource()
    private val store = FakeSnapshotStore()
    private var recordingStore: FakeRecordingStore? = null
    private val seenUi = mutableListOf<String>()
    private lateinit var links: FakeLinkFactory
    private lateinit var env: FakeLiveEnvironment
    private var vm: LiveViewModel? = null

    private val tnpLan = LinkInfo(TransportType.TNP, LinkMode.LAN, lan = true, connectMs = 80)

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        recorder.plant()
    }

    @AfterEach
    fun tearDown() {
        vm?.closeScreen()
        val buffer = recorder.bufferText() + "\n" + seenUi.joinToString("\n")
        scanner.assertClean(buffer, extraLiterals = RedactionFixtures.ALL_SECRETS + LIVE_SECRETS + FAKE_REC_URI)
        recorder.unplant()
        recorder.reset()
        Dispatchers.resetMain()
    }

    private fun TestScope.newVm(recording: FakeRecordingStore = FakeRecordingStore()): LiveViewModel {
        links = FakeLinkFactory { testScheduler.currentTime }
        env = FakeLiveEnvironment(dispatcher, testScheduler)
        recordingStore = recording
        return LiveViewModel(creds, links, net, store, recording, env).also { vm = it }
    }

    // runTest that closes the view model inside the test body: the per-open ticker and the supervisor loops share
    // the test scheduler, so an open view model would keep runTest's final drain advancing virtual time forever.
    private fun vmTest(body: suspend TestScope.() -> Unit) = runTest(dispatcher) {
        try {
            body()
        } finally {
            vm?.closeScreen()
            runCurrent()
        }
    }

    private fun LiveViewModel.snap(): LiveViewUi = ui.value.also { seenUi += it.toString() }

    private fun TestScope.advance(ms: Long) {
        advanceTimeBy(ms)
        runCurrent()
    }

    private val link: FakeCameraLink get() = links.links.last()

    // Opens the screen and brings the first link to Streaming.
    private fun TestScope.liveVm(): LiveViewModel {
        val v = newVm()
        v.open(LIVE_DEVICE_ID, "Кухня")
        runCurrent()
        link.flow.value = LinkState.Streaming(tnpLan, authOk = true)
        runCurrent()
        return v
    }

    // START_BLOCK_BADGE_TABLE
    @Test
    fun `badgeFor connecting and waiting`() {
        assertEquals(LiveBadge("Подключение…", BadgeTone.NEUTRAL), badgeFor(SupervisorState.Connecting(1)))
        assertEquals(LiveBadge("Повтор (3/5)", BadgeTone.WARN), badgeFor(SupervisorState.Connecting(3)))
        assertEquals(
            LiveBadge("Подключение…", BadgeTone.NEUTRAL),
            badgeFor(SupervisorState.Waiting(1, 2_000, ErrorClass.WRONG_PASSWORD, null)),
        )
        assertEquals(
            LiveBadge("Подключение…", BadgeTone.NEUTRAL),
            badgeFor(SupervisorState.Waiting(1, 10_000, ErrorClass.KICK, null)),
        )
        assertEquals(
            LiveBadge("Повтор (4/5)", BadgeTone.WARN),
            badgeFor(SupervisorState.Waiting(4, 10_000, ErrorClass.NETWORK, LinkError(LinkErrorKind.TIMEOUT, -1))),
        )
    }

    @Test
    fun `badgeFor live modes`() {
        fun live(mode: LinkMode, lan: Boolean) =
            badgeFor(SupervisorState.Live(LinkInfo(TransportType.TNP, mode, lan, 10), authOk = true))
        for (mode in LinkMode.entries) assertEquals(LiveBadge("LAN", BadgeTone.GOOD), live(mode, true), mode.name)
        assertEquals(LiveBadge("LAN", BadgeTone.GOOD), live(LinkMode.LAN, false))
        assertEquals(LiveBadge("P2P", BadgeTone.GOOD), live(LinkMode.P2P, false))
        assertEquals(LiveBadge("Relay", BadgeTone.GOOD), live(LinkMode.RELAY, false))
        assertEquals(LiveBadge("Relay", BadgeTone.GOOD), live(LinkMode.TCP_RELAY, false))
        assertEquals(LiveBadge("Relay", BadgeTone.GOOD), live(LinkMode.SDEV_RELAY, false))
        assertEquals(LiveBadge("P2P?", BadgeTone.GOOD), live(LinkMode.UNKNOWN, false))
    }

    @Test
    fun `badgeFor final and idle states`() {
        assertEquals(LiveBadge("Офлайн", BadgeTone.ERROR), badgeFor(SupervisorState.NoNetwork))
        assertEquals("Офлайн", badgeFor(SupervisorState.Exhausted(LinkError(LinkErrorKind.OFFLINE, -3))).text)
        assertEquals("Нет связи", badgeFor(SupervisorState.Exhausted(LinkError(LinkErrorKind.TIMEOUT, -3))).text)
        assertEquals("Нет связи", badgeFor(SupervisorState.Exhausted(null)).text)
        assertEquals("Ошибка пароля", badgeFor(SupervisorState.AuthFailed).text)
        assertEquals("Камера занята", badgeFor(SupervisorState.Kicked).text)
        assertEquals("Ошибка", badgeFor(SupervisorState.Fatal(LinkError(LinkErrorKind.NATIVE_UNAVAILABLE, 0))).text)
        assertEquals(LiveBadge("Не подключено", BadgeTone.NEUTRAL), badgeFor(SupervisorState.Idle))
        for (r in listOf("user", "screen-left", "background")) {
            assertEquals(LiveBadge("Не подключено", BadgeTone.NEUTRAL), badgeFor(SupervisorState.Stopped(r)))
        }
    }
    // END_BLOCK_BADGE_TABLE

    // START_BLOCK_OPEN_AND_RETRY
    @Test
    fun `open connects without any user action`() = vmTest {
        val v = newVm()
        v.open(LIVE_DEVICE_ID, "Кухня")
        runCurrent()
        assertEquals(1, links.opens)
        val ui = v.snap()
        assertEquals("Кухня", ui.title)
        assertEquals("Подключение…", ui.badge.text)
        assertFalse(ui.showConnect)
        assertFalse(ui.showRetry)
        recorder.assertMarkerAppeared("BLOCK_OPEN_LIVE")
        link.flow.value = LinkState.Streaming(tnpLan, authOk = true)
        runCurrent()
        assertEquals(LiveBadge("LAN", BadgeTone.GOOD), v.snap().badge)
        recorder.assertMarkerAppeared("BLOCK_BADGE")
    }

    @Test
    fun `re-open of the same camera keeps the session, another camera restarts`() = vmTest {
        val v = liveVm()
        v.open(LIVE_DEVICE_ID, "Кухня")
        runCurrent()
        assertEquals(1, links.opens)
        assertEquals("LAN", v.snap().badge.text)
        v.open("cam-OTHER-SYNTH", "Двор")
        runCurrent()
        assertTrue(links.links[0].closeReasons.contains("screen-left"))
        assertEquals(1, env.videos[0].releaseCalls)
        assertEquals(2, env.videos.size)
        assertEquals("Двор", v.snap().title)
    }

    @Test
    fun `fatal shows retry with the error text and retry opens again`() = vmTest {
        val v = newVm()
        links.defaultInitial = LinkState.Failed(LinkError(LinkErrorKind.NATIVE_UNAVAILABLE, 0))
        v.open(LIVE_DEVICE_ID, "Кухня")
        runCurrent()
        val ui = v.snap()
        assertEquals("Ошибка", ui.badge.text)
        assertTrue(ui.showRetry)
        assertFalse(ui.showConnect)
        assertEquals("Нативные библиотеки не загружены", ui.message)
        v.retry()
        runCurrent()
        assertEquals(2, links.opens)
    }

    @Test
    fun `auth failed, kicked and exhausted show retry`() = vmTest {
        val v = newVm()
        links.defaultInitial = LinkState.Failed(LinkError(LinkErrorKind.WRONG_PASSWORD, -1))
        v.open(LIVE_DEVICE_ID, "Кухня")
        advance(3_000)
        assertEquals("Ошибка пароля", v.snap().badge.text)
        assertTrue(v.snap().showRetry)
        assertEquals("Неверный пароль камеры", v.snap().message)

        links.defaultInitial = LinkState.Failed(LinkError(LinkErrorKind.KICKED, -1))
        v.retry()
        advance(11_000)
        assertEquals("Камера занята", v.snap().badge.text)
        assertTrue(v.snap().showRetry)
        assertEquals(LiveProbeTexts.KICKED, v.snap().message)

        links.defaultInitial = LinkState.Failed(LinkError(LinkErrorKind.OFFLINE, -3))
        v.retry()
        runCurrent()
        assertEquals("Повтор (2/5)", v.snap().badge.text)
        assertEquals(BadgeTone.WARN, v.snap().badge.tone)
        advance(40_000)
        assertEquals("Офлайн", v.snap().badge.text)
        assertTrue(v.snap().showRetry)
    }

    @Test
    fun `idle and stopped show connect and connect opens`() = vmTest {
        val fresh = newVm()
        assertTrue(fresh.snap().showConnect)
        assertEquals("Не подключено", fresh.snap().badge.text)
        fresh.connect()
        runCurrent()
        assertEquals(0, links.opens)

        val v = liveVm()
        v.onStop()
        runCurrent()
        assertTrue(v.snap().showConnect)
        assertFalse(v.snap().showRetry)
        v.connect()
        runCurrent()
        assertEquals(2, links.opens)
        assertFalse(v.snap().showConnect)
    }
    // END_BLOCK_OPEN_AND_RETRY

    // START_BLOCK_SOUND
    @Test
    fun `muted after open, sound shown once audio was recognised`() = vmTest {
        val v = liveVm()
        assertTrue(v.snap().muted)
        advance(1_000)
        assertFalse(v.snap().soundVisible)
        link.audioSinkSet!!.onAudioUnit(aacUnit())
        advance(1_000)
        assertTrue(v.snap().soundVisible)
        assertTrue(v.snap().muted)
        assertTrue(env.audios.isEmpty())
    }

    @Test
    fun `toggleMute creates the audio output once and releases it on mute`() = vmTest {
        val v = liveVm()
        v.toggleMute()
        runCurrent()
        assertEquals(1, env.audios.size)
        assertFalse(v.snap().muted)
        v.toggleMute()
        runCurrent()
        assertEquals(1, env.audios.size)
        assertEquals(1, env.audios[0].releaseCalls)
        assertTrue(v.snap().muted)
        recorder.assertMarkerAppeared("BLOCK_TOGGLE_AUDIO")
    }

    @Test
    fun `unmute reaches the audio output`() = vmTest {
        val v = liveVm()
        v.toggleMute()
        link.audioSinkSet!!.onAudioUnit(aacUnit())
        assertTrue(env.audios[0].frames >= 1)
        val before = env.audios.sumOf { it.frames }
        v.toggleMute()
        link.audioSinkSet!!.onAudioUnit(aacUnit())
        assertEquals(before, env.audios.sumOf { it.frames })
    }

    @Test
    fun `reconnect after unmute keeps sound on`() = vmTest {
        val v = liveVm()
        v.toggleMute()
        link.flow.value = LinkState.Failed(LinkError(LinkErrorKind.TIMEOUT, -1))
        advance(3_000)
        assertEquals(2, links.opens)
        link.audioSinkSet!!.onAudioUnit(aacUnit())
        assertEquals(1, env.audios.size)
        assertTrue(env.audios[0].frames >= 1)
        assertFalse(v.snap().muted)
    }

    @Test
    fun `lifecycle calls before open are no-ops`() = vmTest {
        val v = newVm()
        v.onStart()
        v.onStop()
        v.toggleMute()
        v.toggleQuality()
        runCurrent()
        assertEquals(0, links.opens)
        assertTrue(v.snap().muted)
        assertTrue(env.audios.isEmpty())
    }

    @Test
    fun `onStop mutes and releases the audio output, onStart keeps it muted`() = vmTest {
        val v = liveVm()
        v.toggleMute()
        runCurrent()
        assertFalse(v.snap().muted)
        v.onStop()
        runCurrent()
        assertEquals(1, env.audios[0].releaseCalls)
        assertTrue(v.snap().muted)
        advance(60_000)
        v.onStart()
        runCurrent()
        assertEquals(2, links.opens)
        assertTrue(v.snap().muted)
        assertEquals(1, env.audios.size)
    }
    // END_BLOCK_SOUND

    // START_BLOCK_QUALITY
    @Test
    fun `quality shown after the first key frame and toggle asks for SD`() = vmTest {
        val v = liveVm()
        assertFalse(v.snap().qualityVisible)
        link.videoSink!!.onVideoUnit(keyUnit(seq = 1, width = 1920, height = 1080))
        advance(1_000)
        val ui = v.snap()
        assertTrue(ui.qualityVisible)
        assertEquals("HD", ui.qualityLabel)
        v.toggleQuality()
        runCurrent()
        assertEquals(IoCtrlMessages.RESOLUTION_SD, link.resolutions.last())
        assertTrue(v.snap().qualityPending)
        recorder.assertMarkerAppeared("BLOCK_QUALITY_SWITCH")
    }

    @Test
    fun `quality hidden when the link cannot switch`() = vmTest {
        val v = liveVm()
        link.videoSink!!.onVideoUnit(keyUnit(seq = 1))
        advance(1_000)
        assertTrue(v.snap().qualityVisible)
        link.capabilitiesFlow.value = LinkCapabilities(resolutionSwitch = false)
        runCurrent()
        assertFalse(v.snap().qualityVisible)
    }
    // END_BLOCK_QUALITY

    // START_BLOCK_SNAPSHOT_TESTS
    @Test
    fun `snapshot messages`() = vmTest {
        val v = liveVm()
        val events = mutableListOf<LiveEvent>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { v.events.collect { events += it } }

        v.saveSnapshot(null)
        runCurrent()
        assertEquals(LiveEvent.Toast("Нет кадра для снимка"), events.last())
        assertEquals(0, store.calls)

        val bitmap = mockk<Bitmap>(relaxed = true)
        v.saveSnapshot(bitmap)
        runCurrent()
        assertEquals(LiveEvent.Toast("Нет кадра для снимка"), events.last())
        assertEquals(0, store.calls)

        env.videos[0].status.value = RENDERING
        runCurrent()
        store.result = SnapshotResult.Saved
        v.saveSnapshot(bitmap)
        runCurrent()
        assertEquals(LiveEvent.Toast("Снимок сохранён в галерею"), events.last())
        store.result = SnapshotResult.PermissionDenied
        v.saveSnapshot(bitmap)
        runCurrent()
        assertEquals(LiveEvent.Toast("Нет разрешения на запись в галерею"), events.last())
        store.result = SnapshotResult.WriteFailed("IOException")
        v.saveSnapshot(bitmap)
        runCurrent()
        assertEquals(LiveEvent.Toast("Не удалось сохранить снимок"), events.last())
        assertEquals(3, store.calls)
        recorder.assertMarkerAppeared("BLOCK_SNAPSHOT")
    }
    // END_BLOCK_SNAPSHOT_TESTS

    // START_BLOCK_LIFECYCLE_TESTS
    @Test
    fun `background stops the link and a return within 5 minutes resumes`() = vmTest {
        val v = liveVm()
        v.onStop()
        runCurrent()
        assertTrue(links.links[0].closeReasons.contains("background"))
        assertEquals("Не подключено", v.snap().badge.text)
        advance(240_000)
        v.onStart()
        runCurrent()
        assertEquals(2, links.opens)
        recorder.assertMarkerAppeared("BLOCK_LIFECYCLE")
    }

    @Test
    fun `return after 6 minutes does not resume`() = vmTest {
        val v = liveVm()
        v.onStop()
        runCurrent()
        advance(360_000)
        v.onStart()
        runCurrent()
        assertEquals(1, links.opens)
        assertTrue(v.snap().showConnect)
    }

    @Test
    fun `closeScreen stops with screen-left and releases the decoder`() = vmTest {
        val v = liveVm()
        v.closeScreen()
        runCurrent()
        assertTrue(links.links[0].closeReasons.contains("screen-left"))
        assertEquals(1, env.videos[0].releaseCalls)
        advance(600_000)
        v.onStart()
        v.connect()
        runCurrent()
        assertEquals(1, links.opens)
    }
    // END_BLOCK_LIFECYCLE_TESTS

    // START_BLOCK_DEBUG_AND_VIDEO
    @Test
    fun `debug line is value-free and toggles`() = vmTest {
        val v = liveVm()
        assertFalse(v.snap().debugExpanded)
        link.videoSink!!.onVideoUnit(keyUnit(seq = 1))
        link.videoSink!!.onVideoUnit(pUnit(seq = 2))
        env.videos[0].status.value = RENDERING
        advance(1_000)
        v.toggleDebug()
        runCurrent()
        val ui = v.snap()
        assertTrue(ui.debugExpanded)
        for (field in listOf("link=", "mode=", "decoder=", "frames=", "fps=", "auth=", "audio=")) {
            assertTrue(ui.debugLine.contains(field), "$field in ${ui.debugLine}")
        }
        assertTrue(ui.debugLine.contains("fps=24.5"), ui.debugLine)
        assertTrue(ui.debugLine.contains("auth=ok"), ui.debugLine)
        scanner.assertClean(ui.debugLine, extraLiterals = LIVE_SECRETS)
        scanner.assertClean(ui.toString(), extraLiterals = LIVE_SECRETS)
        v.toggleDebug()
        runCurrent()
        assertFalse(v.snap().debugExpanded)
    }

    @Test
    fun `video size, aspect and rendering come from the video output`() = vmTest {
        val v = liveVm()
        assertNull(v.snap().videoWidth)
        assertNull(v.snap().videoHeight)
        assertNull(v.snap().videoAspect)
        assertFalse(v.snap().videoRendering)
        env.videos[0].videoSize.value = VideoSize(1920, 1080)
        env.videos[0].status.value = RENDERING
        runCurrent()
        val ui = v.snap()
        assertEquals(1920, ui.videoWidth)
        assertEquals(1080, ui.videoHeight)
        assertEquals(1920f / 1080f, ui.videoAspect!!, 0.001f)
        assertTrue(ui.videoRendering)
    }

    @Test
    fun `decoder reset re-arms the media session pipeline`() = vmTest {
        liveVm()
        link.videoSink!!.onVideoUnit(keyUnit(seq = 1))
        assertEquals(1, env.videos[0].frames.size)
        env.videos[0].resetEvents.tryEmit(Unit)
        runCurrent()
        link.videoSink!!.onVideoUnit(pUnit(seq = 2))
        assertEquals(1, env.videos[0].frames.size)
        link.videoSink!!.onVideoUnit(keyUnit(seq = 3))
        assertEquals(2, env.videos[0].frames.size)
    }
    // END_BLOCK_DEBUG_AND_VIDEO

    // START_BLOCK_ARCHIVE_TESTS
    // Opens the screen with a link that answers 816 (card ok) and 9031 (one segment today, 09:00-10:00 local),
    // then brings the first link to Streaming.
    private fun TestScope.archiveVm(beforeLive: (LiveViewModel) -> Unit = {}): LiveViewModel {
        val v = newVm()
        links.configure = { l ->
            l.onIoCtrl = { type, _ ->
                when (type) {
                    816 -> l.replies.tryEmit(LinkIoCtrlReply(817, SdFixtures.deviceInfo(tfstat = 0, total = 100)))
                    9031 -> l.replies.tryEmit(
                        LinkIoCtrlReply(
                            9032,
                            SdFixtures.tnpIndex(SdTime.toWire(utc("2026-10-30T06:00:00Z"), ZoneOffset.UTC) to 3_600),
                        ),
                    )
                }
            }
        }
        v.open(LIVE_DEVICE_ID, "Кухня")
        runCurrent()
        beforeLive(v)
        link.flow.value = LinkState.Streaming(tnpLan, authOk = true)
        runCurrent()
        return v
    }

    private val ARCHIVE_PAUSE_TYPES = setOf(767, 12718, 794)

    @Test
    fun `archive state starts IDLE after open on a TNP camera`() = vmTest {
        val v = newVm()
        v.open(LIVE_DEVICE_ID, "Кухня")
        runCurrent()
        assertEquals(ArchivePanel.IDLE, v.archive.value.panel)
        assertNull(v.archive.value.message)
        assertTrue(link.sentIoCtrl.isEmpty())
    }

    @Test
    fun `archive is hidden on an unsupported transport`() = vmTest {
        creds.stored = liveCreds(transport = TransportType.LANGTAO)
        val v = newVm()
        v.open(LIVE_DEVICE_ID, "Кухня")
        runCurrent()
        assertEquals(ArchivePanel.HIDDEN, v.archive.value.panel)
        assertEquals("Архив SD на этой камере недоступен", v.archive.value.message)
    }

    @Test
    fun `archive timeline loads after Live`() = vmTest {
        val v = archiveVm()
        assertEquals(ArchivePanel.TIMELINE, v.archive.value.panel)
        assertEquals(1, v.archive.value.segments.size)
        assertEquals(listOf(816, 9031), link.sentIoCtrl.map { it.first })
    }

    @Test
    fun `archiveSeek mutes sound`() = vmTest {
        val v = archiveVm()
        v.toggleMute()
        runCurrent()
        assertFalse(v.snap().muted)
        assertEquals(1, env.audios.size)
        v.archiveSeek(utc("2026-10-30T06:15:00Z"))
        runCurrent()
        assertTrue(v.snap().muted)
        assertEquals(1, env.audios[0].releaseCalls)
        assertTrue(v.archive.value.inArchive)
        assertEquals(9030, link.sentIoCtrl.last().first)
        recorder.assertMarkerAppeared("BLOCK_ARCHIVE_ACTION")
    }

    @Test
    fun `archiveGoLive mutes sound and leaves the archive`() = vmTest {
        val v = archiveVm()
        v.archiveSeek(utc("2026-10-30T06:15:00Z"))
        runCurrent()
        v.toggleMute()
        runCurrent()
        assertFalse(v.snap().muted)
        v.archiveGoLive()
        runCurrent()
        assertTrue(v.snap().muted)
        assertFalse(v.archive.value.inArchive)
    }

    @Test
    fun `quality button hidden while in archive`() = vmTest {
        val v = archiveVm()
        link.videoSink!!.onVideoUnit(keyUnit(seq = 1, width = 1920, height = 1080))
        advance(1_000)
        assertTrue(v.snap().qualityVisible)
        v.archiveSeek(utc("2026-10-30T06:15:00Z"))
        runCurrent()
        assertFalse(v.snap().qualityVisible)
    }

    @Test
    fun `onStop during archive playback keeps the continue label and stops with background`() = vmTest {
        val v = archiveVm()
        v.archiveSeek(utc("2026-10-30T06:15:00Z"))
        runCurrent()
        assertEquals(ArchiveTexts.PAUSE, v.archive.value.pauseLabel)
        v.onStop()
        runCurrent()
        assertEquals("Продолжить", v.archive.value.pauseLabel)
        assertTrue(links.links[0].closeReasons.contains("background"))
    }

    @Test
    fun `onStart within 5 min after archive background resumes live and keeps the marker`() = vmTest {
        val v = archiveVm()
        v.archiveSeek(utc("2026-10-30T06:15:00Z"))
        runCurrent()
        v.onStop()
        runCurrent()
        advance(60_000)
        v.onStart()
        runCurrent()
        assertEquals(2, links.opens)
        link.flow.value = LinkState.Streaming(tnpLan, authOk = true)
        runCurrent()
        advance(2_000)
        val second = links.links[1]
        assertTrue(second.sentIoCtrl.none { it.first in ARCHIVE_PAUSE_TYPES }, "${second.sentIoCtrl.map { it.first }}")
        assertFalse(second.modes.contains(StreamMode.PAUSED))
        assertEquals("Продолжить", v.archive.value.pauseLabel)
        assertTrue(v.archive.value.inArchive)
        assertEquals(utc("2026-10-30T06:15:00Z"), v.archive.value.cursorMs)
        v.archiveTogglePause()
        runCurrent()
        assertEquals(9030, second.sentIoCtrl.last().first)
        assertEquals(ArchiveTexts.PAUSE, v.archive.value.pauseLabel)
    }

    @Test
    fun `day actions reach the archive state`() = vmTest {
        val v = archiveVm()
        v.archiveOpenDays()
        assertTrue(v.archive.value.daysDialogOpen)
        v.archiveCloseDays()
        assertFalse(v.archive.value.daysDialogOpen)
        // Future day is ignored
        v.archiveSelectDay(LocalDate.of(2026, 11, 1))
        assertEquals(LocalDate.of(2026, 10, 30), v.archive.value.selectedDay)
        // Past day is selectable
        v.archiveSelectDay(LocalDate.of(2026, 10, 1))
        assertEquals(LocalDate.of(2026, 10, 1), v.archive.value.selectedDay)
        v.archiveSelectDay(LocalDate.of(2026, 10, 30))
        assertEquals(LocalDate.of(2026, 10, 30), v.archive.value.selectedDay)
        v.archiveRetry()
        runCurrent()
        assertEquals(ArchivePanel.TIMELINE, v.archive.value.panel)
        assertEquals(2, link.sentIoCtrl.count { it.first == 9031 })
    }

    @Test
    fun `closeScreen closes the coordinator`() = vmTest {
        val v = archiveVm()
        v.closeScreen()
        runCurrent()
        val sent = link.sentIoCtrl.size
        v.archiveSeek(utc("2026-10-30T06:15:00Z"))
        v.archiveRetry()
        advance(60_000)
        assertEquals(sent, link.sentIoCtrl.size)
        vm = null
    }

    @Test
    fun `openAt after open forwards to the coordinator once`() = vmTest {
        val t = utc("2026-10-30T06:15:00Z")
        val v = archiveVm(beforeLive = { it.openAt(t) })
        assertTrue(v.archive.value.inArchive)
        assertEquals(t, v.archive.value.cursorMs)
        assertEquals(1, link.sentIoCtrl.count { it.first == 9030 })
        v.openAt(t)
        runCurrent()
        assertEquals(1, link.sentIoCtrl.count { it.first == 9030 })
        recorder.assertMarkerAppeared("BLOCK_ARCHIVE_OPEN_AT")
    }

    @Test
    fun `openAt for hidden archive emits Toast Архив SD на этой камере недоступен`() = vmTest {
        creds.stored = liveCreds(transport = TransportType.LANGTAO)
        val v = newVm()
        val events = mutableListOf<LiveEvent>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { v.events.collect { events += it } }
        v.open(LIVE_DEVICE_ID, "Кухня")
        runCurrent()
        v.openAt(utc("2026-10-30T06:15:00Z"))
        runCurrent()
        assertEquals(listOf<LiveEvent>(LiveEvent.Toast("Архив SD на этой камере недоступен")), events)
    }
    // END_BLOCK_ARCHIVE_TESTS

    // START_BLOCK_RECORDING_TESTS
    // Phase 8 recording behaviors (REC-01 app layer; D-02..D-05, REC-02 signals) over RecordingCoordinator
    // with FakeRecordingStore + FakeMp4Recorder (asMp4) + the passive session taps from env factories.
    private val fakeRec: FakeMp4Recorder get() = env.rec!!
    private val recStore: FakeRecordingStore get() = recordingStore!!

    private fun TestScope.collectEvents(v: LiveViewModel): MutableList<LiveEvent> {
        val events = mutableListOf<LiveEvent>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { v.events.collect { events += it } }
        return events
    }

    // Opens the screen, brings the link to Streaming and sets the decoder to Rendering (the saveSnapshot guard state).
    private fun TestScope.recordingVm(): LiveViewModel {
        val v = liveVm()
        env.videos[0].status.value = RENDERING
        runCurrent()
        return v
    }

    @Test
    fun `toggleRecording without rendering shows not ready and never opens storage`() = vmTest {
        val v = liveVm()
        val events = collectEvents(v)
        v.toggleRecording()
        runCurrent()
        assertEquals(LiveEvent.Toast(LiveViewTexts.REC_NOT_READY), events.last())
        assertEquals(0, recStore.openCalls)
        assertFalse(v.snap().recActive)
    }

    @Test
    fun `toggleRecording starts recording with the per file audio decision`() = vmTest {
        val v = recordingVm()
        v.toggleRecording()
        runCurrent()
        assertEquals(1, recStore.openCalls)
        // D-02: no AAC frame was seen - this file records video-only and started instantly (no waiting).
        assertEquals(false, fakeRec.startCalls.single().second)
        assertTrue(v.snap().recActive)
        assertEquals(0, v.snap().recSeconds)
        recorder.assertMarkerAppeared("BLOCK_REC_START")
    }

    @Test
    fun `toggleRecording stops and saves with the saved event`() = vmTest {
        val v = recordingVm()
        val events = collectEvents(v)
        v.toggleRecording()
        runCurrent()
        assertTrue(v.snap().recActive)
        v.toggleRecording()
        runCurrent()
        assertEquals(1, recStore.finalizeCalls)
        assertEquals(1, fakeRec.stopCalls)
        assertFalse(fakeRec.active)
        assertTrue(events.any { it is LiveEvent.RecordingSaved && it.text == LiveViewTexts.REC_SAVED })
        assertFalse(v.snap().recActive)
        recorder.assertMarkerAppeared("BLOCK_REC_SAVED")
        recorder.assertMarkerAppeared("BLOCK_REC_STOP")
    }

    @Test
    fun `closeScreen auto stops and finalizes the recording`() = vmTest {
        val v = recordingVm()
        val events = collectEvents(v)
        v.toggleRecording()
        runCurrent()
        assertTrue(v.snap().recActive)
        v.closeScreen()
        runCurrent()
        // D-03/D-04: the screen-left teardown finalizes WITHOUT a user stop and still delivers the saved event.
        assertEquals(1, recStore.finalizeCalls)
        recorder.assertMarkerAppeared("BLOCK_REC_AUTO_STOP")
        recorder.assertMarkerAbsent("BLOCK_REC_STOP")
        assertTrue(events.any { it is LiveEvent.RecordingSaved && it.text == LiveViewTexts.REC_SAVED })
        vm = null
    }

    @Test
    fun `session death after retries auto stops and saves`() = vmTest {
        val v = recordingVm()
        val events = collectEvents(v)
        v.toggleRecording()
        runCurrent()
        assertTrue(v.snap().recActive)
        link.flow.value = LinkState.Failed(LinkError(LinkErrorKind.OFFLINE, -3))
        advance(40_000)
        assertEquals(1, recStore.finalizeCalls)
        recorder.assertMarkerAppeared("BLOCK_REC_AUTO_STOP")
        recorder.assertMarkerAbsent("BLOCK_REC_STOP")
        assertTrue(events.any { it is LiveEvent.RecordingSaved && it.text == LiveViewTexts.REC_SAVED })
        assertFalse(v.snap().recActive)
    }

    @Test
    fun `disk pre-flight failure refuses start with the storage toast`() = vmTest {
        val v = recordingVm()
        val events = collectEvents(v)
        env.freeBytesValue = RecordingSpec.MIN_FREE_BYTES - 1
        v.toggleRecording()
        runCurrent()
        assertEquals(LiveEvent.Toast(LiveViewTexts.REC_STORAGE), events.last())
        assertEquals(0, recStore.openCalls)
        assertFalse(v.snap().recActive)
        recorder.assertMarkerAppeared("BLOCK_REC_FAIL")
    }

    @Test
    fun `decoder reset splits the file and re arms the next one`() = vmTest {
        val v = recordingVm()
        v.toggleRecording()
        runCurrent()
        assertEquals(1, recStore.openCalls)
        env.videos[0].resetEvents.tryEmit(Unit)
        advance(3_000)
        val split = fakeRec.splitCalls.single()
        assertEquals("decoder-reset", split.first)
        // D-02 per-file re-evaluation: no AAC seen before the split - the next file is also video-only here.
        assertEquals(false, split.second)
        // REC-02: the next generation's file re-arms with a fresh store target and stays active.
        assertEquals(2, recStore.openCalls)
        assertTrue(v.snap().recActive)
        recorder.assertMarkerAppeared("BLOCK_REC_SPLIT")
    }

    @Test
    fun `recording carries audio only after an aac frame was seen`() = vmTest {
        val v = recordingVm()
        v.toggleRecording()
        runCurrent()
        // The first file: no AAC frames delivered (muted live view) -> video-only.
        assertEquals(false, fakeRec.startCalls.single().second)
        v.toggleMute()
        runCurrent()
        link.audioSinkSet!!.onAudioUnit(aacUnit())
        // A decoder reset closes file 1; the re-armed file re-evaluates the audio decision (D-02 per file, D-01).
        env.videos[0].resetEvents.tryEmit(Unit)
        advance(3_000)
        assertTrue(fakeRec.splitCalls.isNotEmpty())
        assertEquals(true, fakeRec.startCalls.last().second)
        recorder.assertMarkerAppeared("BLOCK_REC_SPLIT")
    }

    @Test
    fun `format change self split finalizes file 1 and re arms file 2 without aborting`() = vmTest {
        val v = recordingVm()
        val events = collectEvents(v)
        v.toggleRecording()
        runCurrent()
        assertEquals(1, recStore.openCalls)

        // Simulate HD<->SD format-change autonomous close from Mp4Recorder: File 1 finalizes cleanly, File 2 opens.
        assertTrue(fakeRec.selfSplits.tryEmit(RecorderSelfSplit(RecorderSelfSplit.REASON_FORMAT_CHANGE, MuxerCloseResult.Stopped)))
        runCurrent()
        assertEquals(1, recStore.finalizeCalls)
        assertEquals(0, recStore.abortCalls)
        assertEquals(2, recStore.openCalls)
        assertEquals(2, fakeRec.startCalls.size)
        assertTrue(v.snap().recActive)
        assertTrue(events.any { it is LiveEvent.RecordingSaved && it.text == LiveViewTexts.REC_SAVED })

        v.toggleRecording()
        runCurrent()
        assertEquals(2, recStore.finalizeCalls)
        assertEquals(0, recStore.abortCalls)
    }

    @Test
    fun `stop timeout preserves the store row instead of aborting`() = vmTest {
        val v = recordingVm()
        val events = collectEvents(v)
        v.toggleRecording()
        runCurrent()
        assertTrue(v.snap().recActive)
        fakeRec.stopResult = RecorderStopResult.TimedOut
        v.toggleRecording()
        runCurrent()
        assertEquals(0, recStore.abortCalls)
        assertEquals(0, recStore.finalizeCalls)
        assertFalse(v.snap().recActive)
        assertEquals(LiveEvent.Toast(LiveViewTexts.REC_FAILED), events.last())
    }

    @Test
    fun `recording logs never carry the saved uri`() = vmTest {
        val v = recordingVm()
        v.toggleRecording()
        runCurrent()
        v.toggleRecording()
        runCurrent()
        assertEquals(1, recStore.finalizeCalls)
        recorder.assertMarkerAppeared("BLOCK_REC_SAVED")
        // T-8-06: the saved uri exists only in the UI event; no trace line ever carries it.
        scanner.assertClean(recorder.bufferText(), extraLiterals = listOf(FAKE_REC_URI))
    }
    // END_BLOCK_RECORDING_TESTS

    // START_BLOCK_CAMERA_CONTROL_TESTS
    @Test
    fun `ptzSupported propagates from credentials and gates PTZ drag`() = vmTest {
        creds.stored = liveCreds(transport = TransportType.TNP).copy(ptzSupported = false)
        val v = liveVm()
        assertFalse(v.snap().ptzSupported)
        v.onPtzDrag(1f, 0f)
        v.onPtzRelease()
        assertTrue(link.sentIoCtrl.none { it.first == CameraControlCodec.IOCTRL_PTZ_MOVE || it.first == CameraControlCodec.IOCTRL_PTZ_STOP })

        v.closeScreen()
        creds.stored = liveCreds(transport = TransportType.TNP).copy(ptzSupported = true)
        v.open(LIVE_DEVICE_ID, "Купол")
        runCurrent()
        link.flow.value = LinkState.Streaming(tnpLan, authOk = true)
        runCurrent()
        assertTrue(v.snap().ptzSupported)
    }

    @Test
    fun `PTZ drag throttles rapid same-direction moves and onPtzRelease always sends PTZ_STOP`() = vmTest {
        creds.stored = liveCreds(transport = TransportType.TNP).copy(ptzSupported = true)
        val v = liveVm()

        // First drag sends immediately (RIGHT)
        v.onPtzDrag(1f, 0f)
        // Rapid same-direction drags within 120 ms coalesce into pending throttle
        advance(30)
        v.onPtzDrag(0.9f, 0.05f)
        advance(30)
        v.onPtzDrag(0.8f, 0f)
        assertEquals(1, link.sentIoCtrl.count { it.first == CameraControlCodec.IOCTRL_PTZ_MOVE })

        // Direction-bucket change (UP) sends immediately, bypassing throttle
        v.onPtzDrag(0f, 1f)
        assertEquals(2, link.sentIoCtrl.count { it.first == CameraControlCodec.IOCTRL_PTZ_MOVE })

        // Releasing cancels any pending throttle job and immediately sends PTZ_STOP (16403)
        v.onPtzRelease()
        advance(200)
        assertEquals(2, link.sentIoCtrl.count { it.first == CameraControlCodec.IOCTRL_PTZ_MOVE })
        val stops = link.sentIoCtrl.filter { it.first == CameraControlCodec.IOCTRL_PTZ_STOP }
        assertEquals(1, stops.size)
        assertArrayEquals(ByteArray(4), stops.single().second)
        scanner.assertClean(recorder.bufferText(), extraLiterals = listOf(LIVE_DEVICE_ID) + LIVE_SECRETS)
    }

    @Test
    fun `onStop sends PTZ_STOP before stopping supervisor when PTZ is active`() = vmTest {
        creds.stored = liveCreds(transport = TransportType.TNP).copy(ptzSupported = true)
        val v = liveVm()

        v.onPtzDrag(0f, -1f)
        v.onStop()
        runCurrent()
        assertTrue(link.sentIoCtrl.any { it.first == CameraControlCodec.IOCTRL_PTZ_STOP })
        recorder.assertMarkerAppeared("BLOCK_PTZ_STOP")
    }

    @Test
    fun `setIrMode and setStatusLed dispatch IOCTRLs and sync from 817 and acks`() = vmTest {
        val v = liveVm()

        // Sync initial state from 817 (day_night_mode=3 ON, close_light=1 LED OFF)
        val devInfo = ByteArray(56).apply {
            this[10] = 3 // ON
            this[49] = 1 // LED OFF
        }
        link.replies.tryEmit(LinkIoCtrlReply(CameraControlCodec.IOCTRL_DEVINFO_RESP, devInfo))
        runCurrent()
        assertEquals(IrMode.ON, v.snap().irMode)
        assertFalse(v.snap().statusLedEnabled)

        // Switch IR to OFF (4897) and ack (4898) with 344-byte TNP DeviceInfoResp
        v.setIrMode(IrMode.OFF)
        assertEquals(IrMode.OFF, v.snap().irMode)
        assertTrue(v.snap().settingsBusy)
        val ackIr344 = ByteArray(344).apply {
            this[3] = 2 // non-zero hardware_version
            this[10] = 2 // OFF
            this[49] = 1 // LED OFF
        }
        link.replies.tryEmit(LinkIoCtrlReply(CameraControlCodec.IOCTRL_SET_IR_MODE_RESP, ackIr344))
        runCurrent()
        assertFalse(v.snap().settingsBusy)
        assertEquals(IrMode.OFF, v.snap().irMode)

        // Switch Status LED to ON (4869) and ack (4877)
        v.setStatusLed(true)
        assertTrue(v.snap().statusLedEnabled)
        assertTrue(v.snap().settingsBusy)
        link.replies.tryEmit(LinkIoCtrlReply(CameraControlCodec.IOCTRL_SET_STATUS_LED_RESP, ByteArray(4)))
        runCurrent()
        assertFalse(v.snap().settingsBusy)

        assertTrue(link.sentIoCtrl.any { it.first == CameraControlCodec.IOCTRL_SET_IR_MODE })
        assertTrue(link.sentIoCtrl.any { it.first == CameraControlCodec.IOCTRL_SET_STATUS_LED })
        recorder.assertMarkerAppeared("BLOCK_SET_IR_MODE")
        recorder.assertMarkerAppeared("BLOCK_SET_STATUS_LED")
        scanner.assertClean(recorder.bufferText(), extraLiterals = listOf(LIVE_DEVICE_ID) + LIVE_SECRETS)
    }
    // END_BLOCK_CAMERA_CONTROL_TESTS

    // START_BLOCK_TALKBACK_TESTS
    @Test
    fun `startTalk mutes downlink without AudioTrack release and stopTalk restores downlink`() = vmTest {
        val v = liveVm()
        assertTrue(v.snap().talkVisible)
        assertFalse(v.snap().holdingTalk)

        // Unmute downlink first so AudioOutput is created and active
        v.toggleMute()
        assertFalse(v.snap().muted)
        val audioOut = env.audios.single()
        assertEquals(0, audioOut.releaseCalls)

        // Start talk-back: mutes downlink without releasing AudioOutput, starts link + engine
        v.startTalk()
        assertTrue(v.snap().holdingTalk)
        assertEquals(1, link.startTalkCalls)
        assertEquals(1, env.talkbackCaptures.single().startCalls)
        assertTrue(link.sentTalkAudio.isNotEmpty())
        assertEquals(listOf(true), audioOut.mutedCalls)
        assertEquals(0, audioOut.releaseCalls)
        // Downlink AAC frames are dropped while DefaultMediaSession is muted
        link.audioSinkSet!!.onAudioUnit(aacUnit())
        assertEquals(0, audioOut.frames)
        recorder.assertMarkerAppeared("BLOCK_TALK_START")

        // Stop talk-back: stops engine + link and restores downlink mute=false
        v.stopTalk()
        assertFalse(v.snap().holdingTalk)
        assertFalse(v.snap().muted)
        assertEquals(1, link.stopTalkCalls)
        assertEquals(1, env.talkbackCaptures.single().releaseCalls)
        assertEquals(1, env.talkbackPosters.single().quitCalls)
        assertEquals(listOf(true, false), audioOut.mutedCalls)
        assertEquals(0, audioOut.releaseCalls)
        link.audioSinkSet!!.onAudioUnit(aacUnit())
        assertEquals(1, audioOut.frames)
        recorder.assertMarkerAppeared("BLOCK_TALK_STOP")
        scanner.assertClean(recorder.bufferText(), extraLiterals = listOf(LIVE_DEVICE_ID) + LIVE_SECRETS)
    }

    @Test
    fun `startTalk when downlink already muted keeps downlink muted after stopTalk`() = vmTest {
        val v = liveVm()
        assertTrue(v.snap().muted)

        v.startTalk()
        assertTrue(v.snap().holdingTalk)
        assertEquals(1, link.startTalkCalls)

        v.stopTalk()
        assertFalse(v.snap().holdingTalk)
        assertTrue(v.snap().muted)
        assertEquals(1, link.stopTalkCalls)
        assertTrue(env.audios.isEmpty())
    }

    @Test
    fun `onStop, closeScreen, and onCleared stop active talk-back cleanly`() = vmTest {
        // 1. onStop()
        val v = liveVm()
        v.startTalk()
        assertTrue(v.snap().holdingTalk)
        v.onStop()
        runCurrent()
        assertFalse(v.snap().holdingTalk)
        assertTrue(link.stopTalkCalls >= 1)
        assertEquals(1, env.talkbackCaptures.last().releaseCalls)

        // 2. closeScreen()
        v.onStart()
        runCurrent()
        link.flow.value = LinkState.Streaming(tnpLan, authOk = true)
        runCurrent()
        v.startTalk()
        assertTrue(v.snap().holdingTalk)
        v.closeScreen()
        runCurrent()
        assertFalse(v.snap().holdingTalk)
        assertTrue(link.stopTalkCalls >= 1)
        assertEquals(1, env.talkbackCaptures.last().releaseCalls)

        // 3. onCleared() via ViewModelStore.clear()
        v.open(LIVE_DEVICE_ID, "Кухня")
        runCurrent()
        link.flow.value = LinkState.Streaming(tnpLan, authOk = true)
        runCurrent()
        v.startTalk()
        assertTrue(v.snap().holdingTalk)
        val store = androidx.lifecycle.ViewModelStore()
        store.put("live", v)
        store.clear()
        runCurrent()
        assertFalse(v.snap().holdingTalk)
        assertTrue(link.stopTalkCalls >= 1)
        assertEquals(1, env.talkbackCaptures.last().releaseCalls)
    }

    @Test
    fun `onTalkPermissionResult and dismissTalkPermissionError update talkPermissionDenied`() = vmTest {
        val v = liveVm()
        assertFalse(v.snap().talkPermissionDenied)

        v.onTalkPermissionResult(granted = false)
        assertTrue(v.snap().talkPermissionDenied)
        recorder.assertMarkerAppeared("BLOCK_TALK_PERM")

        v.dismissTalkPermissionError()
        assertFalse(v.snap().talkPermissionDenied)

        v.onTalkPermissionResult(granted = false)
        assertTrue(v.snap().talkPermissionDenied)
        v.onTalkPermissionResult(granted = true)
        assertFalse(v.snap().talkPermissionDenied)
        scanner.assertClean(recorder.bufferText(), extraLiterals = listOf(LIVE_DEVICE_ID) + LIVE_SECRETS)
    }
    // END_BLOCK_TALKBACK_TESTS

    // START_BLOCK_RTSP_LIVE_TESTS
    // Plan 13-05 Task 1 (RTSP-02/RTSP-04): live experience for an RTSP source matches P2P semantics with
    // distinct, actionable failure UX (D-11/D-12) and honest capability refusals. Synthetic rtsp id keeps the
    // "rtsp:<uuid>" shape of RtspSourcesRepository.deviceId without any real host (RedactionScanner-safe).
    private fun rtspCreds() = liveCreds(transport = TransportType.RTSP).copy(
        p2pId = "",
        initString = null,
        licenseKey = null,
        ptzSupported = false,
    )

    // newVm() must run FIRST (it initializes the lateinit `links`); creds.stored is read per supervisor attempt,
    // so flipping it after newVm but before open still reaches both the VM and the supervisor.
    private fun TestScope.rtspVm(initial: LinkState = LinkState.Connecting): LiveViewModel {
        val v = newVm()
        creds.stored = rtspCreds()
        links.defaultInitial = initial
        v.open(LIVE_DEVICE_ID, "Двор RTSP")
        runCurrent()
        return v
    }

    @Test
    fun `rtsp open gates talk and quality, ptz stays default-false`() = vmTest {
        val v = rtspVm()
        link.flow.value = LinkState.Streaming(
            LinkInfo(TransportType.RTSP, LinkMode.LAN, lan = true, connectMs = 90), authOk = true,
        )
        runCurrent()
        val ui = v.snap()
        assertEquals("LAN", ui.badge.text)
        // D-12: talk-back is not supported over RTSP — button hidden (RtspCameraLink never starts talkback).
        assertFalse(ui.talkVisible)
        // PTZ overlay condition: credentials.ptzSupported=false default (no device_info fetch for RTSP).
        assertFalse(ui.ptzSupported)
        // Quality stays capability-gated: the real RtspCameraLink publishes LinkCapabilities(resolutionSwitch =
        // false) (13-02 contract); FakeCameraLink starts at the UNKNOWN default, so the test scripts the same.
        link.capabilitiesFlow.value = LinkCapabilities(resolutionSwitch = false)
        runCurrent()
        link.videoSink!!.onVideoUnit(keyUnit(seq = 1))
        advance(1_000)
        assertFalse(v.snap().qualityVisible)
        // Sound still follows audio frames (unchanged shared path).
        assertFalse(v.snap().soundVisible)
        link.audioSinkSet!!.onAudioUnit(aacUnit())
        advance(1_000)
        assertTrue(v.snap().soundVisible)
        // Archive panel already HIDDEN via ArchiveSupport.supports(RTSP)==false (SdTypes unchanged).
        assertEquals(ArchivePanel.HIDDEN, v.archive.value.panel)
    }

    @Test
    fun `rtsp auth failed shows login-password hint and asks to edit the source once per edge`() = vmTest {
        val v = newVm()
        creds.stored = rtspCreds()
        links.defaultInitial = LinkState.Failed(LinkError(LinkErrorKind.WRONG_PASSWORD, 401))
        v.open(LIVE_DEVICE_ID, "Двор RTSP")
        val events = collectEvents(v)
        advance(40_000)
        val ui = v.snap()
        assertEquals("Ошибка пароля", ui.badge.text)
        assertTrue(ui.showRetry)
        assertTrue(ui.message!!.contains("логин/пароль"), ui.message!!)
        assertEquals(listOf<LiveEvent>(LiveEvent.EditSourceRequested(LIVE_DEVICE_ID)), events)
        // Retry re-enters AuthFailed: a fresh transition edge fires the event again (still one per edge).
        v.retry()
        advance(40_000)
        assertEquals(2, events.count { it is LiveEvent.EditSourceRequested })
        scanner.assertClean(recorder.bufferText(), extraLiterals = LIVE_SECRETS)
    }

    @Test
    fun `cloud camera auth failed never emits EditSourceRequested`() = vmTest {
        val v = newVm()
        creds.stored = liveCreds(transport = TransportType.TNP)
        links.defaultInitial = LinkState.Failed(LinkError(LinkErrorKind.WRONG_PASSWORD, -20009))
        v.open(LIVE_DEVICE_ID, "Кухня")
        val events = collectEvents(v)
        advance(40_000)
        assertEquals("Неверный пароль камеры", v.snap().message)
        assertTrue(events.none { it is LiveEvent.EditSourceRequested })
    }

    @Test
    fun `rtsp protocol 404 shows URL hint on fatal and after exhausted retries`() = vmTest {
        // Q6 open-question 3 resolution: PROTOCOL stays NETWORK-class (retries keep working); the hint rides the
        // message on Exhausted. The Fatal rendering exercises the same messageFor branch (orchestrator decision 3).
        val v = newVm()
        creds.stored = rtspCreds()
        links.defaultInitial = LinkState.Failed(LinkError(LinkErrorKind.PROTOCOL, 404))
        v.open(LIVE_DEVICE_ID, "Двор RTSP")
        runCurrent()
        advance(40_000)
        var ui = v.snap()
        assertEquals(BadgeTone.ERROR, ui.badge.tone)
        assertTrue(ui.showRetry)
        assertTrue(ui.message!!.contains("URL"), ui.message!!)
        // Manual retry still opens a new link (the first Exhausted consumed attempts 1..5; the fresh run adds 5).
        v.retry()
        advance(40_000)
        assertEquals(10, links.opens)
        ui = v.snap()
        assertTrue(ui.message!!.contains("URL"), ui.message!!)
        // A non-404 protocol code keeps the generic protocol text (no false URL claim).
        v.closeScreen()
        runCurrent()
        links.defaultInitial = LinkState.Failed(LinkError(LinkErrorKind.PROTOCOL, 461))
        v.open(LIVE_DEVICE_ID, "Двор RTSP")
        runCurrent()
        advance(40_000)
        assertEquals("Ошибка протокола", v.snap().message)
    }

    @Test
    fun `rtsp settings attempt refuses with a toast while commands stay inert`() = vmTest {
        val v = rtspVm()
        link.flow.value = LinkState.Streaming(
            LinkInfo(TransportType.RTSP, LinkMode.LAN, lan = true, connectMs = 90), authOk = true,
        )
        runCurrent()
        val events = collectEvents(v)
        // D-12 «понятный отказ»: the vendor IOCTRL sheet answers with a refusal instead of silently no-op'ing.
        v.setIrMode(IrMode.ON)
        runCurrent()
        assertEquals(LiveEvent.Toast(LiveViewTexts.RTSP_SETTINGS_UNSUPPORTED), events.last())
        v.setStatusLed(false)
        runCurrent()
        assertEquals(2, events.count { it == LiveEvent.Toast(LiveViewTexts.RTSP_SETTINGS_UNSUPPORTED) })
        // No IOCTRL ever reaches the RTSP link (commandPort defaults refuse; nothing sent).
        assertTrue(link.sentIoCtrl.isEmpty())
        assertFalse(v.snap().settingsBusy)
        scanner.assertClean(recorder.bufferText(), extraLiterals = LIVE_SECRETS)
    }

    @Test
    fun `rtsp snapshot rides the shared sink path and stays transport agnostic`() = vmTest {
        // D-13 scope guarantee at the VM layer: saveSnapshot guards only on decoder Rendering + bitmap — the
        // same code path P2P uses (no transport branch). The full REC/snapshot device proof is drill 13-06.
        val v = rtspVm()
        link.flow.value = LinkState.Streaming(
            LinkInfo(TransportType.RTSP, LinkMode.LAN, lan = true, connectMs = 90), authOk = true,
        )
        runCurrent()
        val events = collectEvents(v)
        val bitmap = mockk<Bitmap>(relaxed = true)
        store.result = SnapshotResult.Saved
        env.videos[0].status.value = RENDERING
        runCurrent()
        v.saveSnapshot(bitmap)
        runCurrent()
        assertEquals(1, store.calls)
        assertEquals(LiveEvent.Toast(LiveViewTexts.SNAPSHOT_SAVED), events.last())
        // REC toggle passes the same rendering guard into the coordinator (transport never inspected here).
        v.toggleRecording()
        runCurrent()
        assertEquals(1, recStore.openCalls)
        assertTrue(v.snap().recActive)
    }

    @Test
    fun `linkErrorMessage rtsp cases name codec and login hints`() {
        assertEquals(
            LiveViewTexts.RTSP_CODEC_HINT,
            linkErrorMessage(LinkError(LinkErrorKind.UNSUPPORTED_TRANSPORT, 96), TransportType.RTSP),
        )
        assertEquals(
            "Проверьте логин/пароль источника",
            linkErrorMessage(LinkError(LinkErrorKind.WRONG_PASSWORD, 401), TransportType.RTSP),
        )
        assertEquals(
            "Проверьте URL источника (камера не нашла путь)",
            linkErrorMessage(LinkError(LinkErrorKind.PROTOCOL, 404), TransportType.RTSP),
        )
        assertEquals("Ошибка протокола", linkErrorMessage(LinkError(LinkErrorKind.PROTOCOL, 461), TransportType.RTSP))
        // P2P texts unchanged (regression).
        assertEquals("Неверный пароль камеры", linkErrorMessage(LinkError(LinkErrorKind.WRONG_PASSWORD, 0), TransportType.TNP))
        assertEquals("TUTK-камеры пока не поддерживаются", linkErrorMessage(LinkError(LinkErrorKind.UNSUPPORTED_TRANSPORT, 0), TransportType.TUTK))
    }
    // END_BLOCK_RTSP_LIVE_TESTS
}
