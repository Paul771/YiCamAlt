// FILE: GridCoordinator.kt
// VERSION: 0.1.0
// START_MODULE_CONTRACT
//   PURPOSE: Coordinate up to 4 concurrent LiveSessionSupervisor grid tiles, SD quality forcing, single-active-audio
//     mutex, per-tile decoder failure degradation, background lifecycle, and clean fullscreen handoff drain.
//   SCOPE: open(cameras, scope), closeAll(reason), retryTile(slotIndex), attachSurface(slotIndex, surface),
//     detachSurface(slotIndex), toggleAudio(slotIndex), onStop(), onStart(), prepareHandoff(slotIndex, timeoutMs);
//     exposes StateFlow<List<GridSlotSnapshot>> and StateFlow<GridCaps?>.
//   THREADING: StateFlow mutations and slot map updates run on the coordinator scope/dispatcher; each VideoDecoder
//     owns its own media-decoder HandlerThread; at most one AacDecoder runs on media-audio HandlerThread; P2P link
//     open/close runs on env.io (Phase 8 Threading Addendum).
//   DEPENDS: M-GRID-CAPS (DeviceCapsProbe, GridCaps), M-LIVE-SESSION (LiveSessionSupervisor, QualityController,
//     DefaultMediaSession, NetworkMonitor, SupervisorState), M-UI-LIVEVIEW (LiveEnvironment, LiveVideoOutput,
//     LiveAudioOutput), M-STREAM-CORE (CameraLinkFactory, P2pCredentialsSource, LinkState), M-CAMERA-LIST (CameraInfo)
//   LINKS: M-GRID-COORD, V-M-GRID-COORD
//   ROLE: RUNTIME
//   MAP_MODE: EXPORTS
// END_MODULE_CONTRACT
package com.yicamalt.grid

import android.view.Surface
import com.yicamalt.camera.CameraInfo
import com.yicamalt.live.DefaultMediaSession
import com.yicamalt.live.LiveSessionSupervisor
import com.yicamalt.live.MediaSessionFactory
import com.yicamalt.live.NetworkMonitor
import com.yicamalt.live.Quality
import com.yicamalt.live.QualityController
import com.yicamalt.live.SupervisorState
import com.yicamalt.media.DecoderStatus
import com.yicamalt.media.DeviceCapsProbe
import com.yicamalt.media.GridCaps
import com.yicamalt.media.VideoSize
import com.yicamalt.stream.AacConfig
import com.yicamalt.stream.AacFrameSink
import com.yicamalt.stream.CameraLinkFactory
import com.yicamalt.stream.LinkState
import com.yicamalt.stream.P2pCredentialsSource
import com.yicamalt.ui.live.LiveAudioOutput
import com.yicamalt.ui.live.LiveEnvironment
import com.yicamalt.ui.live.LiveVideoOutput
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber
import javax.inject.Inject

// START_MODULE_MAP
//   GridTileSlotState - normalized per-tile UI/session state (IDLE..STOPPED, DECODER_FAILED).
//   GridSlotSnapshot - value-free immutable snapshot of one grid tile (never carries deviceId).
//   GridCoordinator - multi-slot P2P + decoder + single-audio coordinator for the 2x2 grid.
// END_MODULE_MAP

// START_CHANGE_SUMMARY
//   LAST_CHANGE: v0.1.0 - GSD plan 10-01 Tasks 1-2: created GridCoordinator with DeviceCapsProbe budgeting,
//     SD QualityController forcing, single-active-audio mutex, decoder failure degradation, background lifecycle,
//     and prepareHandoff terminal link drain.
// END_CHANGE_SUMMARY

enum class GridTileSlotState {
    IDLE,
    CONNECTING,
    LIVE,
    WAITING,
    NO_NETWORK,
    EXHAUSTED,
    AUTH_FAILED,
    KICKED,
    FATAL,
    STOPPED,
    DECODER_FAILED,
}

data class GridSlotSnapshot(
    val slotIndex: Int,
    val title: String,
    val slotState: GridTileSlotState,
    val supervisorState: SupervisorState,
    val decoderStatus: DecoderStatus,
    val videoSize: VideoSize?,
    val muted: Boolean,
    val decoderDegraded: Boolean,
    val degradedReason: String? = null,
) {
    override fun toString(): String =
        "GridSlotSnapshot(slotIndex=$slotIndex, slotState=$slotState, muted=$muted, decoderDegraded=$decoderDegraded)"
}

private class GridAudioSwitch : AacFrameSink {
    @Volatile
    var target: LiveAudioOutput? = null

    override fun onAacFrame(config: AacConfig, frame: ByteArray, ptsUs: Long) {
        target?.onAacFrame(config, frame, ptsUs)
    }
}

private class GridSlot(
    val slotIndex: Int,
    val camera: CameraInfo,
    val scope: CoroutineScope,
    val videoOutput: LiveVideoOutput,
    val audioSwitch: GridAudioSwitch,
    val supervisor: LiveSessionSupervisor,
) {
    @Volatile
    var currentSession: DefaultMediaSession? = null
    var surface: Surface? = null
    var decoderDegraded: Boolean = false
    var degradedReason: String? = null
}

class GridCoordinator @Inject constructor(
    private val credentials: P2pCredentialsSource,
    private val factory: CameraLinkFactory,
    private val network: NetworkMonitor,
    private val capsProbe: DeviceCapsProbe,
    private val env: LiveEnvironment,
) {
    private val _caps = MutableStateFlow<GridCaps?>(null)
    val caps: StateFlow<GridCaps?> = _caps.asStateFlow()

    private val _slots = MutableStateFlow<List<GridSlotSnapshot>>(emptyList())
    val slots: StateFlow<List<GridSlotSnapshot>> = _slots.asStateFlow()

    private val activeSlots = mutableListOf<GridSlot>()
    private var rootScope: CoroutineScope? = null
    private var ownsRootScope = false
    private var activeAudioSlot: Int? = null
    private var activeAudioOutput: LiveAudioOutput? = null

    // START_CONTRACT: open
    //   PURPOSE: Probe device decoder caps, open up to caps.maxTiles concurrent slots, force SD when forceSd=true.
    //   INPUTS: { cameras: List<CameraInfo>, scope: CoroutineScope? - optional parent scope (defaults to Main.immediate) }
    //   OUTPUTS: { Unit }
    //   SIDE_EFFECTS: starts up to 4 LiveSessionSupervisors, allocates per-slot LiveVideoOutput, updates slots StateFlow
    //   LINKS: M-GRID-COORD, M-GRID-CAPS, M-LIVE-SESSION
    // END_CONTRACT: open
    fun open(cameras: List<CameraInfo>, scope: CoroutineScope? = null) {
        // START_BLOCK_OPEN_GRID
        if (activeSlots.isNotEmpty()) {
            closeAll(REASON_REOPEN)
        }
        val probed = capsProbe.probe()
        _caps.value = probed

        val parent = scope ?: CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate).also {
            ownsRootScope = true
        }
        if (scope != null) {
            ownsRootScope = false
        }
        rootScope = parent

        val selected = cameras.distinctBy { it.deviceId }.take(probed.maxTiles)
        val timing = LiveSessionSupervisor.Timing()

        selected.forEachIndexed { index, camera ->
            val slotScope = CoroutineScope(parent.coroutineContext + SupervisorJob(parent.coroutineContext.job))
            val videoOutput = env.video()
            val audioSwitch = GridAudioSwitch()
            val quality = QualityController(timing.qualitySwitchMs).apply {
                if (probed.forceSd) setManual(Quality.SD)
            }
            lateinit var slot: GridSlot
            val sessions = MediaSessionFactory { creds ->
                val isMuted = activeAudioSlot != index
                DefaultMediaSession(creds, videoOutput, audioSwitch, muted = isMuted).also {
                    slot.currentSession = it
                }
            }
            val supervisor = LiveSessionSupervisor(
                deviceId = camera.deviceId,
                credentials = credentials,
                factory = factory,
                sessions = sessions,
                network = network,
                scope = slotScope,
                ioDispatcher = env.io,
                now = env::now,
                timing = timing,
                quality = quality,
            )
            slot = GridSlot(
                slotIndex = index,
                camera = camera,
                scope = slotScope,
                videoOutput = videoOutput,
                audioSwitch = audioSwitch,
                supervisor = supervisor,
            )
            activeSlots += slot

            slotScope.launch {
                supervisor.state.collect { refresh() }
            }
            slotScope.launch {
                videoOutput.status.collect { status -> onDecoderStatus(slot, status) }
            }
            slotScope.launch {
                videoOutput.videoSize.collect { refresh() }
            }
            slotScope.launch {
                videoOutput.resetEvents.collect { slot.currentSession?.resetPipeline() }
            }
            supervisor.start()
        }

        Timber.d(
            "[Grid][coord][BLOCK_OPEN_GRID] count=%d maxTiles=%d forceSd=%b",
            activeSlots.size,
            probed.maxTiles,
            probed.forceSd,
        )
        refresh()
        // END_BLOCK_OPEN_GRID
    }

    // START_CONTRACT: toggleAudio
    //   PURPOSE: Enforce single-active-audio mutex across the grid: at most one LiveAudioOutput exists at a time.
    //   INPUTS: { slotIndex: Int - target tile index }
    //   OUTPUTS: { Unit }
    //   SIDE_EFFECTS: releases previous LiveAudioOutput before creating a new one via env.audio()
    //   LINKS: M-GRID-COORD, M-MEDIA-AUDIO
    // END_CONTRACT: toggleAudio
    fun toggleAudio(slotIndex: Int) {
        // START_BLOCK_AUDIO_SWITCH
        val slot = activeSlots.getOrNull(slotIndex) ?: return
        if (activeAudioSlot == slotIndex) {
            muteAndReleaseAudio()
            Timber.d("[Grid][coord][BLOCK_AUDIO_SWITCH] slot=%d muted=true", slotIndex)
        } else {
            muteAndReleaseAudio()
            val newOut = env.audio()
            activeAudioOutput = newOut
            activeAudioSlot = slotIndex
            slot.audioSwitch.target = newOut
            slot.currentSession?.setMuted(false)
            Timber.d("[Grid][coord][BLOCK_AUDIO_SWITCH] slot=%d muted=false", slotIndex)
        }
        refresh()
        // END_BLOCK_AUDIO_SWITCH
    }

    fun retryTile(slotIndex: Int) {
        val slot = activeSlots.getOrNull(slotIndex) ?: return
        slot.decoderDegraded = false
        slot.degradedReason = null
        slot.supervisor.retry()
        refresh()
    }

    fun attachSurface(slotIndex: Int, surface: Surface) {
        val slot = activeSlots.getOrNull(slotIndex) ?: return
        slot.surface = surface
        slot.videoOutput.attachSurface(surface)
    }

    fun detachSurface(slotIndex: Int) {
        val slot = activeSlots.getOrNull(slotIndex) ?: return
        slot.surface = null
        slot.videoOutput.detachSurface()
    }

    // START_CONTRACT: onStop
    //   PURPOSE: App went to background: mute & release active audio output and stop all grid supervisors.
    //   INPUTS: none
    //   OUTPUTS: { Unit }
    //   SIDE_EFFECTS: releases audio, calls supervisor.stop("background") on all slots
    //   LINKS: M-GRID-COORD, M-LIVE-SESSION
    // END_CONTRACT: onStop
    fun onStop() {
        // START_BLOCK_LIFECYCLE
        if (activeSlots.isEmpty()) return
        muteAndReleaseAudio()
        activeSlots.forEach { it.supervisor.stop(REASON_BACKGROUND) }
        Timber.d("[Grid][coord][BLOCK_LIFECYCLE] event=background count=%d", activeSlots.size)
        refresh()
        // END_BLOCK_LIFECYCLE
    }

    // START_CONTRACT: onStart
    //   PURPOSE: App returned to foreground: forward onForeground() to all grid supervisors.
    //   INPUTS: none
    //   OUTPUTS: { Unit }
    //   SIDE_EFFECTS: calls supervisor.onForeground() on all slots
    //   LINKS: M-GRID-COORD, M-LIVE-SESSION
    // END_CONTRACT: onStart
    fun onStart() {
        // START_BLOCK_LIFECYCLE
        if (activeSlots.isEmpty()) return
        activeSlots.forEach { it.supervisor.onForeground() }
        Timber.d("[Grid][coord][BLOCK_LIFECYCLE] event=foreground count=%d", activeSlots.size)
        refresh()
        // END_BLOCK_LIFECYCLE
    }

    // START_CONTRACT: prepareHandoff
    //   PURPOSE: Stop all grid sessions, release all decoders, and await terminal LinkState on the tapped tile.
    //   INPUTS: { slotIndex: Int - tapped tile, timeoutMs: Long - max wait for link drain (default 2500ms) }
    //   OUTPUTS: { CameraInfo? - target camera if slotIndex was valid, else null }
    //   SIDE_EFFECTS: stops all supervisors, releases audio & video outputs, cancels slot scopes
    //   LINKS: M-GRID-COORD, M-UI-LIVEVIEW, M-LIVE-SESSION
    // END_CONTRACT: prepareHandoff
    suspend fun prepareHandoff(slotIndex: Int, timeoutMs: Long = DEFAULT_HANDOFF_TIMEOUT_MS): CameraInfo? {
        // START_BLOCK_HANDOFF_DRAIN
        val target = activeSlots.getOrNull(slotIndex) ?: return null
        val targetCamera = target.camera
        val targetSupervisor = target.supervisor
        tearDownSlots(REASON_HANDOFF)
        val terminal = withTimeoutOrNull(timeoutMs) {
            targetSupervisor.currentLinkState.first { state ->
                state is LinkState.Closed || state is LinkState.Idle || state is LinkState.Failed
            }
        }
        Timber.d(
            "[Grid][coord][BLOCK_HANDOFF_DRAIN] slot=%d drained=%b",
            slotIndex,
            terminal != null,
        )
        return targetCamera
        // END_BLOCK_HANDOFF_DRAIN
    }

    // START_CONTRACT: closeAll
    //   PURPOSE: Idempotently stop all grid sessions and release all audio/video outputs.
    //   INPUTS: { reason: String - stop reason (default "screen-left") }
    //   OUTPUTS: { Unit }
    //   SIDE_EFFECTS: stops supervisors, releases audio & video outputs, cancels slot scopes
    //   LINKS: M-GRID-COORD
    // END_CONTRACT: closeAll
    fun closeAll(reason: String = REASON_SCREEN_LEFT) {
        if (activeSlots.isEmpty()) return
        val count = activeSlots.size
        tearDownSlots(reason)
        Timber.d("[Grid][coord][BLOCK_LIFECYCLE] event=close-all count=%d", count)
    }

    private fun tearDownSlots(reason: String) {
        muteAndReleaseAudio()
        val snapshot = activeSlots.toList()
        activeSlots.clear()
        snapshot.forEach { slot ->
            slot.currentSession = null
            slot.surface = null
            slot.supervisor.stop(reason)
            runCatching { slot.videoOutput.release() }
            slot.scope.cancel()
        }
        if (ownsRootScope) {
            rootScope?.cancel()
        }
        rootScope = null
        ownsRootScope = false
        _slots.value = emptyList()
    }

    private fun muteAndReleaseAudio() {
        val prevIdx = activeAudioSlot
        if (prevIdx != null) {
            activeSlots.getOrNull(prevIdx)?.let { prev ->
                prev.currentSession?.setMuted(true)
                prev.audioSwitch.target = null
            }
        }
        activeAudioSlot = null
        val out = activeAudioOutput
        activeAudioOutput = null
        if (out != null) {
            runCatching { out.release() }
        }
    }

    private fun onDecoderStatus(slot: GridSlot, status: DecoderStatus) {
        // START_BLOCK_DECODER_DEGRADE
        when (status) {
            is DecoderStatus.Failed -> {
                if (!slot.decoderDegraded || slot.degradedReason != DEGRADED_FAILED) {
                    slot.decoderDegraded = true
                    slot.degradedReason = DEGRADED_FAILED
                    Timber.d("[Grid][coord][BLOCK_DECODER_DEGRADE] slot=%d status=failed", slot.slotIndex)
                }
            }
            is DecoderStatus.NoDecoder -> {
                if (!slot.decoderDegraded || slot.degradedReason != DEGRADED_NO_DECODER) {
                    slot.decoderDegraded = true
                    slot.degradedReason = DEGRADED_NO_DECODER
                    Timber.d("[Grid][coord][BLOCK_DECODER_DEGRADE] slot=%d status=no-decoder", slot.slotIndex)
                }
            }
            is DecoderStatus.Ready, is DecoderStatus.Rendering -> {
                slot.decoderDegraded = false
                slot.degradedReason = null
            }
            else -> Unit
        }
        refresh()
        // END_BLOCK_DECODER_DEGRADE
    }

    private fun refresh() {
        _slots.value = activeSlots.map { slot ->
            val supState = slot.supervisor.state.value
            val decStatus = slot.videoOutput.status.value
            GridSlotSnapshot(
                slotIndex = slot.slotIndex,
                title = slot.camera.name.ifBlank { DEFAULT_TILE_TITLE },
                slotState = if (slot.decoderDegraded) GridTileSlotState.DECODER_FAILED else mapSupervisorState(supState),
                supervisorState = supState,
                decoderStatus = decStatus,
                videoSize = slot.videoOutput.videoSize.value,
                muted = activeAudioSlot != slot.slotIndex,
                decoderDegraded = slot.decoderDegraded,
                degradedReason = slot.degradedReason,
            )
        }
    }

    private fun mapSupervisorState(state: SupervisorState): GridTileSlotState = when (state) {
        SupervisorState.Idle -> GridTileSlotState.IDLE
        is SupervisorState.Connecting -> GridTileSlotState.CONNECTING
        is SupervisorState.Live -> GridTileSlotState.LIVE
        is SupervisorState.Waiting -> GridTileSlotState.WAITING
        SupervisorState.NoNetwork -> GridTileSlotState.NO_NETWORK
        is SupervisorState.Exhausted -> GridTileSlotState.EXHAUSTED
        SupervisorState.AuthFailed -> GridTileSlotState.AUTH_FAILED
        SupervisorState.Kicked -> GridTileSlotState.KICKED
        is SupervisorState.Fatal -> GridTileSlotState.FATAL
        is SupervisorState.Stopped -> GridTileSlotState.STOPPED
    }

    companion object {
        const val DEFAULT_HANDOFF_TIMEOUT_MS = 2_500L
        private const val DEFAULT_TILE_TITLE = "Камера"
        private const val REASON_SCREEN_LEFT = "screen-left"
        private const val REASON_BACKGROUND = "background"
        private const val REASON_HANDOFF = "handoff"
        private const val REASON_REOPEN = "reopen"
        private const val DEGRADED_FAILED = "decoder-failed"
        private const val DEGRADED_NO_DECODER = "no-decoder"
    }
}
