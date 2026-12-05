// FILE: GridViewModel.kt
// VERSION: 0.2.0
// START_MODULE_CONTRACT
//   PURPOSE: ViewModel projecting GridCoordinator + DeviceCapsProbe state into value-free GridUiState for the 2x2 GridScreen.
//   SCOPE: openGrid (cloud cache merged with local RTSP rows, cloud-first — 13-05), closeGrid, toggleAudio, retryTile,
//     attachSurface, detachSurface, onStart, onStop, onTileTap (with link drain via prepareHandoff); emits
//     BLOCK_OPEN_GRID / BLOCK_HANDOFF_TAP markers.
//   DEPENDS: M-GRID-COORD (GridCoordinator, GridSlotSnapshot, GridTileSlotState), M-GRID-CAPS (GridCaps),
//     M-CAMERA-LIST (CameraListPort, CameraInfo), M-RTSP-SOURCES (RtspSourcesRepository, toCameraInfo),
//     M-UI-LIVEVIEW (LiveBadge, badgeFor)
//   LINKS: M-UI-GRID, V-M-UI-GRID, M-GRID-COORD
//   ROLE: RUNTIME
//   MAP_MODE: EXPORTS
// END_MODULE_CONTRACT
package com.yicamalt.ui.grid

import android.view.Surface
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.yicamalt.camera.CameraInfo
import com.yicamalt.camera.CameraListPort
import com.yicamalt.grid.GridCoordinator
import com.yicamalt.grid.GridSlotSnapshot
import com.yicamalt.grid.GridTileSlotState
import com.yicamalt.media.DecoderStatus
import com.yicamalt.media.GridCaps
import com.yicamalt.rtsp.RtspSourcesRepository
import com.yicamalt.rtsp.toCameraInfo
import com.yicamalt.ui.live.BadgeTone
import com.yicamalt.ui.live.LiveBadge
import com.yicamalt.ui.live.badgeFor
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import timber.log.Timber
import javax.inject.Inject

// START_MODULE_MAP
//   GridTileUi - value-free per-tile UI state (never exposes deviceId).
//   GridUiState - value-free 2x2 grid UI state (tiles, degradationMessage, loading, handoffInProgress).
//   GridViewModel - HiltViewModel bridging GridCoordinator + CameraListPort to GridScreen.
// END_MODULE_MAP

// START_CHANGE_SUMMARY
//   LAST_CHANGE: v0.2.0 - GSD plan 13-05 Task 2 (RTSP-04/D-09): openGrid merges cameraListPort.cachedCameras()
//     with rtspRepo.list().first().map { toCameraInfo() } (cloud-first; explicit override list bypasses the merge);
//     a failing rtsp read degrades to cloud-only tiles. GridCoordinator unchanged — deviceId "rtsp:<id>" resolves
//     through the rebound P2pCredentialsSource port.
//   PREVIOUS: v0.1.0 - GSD plan 10-02 Task 1: created GridViewModel over GridCoordinator & CameraListPort.
// END_CHANGE_SUMMARY

data class GridTileUi(
    val slotIndex: Int,
    val title: String,
    val badge: LiveBadge,
    val muted: Boolean,
    val videoRendering: Boolean,
    val showRetry: Boolean,
    val degradedMessage: String? = null,
) {
    override fun toString(): String =
        "GridTileUi(slotIndex=$slotIndex, badge=${badge.text}, muted=$muted, videoRendering=$videoRendering, showRetry=$showRetry, degraded=${degradedMessage != null})"
}

data class GridUiState(
    val tiles: List<GridTileUi> = emptyList(),
    val degradationMessage: String? = null,
    val loading: Boolean = false,
    val handoffInProgress: Boolean = false,
) {
    override fun toString(): String =
        "GridUiState(tiles=${tiles.size}, hasDegradation=${degradationMessage != null}, loading=$loading, handoffInProgress=$handoffInProgress)"
}

@HiltViewModel
class GridViewModel @Inject constructor(
    private val coordinator: GridCoordinator,
    private val cameraListPort: CameraListPort,
    // Plan 13-05 (RTSP-04/D-09): local RTSP rows from the second DB — usable without any cloud session.
    private val rtspRepo: RtspSourcesRepository,
) : ViewModel() {

    private val totalCameraCount = MutableStateFlow(0)
    private val loading = MutableStateFlow(false)
    private val handoffInProgress = MutableStateFlow(false)

    val ui: StateFlow<GridUiState> = combine(
        coordinator.slots,
        coordinator.caps,
        totalCameraCount,
        loading,
        handoffInProgress,
    ) { slots, caps, totalCount, isLoading, isHandoff ->
        GridUiState(
            tiles = slots.map(::toTileUi),
            degradationMessage = computeDegradationMessage(caps, totalCount),
            loading = isLoading,
            handoffInProgress = isHandoff,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = GridUiState(),
    )

    // START_CONTRACT: openGrid
    //   PURPOSE: Load cached cameras merged with local RTSP rows (cloud-first, 13-05) — or an explicit list —
    //     and open up to caps.maxTiles concurrent grid sessions.
    //   INPUTS: { explicitCameras: List<CameraInfo>? - optional override list for tests or callers }
    //   OUTPUTS: { Unit }
    //   SIDE_EFFECTS: updates loading/totalCameraCount, one rtspRepo.list() first read, calls
    //     coordinator.open(cameras, viewModelScope)
    //   LINKS: M-UI-GRID, M-GRID-COORD, M-CAMERA-LIST, M-RTSP-SOURCES
    // END_CONTRACT: openGrid
    fun openGrid(explicitCameras: List<CameraInfo>? = null) {
        // START_BLOCK_OPEN_GRID
        viewModelScope.launch {
            loading.value = true
            try {
                val base = explicitCameras ?: cameraListPort.cachedCameras() + rtspRows()
                val cameras = base.distinctBy { it.deviceId }
                totalCameraCount.value = cameras.size
                Timber.d("[Grid][vm][BLOCK_OPEN_GRID] cameras=%d", cameras.size)
                if (cameras.isNotEmpty()) {
                    coordinator.open(cameras, viewModelScope)
                } else {
                    coordinator.closeAll(REASON_EMPTY)
                }
            } finally {
                loading.value = false
            }
        }
        // END_BLOCK_OPEN_GRID
    }

    // START_BLOCK_RTSP_MERGE
    // Local second-DB rows mapped through the shared RtspSource.toCameraInfo() (same shape as the camera list).
    // Failures never block the cloud half — an unreadable rtsp store degrades to cloud-only tiles.
    private suspend fun rtspRows(): List<CameraInfo> =
        runCatching { rtspRepo.list().first().map { it.toCameraInfo() } }.getOrDefault(emptyList())
    // END_BLOCK_RTSP_MERGE

    fun toggleAudio(slotIndex: Int) {
        coordinator.toggleAudio(slotIndex)
    }

    fun retryTile(slotIndex: Int) {
        coordinator.retryTile(slotIndex)
    }

    fun attachSurface(slotIndex: Int, surface: Surface) {
        coordinator.attachSurface(slotIndex, surface)
    }

    fun detachSurface(slotIndex: Int) {
        coordinator.detachSurface(slotIndex)
    }

    fun onStop() {
        coordinator.onStop()
    }

    fun onStart() {
        coordinator.onStart()
    }

    fun closeGrid() {
        coordinator.closeAll(REASON_SCREEN_LEFT)
    }

    // START_CONTRACT: onTileTap
    //   PURPOSE: Drain all grid P2P links and decoders before opening the tapped camera in fullscreen LiveViewScreen.
    //   INPUTS: { slotIndex: Int, onReady: (CameraInfo) -> Unit }
    //   OUTPUTS: { Unit }
    //   SIDE_EFFECTS: sets handoffInProgress, awaits coordinator.prepareHandoff(slotIndex), invokes onReady on Main
    //   LINKS: M-UI-GRID, M-GRID-COORD, M-UI-LIVEVIEW
    // END_CONTRACT: onTileTap
    fun onTileTap(slotIndex: Int, onReady: (CameraInfo) -> Unit) {
        // START_BLOCK_HANDOFF_TAP
        if (handoffInProgress.value) return
        handoffInProgress.value = true
        viewModelScope.launch {
            try {
                val cam = coordinator.prepareHandoff(slotIndex)
                Timber.d("[Grid][vm][BLOCK_HANDOFF_TAP] slot=%d ready=%b", slotIndex, cam != null)
                if (cam != null) {
                    onReady(cam)
                }
            } finally {
                handoffInProgress.value = false
            }
        }
        // END_BLOCK_HANDOFF_TAP
    }

    override fun onCleared() {
        coordinator.closeAll(REASON_CLEARED)
    }

    private fun toTileUi(snapshot: GridSlotSnapshot): GridTileUi {
        val badge = if (snapshot.decoderDegraded) {
            LiveBadge("Декодер", BadgeTone.ERROR)
        } else {
            badgeFor(snapshot.supervisorState)
        }
        val rendering = !snapshot.decoderDegraded &&
            (snapshot.decoderStatus is DecoderStatus.Rendering || snapshot.decoderStatus is DecoderStatus.Ready)
        val showRetry = snapshot.slotState == GridTileSlotState.EXHAUSTED ||
            snapshot.slotState == GridTileSlotState.FATAL ||
            snapshot.slotState == GridTileSlotState.DECODER_FAILED
        val degradedMsg = if (snapshot.decoderDegraded) "Ошибка видеодекодера" else null
        return GridTileUi(
            slotIndex = snapshot.slotIndex,
            title = snapshot.title,
            badge = badge,
            muted = snapshot.muted,
            videoRendering = rendering,
            showRetry = showRetry,
            degradedMessage = degradedMsg,
        )
    }

    private fun computeDegradationMessage(caps: GridCaps?, totalCameras: Int): String? {
        if (caps == null || totalCameras == 0) return null
        return when {
            caps.maxTiles < totalCameras ->
                "Устройство поддерживает до ${caps.maxTiles} из $totalCameras камер одновременно"
            caps.forceSd ->
                "Сетка работает в SD-режиме для стабильности"
            else -> null
        }
    }

    companion object {
        private const val REASON_SCREEN_LEFT = "screen-left"
        private const val REASON_CLEARED = "cleared"
        private const val REASON_EMPTY = "empty"
    }
}
