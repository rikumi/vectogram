package com.vectogram.core.design

import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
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
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Registry tracking root-coordinate exclusion rectangles (e.g. sliders, horizontal code blocks)
 * where pointer-down gestures must NEVER initiate interactive swipe-back navigation.
 */
class SwipeBackExclusionRegistry {
    private val zones = ConcurrentHashMap<Any, Rect>()

    fun register(token: Any, rectInRoot: Rect) {
        zones[token] = rectInRoot
    }

    fun unregister(token: Any) {
        zones.remove(token)
    }

    fun isPointExcluded(pointInRoot: Offset): Boolean {
        for (rect in zones.values) {
            if (rect.contains(pointInRoot)) return true
        }
        return false
    }
}

/**
 * Reference-counted blocker allowing modals/overlays (e.g. context menus, image lightbox, video player)
 * to temporarily disable swipe-back & predictive back while open.
 */
@Stable
class SwipeBackBlockerRegistry {
    private val activeBlockers = LinkedHashSet<Any>()
    var blockerCount by mutableIntStateOf(0)
        private set

    val isBlocked: Boolean get() = blockerCount > 0

    fun setBlocked(token: Any, blocked: Boolean) {
        val changed = if (blocked) activeBlockers.add(token) else activeBlockers.remove(token)
        if (changed) {
            blockerCount = activeBlockers.size
        }
    }
}

val LocalSwipeBackExclusionRegistry = compositionLocalOf<SwipeBackExclusionRegistry?> { null }
val LocalSwipeBackBlockerRegistry = compositionLocalOf<SwipeBackBlockerRegistry?> { null }

/**
 * Marks a composable region (such as a [androidx.compose.material3.Slider] setting item or a
 * horizontally scrollable code block) as excluded from initiating interactive swipe-back gestures.
 */
fun Modifier.excludeFromSwipeBack(): Modifier = composed {
    val registry = LocalSwipeBackExclusionRegistry.current
    if (registry == null) {
        this
    } else {
        val token = remember { Any() }
        DisposableEffect(registry, token) {
            onDispose { registry.unregister(token) }
        }
        this.onGloballyPositioned { coords ->
            if (coords.isAttached) {
                registry.register(token, coords.boundsInRoot())
            }
        }
    }
}

/**
 * Temporarily disables interactive swipe-back & predictive back while [blocked] is true.
 */
@Composable
fun SwipeBackBlockerEffect(blocked: Boolean) {
    val registry = LocalSwipeBackBlockerRegistry.current ?: return
    val token = remember { Any() }
    LaunchedEffect(registry, token, blocked) {
        registry.setBlocked(token, blocked)
    }
    DisposableEffect(registry, token) {
        onDispose { registry.setBlocked(token, false) }
    }
}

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
 * Computes the Telegram-style parallax X translation for the screen behind the currently sliding page.
 * At `progress == 0f` (top page fully covering), behind page rests at `-25%` width;
 * at `progress == 1f` (top page slid off to the right), behind page arrives seamlessly at `0f`.
 */
fun computeBehindParallaxOffsetPx(progress: Float, containerWidthPx: Float): Float {
    val clamped = progress.coerceIn(0f, 1f)
    return -containerWidthPx * 0.25f * (1f - clamped)
}

/**
 * Entry in [TelegramBackStack]. Each pushed entry gets a unique [id] so SaveableStateHolder
 * and Compose `key(entry.id)` keep underlying screens alive with zero flicker on pop.
 */
data class SlideNavEntry<T>(
    val id: Long,
    val route: T,
)

@Stable
class TelegramBackStack<T>(
    initialRoute: T,
    private val scope: CoroutineScope,
) {
    private var nextId = 1L
    val entries = mutableStateListOf(SlideNavEntry(id = nextId++, route = initialRoute))

    internal val topOffsetPx = Animatable(0f)
    internal var containerWidthPx by mutableFloatStateOf(0f)
    internal var isProgrammaticAnimating by mutableStateOf(false)

    val canPop: Boolean get() = entries.size > 1

    fun push(route: T) {
        if (isProgrammaticAnimating) return
        val width = containerWidthPx
        entries.add(SlideNavEntry(id = nextId++, route = route))
        if (width > 0f) {
            isProgrammaticAnimating = true
            scope.launch {
                try {
                    topOffsetPx.snapTo(width)
                    topOffsetPx.animateTo(
                        targetValue = 0f,
                        animationSpec = tween(durationMillis = 250, easing = FastOutSlowInEasing),
                    )
                } finally {
                    isProgrammaticAnimating = false
                }
            }
        } else {
            scope.launch { topOffsetPx.snapTo(0f) }
        }
    }

    /**
     * Replaces everything above the root with [route], sliding [route] in from the right.
     */
    fun pushReplacingAboveRoot(route: T) {
        if (isProgrammaticAnimating) return
        val width = containerWidthPx
        while (entries.size > 1) {
            entries.removeAt(entries.lastIndex)
        }
        entries.add(SlideNavEntry(id = nextId++, route = route))
        if (width > 0f) {
            isProgrammaticAnimating = true
            scope.launch {
                try {
                    topOffsetPx.snapTo(width)
                    topOffsetPx.animateTo(
                        targetValue = 0f,
                        animationSpec = tween(durationMillis = 250, easing = FastOutSlowInEasing),
                    )
                } finally {
                    isProgrammaticAnimating = false
                }
            }
        } else {
            scope.launch { topOffsetPx.snapTo(0f) }
        }
    }

    fun pop() {
        if (entries.size <= 1 || isProgrammaticAnimating) return
        val width = containerWidthPx
        if (width <= 0f) {
            entries.removeAt(entries.lastIndex)
            return
        }
        isProgrammaticAnimating = true
        scope.launch {
            try {
                topOffsetPx.animateTo(
                    targetValue = width,
                    animationSpec = tween(durationMillis = 230, easing = FastOutSlowInEasing),
                )
                popImmediate()
            } finally {
                isProgrammaticAnimating = false
            }
        }
    }

    fun popToRoot() {
        if (entries.size <= 1 || isProgrammaticAnimating) return
        val width = containerWidthPx
        if (width <= 0f) {
            while (entries.size > 1) entries.removeAt(entries.lastIndex)
            return
        }
        // Collapse intermediate entries behind the top page so the root becomes visible immediately during exit
        while (entries.size > 2) {
            entries.removeAt(entries.lastIndex - 1)
        }
        pop()
    }

    internal suspend fun popImmediate() {
        if (entries.size > 1) {
            entries.removeAt(entries.lastIndex)
        }
        topOffsetPx.snapTo(0f)
    }
}

@Composable
fun <T> rememberTelegramBackStack(initialRoute: T): TelegramBackStack<T> {
    val scope = rememberCoroutineScope()
    return remember(initialRoute) {
        TelegramBackStack(initialRoute = initialRoute, scope = scope)
    }
}

/**
 * Dual-layer Telegram-style navigation host supporting:
 * 1. **Right-slide push / pop transitions** on every screen change.
 * 2. **Live underlying screen visibility**: renders both the top screen and the screen directly
 *    behind it with smooth `-25% -> 0%` parallax, dimming scrim, and left-edge drop shadow.
 * 3. **Anywhere interactive swipe-back**: drag right from anywhere (except [Modifier.excludeFromSwipeBack]
 *    regions like settings sliders or horizontal code blocks) with velocity + position release decision.
 * 4. **Android 14–16 Predictive Back (`PredictiveBackHandler`)**: drives the exact same translation,
 *    parallax, and scrim animation as interactive swipe-back for 100% consistent feel.
 */
@Composable
fun <T> TelegramSlideNavigationHost(
    backStack: TelegramBackStack<T>,
    modifier: Modifier = Modifier,
    content: @Composable (route: T) -> Unit,
) {
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val dismissKeyboardState = rememberUpdatedState {
        keyboardController?.hide()
        focusManager.clearFocus(force = true)
    }
    val saveableStateHolder = rememberSaveableStateHolder()
    val exclusionRegistry = remember { SwipeBackExclusionRegistry() }
    val blockerRegistry = remember { SwipeBackBlockerRegistry() }

    var containerRootOrigin by remember { mutableStateOf(Offset.Zero) }
    var isPredictiveBackActive by remember { mutableStateOf(false) }

    val entries = backStack.entries
    val topEntry = entries.last()
    val behindEntry = if (entries.size >= 2) entries[entries.lastIndex - 1] else null
    val canSwipeBack = behindEntry != null && !blockerRegistry.isBlocked && !backStack.isProgrammaticAnimating

    // Android 14 / 15 / 16 Predictive Back Gesture: uses the EXACT same animation as swipe-back!
    PredictiveBackHandler(enabled = behindEntry != null && !blockerRegistry.isBlocked) { progressFlow ->
        dismissKeyboardState.value()
        isPredictiveBackActive = true
        val width = backStack.containerWidthPx.coerceAtLeast(1f)
        try {
            progressFlow.collect { backEvent ->
                val targetX = (width * backEvent.progress).coerceIn(0f, width)
                backStack.topOffsetPx.snapTo(targetX)
            }
            // User committed predictive back -> finish sliding right off-screen then pop seamlessly
            val remainingFraction = ((width - backStack.topOffsetPx.value) / width).coerceIn(0.05f, 1f)
            val durationMs = (210f * remainingFraction).roundToInt().coerceIn(85, 210)
            backStack.topOffsetPx.animateTo(
                targetValue = width,
                animationSpec = tween(durationMillis = durationMs, easing = FastOutLinearInEasing),
            )
            backStack.popImmediate()
        } catch (ce: CancellationException) {
            // User cancelled predictive back -> spring smoothly back to 0
            backStack.topOffsetPx.animateTo(
                targetValue = 0f,
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioNoBouncy,
                    stiffness = Spring.StiffnessMediumLow,
                ),
            )
            throw ce
        } finally {
            isPredictiveBackActive = false
        }
    }

    val widthPx = backStack.containerWidthPx
    val currentOffset = backStack.topOffsetPx.value
    val progress = if (widthPx > 0f) (currentOffset / widthPx).coerceIn(0f, 1f) else 0f
    val isMoving = behindEntry != null && currentOffset > 0.5f

    CompositionLocalProvider(
        LocalSwipeBackExclusionRegistry provides exclusionRegistry,
        LocalSwipeBackBlockerRegistry provides blockerRegistry,
    ) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .onSizeChanged { size ->
                    if (size.width > 0) {
                        backStack.containerWidthPx = size.width.toFloat()
                    }
                }
                .onGloballyPositioned { coords ->
                    if (coords.isAttached) {
                        containerRootOrigin = coords.positionInRoot()
                    }
                }
                .pointerInput(canSwipeBack, isPredictiveBackActive) {
                    if (!canSwipeBack || isPredictiveBackActive) return@pointerInput
                    val touchSlop = viewConfiguration.touchSlop
                    val densityPx = density.density

                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val downInRoot = containerRootOrigin + down.position
                        if (exclusionRegistry.isPointExcluded(downInRoot)) {
                            return@awaitEachGesture
                        }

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
                                if (change.isConsumed) {
                                    finished = true
                                    break
                                }

                                val delta = change.positionChange()
                                totalDx += delta.x
                                totalDy += delta.y

                                if (abs(totalDy) > touchSlop && abs(totalDy) >= abs(totalDx)) {
                                    finished = true
                                    break
                                }
                                if (totalDx < -touchSlop && abs(totalDx) > abs(totalDy)) {
                                    finished = true
                                    break
                                }
                                if (totalDx > touchSlop && totalDx > abs(totalDy) * 1.15f) {
                                    lockedRightSwipe = true
                                    dismissKeyboardState.value()
                                    change.consume()
                                    velocityTracker.addPosition(change.uptimeMillis, change.position)
                                    val w = backStack.containerWidthPx.coerceAtLeast(1f)
                                    val initial = (totalDx - touchSlop).coerceIn(0f, w)
                                    scope.launch { backStack.topOffsetPx.snapTo(initial) }
                                }
                            } else {
                                val delta = change.positionChange()
                                change.consume()
                                velocityTracker.addPosition(change.uptimeMillis, change.position)
                                val w = backStack.containerWidthPx.coerceAtLeast(1f)
                                val next = (backStack.topOffsetPx.value + delta.x).coerceIn(0f, w)
                                scope.launch { backStack.topOffsetPx.snapTo(next) }
                            }
                        }

                        if (lockedRightSwipe) {
                            val w = backStack.containerWidthPx.coerceAtLeast(1f)
                            val releaseVelocityX = runCatching { velocityTracker.calculateVelocity().x }.getOrDefault(0f)
                            val shouldGoBack = shouldCompleteSwipeBack(
                                offsetX = backStack.topOffsetPx.value,
                                velocityX = releaseVelocityX,
                                containerWidthPx = w,
                                densityDpToPx = densityPx,
                            )
                            if (shouldGoBack) {
                                val remainingFraction = ((w - backStack.topOffsetPx.value) / w).coerceIn(0.05f, 1f)
                                val speedFactor = (abs(releaseVelocityX) / (1200f * densityPx)).coerceIn(0f, 1f)
                                val durationMs = (220f * remainingFraction * (1f - 0.45f * speedFactor))
                                    .roundToInt()
                                    .coerceIn(90, 230)
                                scope.launch {
                                    backStack.isProgrammaticAnimating = true
                                    try {
                                        backStack.topOffsetPx.animateTo(
                                            targetValue = w,
                                            animationSpec = tween(
                                                durationMillis = durationMs,
                                                easing = FastOutLinearInEasing,
                                            ),
                                        )
                                        backStack.popImmediate()
                                    } finally {
                                        backStack.isProgrammaticAnimating = false
                                    }
                                }
                            } else {
                                scope.launch {
                                    backStack.topOffsetPx.animateTo(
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
            // 1. Underlying screen (kept live so it is immediately visible at frame 0 of swipe-back,
            //    with null exclusion/blocker locals so its controls never interfere with the top screen!)
            if (behindEntry != null) {
                key(behindEntry.id) {
                    CompositionLocalProvider(
                        LocalSwipeBackExclusionRegistry provides null,
                        LocalSwipeBackBlockerRegistry provides null,
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .graphicsLayer {
                                    translationX = if (isMoving && widthPx > 0f) {
                                        computeBehindParallaxOffsetPx(progress, widthPx)
                                    } else {
                                        0f
                                    }
                                },
                        ) {
                            saveableStateHolder.SaveableStateProvider(key = behindEntry.id) {
                                content(behindEntry.route)
                            }

                            // Soft dimming scrim over behind screen fading out as top screen slides away
                            if (isMoving) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .background(Color.Black.copy(alpha = 0.28f * (1f - progress))),
                                )
                            }
                        }
                    }
                }
            }

            // 2. Active top screen translating horizontally with soft left-edge drop shadow
            key(topEntry.id) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .offset {
                            IntOffset(
                                x = if (behindEntry != null) backStack.topOffsetPx.value.roundToInt() else 0,
                                y = 0,
                            )
                        },
                ) {
                    saveableStateHolder.SaveableStateProvider(key = topEntry.id) {
                        content(topEntry.route)
                    }

                    if (isMoving) {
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
    }
}
