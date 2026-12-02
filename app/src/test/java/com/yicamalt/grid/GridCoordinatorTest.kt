// FILE: GridCoordinatorTest.kt
// VERSION: 0.1.0
// START_MODULE_CONTRACT
//   PURPOSE: Deterministic JVM unit tests for GridCoordinator multi-slot P2P lifecycle, SD forcing, single-audio
//     mutex, per-tile decoder degradation, background lifecycle, clean handoff drain, 20x soak, and log redaction.
//   SCOPE: Virtual-time tests using LiveFakes (FakeLinkFactory, FakeNetworkMonitor, FakeCredentialsSource),
//     FakeGridEnvironment, TraceRecorder, and RedactionScanner.
//   DEPENDS: M-GRID-COORD (GridCoordinator), M-GRID-CAPS (DeviceCapsProbe), M-LIVE-SESSION, LiveFakes,
//     TraceRecorder, RedactionScanner
//   LINKS: V-M-GRID-COORD, M-GRID-COORD
//   ROLE: TEST
//   MAP_MODE: LOCALS
// END_MODULE_CONTRACT
package com.yicamalt.grid

import android.view.Surface
import com.yicamalt.camera.CameraInfo
import com.yicamalt.camera.P2pCredentials
import com.yicamalt.camera.TransportType
import com.yicamalt.live.FakeCameraLink
import com.yicamalt.live.FakeLinkFactory
import com.yicamalt.live.FakeNetworkMonitor
import com.yicamalt.live.LIVE_SECRETS
import com.yicamalt.live.LIVE_SYNTH_DID
import com.yicamalt.live.LIVE_SYNTH_INIT
import com.yicamalt.live.LIVE_SYNTH_LIC
import com.yicamalt.live.LIVE_SYNTH_PW
import com.yicamalt.live.SupervisorState
import com.yicamalt.live.keyUnit
import com.yicamalt.media.AudioOutStatus
import com.yicamalt.media.DecoderStatus
import com.yicamalt.media.DeviceCapsProbe
import com.yicamalt.media.VideoSize
import com.yicamalt.stream.AacConfig
import com.yicamalt.stream.DecodableFrame
import com.yicamalt.stream.IoCtrlMessages
import com.yicamalt.stream.LinkInfo
import com.yicamalt.stream.LinkMode
import com.yicamalt.stream.LinkState
import com.yicamalt.stream.P2pCredentialsSource
import com.yicamalt.test.RedactionScanner
import com.yicamalt.test.TraceRecorder
import com.yicamalt.ui.live.LiveAudioOutput
import com.yicamalt.ui.live.LiveEnvironment
import com.yicamalt.ui.live.LiveVideoOutput
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import timber.log.Timber

// START_MODULE_MAP
//   FakeGridVideoOutput - LiveVideoOutput with controllable status/videoSize/resetEvents and release counter.
//   FakeGridAudioOutput - LiveAudioOutput tracking release order and concurrent active count.
//   FakeGridEnvironment - LiveEnvironment using TestCoroutineScheduler and tracking created/released outputs.
//   MultiCamCredentialsSource - P2pCredentialsSource returning distinct synthetic credentials per camera ID.
//   GridCoordinatorTest - unit + soak + redaction tests for GridCoordinator.
// END_MODULE_MAP

// START_CHANGE_SUMMARY
//   LAST_CHANGE: v0.1.0 - GSD plan 10-01 Tasks 1-2: comprehensive JVM tests for GridCoordinator.
// END_CHANGE_SUMMARY

private class FakeGridVideoOutput : LiveVideoOutput {
    override val status = MutableStateFlow<DecoderStatus>(DecoderStatus.Idle)
    override val videoSize = MutableStateFlow<VideoSize?>(null)
    override val resetEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 4)
    var releaseCalls = 0
    var attachCalls = 0
    var detachCalls = 0

    override fun attachSurface(surface: Surface) {
        attachCalls++
    }

    override fun detachSurface() {
        detachCalls++
    }

    override fun release() {
        releaseCalls++
    }

    override fun onFrame(frame: DecodableFrame) = Unit
    override fun onUnsupportedCodec(codecId: Int) = Unit
}

private class FakeGridAudioOutput(
    private val onRelease: () -> Unit,
) : LiveAudioOutput {
    override val status = MutableStateFlow<AudioOutStatus>(AudioOutStatus.Idle)
    var releaseCalls = 0
    var releasedBeforeNextCreate = false

    override fun release() {
        releaseCalls++
        onRelease()
    }

    override fun onAacFrame(config: AacConfig, frame: ByteArray, ptsUs: Long) = Unit
}

private class FakeGridEnvironment(
    private val scheduler: TestCoroutineScheduler,
    private val dispatcher: CoroutineDispatcher,
) : LiveEnvironment() {
    override val io: CoroutineDispatcher get() = dispatcher
    override fun now(): Long = scheduler.currentTime

    val videos = mutableListOf<FakeGridVideoOutput>()
    val audios = mutableListOf<FakeGridAudioOutput>()
    var activeAudioCount = 0
    var maxConcurrentAudio = 0

    override fun video(): LiveVideoOutput = FakeGridVideoOutput().also { videos += it }

    override fun audio(): LiveAudioOutput {
        activeAudioCount++
        if (activeAudioCount > maxConcurrentAudio) {
            maxConcurrentAudio = activeAudioCount
        }
        return FakeGridAudioOutput(onRelease = { activeAudioCount-- }).also { audios += it }
    }

    val releasedVideoCount: Int get() = videos.count { it.releaseCalls > 0 }
    val releasedAudioCount: Int get() = audios.count { it.releaseCalls > 0 }
}

private class MultiCamCredentialsSource : P2pCredentialsSource {
    override fun credentialsFor(deviceId: String): P2pCredentials = P2pCredentials(
        deviceId = deviceId,
        p2pId = LIVE_SYNTH_DID,
        transport = TransportType.TNP,
        password = LIVE_SYNTH_PW,
        initString = LIVE_SYNTH_INIT,
        licenseKey = LIVE_SYNTH_LIC,
        p2pEncrypt = false,
        wakeup = false,
        needsPincode = false,
        transportVerified = true,
    )

    override suspend fun refreshCredentials(deviceId: String): P2pCredentials = credentialsFor(deviceId)
}

@OptIn(ExperimentalCoroutinesApi::class)
class GridCoordinatorTest {

    private lateinit var scheduler: TestCoroutineScheduler
    private lateinit var dispatcher: TestDispatcher
    private lateinit var traces: TraceRecorder
    private lateinit var env: FakeGridEnvironment
    private lateinit var factory: FakeLinkFactory
    private lateinit var network: FakeNetworkMonitor
    private lateinit var creds: MultiCamCredentialsSource

    private val camIds = listOf("cam-SYNTH-0", "cam-SYNTH-1", "cam-SYNTH-2", "cam-SYNTH-3", "cam-SYNTH-4")
    private val cameras = camIds.mapIndexed { i, id ->
        CameraInfo(deviceId = id, name = "Cam $i", model = "Yi", online = true, streamUrl = null)
    }

    @BeforeEach
    fun setUp() {
        scheduler = TestCoroutineScheduler()
        dispatcher = StandardTestDispatcher(scheduler)
        Dispatchers.setMain(dispatcher)
        traces = TraceRecorder()
        traces.plant()
        env = FakeGridEnvironment(scheduler, dispatcher)
        factory = FakeLinkFactory(env::now)
        network = FakeNetworkMonitor(available = true)
        creds = MultiCamCredentialsSource()
    }

    @AfterEach
    fun tearDown() {
        traces.unplant()
        Dispatchers.resetMain()
    }

    private fun newCoordinator(maxHwInstances: Int? = 4): GridCoordinator = GridCoordinator(
        credentials = creds,
        factory = factory,
        network = network,
        capsProbe = DeviceCapsProbe { maxHwInstances },
        env = env,
    )

    private fun makeLinkStreaming(link: FakeCameraLink, width: Int = 1920, height: Int = 1080) {
        link.flow.value = LinkState.Streaming(
            LinkInfo(transport = TransportType.TNP, mode = LinkMode.P2P, lan = true, connectMs = 10),
            authOk = true,
        )
        link.videoSink?.onVideoUnit(keyUnit(width = width, height = height, useCount = 1))
    }

    @Test
    fun `open caps slots to DeviceCapsProbe maxTiles and forces SD on multi-tile LAN`() = runTest(scheduler) {
        val coord = newCoordinator(maxHwInstances = 4)
        coord.open(cameras, backgroundScope)
        runCurrent()

        assertEquals(4, coord.slots.value.size)
        assertEquals(4, factory.opens)
        assertEquals(4, env.videos.size)
        assertEquals(0, env.audios.size)
        assertTrue(coord.slots.value.all { it.muted })

        // Camera sends 1080p keyframe over LAN P2P; forceSd=true must send RESOLUTION_SD (4881)
        factory.links.forEach { link -> makeLinkStreaming(link, width = 1920, height = 1080) }
        advanceTimeBy(1_100L)
        runCurrent()

        assertTrue(coord.slots.value.all { it.slotState == GridTileSlotState.LIVE })
        factory.links.forEach { link ->
            assertTrue(
                link.resolutions.contains(IoCtrlMessages.RESOLUTION_SD),
                "Expected SD request on forceSd=true",
            )
        }

        coord.closeAll()
        runCurrent()
    }

    @Test
    fun `fallback caps opens 2 slots and hw-1 opens 1 slot without forcing SD`() = runTest(scheduler) {
        val fallbackCoord = newCoordinator(maxHwInstances = null)
        fallbackCoord.open(cameras, backgroundScope)
        runCurrent()
        assertEquals(2, fallbackCoord.slots.value.size)
        fallbackCoord.closeAll()
        runCurrent()

        factory.links.clear()
        val singleCoord = newCoordinator(maxHwInstances = 1)
        singleCoord.open(cameras, backgroundScope)
        runCurrent()
        assertEquals(1, singleCoord.slots.value.size)
        makeLinkStreaming(factory.links.single(), width = 1920, height = 1080)
        advanceTimeBy(1_100L)
        runCurrent()
        assertFalse(factory.links.single().resolutions.contains(IoCtrlMessages.RESOLUTION_SD))
        singleCoord.closeAll()
        runCurrent()
    }

    @Test
    fun `single active audio mutex releases previous LiveAudioOutput before creating next`() = runTest(scheduler) {
        val coord = newCoordinator(maxHwInstances = 2)
        coord.open(cameras.take(2), backgroundScope)
        runCurrent()

        assertEquals(0, env.audios.size)

        // Unmute slot 0
        coord.toggleAudio(0)
        runCurrent()
        assertEquals(1, env.audios.size)
        assertEquals(1, env.activeAudioCount)
        assertEquals(1, env.maxConcurrentAudio)
        assertFalse(coord.slots.value[0].muted)
        assertTrue(coord.slots.value[1].muted)

        // Unmute slot 1 -> must release slot 0's audio output BEFORE allocating slot 1's
        coord.toggleAudio(1)
        runCurrent()
        assertEquals(2, env.audios.size)
        assertEquals(1, env.audios[0].releaseCalls)
        assertEquals(0, env.audios[1].releaseCalls)
        assertEquals(1, env.activeAudioCount)
        assertEquals(1, env.maxConcurrentAudio)
        assertTrue(coord.slots.value[0].muted)
        assertFalse(coord.slots.value[1].muted)

        // Mute slot 1
        coord.toggleAudio(1)
        runCurrent()
        assertEquals(1, env.audios[1].releaseCalls)
        assertEquals(0, env.activeAudioCount)
        assertTrue(coord.slots.value.all { it.muted })

        coord.closeAll()
        runCurrent()
    }

    @Test
    fun `DecoderStatus Failed on slot 1 degrades only slot 1 while slot 0 keeps rendering`() = runTest(scheduler) {
        val coord = newCoordinator(maxHwInstances = 2)
        coord.open(cameras.take(2), backgroundScope)
        runCurrent()

        factory.links.forEach { makeLinkStreaming(it) }
        env.videos[0].status.value = DecoderStatus.Rendering(
            ready = DecoderStatus.Ready("video/avc", "hw.avc", hw = true, lowLatency = false),
            framesRendered = 10,
            fps = 20.0,
        )
        env.videos[1].status.value = DecoderStatus.Failed(resets = 3)
        runCurrent()

        val s0 = coord.slots.value[0]
        val s1 = coord.slots.value[1]
        assertFalse(s0.decoderDegraded)
        assertEquals(GridTileSlotState.LIVE, s0.slotState)
        assertTrue(s1.decoderDegraded)
        assertEquals(GridTileSlotState.DECODER_FAILED, s1.slotState)
        assertEquals("decoder-failed", s1.degradedReason)

        coord.closeAll()
        runCurrent()
    }

    @Test
    fun `onStop mutes audio and stops all supervisors and onStart resumes them`() = runTest(scheduler) {
        val coord = newCoordinator(maxHwInstances = 2)
        coord.open(cameras.take(2), backgroundScope)
        runCurrent()
        factory.links.forEach { makeLinkStreaming(it) }
        runCurrent()

        coord.toggleAudio(0)
        runCurrent()
        assertFalse(coord.slots.value[0].muted)
        assertEquals(1, env.activeAudioCount)

        coord.onStop()
        runCurrent()
        assertEquals(0, env.activeAudioCount)
        assertTrue(coord.slots.value.all { it.muted })
        assertTrue(coord.slots.value.all { it.supervisorState is SupervisorState.Stopped })

        coord.onStart()
        runCurrent()
        assertEquals(4, factory.opens) // 2 initial + 2 resumed

        coord.closeAll()
        runCurrent()
    }

    @Test
    fun `prepareHandoff stops all slots releases outputs and awaits terminal LinkState`() = runTest(scheduler) {
        val coord = newCoordinator(maxHwInstances = 2)
        coord.open(cameras.take(2), backgroundScope)
        runCurrent()
        factory.links.forEach { makeLinkStreaming(it) }
        runCurrent()
        coord.toggleAudio(0)
        runCurrent()

        val target = coord.prepareHandoff(slotIndex = 1, timeoutMs = 2_500L)
        runCurrent()

        assertNotNull(target)
        assertEquals("cam-SYNTH-1", target?.deviceId)
        assertTrue(coord.slots.value.isEmpty())
        assertEquals(2, env.releasedVideoCount)
        assertEquals(1, env.releasedAudioCount)
        assertEquals(0, env.activeAudioCount)
        assertTrue(factory.links.all { it.terminal() })
    }

    @Test
    fun `20x start-stop soak test leaks zero outputs and logs pass RedactionScanner`() = runTest(scheduler) {
        val coord = newCoordinator(maxHwInstances = 4)
        repeat(20) { cycle ->
            coord.open(cameras.take(4), backgroundScope)
            runCurrent()
            factory.links.takeLast(4).forEach { makeLinkStreaming(it) }
            runCurrent()
            coord.toggleAudio(cycle % 4)
            runCurrent()
            coord.closeAll()
            runCurrent()
        }

        assertEquals(80, env.videos.size)
        assertEquals(80, env.releasedVideoCount)
        assertEquals(20, env.audios.size)
        assertEquals(20, env.releasedAudioCount)
        assertEquals(0, env.activeAudioCount)
        assertTrue(coord.slots.value.isEmpty())

        RedactionScanner().assertClean(
            buffer = traces.bufferText(),
            extraLiterals = LIVE_SECRETS + camIds,
        )
    }
}
