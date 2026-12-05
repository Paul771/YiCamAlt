// FILE: LiveViewScreen.kt
// VERSION: 0.6.0
// START_MODULE_CONTRACT
//   PURPOSE: Compose live view of one camera (M-UI-LIVEVIEW renderer): TextureView video with badge and controls drawn
//     over the picture, fullscreen, pinch / pan / double-tap zoom, snapshot, PTZ joystick, IR/LED settings,
//     Push-to-Talk mic button + RECORD_AUDIO permission UX, and lifecycle binding.
//   SCOPE: binds LiveViewModel to the composition (open on enter, ON_STOP / ON_START, closeScreen on dispose);
//     TextureView in one stable composition slot (portrait and fullscreen differ only by modifiers); fullscreen by
//     button or landscape with hidden system bars, controls auto-hide in fullscreen, back leaves fullscreen first
//     (D-08); zoom up to 4x with clamped pan and fit / fill double tap (D-09); keepScreenOn while rendering;
//     snapshot via TextureView.getBitmap(videoW, videoH) with the API 26-28 storage permission (LIVE-08);
//     orientation and system bars restored on leave (D-10); SD archive panel under the video (D-01) with the day
//     dialog, fullscreen overlay pause / «Живой» and a «Запись HH:mm:ss» label in the archive. Phase 8 REC UI: the
//     record button in the overlay row (D-06), the red-dot REC indicator with the duration counter (D-07, always
//     visible while recording) and the saved-recording chip with tap-to-open in the system player (D-08). Phase 11
//     control UI: PtzJoystickOverlay in BLOCK_OVERLAYS above BLOCK_GESTURES (ui.ptzSupported && ui.isLive && !archive.inArchive)
//     and Settings button opening CameraSettingsSheet (IR auto/on/off + Status LED toggle). Never shows or logs the
//     device id or camera name; the recording uri exists only in the event and the Intent.
//   DEPENDS: M-UI-LIVEVIEW (LiveViewModel, ZoomMath, ArchivePanel, DayPickerDialog, PtzJoystickOverlay, CameraSettingsSheet), M-MEDIA-SNAPSHOT (via the view model)
//   LINKS: M-UI-LIVEVIEW, V-M-UI-LIVEVIEW, M-UI-SHELL
//   ROLE: RUNTIME
//   MAP_MODE: EXPORTS
// END_MODULE_CONTRACT
package com.yicamalt.ui.live

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.SurfaceTexture
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.view.OrientationEventListener
import android.view.Surface
import android.view.TextureView
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.StopCircle
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.delay
import timber.log.Timber
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

// START_MODULE_MAP
//   LiveViewScreen - live view of one camera: TextureView video, badge, sound / HD-SD / REC (D-06) / snapshot /
//     settings (CameraSettingsSheet) / fullscreen controls, PtzJoystickOverlay (PTZ cameras in live), REC indicator
//     chip + saved-recording chip in the badge overlay (D-07/D-08), retry / connect, zoom gestures, lifecycle binding,
//     archive panel / day dialog / fullscreen archive controls, onEditRtspSource repair affordance (13-05 D-11).
// END_MODULE_MAP

// START_CHANGE_SUMMARY
//   LAST_CHANGE: v0.7.0 - GSD plan 13-05 Task 1 (D-11/D-12): onEditRtspSource param (default {}), the event
//     collector handles LiveEvent.EditSourceRequested; talk button hidden for RTSP via ui.talkVisible gating in
//     the view model. PTZ overlay condition unchanged (rtsp ptzSupported=false). Snapshot/REC ride the shared
//     sinks untouched (D-13).
//   PREVIOUS: v0.6.0 - GSD plan 12-03 Task 2 (TB-01, TB-02): added Push-to-Talk mic button in BLOCK_OVERLAYS
//     with awaitEachGesture + DisposableEffect.onDispose cleanup, RECORD_AUDIO RequestPermission launcher, and
//     denied-permission banner with Retry / ACTION_APPLICATION_DETAILS_SETTINGS fallback.
//   PREVIOUS: v0.5.0 - GSD plan 11-03: wired PtzJoystickOverlay in BLOCK_OVERLAYS above BLOCK_GESTURES (gated on
//     ui.ptzSupported && ui.isLive && !archive.inArchive) and Settings IconButton opening CameraSettingsSheet (IR + LED).
//   PREV_CHANGE: v0.4.0 - GSD plan 08-04: REC in the live overlay (D-06/D-07/D-08). Task 1: a REC IconButton in the
//     existing controls row (sound / quality / REC / snapshot / fullscreen order), FiberManualRecord when idle and
//     StopCircle while ui.recActive (RecAccent red), onClick -> viewModel.toggleRecording() (no screen-side state);
//     the row's existing visibility shows it in portrait and fullscreen. Task 2: the REC indicator chip
//     (red dot + mm:ss / h:mm:ss duration over ui.recSeconds, D-05: always visible for the whole recording) and the
//     one-shot clickable «Запись сохранена» chip on LiveEvent.RecordingSaved, both in the badge overlay Column; tap
//     opens the MP4 in the system player (ACTION_VIEW + setDataAndType(uri, "video/mp4") +
//     FLAG_GRANT_READ_URI_PERMISSION, BLOCK_SAVED_OPEN); auto-hide after ~4 s (REC_SAVED_AUTOHIDE_MS; a platform
//     Toast is not reliably tappable on API 30+). REC_FAILED / REC_NOT_READY / REC_STORAGE stay plain Toasts. The
//     uri never appears in any log (T-8-08).
//   PREV_CHANGE: v0.3.0 - GSD plan 05-05: initialArchiveMs (default null keeps every call site): after open() the
//     same LaunchedEffect(deviceId, initialArchiveMs) calls LiveViewModel.openAt once per screen entry; the Toast
//     collector now starts first so the synchronous hidden-archive Toast is not lost. Log hasOpenAt only.
//   PREVIOUS: v0.2.0 - GSD plan 04-07: archive panel under the video (D-01), day dialog, overlay pause / «Живой»
//     in fullscreen (portrait keeps them in the panel only). TextureView slot, zoom, snapshot, fullscreen unchanged
//     and in the same composition position (panel added after the video Box). D-05 accepted state: after a
//     background auto-resume the archive is Paused(BACKGROUND), live plays under «Продолжить» / «Живой».
//   PREVIOUS: v0.1.0 - GSD plan 03-11: created. TextureView instead of SurfaceView (overlays over the picture,
//     graphicsLayer zoom, getBitmap snapshot; no z-order override needed).Portrait look: white Surface with black text (user
//     decision), black video box. Snapshot size = decoded ui.videoWidth x ui.videoHeight (TextureView size only as a
//     fallback); graphicsLayer zoom does not affect getBitmap, so the frame is full and unzoomed.
// END_CHANGE_SUMMARY

private val BadgeGood = Color(0xFF2E7D32)
private val BadgeWarn = Color(0xFFF9A825)
private val BadgeError = Color(0xFFC62828)
private val BadgeNeutral = Color(0xFF616161)
private val OverlayBg = Color(0x88000000)
private val RecAccent = Color(0xFFFF5252)
private val RecordingLabel: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss")
private const val NOW_TICK_MS = 30_000L
private const val REC_SAVED_AUTOHIDE_MS = 4_000L

private fun Context.findActivity(): Activity? {
    var c: Context? = this
    while (c is ContextWrapper) {
        if (c is Activity) return c
        c = c.baseContext
    }
    return null
}

private fun badgeColor(tone: BadgeTone): Color = when (tone) {
    BadgeTone.GOOD -> BadgeGood
    BadgeTone.WARN -> BadgeWarn
    BadgeTone.ERROR -> BadgeError
    BadgeTone.NEUTRAL -> BadgeNeutral
}

// START_CONTRACT: recDurationText
//   PURPOSE: REC duration text (D-07): mm:ss, switching to HH:mm:ss once the recording passes 1 h.
//   INPUTS: { seconds: Int - ui.recSeconds from the view model's 1 s TICK refresh loop }
//   OUTPUTS: { String - "mm:ss" below 1 h (e.g. 00:07), "HH:mm:ss" at 1 h and above (e.g. 01:02:05) }
//   SIDE_EFFECTS: none
//   LINKS: M-UI-LIVEVIEW, M-LIVE-RECORD
// END_CONTRACT: recDurationText
private fun recDurationText(seconds: Int): String {
    val h = seconds / 3_600
    val m = (seconds % 3_600) / 60
    val s = seconds % 60
    return if (h > 0) {
        String.format(Locale.ROOT, "%02d:%02d:%02d", h, m, s)
    } else {
        String.format(Locale.ROOT, "%02d:%02d", m, s)
    }
}

// START_CONTRACT: openSavedRecording
//   PURPOSE: Open a saved MP4 in the system player (D-08): ACTION_VIEW with a video/mp4 read grant.
//   INPUTS: { context: Context - app context; uri: Uri - the recording store's content uri, UI-only }
//   OUTPUTS: { Unit }
//   SIDE_EFFECTS: may start the system player activity; a start failure is a value-free log line - the uri is never
//     logged (T-8-08).
//   LINKS: M-MEDIA-RECORD (RecordingStore uri), LiveEvent.RecordingSaved, M-UI-LIVEVIEW
// END_CONTRACT: openSavedRecording
private fun openSavedRecording(context: Context, uri: Uri) {
    // START_BLOCK_SAVED_OPEN
    runCatching {
        context.startActivity(
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "video/mp4")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
        )
    }.onFailure {
        Timber.d("[LiveView][screen][BLOCK_SAVED_OPEN] result=player-start-failed")
    }
    // END_BLOCK_SAVED_OPEN
}

// START_CONTRACT: LiveViewScreen
//   PURPOSE: Show the live stream of one camera with all Phase 3 controls (D-04..D-10).
//   INPUTS: { deviceId: String - cloud uid, never shown or logged; title: String - camera name for the title row;
//     onClose: () -> Unit - leave the screen; initialArchiveMs: Long? - event time to open the SD archive at (EVT-04),
//     null for a plain open; plain remember state of the caller, never saved or logged; viewModel: LiveViewModel }
//   OUTPUTS: { Unit - composable }
//   SIDE_EFFECTS: LiveViewModel.open / onStop / onStart / closeScreen; activity requestedOrientation and system bars
//     (restored on dispose); Toasts; BLOCK_RENDER_VIDEO_SURFACE / BLOCK_FULLSCREEN / BLOCK_LIFECYCLE logs
//   LINKS: M-UI-LIVEVIEW, LiveViewModel, ZoomMath
// END_CONTRACT: LiveViewScreen
@Composable
fun LiveViewScreen(
    deviceId: String,
    title: String,
    onClose: () -> Unit,
    initialArchiveMs: Long? = null,
    // D-11 (13-05): host opens the AddRtspSourceDialog edit variant for this internal "rtsp:<id>" deviceId.
    onEditRtspSource: (String) -> Unit = {},
    viewModel: LiveViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val view = LocalView.current
    val activity = remember(context) { context.findActivity() }
    val ui by viewModel.ui.collectAsState()
    val archive by viewModel.archive.collectAsState()
    var settingsOpen by remember { mutableStateOf(false) }
    // UI-only display zone (the view model uses LiveEnvironment.zone()); wall clock for today's ruler centre.
    val zone = remember { ZoneId.systemDefault() }
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            nowMs = System.currentTimeMillis()
            delay(NOW_TICK_MS)
        }
    }

    // START_BLOCK_BIND_LIVE
    // The Toast / event collector is declared first so it subscribes before open / openAt can emit (the
    // hidden-archive Toast of openAt is emitted synchronously, events have no replay).
    var recSaved by remember { mutableStateOf<LiveEvent.RecordingSaved?>(null) }
    // START_BLOCK_SAVED_CHIP_STATE
    // D-08: one-shot saved-recording chip state, cleared on tap or after ~4 s (REC_SAVED_AUTOHIDE_MS).
    LaunchedEffect(viewModel) {
        viewModel.events.collect { e ->
            when (e) {
                is LiveEvent.Toast -> Toast.makeText(context, e.text, Toast.LENGTH_SHORT).show()
                is LiveEvent.RecordingSaved -> recSaved = e
                // D-11 (13-05): RTSP AuthFailed routes to the edit-source dialog (host-owned navigation).
                is LiveEvent.EditSourceRequested -> onEditRtspSource(e.deviceId)
            }
        }
    }
    LaunchedEffect(recSaved) {
        if (recSaved != null) {
            delay(REC_SAVED_AUTOHIDE_MS)
            recSaved = null
        }
    }
    // END_BLOCK_SAVED_CHIP_STATE
    // Once per screen entry: open, then the optional event -> SD jump (EVT-04).
    LaunchedEffect(deviceId, initialArchiveMs) {
        viewModel.open(deviceId, title)
        Timber.d("[LiveView][screen][BLOCK_BIND_LIVE] hasOpenAt=%b", initialArchiveMs != null)
        if (initialArchiveMs != null) viewModel.openAt(initialArchiveMs)
    }
    // END_BLOCK_BIND_LIVE

    // START_BLOCK_LIFECYCLE
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> {
                    Timber.d("[LiveView][lifecycle][BLOCK_LIFECYCLE] event=%s", "stop")
                    viewModel.onStop()
                }
                Lifecycle.Event.ON_START -> {
                    Timber.d("[LiveView][lifecycle][BLOCK_LIFECYCLE] event=%s", "start")
                    viewModel.onStart()
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    // END_BLOCK_LIFECYCLE

    // Screen state.
    var requestedFullscreen by remember { mutableStateOf(false) }
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val fullscreen = ZoomMath.isFullscreen(landscape, requestedFullscreen)
    var zoom by remember { mutableStateOf(Zoom()) }
    var controlsVisible by remember { mutableStateOf(true) }
    var boxSize by remember { mutableStateOf(IntSize.Zero) }
    val textureRef = remember { mutableStateOf<TextureView?>(null) }

    // START_BLOCK_FULLSCREEN
    // After a forced PORTRAIT exit, give the sensor back only once the phone is physically portrait (Pitfall 9).
    val portraitWaiter = remember(activity) {
        object : OrientationEventListener(context) {
            override fun onOrientationChanged(orientation: Int) {
                if (orientation == ORIENTATION_UNKNOWN) return
                if (orientation in 0..30 || orientation in 330..359) {
                    activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                    disable()
                }
            }
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            portraitWaiter.disable()
            viewModel.closeScreen()
            activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            activity?.window?.let { w ->
                WindowCompat.getInsetsController(w, view).show(WindowInsetsCompat.Type.systemBars())
            }
            Timber.d("[LiveView][lifecycle][BLOCK_LIFECYCLE] event=%s", "dispose")
        }
    }
    LaunchedEffect(fullscreen) {
        Timber.d(
            "[LiveView][render][BLOCK_FULLSCREEN] on=%b source=%s",
            fullscreen,
            if (requestedFullscreen) "button" else "rotation",
        )
        activity?.window?.let { w ->
            WindowCompat.getInsetsController(w, view).apply {
                systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                if (fullscreen) hide(WindowInsetsCompat.Type.systemBars()) else show(WindowInsetsCompat.Type.systemBars())
            }
        }
        zoom = Zoom()
        controlsVisible = true
    }
    LaunchedEffect(controlsVisible, fullscreen) {
        if (fullscreen && controlsVisible) {
            delay(ZoomMath.CONTROLS_AUTO_HIDE_MS)
            controlsVisible = false
        }
    }
    val enterFullscreen = {
        requestedFullscreen = true
        portraitWaiter.disable()
        activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
    }
    val exitFullscreen = {
        requestedFullscreen = false
        activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        if (portraitWaiter.canDetectOrientation()) {
            portraitWaiter.enable()
        } else {
            activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }
    BackHandler {
        if (fullscreen) exitFullscreen() else onClose()
    }
    // END_BLOCK_FULLSCREEN

    // START_BLOCK_SNAPSHOT_CAPTURE
    // Main thread (TextureView requirement). Decoded stream size from LiveViewUi; the TextureView size is a fallback.
    val capture = {
        val tv = textureRef.value
        val bmp = if (ui.videoRendering && tv != null && tv.isAvailable) {
            tv.getBitmap(ui.videoWidth ?: tv.width, ui.videoHeight ?: tv.height)
        } else {
            null
        }
        viewModel.saveSnapshot(bmp)
    }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            capture()
        } else {
            Toast.makeText(context, LiveViewTexts.SNAPSHOT_DENIED, Toast.LENGTH_SHORT).show()
        }
    }
    val onSnapshot = {
        val needsPermission = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) !=
            PackageManager.PERMISSION_GRANTED
        if (needsPermission) permissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE) else capture()
    }
    // END_BLOCK_SNAPSHOT_CAPTURE

    // START_BLOCK_TALK_PERMISSION
    val recordAudioLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        viewModel.onTalkPermissionResult(granted)
    }
    DisposableEffect(Unit) {
        onDispose { viewModel.stopTalk() }
    }
    // END_BLOCK_TALK_PERMISSION

    val fg = if (fullscreen) Color.White else Color.Black
    Surface(
        modifier = Modifier.fillMaxSize(),
        color = if (fullscreen) Color.Black else Color.White,
        contentColor = fg,
    ) {
        Column(
            modifier = if (fullscreen) Modifier.fillMaxSize() else Modifier.fillMaxSize().safeDrawingPadding(),
            verticalArrangement = Arrangement.spacedBy(if (fullscreen) 0.dp else 8.dp),
        ) {
            if (!fullscreen) {
                Text(
                    ui.title,
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 12.dp),
                )
            }
            // Stable slot: this Box (and the TextureView inside) stays at the same position in both modes (Pitfall 8).
            Box(
                modifier = (
                    if (fullscreen) Modifier.fillMaxSize() else Modifier.fillMaxWidth().aspectRatio(ui.videoAspect ?: (16f / 9f))
                    )
                    .background(Color.Black)
                    .clipToBounds()
                    .onSizeChanged { boxSize = it },
            ) {
                // START_BLOCK_RENDER_VIDEO_SURFACE
                AndroidView(
                    factory = { ctx ->
                        TextureView(ctx).apply {
                            surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                                override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) {
                                    Timber.d("[LiveView][render][BLOCK_RENDER_VIDEO_SURFACE] event=available w=%d h=%d", width, height)
                                    viewModel.attachSurface(Surface(st))
                                }
                                override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) = Unit
                                override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                                    Timber.d("[LiveView][render][BLOCK_RENDER_VIDEO_SURFACE] event=destroyed w=%d h=%d", width, height)
                                    viewModel.detachSurface()
                                    return true
                                }
                                override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
                            }
                            textureRef.value = this
                        }
                    },
                    update = { it.keepScreenOn = ui.videoRendering },
                    modifier = Modifier.fillMaxSize().graphicsLayer {
                        // Stopped / given-up session: hide the last decoded frame so it does not look like live video.
                        alpha = if (ui.showConnect || ui.showRetry) 0f else 1f
                        scaleX = zoom.scale
                        scaleY = zoom.scale
                        translationX = zoom.tx
                        translationY = zoom.ty
                    },
                )
                // END_BLOCK_RENDER_VIDEO_SURFACE

                // START_BLOCK_GESTURES
                val vw = ui.videoWidth
                val vh = ui.videoHeight
                Box(
                    Modifier
                        .matchParentSize()
                        .pointerInput(boxSize) {
                            detectTransformGestures { _, pan, zoomChange, _ ->
                                zoom = ZoomMath.applyGesture(
                                    zoom, zoomChange, pan.x, pan.y,
                                    boxSize.width.toFloat(), boxSize.height.toFloat(),
                                )
                            }
                        }
                        .pointerInput(boxSize, ui.videoWidth, ui.videoHeight) {
                            detectTapGestures(
                                onTap = { controlsVisible = !controlsVisible },
                                onDoubleTap = {
                                    val fill = if (vw != null && vh != null) {
                                        ZoomMath.fillScale(boxSize.width.toFloat(), boxSize.height.toFloat(), vw, vh)
                                    } else {
                                        1f
                                    }
                                    zoom = ZoomMath.doubleTap(zoom, fill)
                                },
                            )
                        },
                )
                // END_BLOCK_GESTURES

                // START_BLOCK_OVERLAYS
                Column(
                    modifier = Modifier.align(Alignment.TopStart).padding(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        ui.badge.text,
                        color = Color.White,
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier
                            .background(badgeColor(ui.badge.tone), RoundedCornerShape(12.dp))
                            .clickable { viewModel.toggleDebug() }
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                    if (ui.debugExpanded) {
                        Text(
                            ui.debugLine,
                            color = Color.White,
                            fontFamily = FontFamily.Monospace,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.background(OverlayBg).padding(4.dp),
                        )
                    }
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
                    // REC indicator (D-07): red dot + duration while ui.recActive, styled like the archive label
                    // chip; stays visible for the whole recording (D-05) in both orientations (same overlay layer).
                    if (ui.recActive) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            modifier = Modifier.background(OverlayBg, RoundedCornerShape(12.dp))
                                .padding(horizontal = 10.dp, vertical = 4.dp),
                        ) {
                            Box(modifier = Modifier.size(10.dp).background(RecAccent, CircleShape))
                            Text(
                                recDurationText(ui.recSeconds),
                                color = Color.White,
                                style = MaterialTheme.typography.labelMedium,
                            )
                        }
                    }
                    // D-08: saved-recording chip: a one-shot clickable overlay chip instead of a platform Toast
                    // (not reliably tappable on API 30+); tap opens the file (BLOCK_SAVED_OPEN) and clears the
                    // chip; otherwise the auto-hide LaunchedEffect (BLOCK_SAVED_CHIP_STATE) clears it after ~4 s.
                    recSaved?.let { saved ->
                        Text(
                            saved.text,
                            color = Color.White,
                            style = MaterialTheme.typography.labelMedium,
                            modifier = Modifier
                                .background(OverlayBg, RoundedCornerShape(12.dp))
                                .clickable {
                                    recSaved = null
                                    openSavedRecording(context, saved.uri)
                                }
                                .padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                    }
                }
                if (ui.showRetry) {
                    Button(onClick = { viewModel.retry() }, modifier = Modifier.align(Alignment.Center)) { Text("Повторить") }
                } else if (ui.showConnect) {
                    Button(onClick = { viewModel.connect() }, modifier = Modifier.align(Alignment.Center)) { Text("Подключить") }
                }
                if (ui.ptzSupported && ui.isLive && !archive.inArchive) {
                    PtzJoystickOverlay(
                        onDrag = viewModel::onPtzDrag,
                        onRelease = viewModel::onPtzRelease,
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(start = 12.dp, bottom = 56.dp),
                    )
                }
                if (ui.talkPermissionDenied) {
                    Surface(
                        color = OverlayBg,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .padding(top = 44.dp, start = 12.dp, end = 12.dp),
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                "Нужен доступ к микрофону для двусторонней связи",
                                color = Color.White,
                                style = MaterialTheme.typography.bodySmall,
                            )
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Button(
                                    onClick = {
                                        val hostActivity = context.findActivity()
                                        val canPrompt = hostActivity != null &&
                                            ActivityCompat.shouldShowRequestPermissionRationale(
                                                hostActivity,
                                                Manifest.permission.RECORD_AUDIO,
                                            )
                                        if (canPrompt) {
                                            recordAudioLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                        } else {
                                            val intent = Intent(
                                                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                                Uri.fromParts("package", context.packageName, null),
                                            )
                                            runCatching { context.startActivity(intent) }
                                        }
                                    },
                                ) {
                                    Text("Повторить")
                                }
                                TextButton(onClick = { viewModel.dismissTalkPermissionError() }) {
                                    Text("Закрыть", color = Color.White)
                                }
                            }
                        }
                    }
                }
                if (controlsVisible || !fullscreen) {
                    Row(
                        modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(OverlayBg)
                            .padding(horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.End,
                    ) {
                        if (ui.talkVisible) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                modifier = Modifier
                                    .background(
                                        if (ui.holdingTalk) RecAccent else Color(0x44FFFFFF),
                                        RoundedCornerShape(16.dp),
                                    )
                                    .pointerInput(ui.talkVisible) {
                                        awaitEachGesture {
                                            val down = awaitFirstDown(requireUnconsumed = false)
                                            down.consume()
                                            val granted = ContextCompat.checkSelfPermission(
                                                context,
                                                Manifest.permission.RECORD_AUDIO,
                                            ) == PackageManager.PERMISSION_GRANTED
                                            if (!granted) {
                                                recordAudioLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                                waitForUpOrCancellation()
                                            } else {
                                                viewModel.startTalk()
                                                try {
                                                    waitForUpOrCancellation()
                                                } finally {
                                                    viewModel.stopTalk()
                                                }
                                            }
                                        }
                                    }
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                            ) {
                                Icon(
                                    Icons.Filled.Mic,
                                    contentDescription = "Удерживайте для разговора",
                                    tint = Color.White,
                                    modifier = Modifier.size(18.dp),
                                )
                                if (ui.holdingTalk) {
                                    Text(
                                        "Говорите...",
                                        color = Color.White,
                                        style = MaterialTheme.typography.labelMedium,
                                    )
                                }
                            }
                        }
                        if (ui.soundVisible) {
                            IconButton(onClick = { viewModel.toggleMute() }) {
                                Icon(
                                    if (ui.muted) Icons.AutoMirrored.Filled.VolumeOff else Icons.AutoMirrored.Filled.VolumeUp,
                                    contentDescription = if (ui.muted) "Включить звук" else "Выключить звук",
                                    tint = Color.White,
                                )
                            }
                        }
                        if (ui.qualityVisible) {
                            TextButton(
                                onClick = { viewModel.toggleQuality() },
                                enabled = !ui.qualityPending,
                                colors = ButtonDefaults.textButtonColors(
                                    contentColor = Color.White,
                                    disabledContentColor = Color.Gray,
                                ),
                            ) { Text(ui.qualityLabel ?: "") }
                        }
                        // Archive playback controls in fullscreen (D-01); portrait has them in ArchivePanel.
                        if (fullscreen && archive.inArchive) {
                            IconButton(onClick = { viewModel.archiveTogglePause() }) {
                                Icon(
                                    if (archive.playing) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                                    contentDescription = archive.pauseLabel,
                                    tint = Color.White,
                                )
                            }
                            TextButton(onClick = viewModel::archiveGoLive) { Text(ArchiveTexts.LIVE, color = fg) }
                        }
                        // REC (D-06): one toggle call in both states, no screen-side state; this row's existing
                        // visibility (controlsVisible || !fullscreen) shows it in portrait and fullscreen alike.
                        IconButton(onClick = { viewModel.toggleRecording() }) {
                            if (ui.recActive) {
                                Icon(Icons.Filled.StopCircle, contentDescription = "Остановить запись", tint = RecAccent)
                            } else {
                                Icon(Icons.Filled.FiberManualRecord, contentDescription = "Запись", tint = Color.White)
                            }
                        }
                        IconButton(onClick = onSnapshot) {
                            Icon(Icons.Filled.PhotoCamera, contentDescription = "Снимок", tint = Color.White)
                        }
                        IconButton(onClick = { settingsOpen = true }) {
                            Icon(Icons.Filled.Settings, contentDescription = "Настройки камеры", tint = Color.White)
                        }
                        IconButton(onClick = { if (fullscreen) exitFullscreen() else enterFullscreen() }) {
                            Icon(
                                if (fullscreen) Icons.Filled.FullscreenExit else Icons.Filled.Fullscreen,
                                contentDescription = if (fullscreen) "Свернуть" else "На весь экран",
                                tint = Color.White,
                            )
                        }
                    }
                }
                // END_BLOCK_OVERLAYS
            }
            if (!fullscreen) {
                ArchivePanel(
                    archive, zone, nowMs,
                    onOpenDays = viewModel::archiveOpenDays,
                    onSeek = viewModel::archiveSeek,
                    onTogglePause = viewModel::archiveTogglePause,
                    onLive = viewModel::archiveGoLive,
                    onRetry = viewModel::archiveRetry,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                )
                ui.message?.let {
                    Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(horizontal = 12.dp))
                }
            }
        }
        if (archive.daysDialogOpen) {
            DayPickerDialog(
                archive,
                onSelect = {
                    viewModel.archiveSelectDay(it)
                    viewModel.archiveCloseDays()
                },
                onDismiss = viewModel::archiveCloseDays,
            )
        }
        if (settingsOpen) {
            CameraSettingsSheet(
                irMode = ui.irMode,
                statusLedEnabled = ui.statusLedEnabled,
                settingsBusy = ui.settingsBusy,
                onSelectIrMode = viewModel::setIrMode,
                onToggleLed = viewModel::setStatusLed,
                onDismiss = { settingsOpen = false },
            )
        }
    }
}
