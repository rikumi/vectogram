package com.vectogram.feature.chat

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Pure Kotlin Telegram-style swipe-back completion decision combining release position and velocity.
 *
 * - An explicit fast leftward flick cancels swipe-back even past the midpoint.
 * - A fast rightward fling completes swipe-back with minimal drag travel.
 * - A moderate drag + velocity projection or dragging past 35% of screen width completes swipe-back.
 */
fun shouldCompleteSwipeBack(
    offsetX: Float,
    velocityX: Float,
    containerWidthPx: Float,
    densityDpToPx: Float,
): Boolean {
    if (containerWidthPx <= 0f || offsetX <= 0f) return false
    val minDistanceForFlingPx = 24f * densityDpToPx
    val flingThresholdPxPerSec = 360f * densityDpToPx
    val cancelFlingThresholdPxPerSec = -420f * densityDpToPx

    if (velocityX <= cancelFlingThresholdPxPerSec) return false
    if (velocityX >= flingThresholdPxPerSec && offsetX >= minDistanceForFlingPx) return true
    if (offsetX >= containerWidthPx * 0.35f) return true

    val projectedX = offsetX + velocityX * 0.18f
    return projectedX >= containerWidthPx * 0.45f && offsetX >= minDistanceForFlingPx
}

/**
 * Full-area interactive swipe-right-to-go-back container matching Telegram Android's behavior:
 * - Can start anywhere horizontally across the chat screen (not restricted to the screen edge).
 * - Coexists cleanly with vertical scrolling and leftward swipe-to-reply (only captures unconsumed
 *   predominantly rightward horizontal gestures).
 * - Animates smoothly on release using combined velocity + position threshold before invoking [onSwipeBack].
 */
@Composable
fun InteractiveSwipeBackContainer(
    enabled: Boolean,
    onSwipeBack: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val currentOnSwipeBack by rememberUpdatedState(onSwipeBack)

    var containerWidthPx by remember { mutableFloatStateOf(0f) }
    val offsetX = remember { Animatable(0f) }

    val progress = if (containerWidthPx > 0f) {
        (offsetX.value / containerWidthPx).coerceIn(0f, 1f)
    } else {
        0f
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .onSizeChanged { size ->
                if (size.width > 0) {
                    containerWidthPx = size.width.toFloat()
                }
            }
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                val touchSlop = viewConfiguration.touchSlop
                val densityPx = density.density

                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val pointerId = down.id
                    val velocityTracker = VelocityTracker()
                    velocityTracker.addPosition(down.uptimeMillis, down.position)

                    var totalDx = 0f
                    var totalDy = 0f
                    var lockedRightSwipe = false
                    var finished = false

                    while (!finished) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == pointerId } ?: break

                        if (!change.pressed) {
                            finished = true
                            break
                        }

                        if (!lockedRightSwipe) {
                            // If a child already consumed this pointer (e.g. leftward SwipeToReply
                            // or horizontal code block scroll), yield completely.
                            if (change.isConsumed) {
                                finished = true
                                break
                            }

                            val delta = change.positionChange()
                            totalDx += delta.x
                            totalDy += delta.y

                            if (abs(totalDy) > touchSlop && abs(totalDy) >= abs(totalDx)) {
                                // Vertical scroll intent -> yield to InfiniteChatViewport
                                finished = true
                                break
                            }
                            if (totalDx < -touchSlop && abs(totalDx) > abs(totalDy)) {
                                // Leftward swipe intent -> yield to SwipeToReplyRow
                                finished = true
                                break
                            }
                            if (totalDx > touchSlop && totalDx > abs(totalDy) * 1.15f) {
                                lockedRightSwipe = true
                                change.consume()
                                velocityTracker.addPosition(change.uptimeMillis, change.position)
                                val width = containerWidthPx.coerceAtLeast(1f)
                                val initial = (totalDx - touchSlop).coerceIn(0f, width)
                                scope.launch { offsetX.snapTo(initial) }
                            }
                        } else {
                            val delta = change.positionChange()
                            change.consume()
                            velocityTracker.addPosition(change.uptimeMillis, change.position)
                            val width = containerWidthPx.coerceAtLeast(1f)
                            val next = (offsetX.value + delta.x).coerceIn(0f, width)
                            scope.launch { offsetX.snapTo(next) }
                        }
                    }

                    if (lockedRightSwipe) {
                        val width = containerWidthPx.coerceAtLeast(1f)
                        val releaseVelocityX = runCatching { velocityTracker.calculateVelocity().x }.getOrDefault(0f)
                        val shouldGoBack = shouldCompleteSwipeBack(
                            offsetX = offsetX.value,
                            velocityX = releaseVelocityX,
                            containerWidthPx = width,
                            densityDpToPx = densityPx,
                        )
                        if (shouldGoBack) {
                            val remainingFraction = ((width - offsetX.value) / width).coerceIn(0.05f, 1f)
                            val speedFactor = (abs(releaseVelocityX) / (1200f * densityPx)).coerceIn(0f, 1f)
                            val durationMs = (220f * remainingFraction * (1f - 0.45f * speedFactor))
                                .roundToInt()
                                .coerceIn(90, 230)
                            scope.launch {
                                offsetX.animateTo(
                                    targetValue = width,
                                    animationSpec = tween(
                                        durationMillis = durationMs,
                                        easing = FastOutLinearInEasing,
                                    ),
                                )
                                currentOnSwipeBack()
                            }
                        } else {
                            scope.launch {
                                offsetX.animateTo(
                                    targetValue = 0f,
                                    animationSpec = spring(
                                        dampingRatio = Spring.DampingRatioNoBouncy,
                                        stiffness = Spring.StiffnessMediumLow,
                                    ),
                                )
                            }
                        }
                    }
                }
            },
    ) {
        // Subtle Telegram-style scrim behind the sliding chat screen
        if (progress > 0.001f) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.28f * (1f - progress))),
            )
        }

        // Translating chat content + soft left-edge drop shadow
        Box(
            modifier = Modifier
                .fillMaxSize()
                .offset { IntOffset(offsetX.value.roundToInt(), 0) },
        ) {
            content()

            if (progress > 0.001f) {
                Box(
                    modifier = Modifier
                        .offset(x = (-14).dp)
                        .width(14.dp)
                        .fillMaxHeight()
                        .background(
                            Brush.horizontalGradient(
                                colors = listOf(
                                    Color.Transparent,
                                    Color.Black.copy(alpha = 0.16f * (1f - progress)),
                                ),
                            ),
                        ),
                )
            }
        }
    }
}
