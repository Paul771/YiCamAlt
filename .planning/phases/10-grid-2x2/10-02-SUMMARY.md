---
phase: 10-grid-2x2
plan: 02
subsystem: ui-grid
tags: [grid, compose, textureview, robolectric, hilt, handoff]
requires:
  - M-GRID-CAPS (DeviceCapsProbe, GridCaps)
  - M-GRID-COORD (GridCoordinator, GridSlotSnapshot, GridTileSlotState)
  - M-CAMERA-LIST (CameraListPort, CameraInfo)
  - M-UI-LIVEVIEW (LiveBadge, badgeFor, LiveViewScreen)
provides:
  - M-UI-GRID (GridViewModel, GridUiState, GridTileUi, GridScreen)
  - AppShellScreen Grid entry point and Grid -> LiveViewScreen handoff
  - DEBT-02 Robolectric JVM test suite (GridViewModelTest)
affects:
  - M-UI-SHELL (AppShellScreen)
tech-stack:
  added: []
  patterns:
    - Compose 2x2 Column/Row grid with key(tile.slotIndex) and AndroidView(TextureView) + Modifier.clipToBounds()
    - Value-free GridUiState / GridTileUi (deviceId excluded from UI state and toString())
    - Plain remember showGrid state in AppShellScreen (never rememberSaveable) with prepareHandoff() link drain before LiveViewScreen
    - RobolectricTestRunner (@Config(application = Application::class, sdk = [33])) + JUnit4 ViewModel unit tests
key-files:
  created:
    - app/src/main/java/com/yicamalt/ui/grid/GridViewModel.kt
    - app/src/main/java/com/yicamalt/ui/grid/GridScreen.kt
    - app/src/test/java/com/yicamalt/ui/grid/GridViewModelTest.kt
  modified:
    - app/src/main/java/com/yicamalt/ui/shell/AppShellScreen.kt
decisions:
  - Used DisposableEffect(LocalLifecycleOwner.current) with LifecycleEventObserver for ON_START/ON_STOP in GridScreen, matching LiveViewScreen.
  - Guarded GridViewModel.onTileTap() with handoffInProgress to prevent double-tap concurrent prepareHandoff() calls.
status: complete
---

# Phase 10 Plan 02: 2x2 Grid UI, Handoff & DEBT-02 Robolectric Tests Summary

Implemented the 2×2 multi-camera grid UI (`GridViewModel`, `GridScreen`), wired the `AppShellScreen` TopAppBar entry point and clean `LiveViewScreen` handoff, and delivered the `DEBT-02` Robolectric JVM test suite (`GridViewModelTest`).

## What Was Built

1. **Grid ViewModel (`app/src/main/java/com/yicamalt/ui/grid/GridViewModel.kt`)**
   - `@HiltViewModel` combining `GridCoordinator.slots` and `GridCoordinator.caps` with `CameraListPort.cachedCameras()` into value-free `GridUiState(tiles, degradationMessage, loading, handoffInProgress)`.
   - `GridTileUi` excludes `deviceId` from both fields and `toString()`.
   - Computes degradation banner when `caps.maxTiles < cameras.size` (`"Устройство поддерживает до ${caps.maxTiles} из $totalCameras камер одновременно"`) or `caps.forceSd` (`"Сетка работает в SD-режиме для стабильности"`).
   - `onTileTap(slotIndex, onReady)` sets `handoffInProgress = true`, awaits `coordinator.prepareHandoff(slotIndex)` to drain all P2P links and release decoders, and invokes `onReady(camera)`.

2. **Grid Screen (`app/src/main/java/com/yicamalt/ui/grid/GridScreen.kt`)**
   - Renders `TopAppBar("Сетка 2×2")` with back button, optional `secondaryContainer` degradation banner, and 2×2 `Column` + `Row` layout with `key(tile.slotIndex)` and `Modifier.clipToBounds()`.
   - Hosts `TextureView` per slot via `AndroidView` with `SurfaceTextureListener` (`attachSurface` / `detachSurface`), compact connection badge, camera title, mute/unmute `IconButton` (muted by default, single-active-audio toggle), and retry/decoder-degraded overlay.
   - Binds `ON_START` / `ON_STOP` via `LifecycleEventObserver`, `LaunchedEffect(Unit)` for `openGrid()`, `DisposableEffect(Unit)` for `closeGrid()`, and `BackHandler`.

3. **AppShellScreen Wiring (`app/src/main/java/com/yicamalt/ui/shell/AppShellScreen.kt`)**
   - Added plain `remember { mutableStateOf(false) }` `showGrid` state (never `rememberSaveable`), cleared on `openEventsTrigger`, tab switch, and logout.
   - Added `Icons.Filled.GridView` `TopAppBar` action on `ShellTab.Cameras` (keeping tab indices 0/1/2 unchanged).
   - Renders `GridScreen` when `showGrid` is true and routes `onOpenCamera` to `LiveViewScreen` after `prepareHandoff()` drain completes.

4. **DEBT-02 Robolectric JVM Test Suite (`app/src/test/java/com/yicamalt/ui/grid/GridViewModelTest.kt`)**
   - `@RunWith(RobolectricTestRunner::class)` + `@Config(application = Application::class, sdk = [33])` using JUnit4 and `LiveFakes` / `TraceRecorder` / `RedactionScanner`.
   - Verifies 4-tile open with SD banner, `maxTiles=2` tile-count banner, single-active-audio toggle, `onStop`/`onStart` lifecycle, `onTileTap` link drain + `onReady` callback, and zero secret/deviceId leaks in `GridUiState.toString()` and Timber logs.

## Deviations from Plan

None - plan executed as written.

## Verification & Test Counts

- `powershell -NoProfile -ExecutionPolicy Bypass -File tools/gradle.ps1 :app:testDebugUnitTest --tests "com.yicamalt.ui.grid.GridViewModelTest" --tests "com.yicamalt.media.DeviceCapsProbeTest" --tests "com.yicamalt.grid.GridCoordinatorTest"`: **PASSED** (exit 0)
  - `GridViewModelTest`: **6 tests, 0 skipped, 0 failures, 0 errors** (5.873s)
  - `DeviceCapsProbeTest`: **5 tests, 0 skipped, 0 failures, 0 errors** (0.007s)
  - `GridCoordinatorTest`: **7 tests, 0 skipped, 0 failures, 0 errors** (0.571s)
  - **Total:** **18 tests, 0 skipped, 0 failures, 0 errors**
- `powershell -NoProfile -ExecutionPolicy Bypass -File tools/gradle.ps1 :app:assembleDebug`: **PASSED** (exit 0, `vendor natives: OK (8 libs, manifest match)`)
- Verified `RobolectricTestRunner` present in `GridViewModelTest.kt` and `rememberSaveable` not used in `AppShellScreen.kt`.

## Self-Check: PASSED
