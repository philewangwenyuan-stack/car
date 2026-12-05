package com.sinelynx.bricktransporter.feature.common.component

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.sinelynx.bricktransporter.feature.common.R
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.round
import kotlin.math.roundToInt

enum class DirectionCommand {
    Up, Down, Left, Right, Stop
}

data class JoystickPosition(
    val xPx: Float,
    val yPx: Float,
    val normalizedX: Float,
    val normalizedY: Float,
    val distanceRatio: Float,
    val isLocked: Boolean = false
)

@Composable
fun VirtualDirectionPad(
    modifier: Modifier = Modifier,
    size: Dp = 220.dp,
    onCommandStart: (DirectionCommand) -> Unit = {},
    onCommandEnd: (DirectionCommand) -> Unit = {},
    onPositionChanged: (JoystickPosition) -> Unit = {},
    allowBoundaryLock: Boolean = true,
) {
    val density = LocalDensity.current
    val thumbSize = 56.dp
    val sizePx = with(density) { size.toPx() }
    val thumbSizePx = with(density) { thumbSize.toPx() }
    val maxThumbDistancePx = (sizePx - thumbSizePx) / 2f
    val deadZonePx = with(density) { 8.dp.toPx() }
    val boundaryTolerancePx = with(density) { 1.dp.toPx() }
    var thumbOffset by remember { mutableStateOf(Offset.Zero) }
    var activeCommand by remember { mutableStateOf(DirectionCommand.Stop) }
    var isLocked by remember { mutableStateOf(false) }
    var lastEmittedState by remember { mutableStateOf<Triple<Float, Float, Boolean>?>(null) }

    fun resolveDirection(offset: Offset): DirectionCommand {
        val distance = hypot(offset.x, offset.y)
        if (distance <= deadZonePx) return DirectionCommand.Stop
        return if (abs(offset.x) > abs(offset.y)) {
            if (offset.x > 0f) DirectionCommand.Right else DirectionCommand.Left
        } else {
            if (offset.y > 0f) DirectionCommand.Down else DirectionCommand.Up
        }
    }

    fun updateDirection(newDirection: DirectionCommand) {
        if (newDirection == activeCommand) return
        onCommandEnd(activeCommand)
        activeCommand = newDirection
        onCommandStart(newDirection)
    }

    fun emitPosition(offset: Offset, force: Boolean = false) {
        val normalizedX = roundTo2Decimals((offset.x / maxThumbDistancePx).coerceIn(-1f, 1f))
        val normalizedY = roundTo2Decimals((offset.y / maxThumbDistancePx).coerceIn(-1f, 1f))
        val emittedState = Triple(normalizedX, normalizedY, isLocked)
        if (!force && emittedState == lastEmittedState) return

        lastEmittedState = emittedState
        val distanceRatio = (hypot(offset.x, offset.y) / maxThumbDistancePx).coerceIn(0f, 1f)
        onPositionChanged(
            JoystickPosition(
                xPx = offset.x,
                yPx = offset.y,
                normalizedX = normalizedX,
                normalizedY = normalizedY,
                distanceRatio = distanceRatio,
                isLocked = isLocked
            )
        )
    }

    Box(modifier = modifier.size(size), contentAlignment = Alignment.Center) {
        Box(
            modifier = Modifier
                .matchParentSize()
                .shadow(
                    elevation = 12.dp,
                    shape = CircleShape,
                    spotColor = Color(0x22000000),
                    ambientColor = Color(0x22000000)
                )
                .background(Color(0xFFF6F8FB), CircleShape)
                .border(1.dp, Color.White, CircleShape)
                .pointerInput(maxThumbDistancePx, boundaryTolerancePx, allowBoundaryLock) {
                    coroutineScope {
                        awaitEachGesture {
                            var boundaryLockJob: Job? = null

                            fun cancelBoundaryLockCountdown() {
                                boundaryLockJob?.cancel()
                                boundaryLockJob = null
                            }

                            fun updateThumb(pointer: Offset) {
                                if (isLocked) return
                                val center = Offset(size.toPx() / 2f, size.toPx() / 2f)
                                val requested = pointer - center
                                val distance = hypot(requested.x, requested.y)
                                thumbOffset = if (distance <= maxThumbDistancePx) {
                                    requested
                                } else {
                                    val ratio = maxThumbDistancePx / max(distance, 0.0001f)
                                    Offset(requested.x * ratio, requested.y * ratio)
                                }
                                updateDirection(resolveDirection(thumbOffset))
                                emitPosition(thumbOffset)

                                val isAtBoundary =
                                    hypot(thumbOffset.x, thumbOffset.y) >=
                                        maxThumbDistancePx - boundaryTolerancePx
                                if (allowBoundaryLock && isAtBoundary && boundaryLockJob == null) {
                                    boundaryLockJob = launch {
                                        delay(BOUNDARY_LOCK_DURATION_MS)
                                        isLocked = true
                                        emitPosition(thumbOffset, force = true)
                                    }
                                } else if (!isAtBoundary) {
                                    cancelBoundaryLockCountdown()
                                }
                            }

                            val down = awaitFirstDown(requireUnconsumed = false)
                            if (isLocked) {
                                isLocked = false
                                lastEmittedState = null
                            }
                            updateThumb(down.position)
                            down.consume()

                            var pointerChange = down
                            while (pointerChange.pressed) {
                                val event = awaitPointerEvent()
                                pointerChange = event.changes
                                    .firstOrNull { it.id == down.id }
                                    ?: break
                                if (pointerChange.pressed) {
                                    updateThumb(pointerChange.position)
                                }
                                pointerChange.consume()
                            }

                            cancelBoundaryLockCountdown()
                            if (!isLocked) {
                                val previousState = lastEmittedState
                                thumbOffset = Offset.Zero
                                updateDirection(DirectionCommand.Stop)
                                val wasMovingOrLocked = previousState != null &&
                                    (previousState.first != 0f || previousState.second != 0f || previousState.third)
                                if (wasMovingOrLocked) {
                                    emitPosition(thumbOffset, force = true)
                                }
                            }
                        }
                    }
                }
        )
        Box(
            modifier = Modifier
                .size(thumbSize)
                .offset {
                    IntOffset(
                        x = thumbOffset.x.roundToInt(),
                        y = thumbOffset.y.roundToInt()
                    )
                }
                .shadow(
                    elevation = 8.dp,
                    shape = CircleShape,
                    spotColor = Color(0x1A000000),
                    ambientColor = Color(0x1A000000)
                )
        ) {
            Image(
                painter = painterResource(id = R.drawable.ic_virtual_control),
                contentDescription = "方向摇杆"
            )
        }
    }

    LaunchedEffect(Unit) {
        onCommandStart(DirectionCommand.Stop)
    }
    LaunchedEffect(activeCommand) {
        if (activeCommand == DirectionCommand.Stop) {
            onCommandEnd(DirectionCommand.Stop)
        }
    }
}

private fun roundTo2Decimals(value: Float): Float {
    return round(value * 100f) / 100f
}

private const val BOUNDARY_LOCK_DURATION_MS = 2_000L
