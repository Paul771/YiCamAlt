// FILE: GridScreen.kt
// VERSION: 0.1.0
// START_MODULE_CONTRACT
//   PURPOSE: Compose 2x2 multi-camera grid screen with TextureView tiles, clipToBounds, single-active-audio
//     toggle, degradation banner, lifecycle binding, and BackHandler.
//   SCOPE: renders TopAppBar, optional degradation banner, 2x2 Column/Row layout with key(tile.slotIndex),
//     AndroidView(TextureView) per slot, compact badge/title/mute/retry overlays; emits BLOCK_RENDER_GRID,
//     BLOCK_RENDER_TILE_SURFACE, BLOCK_LIFECYCLE markers.
//   DEPENDS: M-UI-GRID (GridViewModel, GridUiState, GridTileUi), M-CAMERA-LIST (CameraInfo),
//     M-UI-LIVEVIEW (BadgeTone)
//   LINKS: M-UI-GRID, V-M-UI-GRID, M-UI-SHELL, M-UI-LIVEVIEW
//   ROLE: RUNTIME
//   MAP_MODE: EXPORTS
// END_MODULE_CONTRACT
package com.yicamalt.ui.grid

import android.graphics.SurfaceTexture
import android.view.Surface
import android.view.TextureView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.yicamalt.camera.CameraInfo
import com.yicamalt.ui.live.BadgeTone
import timber.log.Timber

// START_MODULE_MAP
//   GridScreen - 2x2 multi-camera grid composable with TextureView slots and handoff-safe tap handling.
// END_MODULE_MAP

// START_CHANGE_SUMMARY
//   LAST_CHANGE: v0.1.0 - GSD plan 10-02 Task 1: created GridScreen 2x2 TextureView layout with clipToBounds(),
//     degradation banner, single-audio toggle, lifecycle ON_START/ON_STOP binding, and BackHandler.
// END_CHANGE_SUMMARY

private val GridBadgeGood = Color(0xFF2E7D32)
private val GridBadgeWarn = Color(0xFFEF6C00)
private val GridBadgeError = Color(0xFFC62828)
private val GridBadgeNeutral = Color(0xFF616161)
private val GridOverlayBg = Color(0x88000000)

private fun gridBadgeColor(tone: BadgeTone): Color = when (tone) {
    BadgeTone.GOOD -> GridBadgeGood
    BadgeTone.WARN -> GridBadgeWarn
    BadgeTone.ERROR -> GridBadgeError
    BadgeTone.NEUTRAL -> GridBadgeNeutral
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GridScreen(
    onOpenCamera: (CameraInfo) -> Unit,
    onClose: () -> Unit,
    viewModel: GridViewModel = hiltViewModel(),
) {
    val ui by viewModel.ui.collectAsState()

    LaunchedEffect(Unit) {
        viewModel.openGrid()
    }

    DisposableEffect(Unit) {
        onDispose {
            viewModel.closeGrid()
        }
    }

    // START_BLOCK_LIFECYCLE
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> {
                    Timber.d("[Grid][lifecycle][BLOCK_LIFECYCLE] event=stop")
                    viewModel.onStop()
                }
                Lifecycle.Event.ON_START -> {
                    Timber.d("[Grid][lifecycle][BLOCK_LIFECYCLE] event=start")
                    viewModel.onStart()
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    // END_BLOCK_LIFECYCLE

    BackHandler {
        onClose()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Сетка 2×2") },
                navigationIcon = {
                    IconButton(onClick = onClose) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Назад")
                    }
                },
            )
        },
    ) { padding ->
        // START_BLOCK_RENDER_GRID
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            ui.degradationMessage?.let { msg ->
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = msg,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    )
                }
            }

            when {
                ui.loading && ui.tiles.isEmpty() -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                }
                ui.tiles.isEmpty() -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text("Нет доступных камер", style = MaterialTheme.typography.bodyLarge)
                    }
                }
                else -> {
                    val rows = ui.tiles.chunked(2)
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(4.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        rows.forEach { rowTiles ->
                            Row(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                rowTiles.forEach { tile ->
                                    key(tile.slotIndex) {
                                        GridTileCell(
                                            tile = tile,
                                            handoffInProgress = ui.handoffInProgress,
                                            onTap = { viewModel.onTileTap(tile.slotIndex, onOpenCamera) },
                                            onToggleAudio = { viewModel.toggleAudio(tile.slotIndex) },
                                            onRetry = { viewModel.retryTile(tile.slotIndex) },
                                            onAttachSurface = { surface ->
                                                viewModel.attachSurface(tile.slotIndex, surface)
                                            },
                                            onDetachSurface = {
                                                viewModel.detachSurface(tile.slotIndex)
                                            },
                                            modifier = Modifier
                                                .weight(1f)
                                                .fillMaxHeight(),
                                        )
                                    }
                                }
                                if (rowTiles.size == 1) {
                                    Spacer(Modifier.weight(1f).fillMaxHeight())
                                }
                            }
                        }
                    }
                }
            }
        }
        // END_BLOCK_RENDER_GRID
    }
}

@Composable
private fun GridTileCell(
    tile: GridTileUi,
    handoffInProgress: Boolean,
    onTap: () -> Unit,
    onToggleAudio: () -> Unit,
    onRetry: () -> Unit,
    onAttachSurface: (Surface) -> Unit,
    onDetachSurface: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .background(Color.Black)
            .clipToBounds()
            .clickable(enabled = !handoffInProgress) { onTap() },
    ) {
        // START_BLOCK_RENDER_TILE_SURFACE
        AndroidView(
            factory = { ctx ->
                TextureView(ctx).apply {
                    surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                        override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) {
                            Timber.d(
                                "[Grid][render][BLOCK_RENDER_TILE_SURFACE] slot=%d event=available w=%d h=%d",
                                tile.slotIndex,
                                width,
                                height,
                            )
                            onAttachSurface(Surface(st))
                        }

                        override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) = Unit

                        override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                            Timber.d(
                                "[Grid][render][BLOCK_RENDER_TILE_SURFACE] slot=%d event=destroyed",
                                tile.slotIndex,
                            )
                            onDetachSurface()
                            return true
                        }

                        override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
                    }
                }
            },
            update = { it.keepScreenOn = tile.videoRendering },
            modifier = Modifier.fillMaxSize(),
        )
        // END_BLOCK_RENDER_TILE_SURFACE

        Column(
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(6.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = tile.badge.text,
                color = Color.White,
                style = MaterialTheme.typography.labelSmall,
                modifier = Modifier
                    .background(gridBadgeColor(tile.badge.tone), RoundedCornerShape(8.dp))
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            )
            Text(
                text = tile.title,
                color = Color.White,
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .background(GridOverlayBg, RoundedCornerShape(6.dp))
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            )
        }

        IconButton(
            onClick = onToggleAudio,
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(2.dp)
                .size(36.dp),
        ) {
            Icon(
                imageVector = if (tile.muted) {
                    Icons.AutoMirrored.Filled.VolumeOff
                } else {
                    Icons.AutoMirrored.Filled.VolumeUp
                },
                contentDescription = if (tile.muted) "Включить звук" else "Выключить звук",
                tint = Color.White,
            )
        }

        if (tile.degradedMessage != null || tile.showRetry) {
            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .background(GridOverlayBg, RoundedCornerShape(8.dp))
                    .padding(8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                tile.degradedMessage?.let { msg ->
                    Text(
                        text = msg,
                        color = Color.White,
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
                if (tile.showRetry) {
                    Button(onClick = onRetry) {
                        Text("Повтор")
                    }
                }
            }
        }
    }
}
