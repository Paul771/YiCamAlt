// FILE: GridViewModelTest.kt
// VERSION: 0.1.0
// START_MODULE_CONTRACT
//   PURPOSE: DEBT-02 Robolectric JVM unit tests for GridViewModel (2x2 tiles, degradation banner, single active
//     audio toggle, ON_STOP/ON_START lifecycle, handoff drain on tile tap, and RedactionScanner).
//   SCOPE: Runs under RobolectricTestRunner (@Config(application = Application::class, sdk = [33])) without a
//     physical device using LiveFakes, TraceRecorder, and RedactionScanner.
//   DEPENDS: M-UI-GRID (GridViewModel, GridUiState, GridTileUi), M-GRID-COORD (GridCoordinator),
//     M-GRID-CAPS (DeviceCapsProbe, CodecCapsSource), M-CAMERA-LIST (CameraListPort, CameraInfo),
//     LiveFakes, TraceRecorder, RedactionScanner
//   LINKS: V-M-UI-GRID, M-UI-GRID, DEBT-02, GRID-01, GRID-02
//   ROLE: TEST
//   MAP_MODE: LOCALS
// END_MODULE_CONTRACT
package com.yicamalt.ui.grid

import android.app.Application
import android.view.Surface
import com.yicamalt.camera.CameraInfo
import com.yicamalt.camera.CameraListPort
import com.yicamalt.camera.P2pCredentials
import com.yicamalt.camera.TransportType
import com.yicamalt.grid.GridCoordinator
import com.yicamalt.live.FakeLinkFactory
import com.yicamalt.live.FakeNetworkMonitor
import com.yicamalt.live.LIVE_SECRETS
import com.yicamalt.live.LIVE_SYNTH_DID
import com.yicamalt.live.LIVE_SYNTH_INIT
import com.yicamalt.live.LIVE_SYNTH_LIC
import com.yicamalt.live.LIVE_SYNTH_PW
import com.yicamalt.media.AudioOutStatus
import com.yicamalt.media.CodecCapsSource
import com.yicamalt.media.DecoderStatus
import com.yicamalt.media.DeviceCapsProbe
import com.yicamalt.media.VideoSize
import com.yicamalt.rtsp.RtspSource
import com.yicamalt.rtsp.RtspSourcesRepository
import com.yicamalt.rtsp.buildDisplayUrl
import com.yicamalt.rtsp.parseRtspUrl
import com.yicamalt.stream.AacConfig
import com.yicamalt.stream.DecodableFrame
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
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

// START_MODULE_MAP
//   FakeVmVideoOutput - controllable LiveVideoOutput for Robolectric GridViewModelTest.
//   FakeVmAudioOutput - release-counting LiveAudioOutput for single-audio verification.
//   FakeVmEnvironment - LiveEnvironment using TestCoroutineScheduler and fake outputs.
//   FakeVmCredentialsSource - P2pCredentialsSource returning synthetic credentials.
//   FakeCameraListPort - CameraListPort returning configurable cached camera list.
//   GridViewModelTest - DEBT-02 Robolectric JVM test suite for GridViewModel.
// END_MODULE_MAP

// START_CHANGE_SUMMARY
//   LAST_CHANGE: v0.2.0 - GSD plan 13-05 Task 2: START_BLOCK_RTSP_GRID_TESTS — merged cloud+rtsp camera source
//     (cloud-first ordering, rtsp:<id> deviceIds) and the logged-out RTSP-only grid case (D-09). The VM now takes
//     a third constructor param (RtspSourcesRepository); tests inject an open-class flow-double (13-04 precedent).
//   PREVIOUS: v0.1.0 - GSD plan 10-02 Task 2: created DEBT-02 Robolectric JVM test suite for GridViewModel.
// END_CHANGE_SUMMARY

private class FakeVmVideoOutput : LiveVideoOutput {
    override val status = MutableStateFlow<DecoderStatus>(DecoderStatus.Idle)
    override val videoSize = MutableStateFlow<VideoSize?>(null)
    override val resetEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 4)
    var releaseCalls = 0

    override fun attachSurface(surface: Surface) = Unit
    override fun detachSurface() = Unit
    override fun release() {
        releaseCalls++
    }
    override fun onFrame(frame: DecodableFrame) = Unit
    override fun onUnsupportedCodec(codecId: Int) = Unit
}

private class FakeVmAudioOutput(
    private val onRelease: () -> Unit,
) : LiveAudioOutput {
    override val status = MutableStateFlow<AudioOutStatus>(AudioOutStatus.Idle)
    var releaseCalls = 0

    override fun release() {
        releaseCalls++
        onRelease()
    }

    override fun onAacFrame(config: AacConfig, frame: ByteArray, ptsUs: Long) = Unit
}

private class FakeVmEnvironment(
    private val scheduler: TestCoroutineScheduler,
    private val dispatcher: CoroutineDispatcher,
) : LiveEnvironment() {
    override val io: CoroutineDispatcher get() = dispatcher
    override fun now(): Long = scheduler.currentTime

    val videos = mutableListOf<FakeVmVideoOutput>()
    val audios = mutableListOf<FakeVmAudioOutput>()
    var activeAudioCount = 0

    override fun video(): LiveVideoOutput = FakeVmVideoOutput().also { videos += it }

    override fun audio(): LiveAudioOutput {
        activeAudioCount++
        return FakeVmAudioOutput(onRelease = { activeAudioCount-- }).also { audios += it }
    }
}

private class FakeVmCredentialsSource : P2pCredentialsSource {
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

private class FakeCameraListPort(
    private val cameras: List<CameraInfo>,
) : CameraListPort {
    override suspend fun getCameraList(): List<CameraInfo> = cameras
    override suspend fun cachedCameras(): List<CameraInfo> = cameras
}

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class GridViewModelTest {

    private lateinit var scheduler: TestCoroutineScheduler
    private lateinit var dispatcher: TestDispatcher
    private lateinit var traces: TraceRecorder
    private lateinit var env: FakeVmEnvironment
    private lateinit var factory: FakeLinkFactory
    private lateinit var network: FakeNetworkMonitor
    private lateinit var creds: FakeVmCredentialsSource
    private var activeVm: GridViewModel? = null

    private val camIds = listOf("cam-VM-SYNTH-0", "cam-VM-SYNTH-1", "cam-VM-SYNTH-2", "cam-VM-SYNTH-3")
    private val cameras = camIds.mapIndexed { i, id ->
        CameraInfo(deviceId = id, name = "Cam $i", model = "Y21", online = true, streamUrl = null)
    }

    @Before
    fun setUp() {
        scheduler = TestCoroutineScheduler()
        dispatcher = StandardTestDispatcher(scheduler)
        Dispatchers.setMain(dispatcher)
        traces = TraceRecorder()
        traces.plant()
        env = FakeVmEnvironment(scheduler, dispatcher)
        factory = FakeLinkFactory(env::now)
        network = FakeNetworkMonitor(available = true)
        creds = FakeVmCredentialsSource()
    }

    @After
    fun tearDown() {
        activeVm?.closeGrid()
        activeVm = null
        traces.unplant()
        Dispatchers.resetMain()
    }

    private fun createViewModel(maxHardwareInstances: Int): GridViewModel {
        val probe = DeviceCapsProbe(object : CodecCapsSource {
            override fun maxHardwareInstances(mime: String): Int = maxHardwareInstances
        })
        val coordinator = GridCoordinator(creds, factory, network, probe, env)
        return GridViewModel(coordinator, FakeCameraListPort(cameras), FakeRtspSourcesFlow(emptyList())).also { activeVm = it }
    }

    @Test
    fun `openGrid with 4 cameras and maxTiles=4 populates 4 muted tiles with SD banner`() {
        val vm = createViewModel(maxHardwareInstances = 4)

        vm.openGrid()
        scheduler.runCurrent()

        val state = vm.ui.value
        assertEquals(4, state.tiles.size)
        assertTrue(state.tiles.all { it.muted })
        assertNotNull(state.degradationMessage)
        assertTrue(state.degradationMessage!!.contains("SD"))
    }

    @Test
    fun `openGrid with 4 cameras and maxTiles=2 opens 2 tiles with tile-count banner`() {
        val vm = createViewModel(maxHardwareInstances = 2)

        vm.openGrid()
        scheduler.runCurrent()

        val state = vm.ui.value
        assertEquals(2, state.tiles.size)
        assertNotNull(state.degradationMessage)
        assertTrue(state.degradationMessage!!.contains("2 из 4"))
    }

    @Test
    fun `toggleAudio enforces single active unmuted tile`() {
        val vm = createViewModel(maxHardwareInstances = 4)

        vm.openGrid()
        scheduler.runCurrent()

        vm.toggleAudio(0)
        scheduler.runCurrent()
        assertFalse(vm.ui.value.tiles[0].muted)
        assertTrue(vm.ui.value.tiles[1].muted)
        assertEquals(1, env.activeAudioCount)

        vm.toggleAudio(1)
        scheduler.runCurrent()
        assertTrue(vm.ui.value.tiles[0].muted)
        assertFalse(vm.ui.value.tiles[1].muted)
        assertEquals(1, env.activeAudioCount)
    }

    @Test
    fun `onStop mutes audio and stops sessions, onStart resumes`() {
        val vm = createViewModel(maxHardwareInstances = 4)

        vm.openGrid()
        scheduler.runCurrent()
        factory.links.forEach { link ->
            link.flow.value = LinkState.Streaming(
                LinkInfo(transport = TransportType.TNP, mode = LinkMode.P2P, lan = false, connectMs = 10),
                authOk = true,
            )
        }
        scheduler.runCurrent()

        vm.toggleAudio(2)
        scheduler.runCurrent()
        assertFalse(vm.ui.value.tiles[2].muted)

        vm.onStop()
        scheduler.runCurrent()
        assertEquals(0, env.activeAudioCount)
        assertTrue(vm.ui.value.tiles.all { it.muted })

        val countBefore = factory.opens
        vm.onStart()
        scheduler.runCurrent()
        assertTrue(factory.opens > countBefore)
    }

    @Test
    fun `onTileTap drains grid links and invokes onReady with tapped camera`() {
        val vm = createViewModel(maxHardwareInstances = 4)

        vm.openGrid()
        scheduler.runCurrent()
        factory.links.forEach { link ->
            link.flow.value = LinkState.Streaming(
                LinkInfo(transport = TransportType.TNP, mode = LinkMode.P2P, lan = false, connectMs = 10),
                authOk = true,
            )
        }
        scheduler.runCurrent()

        var openedCamera: CameraInfo? = null
        vm.onTileTap(1) { cam -> openedCamera = cam }
        scheduler.advanceUntilIdle()

        assertEquals(cameras[1], openedCamera)
        assertFalse(vm.ui.value.handoffInProgress)
        assertTrue(vm.ui.value.tiles.isEmpty())
    }

    @Test
    fun `GridUiState toString and Timber logs contain no secrets or deviceIds`() {
        val vm = createViewModel(maxHardwareInstances = 4)

        vm.openGrid()
        scheduler.runCurrent()
        vm.toggleAudio(0)
        scheduler.runCurrent()
        vm.onTileTap(1) {}
        scheduler.advanceUntilIdle()

        val uiDump = vm.ui.value.toString() + " " + vm.ui.value.tiles.joinToString()
        val combined = traces.bufferText() + "\n" + uiDump
        RedactionScanner().assertClean(
            buffer = combined,
            extraLiterals = LIVE_SECRETS + camIds,
        )
    }

    // START_BLOCK_RTSP_GRID_TESTS
    // Plan 13-05 Task 2 (RTSP-04/D-09): grid tiles include RTSP cameras — cloud rows first, then local rtsp
    // rows from the second DB; an empty/failed cloud half still opens RTSP-only tiles. Synthetic ids only.
    private val rtspIds = listOf("rtsp:synth-grid-0001", "rtsp:synth-grid-0002")
    private val rtspRows = listOf(rtspRow("synth-grid-0001", "Rtsp 0"), rtspRow("synth-grid-0002", "Rtsp 1"))
    private val rtspCameras = rtspRows.map {
        CameraInfo(
            deviceId = it.deviceId, name = it.name, model = "RTSP", online = true,
            streamUrl = it.url, transport = TransportType.RTSP,
        )
    }

    @Test
    fun `openGrid merges cloud cameras first then rtsp rows`() {
        val vm = createRtspViewModel(cloud = cameras.take(2), rtsp = rtspRows)

        vm.openGrid()
        scheduler.runCurrent()

        assertEquals(4, factory.opens)
        assertEquals(listOf(camIds[0], camIds[1], rtspIds[0], rtspIds[1]), factory.links.map { it.deviceId })
        assertEquals(4, vm.ui.value.tiles.size)
        // RTSP tiles carry the merged names through the snapshot.
        assertTrue(vm.ui.value.tiles.any { it.title == "Rtsp 0" })
    }

    @Test
    fun `logged-out cloud list still opens rtsp-only tiles`() {
        val vm = createRtspViewModel(cloud = emptyList(), rtsp = rtspRows)

        vm.openGrid()
        scheduler.runCurrent()

        assertEquals(2, factory.opens)
        assertEquals(rtspIds, factory.links.map { it.deviceId })
        assertEquals(2, vm.ui.value.tiles.size)
        assertFalse(vm.ui.value.loading)
    }

    private fun createRtspViewModel(cloud: List<CameraInfo>, rtsp: List<RtspSource>): GridViewModel {
        val probe = DeviceCapsProbe(object : CodecCapsSource {
            override fun maxHardwareInstances(mime: String): Int = 4
        })
        val coordinator = GridCoordinator(creds, factory, network, probe, env)
        return GridViewModel(coordinator, FakeCameraListPort(cloud), FakeRtspSourcesFlow(rtsp)).also { activeVm = it }
    }

    /** Minimal open-class double of RtspSourcesRepository (13-04 precedent: JVM-only flow, no Room boot). */
    private class FakeRtspSourcesFlow(private val rows: List<RtspSource>) : RtspSourcesRepository() {
        override fun list(): Flow<List<RtspSource>> = MutableStateFlow(rows)
    }

    // rtsp.invalid is a reserved SYNTH domain (never resolvable; RedactionScanner-safe like 13-04's fixtures).
    private fun rtspRow(id: String, name: String): RtspSource {
        val parts = requireNotNull(parseRtspUrl("rtsp://synth.rtsp.invalid/live"))
        return RtspSource(
            id = id,
            name = name,
            url = buildDisplayUrl(parts.scheme, parts.host, parts.port, parts.path),
            scheme = parts.scheme, host = parts.host, port = parts.port, path = parts.path,
            username = null, createdAtMs = 0, updatedAtMs = 0,
        )
    }
    // END_BLOCK_RTSP_GRID_TESTS
}
