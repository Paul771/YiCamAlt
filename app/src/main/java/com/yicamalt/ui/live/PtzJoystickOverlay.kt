// FILE: PtzJoystickOverlay.kt
// VERSION: 0.1.0
// START_MODULE_CONTRACT
//   PURPOSE: Compose tap-hold-move PTZ joystick overlay (M-UI-LIVEVIEW) that maps drag vectors to [-1, 1] and
//     guarantees onRelease() on pointer up, cancel, and composition dispose.
//   SCOPE: circular touch pad rendered above BLOCK_GESTURES; consumes pointer events so ZoomMath never pans/zooms
//     during PTZ drag; invokes onDrag(dx, dy) and onRelease() with zero device identifiers.
//   DEPENDS: none (pure Compose UI + callbacks)
//   LINKS: M-UI-LIVEVIEW, V-M-UI-LIVEVIEW, T-11-08
//   ROLE: RUNTIME
//   MAP_MODE: EXPORTS
// END_MODULE_CONTRACT
package com.yicamalt.ui.live

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.math.hypot
import kotlin.math.roundToInt

// START_MODULE_MAP
//   PtzJoystickOverlay - circular tap-hold-move PTZ joystick overlay with guaranteed release/cancel/dispose stop.
// END_MODULE_MAP

// START_CHANGE_SUMMARY
//   LAST_CHANGE: v0.1.0 - GSD plan 11-03: created PtzJoystickOverlay with awaitEachGesture consumption and
//     DisposableEffect onRelease safety (T-11-08).
// END_CHANGE_SUMMARY

private val PadBackground = Color(0x66000000)
private val PadBorder = Color(0x66FFFFFF)
private val KnobColor = Color(0xDDFFFFFF)

// START_CONTRACT: PtzJoystickOverlay
//   PURPOSE: Render a circular PTZ joystick that emits normalized (dx, dy) in [-1f, 1f] and guarantees onRelease().
//   INPUTS: { onDrag: (Float, Float) -> Unit, onRelease: () -> Unit, modifier: Modifier, size: Dp }
//   OUTPUTS: { Unit }
//   SIDE_EFFECTS: consumes pointer gestures; invokes onRelease() on pointer up/cancel and DisposableEffect dispose
//   LINKS: LiveViewScreen, LiveViewModel.onPtzDrag, LiveViewModel.onPtzRelease, T-11-08
// END_CONTRACT: PtzJoystickOverlay
@Composable
fun PtzJoystickOverlay(
    onDrag: (dx: Float, dy: Float) -> Unit,
    onRelease: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 112.dp,
) {
    val currentOnDrag by rememberUpdatedState(onDrag)
    val currentOnRelease by rememberUpdatedState(onRelease)
    val density = LocalDensity.current
    val padSizePx = with(density) { size.toPx() }
    val knobSize = 40.dp
    val knobRadiusPx = with(density) { (knobSize / 2).toPx() }
    val maxRadiusPx = (padSizePx / 2f - knobRadiusPx).coerceAtLeast(1f)
    val center = Offset(padSizePx / 2f, padSizePx / 2f)

    var knobOffset by remember { mutableStateOf(Offset.Zero) }

    // START_BLOCK_PTZ_JOYSTICK_DISPOSE
    DisposableEffect(Unit) {
        onDispose {
            knobOffset = Offset.Zero
            currentOnRelease()
        }
    }
    // END_BLOCK_PTZ_JOYSTICK_DISPOSE

    // START_BLOCK_PTZ_JOYSTICK_GESTURE
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(size)
            .background(PadBackground, CircleShape)
            .border(1.dp, PadBorder, CircleShape)
            .pointerInput(padSizePx, maxRadiusPx) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    down.consume()
                    try {
                        val initialDelta = clampToCircle(down.position - center, maxRadiusPx)
                        knobOffset = initialDelta
                        currentOnDrag(
                            (initialDelta.x / maxRadiusPx).coerceIn(-1f, 1f),
                            (initialDelta.y / maxRadiusPx).coerceIn(-1f, 1f),
                        )
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id }
                                ?: event.changes.firstOrNull()
                                ?: break
                            if (!change.pressed) {
                                change.consume()
                                break
                            }
                            change.consume()
                            val delta = clampToCircle(change.position - center, maxRadiusPx)
                            knobOffset = delta
                            currentOnDrag(
                                (delta.x / maxRadiusPx).coerceIn(-1f, 1f),
                                (delta.y / maxRadiusPx).coerceIn(-1f, 1f),
                            )
                        }
                    } finally {
                        knobOffset = Offset.Zero
                        currentOnRelease()
                    }
                }
            },
    ) {
        Box(
            modifier = Modifier
                .offset { IntOffset(knobOffset.x.roundToInt(), knobOffset.y.roundToInt()) }
                .size(knobSize)
                .background(KnobColor, CircleShape),
        )
    }
    // END_BLOCK_PTZ_JOYSTICK_GESTURE
}

private fun clampToCircle(delta: Offset, maxRadius: Float): Offset {
    val dist = hypot(delta.x, delta.y)
    return if (dist <= maxRadius || dist <= 0f) {
        delta
    } else {
        val scale = maxRadius / dist
        Offset(delta.x * scale, delta.y * scale)
    }
}
