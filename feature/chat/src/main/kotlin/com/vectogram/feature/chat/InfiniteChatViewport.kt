package com.vectogram.feature.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.ScrollableDefaults
import androidx.compose.foundation.gestures.rememberScrollableState
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.vectogram.core.design.VectogramTheme
import com.vectogram.core.model.MessageKind
import com.vectogram.core.model.TimelineMessage
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Scoped scroll-velocity state holder so only heavy newly-entering media (e.g. unmounted silent
 * videos) read fast-scrolling state, preventing stickers and text bubbles from recomposing on scroll.
 */
internal val LocalChatFastScrollingState = compositionLocalOf<State<Boolean>> {
    mutableStateOf(false)
}

/**
 * Placement record for a single item currently intersecting the visible viewport `[0, viewportHeightPx]`.
 */
data class VisibleViewportItem(
    val index: Int,
    val item: ChatListItem,
    val topPx: Float,
    val estimatedHeightPx: Int,
) {
    val bottomPx: Float get() = topPx + estimatedHeightPx
}

/**
 * Pure Kotlin relative-displacement virtual scroll engine.
 *
 * Core invariants:
 * 1. **Relative anchor on bottom edge of a stable message**:
 *    Tracks [anchorKey] (always preferring a [ChatListItem.MessageItem] rather than a migrating
 *    [ChatListItem.DateHeader]) and its bottom edge [anchorBottomPx] relative to viewport top,
 *    plus cumulative [relativeOffsetPx]. Never assumes top == 0 or bottom == 0.
 * 2. **Strict viewport culling**:
 *    [computeVisibleWindow] emits ONLY items intersecting `[0, viewportHeightPx]`. Off-screen items
 *    are immediately excluded and disposed from Compose composition.
 * 3. **Zero-jump upward pagination**:
 *    Because [anchorKey] is pinned to the bottom-most visible message and measured via its bottom
 *    edge [anchorBottomPx], prepending older messages above (and measuring their actual heights)
 *    expands strictly upward above the viewport — every visible message below stays at 0.0px shift.
 * 4. **Initial read-position framing**:
 *    On opening a chat, positions the viewport starting from the user's last read event downward
 *    for one full screen (or docks cleanly at the latest message bottom when there is less than
 *    one screen of unread messages).
 */
@Stable
class RelativeScrollEngine(
    private val defaultItemHeightPx: Int = 180,
    private val topPaddingPx: Int = 24,
    private val bottomPaddingPx: Int = 24,
) {
    private var chronologicalItems: List<ChatListItem> = emptyList()
    private val indexByKey = HashMap<String, Int>()
    private val measuredHeights = HashMap<String, Int>()

    /**
     * Stable anchor key (prefers [ChatListItem.MessageItem]) and its bottom edge relative to viewport top.
     */
    var anchorKey: String? = null
        private set
    var anchorBottomPx: Float = 0f
        private set

    /**
     * Convenience read-only top position of the current anchor item.
     */
    val anchorViewportTopPx: Float
        get() {
            val idx = resolveAnchorIndex() ?: return anchorBottomPx
            return anchorBottomPx - heightOf(chronologicalItems[idx])
        }

    /**
     * Cumulative relative displacement applied by user gestures (arbitrary signed coordinate;
     * never constrained or reset to 0 at top or bottom).
     */
    var relativeOffsetPx: Double = 0.0
        private set

    /**
     * Last known viewport height in pixels (updated inside MeasureScope without touching Snapshot state).
     */
    var lastViewportHeightPx: Int = 0
        private set

    /**
     * True when the user is parked at the latest message end (bottom of chat).
     */
    var isNearLatest: Boolean = true
        private set

    private var hasAnchoredWithRealViewport: Boolean = false
    private var userHasScrolledManually: Boolean = false
    private var appliedInitialReadEventId: String? = null
    private var pendingInitialReadAlignKey: String? = null
    private var lastHandledScrollToLatestSignal: Long = 0L
    private var pendingScrollToLatest: Boolean = false

    /**
     * Monotonic state version bumped on explicit scroll/jump/re-anchor actions to invalidate layout.
     */
    var layoutVersion by mutableLongStateOf(0L)
        private set

    /**
     * Returns true when [syncInLayout] has not yet processed the given dataset / read marker /
     * outgoing scroll signal, so a fallback effect can trigger layout without redundant passes.
     */
    fun needsSync(
        newChronologicalItems: List<ChatListItem>,
        initialReadEventId: String? = null,
        scrollToLatestSignal: Long = 0L,
    ): Boolean {
        if (newChronologicalItems !== chronologicalItems) return true
        if (scrollToLatestSignal > lastHandledScrollToLatestSignal) return true
        if (!userHasScrolledManually &&
            !initialReadEventId.isNullOrBlank() &&
            appliedInitialReadEventId != initialReadEventId &&
            indexByKey.containsKey("msg_$initialReadEventId")
        ) {
            return true
        }
        return false
    }

    /**
     * Synchronizes dataset, viewport height, outgoing scroll signals, and initial read positioning
     * directly (safe to invoke both inside MeasureScope and from unit tests — never writes Compose
     * snapshot state).
     */
    fun syncInLayout(
        newChronologicalItems: List<ChatListItem>,
        viewportHeightPx: Int,
        initialReadEventId: String? = null,
        scrollToLatestSignal: Long = 0L,
    ) {
        val previousHeight = lastViewportHeightPx
        if (viewportHeightPx > 0) {
            lastViewportHeightPx = viewportHeightPx
        }
        val effectiveViewport = if (viewportHeightPx > 0) viewportHeightPx else lastViewportHeightPx

        val hasNewScrollSignal = scrollToLatestSignal > lastHandledScrollToLatestSignal
        if (hasNewScrollSignal) {
            lastHandledScrollToLatestSignal = scrollToLatestSignal
            userHasScrolledManually = true
            pendingInitialReadAlignKey = null
            pendingScrollToLatest = true
        }

        var anchoredForEffectiveViewport = false

        val datasetChanged = newChronologicalItems !== chronologicalItems ||
            newChronologicalItems.size != chronologicalItems.size ||
            newChronologicalItems.lastOrNull()?.stableKey != chronologicalItems.lastOrNull()?.stableKey ||
            newChronologicalItems.firstOrNull()?.stableKey != chronologicalItems.firstOrNull()?.stableKey
        if (datasetChanged) {
            val previousItems = chronologicalItems
            val previousLatestItem = previousItems.lastOrNull()
            val previousLatestKey = previousLatestItem?.stableKey
            val previousLatestHeight = previousLatestKey?.let { measuredHeights[it] }
            val wasEmpty = previousItems.isEmpty()
            val previousAnchorKey = anchorKey
            val previousAnchorIndex = previousAnchorKey?.let { indexByKey[it] }
            val wasAnchoredAtLatest = previousAnchorKey != null && previousAnchorKey == previousLatestKey
            val previousWasNearLatest = isNearLatest

            chronologicalItems = newChronologicalItems
            indexByKey.clear()
            newChronologicalItems.forEachIndexed { index, item ->
                indexByKey[item.stableKey] = index
            }

            if (measuredHeights.size > newChronologicalItems.size + 128) {
                measuredHeights.keys.retainAll(indexByKey.keys)
            }

            if (newChronologicalItems.isEmpty()) {
                anchorKey = null
                anchorBottomPx = 0f
                hasAnchoredWithRealViewport = false
                pendingInitialReadAlignKey = null
                isNearLatest = true
                return
            }

            val currentAnchor = anchorKey
            val newLatestItem = newChronologicalItems.last()
            val newLatestKey = newLatestItem.stableKey
            val isNewLatestTail = previousLatestKey != null && previousLatestKey != newLatestKey
            val isNewOwnMessage = isNewLatestTail &&
                (newLatestItem as? ChatListItem.MessageItem)?.message?.isMine == true

            // When an optimistic outgoing message is replaced by its SDK local echo or server event
            // (same kind at the tail), inherit its measured height so the swap causes 0px jitter.
            if (previousLatestKey != null &&
                previousLatestKey != newLatestKey &&
                !indexByKey.containsKey(previousLatestKey) &&
                previousLatestHeight != null &&
                !measuredHeights.containsKey(newLatestKey) &&
                areSameVisualKind(previousLatestItem, newLatestItem)
            ) {
                measuredHeights[newLatestKey] = previousLatestHeight
            }

            when {
                pendingScrollToLatest && effectiveViewport > 0 -> {
                    pendingScrollToLatest = false
                    anchorToLatestInternal(effectiveViewport)
                    anchoredForEffectiveViewport = true
                }

                wasEmpty || currentAnchor == null -> {
                    positionInitially(effectiveViewport, initialReadEventId)
                    anchoredForEffectiveViewport = effectiveViewport > 0
                }

                !indexByKey.containsKey(currentAnchor) -> {
                    // Existing anchor disappeared (e.g., optimistic tempId replaced by real eventId,
                    // or a message was removed). Never jump back to initialReadEventId once already
                    // anchored with a real viewport.
                    if (!hasAnchoredWithRealViewport) {
                        positionInitially(effectiveViewport, initialReadEventId)
                        anchoredForEffectiveViewport = effectiveViewport > 0
                    } else if (effectiveViewport > 0 && (previousWasNearLatest || wasAnchoredAtLatest || isNewOwnMessage)) {
                        anchorToLatestInternal(effectiveViewport)
                        anchoredForEffectiveViewport = true
                    } else {
                        val fallbackKey = findNearestSurvivingKey(previousItems, previousAnchorIndex)
                        if (fallbackKey != null) {
                            anchorKey = fallbackKey
                            if (effectiveViewport > 0) {
                                clampBoundsIfOverscrolled(effectiveViewport)
                                reanchorToBottomVisibleMessage(effectiveViewport)
                                updateNearLatestFlag(effectiveViewport)
                            }
                        } else if (effectiveViewport > 0) {
                            anchorToLatestInternal(effectiveViewport)
                            anchoredForEffectiveViewport = true
                        }
                    }
                }

                previousLatestKey != null && previousLatestKey != newLatestKey && effectiveViewport > 0 &&
                    (previousWasNearLatest || isNewOwnMessage) -> {
                    if (isNewOwnMessage) {
                        userHasScrolledManually = true
                        pendingInitialReadAlignKey = null
                    }
                    anchorToLatestInternal(effectiveViewport)
                    anchoredForEffectiveViewport = true
                }

                else -> {
                    // Older history prepended at top OR new message arrived while user scrolled up:
                    // keep anchorKey + anchorBottomPx completely untouched (0.0px shift for items below)!
                    if (effectiveViewport > 0) {
                        updateNearLatestFlag(effectiveViewport)
                    }
                }
            }
        }

        if (chronologicalItems.isEmpty() || effectiveViewport <= 0) return

        // Fulfill an explicit scroll-to-latest request even if the dataset reference did not change
        // (e.g. attachment send starting upload, or viewport height becoming ready right after send).
        if (pendingScrollToLatest) {
            pendingScrollToLatest = false
            anchorToLatestInternal(effectiveViewport)
            return
        }

        // Handle deferred initial viewport measurement
        if (!hasAnchoredWithRealViewport || anchorKey == null || !indexByKey.containsKey(anchorKey)) {
            positionInitially(effectiveViewport, initialReadEventId)
            return
        }

        // If initialReadEventId arrived asynchronously (or was just paginated into view) and user
        // has not manually scrolled yet, jump to one screen downward from the read marker.
        if (!userHasScrolledManually &&
            !initialReadEventId.isNullOrBlank() &&
            appliedInitialReadEventId != initialReadEventId
        ) {
            val targetKey = "msg_$initialReadEventId"
            if (indexByKey.containsKey(targetKey)) {
                positionOneScreenDownFromReadInternal(targetKey, effectiveViewport)
                appliedInitialReadEventId = initialReadEventId
                return
            }
        }

        // Handle viewport resize (e.g. IME open / close or composer height change) by preserving
        // bottom-edge anchor — skipped when we already anchored directly to effectiveViewport above.
        if (!anchoredForEffectiveViewport && previousHeight > 0 && previousHeight != effectiveViewport) {
            val deltaH = effectiveViewport - previousHeight
            anchorBottomPx += deltaH
            clampBoundsIfOverscrolled(effectiveViewport)
            reanchorToBottomVisibleMessage(effectiveViewport)
            updateNearLatestFlag(effectiveViewport)
        }
    }

    /**
     * Convenience wrapper for tests / imperative callers that also bumps [layoutVersion].
     */
    fun syncItems(
        newChronologicalItems: List<ChatListItem>,
        viewportHeightPx: Int = lastViewportHeightPx,
        initialReadEventId: String? = null,
        scrollToLatestSignal: Long = lastHandledScrollToLatestSignal,
    ) {
        syncInLayout(
            newChronologicalItems = newChronologicalItems,
            viewportHeightPx = viewportHeightPx,
            initialReadEventId = initialReadEventId,
            scrollToLatestSignal = scrollToLatestSignal,
        )
        bumpVersion()
    }

    fun onViewportHeightObserved(viewportHeightPx: Int) {
        if (viewportHeightPx <= 0) return
        val previousHeight = lastViewportHeightPx
        lastViewportHeightPx = viewportHeightPx
        if (chronologicalItems.isEmpty()) return

        if (!hasAnchoredWithRealViewport || anchorKey == null || !indexByKey.containsKey(anchorKey)) {
            positionInitially(viewportHeightPx, appliedInitialReadEventId)
            return
        }
        if (previousHeight > 0 && previousHeight != viewportHeightPx) {
            val deltaH = viewportHeightPx - previousHeight
            anchorBottomPx += deltaH
            clampBoundsIfOverscrolled(viewportHeightPx)
            reanchorToBottomVisibleMessage(viewportHeightPx)
            updateNearLatestFlag(viewportHeightPx)
        }
    }

    fun anchorToLatest(viewportHeightPx: Int = lastViewportHeightPx) {
        if (chronologicalItems.isEmpty()) return
        userHasScrolledManually = true
        pendingInitialReadAlignKey = null
        pendingScrollToLatest = false
        if (viewportHeightPx <= 0) {
            anchorKey = pickPreferredBottomMessageKey() ?: chronologicalItems.last().stableKey
            hasAnchoredWithRealViewport = false
            isNearLatest = true
            bumpVersion()
            return
        }
        anchorToLatestInternal(viewportHeightPx)
        bumpVersion()
    }

    fun jumpToEvent(
        eventId: String,
        viewportHeightPx: Int = lastViewportHeightPx,
    ): Boolean {
        val targetKey = "msg_$eventId"
        val targetIdx = indexByKey[targetKey] ?: return false
        val effectiveViewport = if (viewportHeightPx > 0) viewportHeightPx else 1000
        userHasScrolledManually = true
        pendingInitialReadAlignKey = null
        pendingScrollToLatest = false
        val targetItem = chronologicalItems[targetIdx]
        val targetTop = (effectiveViewport * 0.35f).coerceAtLeast(topPaddingPx.toFloat())
        anchorKey = targetKey
        anchorBottomPx = targetTop + heightOf(targetItem)
        hasAnchoredWithRealViewport = viewportHeightPx > 0
        clampBoundsIfOverscrolled(effectiveViewport)
        reanchorToBottomVisibleMessage(effectiveViewport)
        updateNearLatestFlag(effectiveViewport)
        bumpVersion()
        return true
    }

    /**
     * Applies a relative scroll delta (positive = drag down towards older messages,
     * negative = drag up towards newer messages). Returns actual consumed delta.
     */
    fun applyRelativeScroll(
        deltaY: Float,
        viewportHeightPx: Int = lastViewportHeightPx,
    ): Float {
        if (chronologicalItems.isEmpty() || viewportHeightPx <= 0 || deltaY == 0f) return 0f

        userHasScrolledManually = true
        pendingInitialReadAlignKey = null
        pendingScrollToLatest = false

        val anchorIdx = resolveAnchorIndex() ?: return 0f
        val (firstTop, lastBottom) = computeExtentsRelativeToViewport(anchorIdx, anchorBottomPx)

        val minTopLimit = topPaddingPx.toFloat()
        val maxBottomLimit = (viewportHeightPx - bottomPaddingPx).toFloat()

        var allowedDelta = deltaY
        val totalContentHeight = lastBottom - firstTop
        val availableHeight = (viewportHeightPx - topPaddingPx - bottomPaddingPx).toFloat()

        if (totalContentHeight <= availableHeight) {
            // Content shorter than viewport: dock gently at bottom without scrolling off-screen
            val neededToDock = maxBottomLimit - lastBottom
            allowedDelta = if (abs(neededToDock) > 0.5f) neededToDock else 0f
        } else {
            if (allowedDelta > 0f && firstTop + allowedDelta > minTopLimit) {
                allowedDelta = (minTopLimit - firstTop).coerceAtLeast(0f)
            }
            if (allowedDelta < 0f && lastBottom + allowedDelta < maxBottomLimit) {
                allowedDelta = (maxBottomLimit - lastBottom).coerceAtMost(0f)
            }
        }

        if (allowedDelta == 0f) return 0f

        relativeOffsetPx += allowedDelta.toDouble()
        anchorBottomPx += allowedDelta
        reanchorToBottomVisibleMessage(viewportHeightPx)
        updateNearLatestFlag(viewportHeightPx)
        bumpVersion()
        return allowedDelta
    }

    /**
     * Computes ONLY the items whose vertical interval intersects `[0, viewportHeightPx]`.
     * Items outside the viewport are strictly excluded so they are immediately unmounted.
     */
    fun computeVisibleWindow(viewportHeightPx: Int = lastViewportHeightPx): List<VisibleViewportItem> {
        if (chronologicalItems.isEmpty() || viewportHeightPx <= 0) return emptyList()
        val anchorIdx = resolveAnchorIndex() ?: return emptyList()

        val result = ArrayList<VisibleViewportItem>(20)
        val anchorItem = chronologicalItems[anchorIdx]
        val anchorH = heightOf(anchorItem)
        val anchorTop = anchorBottomPx - anchorH

        // Walk upward from anchor (older messages) while still visible
        val above = ArrayList<VisibleViewportItem>()
        var cursorBottom = anchorTop
        var idx = anchorIdx - 1
        while (idx >= 0 && cursorBottom > 0f) {
            val item = chronologicalItems[idx]
            val h = heightOf(item)
            val top = cursorBottom - h
            if (top < viewportHeightPx && cursorBottom > 0f) {
                above.add(VisibleViewportItem(idx, item, top, h))
            }
            cursorBottom = top
            idx--
        }
        for (i in above.lastIndex downTo 0) {
            result.add(above[i])
        }

        // Anchor itself if intersecting viewport
        if (anchorTop < viewportHeightPx && anchorBottomPx > 0f) {
            result.add(VisibleViewportItem(anchorIdx, anchorItem, anchorTop, anchorH))
        }

        // Walk downward from anchor (newer messages) while still visible
        var cursorTop = anchorBottomPx
        idx = anchorIdx + 1
        while (idx < chronologicalItems.size && cursorTop < viewportHeightPx) {
            val item = chronologicalItems[idx]
            val h = heightOf(item)
            val bottom = cursorTop + h
            if (cursorTop < viewportHeightPx && bottom > 0f) {
                result.add(VisibleViewportItem(idx, item, cursorTop, h))
            }
            cursorTop = bottom
            idx++
        }

        return result
    }

    /**
     * Records the real measured height of a currently visible item without disturbing items below.
     *
     * Key guarantee:
     * - Items strictly above [anchorKey] (`itemIdx < anchorIdx`), including all newly prepended
     *   older history, NEVER alter [anchorBottomPx]. Everything below stays at 0.0px shift!
     * - Anchor item itself (`itemIdx == anchorIdx`) grows upward from its fixed [anchorBottomPx],
     *   unless we are aligning top-down from [pendingInitialReadAlignKey].
     * - Items below anchor (`itemIdx > anchorIdx`) only pull [anchorBottomPx] upward when parked
     *   at the latest bottom ([isNearLatest]) so the bottom edge remains cleanly docked.
     */
    fun recordMeasuredHeight(
        key: String,
        actualHeightPx: Int,
        viewportHeightPx: Int,
    ): Boolean {
        if (actualHeightPx <= 0) return false
        val itemIdx = indexByKey[key] ?: return false
        val previous = measuredHeights[key] ?: estimateHeightPx(chronologicalItems[itemIdx])
        val delta = actualHeightPx - previous
        if (delta == 0) return false

        measuredHeights[key] = actualHeightPx
        val anchorIdx = resolveAnchorIndex() ?: return true

        val pendingReadKey = pendingInitialReadAlignKey
        if (pendingReadKey != null && !userHasScrolledManually && viewportHeightPx > 0) {
            // While initially measuring the "one screen down from read marker" view, keep the
            // read marker pinned at topPaddingPx unless total unread content fits in one screen.
            if (indexByKey.containsKey(pendingReadKey)) {
                positionOneScreenDownFromReadInternal(pendingReadKey, viewportHeightPx)
                return true
            }
        }

        if (isNearLatest && itemIdx > anchorIdx && viewportHeightPx > 0) {
            anchorBottomPx -= delta
            clampBottomOnlyIfShort(viewportHeightPx)
        }
        // Note: if itemIdx <= anchorIdx, anchorBottomPx stays untouched -> items below never move!
        if (viewportHeightPx > 0) {
            updateNearLatestFlag(viewportHeightPx)
        }
        return true
    }

    /**
     * Returns true when the visible top edge is within [thresholdItems] of the oldest loaded message.
     */
    fun isNearOldestEdge(visible: List<VisibleViewportItem>, thresholdItems: Int = 5): Boolean {
        if (chronologicalItems.isEmpty() || visible.isEmpty()) return false
        val minVisibleIdx = visible.first().index
        return minVisibleIdx <= thresholdItems
    }

    /**
     * Returns items immediately adjacent (just outside the viewport) for background
     * [AsyncMessageRenderCache] precomputation only — NEVER composed into the UI tree.
     */
    fun getPrefetchCandidates(visible: List<VisibleViewportItem>, radius: Int = 8): List<TimelineMessage> {
        if (chronologicalItems.isEmpty() || visible.isEmpty()) return emptyList()
        val firstIdx = visible.first().index
        val lastIdx = visible.last().index
        val from = (firstIdx - radius).coerceAtLeast(0)
        val to = (lastIdx + radius).coerceAtMost(chronologicalItems.lastIndex)
        val messages = ArrayList<TimelineMessage>(to - from + 1)
        for (i in from..to) {
            val item = chronologicalItems[i]
            if (item is ChatListItem.MessageItem) {
                messages.add(item.message)
            }
        }
        return messages
    }

    fun totalItemCount(): Int = chronologicalItems.size

    private fun positionInitially(
        viewportHeightPx: Int,
        initialReadEventId: String?,
    ) {
        if (chronologicalItems.isEmpty()) return
        if (viewportHeightPx <= 0) {
            anchorKey = pickPreferredBottomMessageKey() ?: chronologicalItems.last().stableKey
            anchorBottomPx = 0f
            hasAnchoredWithRealViewport = false
            isNearLatest = true
            return
        }

        if (!initialReadEventId.isNullOrBlank()) {
            val readKey = "msg_$initialReadEventId"
            if (indexByKey.containsKey(readKey)) {
                positionOneScreenDownFromReadInternal(readKey, viewportHeightPx)
                appliedInitialReadEventId = initialReadEventId
                return
            }
        }

        // Default: dock cleanly at the bottom (latest message), never at the top.
        anchorToLatestInternal(viewportHeightPx)
    }

    /**
     * Positions the viewport so the user's last read message sits at [topPaddingPx] and one full
     * screen of newer unread messages fills the viewport downward. If fewer than one screen of
     * newer messages remain, docks cleanly to the bottom (latest message).
     */
    private fun positionOneScreenDownFromReadInternal(
        readKey: String,
        viewportHeightPx: Int,
    ) {
        val readIdx = indexByKey[readKey] ?: return
        val readItem = chronologicalItems[readIdx]
        val readBottom = topPaddingPx.toFloat() + heightOf(readItem)

        // Compute where the very last message bottom would land if readItem top is at topPaddingPx
        var lastBottom = readBottom
        for (i in readIdx + 1 until chronologicalItems.size) {
            lastBottom += heightOf(chronologicalItems[i])
        }

        val maxBottomLimit = (viewportHeightPx - bottomPaddingPx).toFloat()
        if (lastBottom <= maxBottomLimit) {
            // Unread tail is shorter than one screen (or read item is already the latest):
            // dock cleanly at the latest message bottom so no empty gap appears below.
            pendingInitialReadAlignKey = null
            anchorToLatestInternal(viewportHeightPx)
        } else {
            // More than one screen of unread messages below the read marker:
            // frame exactly one screen downward from the read marker!
            anchorKey = readKey
            anchorBottomPx = readBottom
            pendingInitialReadAlignKey = readKey
            hasAnchoredWithRealViewport = true
            // Re-anchor onto the bottom-most visible message (preserving exact same coordinates)
            // so subsequent upward pagination keeps lower items completely stationary.
            reanchorToBottomVisibleMessage(viewportHeightPx)
            updateNearLatestFlag(viewportHeightPx)
        }
    }

    private fun anchorToLatestInternal(viewportHeightPx: Int) {
        val latest = chronologicalItems.lastOrNull() ?: return
        anchorKey = latest.stableKey
        anchorBottomPx = (viewportHeightPx - bottomPaddingPx).toFloat()
        hasAnchoredWithRealViewport = true
        isNearLatest = true
        reanchorToBottomVisibleMessage(viewportHeightPx)
        updateNearLatestFlag(viewportHeightPx)
    }

    private fun areSameVisualKind(a: ChatListItem?, b: ChatListItem?): Boolean {
        if (a !is ChatListItem.MessageItem || b !is ChatListItem.MessageItem) return false
        return a.message.kind::class == b.message.kind::class
    }

    private fun findNearestSurvivingKey(
        previousItems: List<ChatListItem>,
        previousAnchorIndex: Int?,
    ): String? {
        if (previousAnchorIndex == null || previousItems.isEmpty()) return null
        val maxDistance = maxOf(previousAnchorIndex, previousItems.lastIndex - previousAnchorIndex)
        for (offset in 1..maxDistance) {
            val after = previousItems.getOrNull(previousAnchorIndex + offset)?.stableKey
            if (after != null && indexByKey.containsKey(after)) return after
            val before = previousItems.getOrNull(previousAnchorIndex - offset)?.stableKey
            if (before != null && indexByKey.containsKey(before)) return before
        }
        return null
    }

    private fun pickPreferredBottomMessageKey(): String? {
        for (i in chronologicalItems.lastIndex downTo 0) {
            val item = chronologicalItems[i]
            if (item is ChatListItem.MessageItem) return item.stableKey
        }
        return chronologicalItems.lastOrNull()?.stableKey
    }

    private fun resolveAnchorIndex(): Int? {
        val key = anchorKey ?: return null
        return indexByKey[key]
    }

    private fun heightOf(item: ChatListItem): Int {
        return measuredHeights[item.stableKey] ?: estimateHeightPx(item)
    }

    private fun estimateHeightPx(item: ChatListItem): Int = when (item) {
        is ChatListItem.DateHeader -> (defaultItemHeightPx * 0.55f).roundToInt().coerceAtLeast(48)
        is ChatListItem.MessageItem -> when (item.message.kind) {
            is MessageKind.Image,
            is MessageKind.Video,
            is MessageKind.Sticker,
            -> (defaultItemHeightPx * 2.6f).roundToInt()
            is MessageKind.Notice -> (defaultItemHeightPx * 0.55f).roundToInt().coerceAtLeast(48)
            else -> defaultItemHeightPx
        }
    }

    private fun computeExtentsRelativeToViewport(
        anchorIdx: Int,
        anchorBottom: Float,
    ): Pair<Float, Float> {
        var firstTop = anchorBottom - heightOf(chronologicalItems[anchorIdx])
        for (i in anchorIdx - 1 downTo 0) {
            firstTop -= heightOf(chronologicalItems[i])
        }
        var lastBottom = anchorBottom
        for (i in anchorIdx + 1 until chronologicalItems.size) {
            lastBottom += heightOf(chronologicalItems[i])
        }
        return firstTop to lastBottom
    }

    private fun clampBottomOnlyIfShort(viewportHeightPx: Int) {
        if (viewportHeightPx <= 0 || chronologicalItems.isEmpty()) return
        val anchorIdx = resolveAnchorIndex() ?: return
        val (_, lastBottom) = computeExtentsRelativeToViewport(anchorIdx, anchorBottomPx)
        val maxBottomLimit = (viewportHeightPx - bottomPaddingPx).toFloat()
        if (lastBottom < maxBottomLimit) {
            anchorBottomPx += (maxBottomLimit - lastBottom)
        }
    }

    private fun clampBoundsIfOverscrolled(viewportHeightPx: Int) {
        if (viewportHeightPx <= 0 || chronologicalItems.isEmpty()) return
        val anchorIdx = resolveAnchorIndex() ?: return
        val (firstTop, lastBottom) = computeExtentsRelativeToViewport(anchorIdx, anchorBottomPx)
        val minTopLimit = topPaddingPx.toFloat()
        val maxBottomLimit = (viewportHeightPx - bottomPaddingPx).toFloat()
        val totalHeight = lastBottom - firstTop
        val availableHeight = (viewportHeightPx - topPaddingPx - bottomPaddingPx).toFloat()

        if (totalHeight <= availableHeight) {
            anchorBottomPx += (maxBottomLimit - lastBottom)
        } else {
            if (firstTop > minTopLimit) {
                anchorBottomPx -= (firstTop - minTopLimit)
            } else if (lastBottom < maxBottomLimit) {
                anchorBottomPx += (maxBottomLimit - lastBottom)
            }
        }
    }

    /**
     * Re-anchors onto the bottom-most visible [ChatListItem.MessageItem] (never a [ChatListItem.DateHeader])
     * without changing any item's pixel coordinates. This guarantees upward history pagination
     * expands strictly above while lower items remain 100% stationary.
     */
    private fun reanchorToBottomVisibleMessage(viewportHeightPx: Int) {
        if (viewportHeightPx <= 0 || chronologicalItems.isEmpty()) return
        val visible = computeVisibleWindow(viewportHeightPx)
        if (visible.isEmpty()) return
        val preferred = visible.lastOrNull { it.item is ChatListItem.MessageItem } ?: visible.last()
        anchorKey = preferred.item.stableKey
        anchorBottomPx = preferred.bottomPx
    }

    private fun updateNearLatestFlag(viewportHeightPx: Int) {
        if (viewportHeightPx <= 0 || chronologicalItems.isEmpty()) {
            isNearLatest = true
            return
        }
        val anchorIdx = resolveAnchorIndex() ?: return
        val (_, lastBottom) = computeExtentsRelativeToViewport(anchorIdx, anchorBottomPx)
        val distanceFromBottom = lastBottom - (viewportHeightPx - bottomPaddingPx)
        val threshold = (defaultItemHeightPx * 1.15f).coerceAtLeast(96f)
        isNearLatest = distanceFromBottom <= threshold
    }

    /**
     * Distance in pixels between the bottom of the newest loaded message and the viewport bottom edge.
     */
    fun computeDistanceFromLatestPx(viewportHeightPx: Int = lastViewportHeightPx): Float {
        if (viewportHeightPx <= 0 || chronologicalItems.isEmpty()) return 0f
        val anchorIdx = resolveAnchorIndex() ?: return 0f
        val (_, lastBottom) = computeExtentsRelativeToViewport(anchorIdx, anchorBottomPx)
        return (lastBottom - (viewportHeightPx - bottomPaddingPx)).coerceAtLeast(0f)
    }

    private fun bumpVersion() {
        layoutVersion += 1L
    }
}

/**
 * High-performance infinite chat scroll viewport:
 * - Strictly composes ONLY items currently intersecting the screen viewport; invisible items
 *   are immediately removed from the composition tree.
 * - Driven by [RelativeScrollEngine] (relative bottom-edge anchor displacement on stable message
 *   items; never assumes top/bottom == 0; upward history loading keeps lower messages stationary).
 * - Opens positioned one screen downward from the user's last read event (or docked at bottom).
 * - Triggers background [AsyncMessageRenderCache] precomputation and tracks scroll velocity so
 *   newly visible heavy items render asynchronously without frame drops.
 */
@Composable
fun InfiniteChatViewport(
    chronologicalItems: List<ChatListItem>,
    engine: RelativeScrollEngine,
    isLoadingOlder: Boolean,
    hasMoreHistory: Boolean,
    onLoadOlder: () -> Unit,
    modifier: Modifier = Modifier,
    initialReadEventId: String? = null,
    scrollToLatestSignal: Long = 0L,
    onVisibleBottomMessageChanged: (TimelineMessage) -> Unit = {},
    horizontalPadding: Dp = 8.dp,
    itemContent: @Composable (item: ChatListItem) -> Unit,
) {
    val colors = VectogramTheme.colors
    val density = LocalDensity.current
    val horizontalPadPx = with(density) { horizontalPadding.roundToPx() }

    val fastScrollingState = remember { mutableStateOf(false) }
    var lastDeltaEventTimeMs by remember { mutableLongStateOf(0L) }
    var showScrollToBottom by remember { mutableStateOf(false) }

    // Automatically relax fast-scrolling flag shortly after scrolling decelerates/stops
    LaunchedEffect(lastDeltaEventTimeMs) {
        if (fastScrollingState.value) {
            delay(140L)
            fastScrollingState.value = false
        }
    }

    // Fallback sync only if SubcomposeLayout did not already observe this dataset/signal change
    // on the same frame — avoids a redundant second layout pass after every sent message.
    LaunchedEffect(chronologicalItems, initialReadEventId, scrollToLatestSignal) {
        if (engine.needsSync(chronologicalItems, initialReadEventId, scrollToLatestSignal)) {
            engine.syncItems(
                newChronologicalItems = chronologicalItems,
                initialReadEventId = initialReadEventId,
                scrollToLatestSignal = scrollToLatestSignal,
            )
        }
    }

    // Safely run background prefetching, top-edge pagination, scroll-to-bottom visibility,
    // and read-receipt advancement outside MeasureScope.
    val currentVersion = engine.layoutVersion
    LaunchedEffect(
        currentVersion,
        chronologicalItems,
        initialReadEventId,
        scrollToLatestSignal,
        hasMoreHistory,
        isLoadingOlder,
    ) {
        val vpHeight = engine.lastViewportHeightPx
        showScrollToBottom = chronologicalItems.isNotEmpty() &&
            engine.computeDistanceFromLatestPx(vpHeight) > 48f
        if (vpHeight <= 0 || chronologicalItems.isEmpty()) return@LaunchedEffect

        val visible = engine.computeVisibleWindow(vpHeight)
        if (visible.isNotEmpty()) {
            AsyncMessageRenderCache.prefetchAsync(engine.getPrefetchCandidates(visible, radius = 8))

            // Report the bottom-most visible message so read receipts advance accurately as user reads
            val bottomVisibleMessage = visible
                .asReversed()
                .firstNotNullOfOrNull { (it.item as? ChatListItem.MessageItem)?.message }
            if (bottomVisibleMessage != null) {
                onVisibleBottomMessageChanged(bottomVisibleMessage)
            }

            if (hasMoreHistory && !isLoadingOlder && engine.isNearOldestEdge(visible, thresholdItems = 5)) {
                onLoadOlder()
            }
        }
    }

    val scrollableState = rememberScrollableState { delta ->
        if (abs(delta) > 42f) {
            fastScrollingState.value = true
            lastDeltaEventTimeMs = System.currentTimeMillis()
        }
        val consumed = engine.applyRelativeScroll(deltaY = delta)
        showScrollToBottom = chronologicalItems.isNotEmpty() &&
            engine.computeDistanceFromLatestPx() > 48f
        consumed
    }
    val flingBehavior = ScrollableDefaults.flingBehavior()

    CompositionLocalProvider(LocalChatFastScrollingState provides fastScrollingState) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .clipToBounds()
            .scrollable(
                state = scrollableState,
                orientation = Orientation.Vertical,
                flingBehavior = flingBehavior,
            ),
    ) {
        SubcomposeLayout(modifier = Modifier.fillMaxSize()) { constraints ->
            // Read layoutVersion so relative scroll and jumps invalidate layout
            val version = engine.layoutVersion
            val maxW = constraints.maxWidth
            val maxH = constraints.maxHeight

            // Synchronize items, outgoing scroll signal, viewport height, and initial read-position
            // framing synchronously on the very same frame (zero-frame delay, zero bottom flash).
            engine.syncInLayout(
                newChronologicalItems = chronologicalItems,
                viewportHeightPx = maxH,
                initialReadEventId = initialReadEventId,
                scrollToLatestSignal = scrollToLatestSignal,
            )

            val itemConstraints = Constraints(
                minWidth = (maxW - horizontalPadPx * 2).coerceAtLeast(0),
                maxWidth = (maxW - horizontalPadPx * 2).coerceAtLeast(0),
                minHeight = 0,
                maxHeight = Constraints.Infinity,
            )

            // Strictly subcompose ONLY visible items. Run up to 3 passes in case real measured
            // heights are smaller than estimates and reveal additional visible items at edges.
            val placeableByKey = LinkedHashMap<String, Placeable>(24)
            var currentVisible = engine.computeVisibleWindow(maxH)

            for (pass in 0..2) {
                var anyNewMeasured = false
                var anyHeightChanged = false
                for (v in currentVisible) {
                    val key = v.item.stableKey
                    if (placeableByKey.containsKey(key)) continue
                    val measurables = subcompose(slotId = key) {
                        itemContent(v.item)
                    }
                    val placeable = measurables.firstOrNull()?.measure(itemConstraints) ?: continue
                    placeableByKey[key] = placeable
                    anyNewMeasured = true
                    if (engine.recordMeasuredHeight(key, placeable.height, maxH)) {
                        anyHeightChanged = true
                    }
                }
                if (!anyNewMeasured && !anyHeightChanged) break
                currentVisible = engine.computeVisibleWindow(maxH)
            }

            val finalVisible = engine.computeVisibleWindow(maxH)

            @Suppress("UNUSED_EXPRESSION")
            version

            layout(maxW, maxH) {
                for (v in finalVisible) {
                    val placeable = placeableByKey[v.item.stableKey] ?: continue
                    val y = v.topPx.roundToInt()
                    if (y + placeable.height > 0 && y < maxH) {
                        placeable.placeRelative(x = horizontalPadPx, y = y)
                    }
                }
            }
        }

        // Subtle floating top spinner while asynchronously loading earlier history
        AnimatedVisibility(
            visible = isLoadingOlder,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 8.dp),
        ) {
            Surface(
                shape = CircleShape,
                color = colors.surface.copy(alpha = 0.92f),
                shadowElevation = 3.dp,
            ) {
                Box(
                    modifier = Modifier.padding(7.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(
                        color = colors.primaryAccent,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }

        // Telegram-style floating "Scroll to Bottom" button when not at bottom
        AnimatedVisibility(
            visible = showScrollToBottom,
            enter = fadeIn() + scaleIn(initialScale = 0.82f),
            exit = fadeOut() + scaleOut(targetScale = 0.82f),
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(end = 14.dp, bottom = 14.dp),
        ) {
            Surface(
                onClick = {
                    engine.anchorToLatest()
                    showScrollToBottom = false
                },
                shape = CircleShape,
                color = colors.surface,
                shadowElevation = 4.dp,
                modifier = Modifier
                    .size(44.dp)
                    .border(0.7.dp, colors.divider, CircleShape),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    val arrowColor = colors.textSecondary
                    Canvas(modifier = Modifier.size(18.dp)) {
                        val strokePx = 2.1.dp.toPx()
                        val path = Path().apply {
                            moveTo(size.width * 0.20f, size.height * 0.36f)
                            lineTo(size.width * 0.50f, size.height * 0.68f)
                            lineTo(size.width * 0.80f, size.height * 0.36f)
                        }
                        drawPath(
                            path = path,
                            color = arrowColor,
                            style = Stroke(
                                width = strokePx,
                                cap = StrokeCap.Round,
                                join = StrokeJoin.Round,
                            ),
                        )
                    }
                }
            }
        }
    }
    }
}
