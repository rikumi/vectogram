package com.vectogram.feature.chat

import com.vectogram.core.design.SwipeBackExclusionRegistry
import com.vectogram.core.design.computeBehindParallaxOffsetPx
import com.vectogram.core.design.shouldCompleteSwipeBack
import com.vectogram.core.model.MessageKind
import com.vectogram.core.model.TimelineMessage
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class InfiniteChatViewportTest {

    @Before
    fun resetCache() {
        AsyncMessageRenderCache.clearForTest()
    }

    private fun makeChronologicalItems(count: Int, idPrefix: String = "e", baseTs: Long = 1_700_000_000_000L): List<ChatListItem.MessageItem> {
        return (0 until count).map { i ->
            ChatListItem.MessageItem(
                message = TimelineMessage(
                    eventId = "${idPrefix}_$i",
                    roomId = "!room:matrix.org",
                    senderId = if (i % 2 == 0) "@alice:matrix.org" else "@bob:matrix.org",
                    senderName = if (i % 2 == 0) "Alice" else "Bob",
                    isMine = i % 2 == 1,
                    timestamp = baseTs + i * 1_000L,
                    kind = MessageKind.Text(body = "Message #$i with **bold** and https://matrix.org/$i"),
                ),
                groupPosition = BubbleGroupPosition.SINGLE,
                showSenderHeader = false,
                showAvatar = false,
                hasTail = true,
            )
        }
    }

    @Test
    fun `only items intersecting visible viewport are emitted and off-screen items are immediately evicted`() {
        val engine = RelativeScrollEngine(
            defaultItemHeightPx = 100,
            topPaddingPx = 20,
            bottomPaddingPx = 20,
        )
        val items = makeChronologicalItems(1000)
        val viewportH = 800

        engine.onViewportHeightObserved(viewportH)
        engine.syncItems(items, viewportH)

        val initialVisible = engine.computeVisibleWindow(viewportH)
        // With 100px items and 800px viewport, strictly ~8-9 items intersect [0, 800]
        assertTrue("Expected <= 10 visible items, got ${initialVisible.size}", initialVisible.size in 7..10)
        assertTrue(initialVisible.all { it.topPx < viewportH && it.topPx + it.estimatedHeightPx > 0f })
        assertEquals("msg_e_999", initialVisible.last().item.stableKey)

        // Scroll far up towards older messages by relative delta (+5000px)
        val consumed = engine.applyRelativeScroll(deltaY = 5000f, viewportHeightPx = viewportH)
        assertEquals(5000f, consumed, 0.5f)

        val scrolledVisible = engine.computeVisibleWindow(viewportH)
        assertTrue("Expected <= 10 visible items after scroll, got ${scrolledVisible.size}", scrolledVisible.size in 7..10)
        assertTrue(scrolledVisible.all { it.topPx < viewportH && it.topPx + it.estimatedHeightPx > 0f })

        // Previously visible latest items must be strictly absent (immediately removed)
        val initialKeys = initialVisible.map { it.item.stableKey }.toSet()
        val scrolledKeys = scrolledVisible.map { it.item.stableKey }.toSet()
        assertTrue("Off-screen items must be completely evicted", initialKeys.intersect(scrolledKeys).isEmpty())
    }

    @Test
    fun `relative displacement does not assume top or bottom is zero and supports arbitrary shifts`() {
        val engine = RelativeScrollEngine(
            defaultItemHeightPx = 120,
            topPaddingPx = 10,
            bottomPaddingPx = 10,
        )
        val items = makeChronologicalItems(200)
        val viewportH = 720

        engine.onViewportHeightObserved(viewportH)
        engine.syncItems(items, viewportH)

        // Scroll up then down partially: relativeOffsetPx tracks arbitrary relative displacement
        val up = engine.applyRelativeScroll(1234.5f, viewportH)
        val down = engine.applyRelativeScroll(-345.5f, viewportH)
        assertEquals(1234.5f, up, 0.5f)
        assertEquals(-345.5f, down, 0.5f)
        assertEquals(889.0, engine.relativeOffsetPx, 1.0)
        assertNotEquals(0f, engine.anchorViewportTopPx)
        assertFalse(engine.isNearLatest)
    }

    @Test
    fun `prepending older history at top produces zero visual jump on current anchor`() {
        val engine = RelativeScrollEngine(
            defaultItemHeightPx = 100,
            topPaddingPx = 20,
            bottomPaddingPx = 20,
        )
        val initialBatch = makeChronologicalItems(50, idPrefix = "new", baseTs = 1_700_100_000_000L)
        val viewportH = 600

        engine.onViewportHeightObserved(viewportH)
        engine.syncItems(initialBatch, viewportH)

        // Scroll near the top of initialBatch
        engine.applyRelativeScroll(deltaY = 4000f, viewportHeightPx = viewportH)
        val beforeAnchorKey = engine.anchorKey
        val beforeAnchorTop = engine.anchorViewportTopPx
        val beforeVisible = engine.computeVisibleWindow(viewportH)
        assertNotNull(beforeAnchorKey)
        assertTrue(engine.isNearOldestEdge(beforeVisible, thresholdItems = 10))

        // Prepend 80 older messages at the top (including a DateHeader that migrates to index 0)
        val olderBatch = makeChronologicalItems(80, idPrefix = "old", baseTs = 1_700_000_000_000L)
        val dateHeader = ChatListItem.DateHeader(dayKey = "2023-11-14", timestamp = 1_700_000_000_000L)
        val combined = listOf(dateHeader) + olderBatch + initialBatch
        engine.syncItems(combined, viewportH)

        // Visual anchor key and exact pixel position must remain completely unchanged (0px jump)
        assertEquals(beforeAnchorKey, engine.anchorKey)
        assertEquals(beforeAnchorTop, engine.anchorViewportTopPx, 0.01f)

        // Even when newly prepended upper items report very different real measured heights,
        // lower visible items MUST remain completely stationary (0.0px shift).
        val beforeLowerMap = beforeVisible.associate { it.item.stableKey to it.topPx }
        engine.recordMeasuredHeight("msg_old_79", actualHeightPx = 380, viewportHeightPx = viewportH)
        engine.recordMeasuredHeight("msg_old_78", actualHeightPx = 52, viewportHeightPx = viewportH)
        val afterVisible = engine.computeVisibleWindow(viewportH)
        for (v in afterVisible) {
            val prevTop = beforeLowerMap[v.item.stableKey]
            if (prevTop != null) {
                assertEquals("Lower message ${v.item.stableKey} must stay stationary", prevTop, v.topPx, 0.01f)
            }
        }
    }

    @Test
    fun `opening chat positions one screen downward from own read event when unread exceeds one screen`() {
        val engine = RelativeScrollEngine(
            defaultItemHeightPx = 100,
            topPaddingPx = 20,
            bottomPaddingPx = 20,
        )
        val items = makeChronologicalItems(60)
        val viewportH = 600

        // Own last read event is e_20 -> 39 unread messages below (> 1 screen)
        engine.syncInLayout(items, viewportHeightPx = viewportH, initialReadEventId = "e_20")
        val visible = engine.computeVisibleWindow(viewportH)

        // e_20 should be placed at topPaddingPx (20px) and one full screen of unread messages below it
        val readVisible = visible.firstOrNull { it.item.stableKey == "msg_e_20" }
        assertNotNull("Read marker e_20 should be visible at top of viewport", readVisible)
        assertEquals(20f, readVisible!!.topPx, 0.5f)
        assertEquals("msg_e_25", visible.last().item.stableKey)
        assertFalse("Should not be at bottom yet because unread messages continue below", engine.isNearLatest)
    }

    @Test
    fun `opening chat docks cleanly at bottom when unread tail is shorter than one screen or fully read`() {
        val engine = RelativeScrollEngine(
            defaultItemHeightPx = 100,
            topPaddingPx = 20,
            bottomPaddingPx = 20,
        )
        val items = makeChronologicalItems(60)
        val viewportH = 600

        // Own last read event is e_57 -> only 2 unread messages below (< 1 screen)
        engine.syncInLayout(items, viewportHeightPx = viewportH, initialReadEventId = "e_57")
        val visible = engine.computeVisibleWindow(viewportH)

        assertEquals("msg_e_59", visible.last().item.stableKey)
        assertEquals(580f, visible.last().bottomPx, 1f)
        assertTrue(engine.isNearLatest)
    }

    @Test
    fun `appending new messages at bottom preserves reading position when browsing history`() {
        val engine = RelativeScrollEngine(
            defaultItemHeightPx = 100,
            topPaddingPx = 20,
            bottomPaddingPx = 20,
        )
        val items = makeChronologicalItems(60)
        val viewportH = 600

        engine.onViewportHeightObserved(viewportH)
        engine.syncItems(items, viewportH)

        // User scrolls up to read history
        engine.applyRelativeScroll(deltaY = 2000f, viewportHeightPx = viewportH)
        assertFalse(engine.isNearLatest)
        val readingAnchor = engine.anchorKey
        val readingTop = engine.anchorViewportTopPx

        // New message arrives at the bottom
        val extra = makeChronologicalItems(3, idPrefix = "incoming", baseTs = 1_700_500_000_000L)
        engine.syncItems(items + extra, viewportH)

        // User's reading anchor must not move
        assertEquals(readingAnchor, engine.anchorKey)
        assertEquals(readingTop, engine.anchorViewportTopPx, 0.01f)

        // Now jump back to latest; another incoming message should stay docked at bottom
        engine.anchorToLatest(viewportH)
        assertTrue(engine.isNearLatest)
        val extra2 = makeChronologicalItems(1, idPrefix = "incoming2", baseTs = 1_700_600_000_000L)
        engine.syncItems(items + extra + extra2, viewportH)
        val visibleAfterLatest = engine.computeVisibleWindow(viewportH)
        assertEquals("msg_incoming2_0", visibleAfterLatest.last().item.stableKey)
    }

    @Test
    fun `viewport resize keeps bottom messages anchored when keyboard opens or closes`() {
        val engine = RelativeScrollEngine(
            defaultItemHeightPx = 100,
            topPaddingPx = 20,
            bottomPaddingPx = 20,
        )
        val items = makeChronologicalItems(30)
        engine.onViewportHeightObserved(1000)
        engine.syncItems(items, 1000)
        assertEquals("msg_e_29", engine.computeVisibleWindow(1000).last().item.stableKey)

        // Keyboard opens -> viewport shrinks from 1000px to 550px
        engine.onViewportHeightObserved(550)
        val visibleShrunk = engine.computeVisibleWindow(550)
        assertEquals("msg_e_29", visibleShrunk.last().item.stableKey)
        val latestBottom = visibleShrunk.last().topPx + visibleShrunk.last().estimatedHeightPx
        assertEquals(530f, latestBottom, 1.5f)
    }

    @Test
    fun `async message render cache computes rich blocks off main thread and enforces bounded LRU`() = runBlocking {
        val items = makeChronologicalItems(300)
        val sample = items[0].message

        assertEquals(null, AsyncMessageRenderCache.peek(sample))
        val prepared = AsyncMessageRenderCache.prepare(sample)
        assertTrue(prepared.blocks.isNotEmpty())
        assertTrue(prepared.timeLabel.isNotBlank())
        assertEquals(prepared, AsyncMessageRenderCache.peek(sample))

        // Populate beyond LRU cap (256)
        for (item in items) {
            AsyncMessageRenderCache.prepare(item.message)
        }
        assertTrue("Cache size should remain bounded <= 256", AsyncMessageRenderCache.sizeForTest() <= 256)

        // Local echo -> remote eventId transition in the same minute must hit the exact same cache key
        val localEcho = sample.copy(eventId = "txn_local_123")
        val remoteEcho = sample.copy(eventId = "\$remote_server_456")
        val preparedEcho = AsyncMessageRenderCache.prepare(localEcho)
        assertEquals(preparedEcho, AsyncMessageRenderCache.peek(remoteEcho))
    }

    @Test
    fun `media and reply quote corner radii derive dynamically from bubble corner radius`() {
        assertEquals(12, computeInnerMediaCornerRadiusDp(16))
        assertEquals(2, computeInnerMediaCornerRadiusDp(4))
        assertEquals(2, computeInnerMediaCornerRadiusDp(2))
        assertEquals(18, computeInnerMediaCornerRadiusDp(22))

        assertTrue(computeReplyQuoteCornerRadiusDp(16) > computeReplyQuoteCornerRadiusDp(4))
        assertEquals(2f, computeReplyQuoteCornerRadiusDp(2), 0.01f)
        assertTrue(computeStandaloneReplyCardCornerRadiusDp(20) > computeStandaloneReplyCardCornerRadiusDp(6))
    }

    @Test
    fun `context menu anchors below or above message without overlapping spotlighted message`() {
        // Message near upper-middle: plenty of space below -> menu below message, reactions above
        val below = computeContextMenuPlacement(
            anchorTopPx = 400,
            anchorHeightPx = 120,
            reactionHeightPx = 90,
            menuHeightPx = 320,
            safeTopPx = 80,
            safeBottomPx = 1800,
            gapPx = 16,
        )
        assertFalse(below.menuAboveMessage)
        assertEquals(400, below.messageTopPx)
        assertEquals(536, below.menuTopPx)
        assertTrue(below.reactionTopPx!! + 90 <= below.messageTopPx)

        // Message near bottom: no space below -> menu above message, reactions above menu
        val above = computeContextMenuPlacement(
            anchorTopPx = 1620,
            anchorHeightPx = 120,
            reactionHeightPx = 90,
            menuHeightPx = 320,
            safeTopPx = 80,
            safeBottomPx = 1800,
            gapPx = 16,
        )
        assertTrue(above.menuAboveMessage)
        assertEquals(1620, above.messageTopPx)
        assertTrue(above.menuTopPx + 320 <= above.messageTopPx)
        assertTrue(above.reactionTopPx!! + 90 <= above.menuTopPx)
    }

    @Test
    fun `interactive swipe back uses combined velocity and position like Telegram`() {
        val width = 1080f
        val density = 3f // 1dp = 3px

        // Small slow drag -> cancel
        assertFalse(shouldCompleteSwipeBack(offsetX = 120f, velocityX = 80f, containerWidthPx = width, densityDpToPx = density))

        // Drag past 35% with 0 velocity -> complete
        assertTrue(shouldCompleteSwipeBack(offsetX = 400f, velocityX = 0f, containerWidthPx = width, densityDpToPx = density))

        // Past halfway, but user rapidly flicks back left -> cancel
        assertFalse(shouldCompleteSwipeBack(offsetX = 620f, velocityX = -1800f, containerWidthPx = width, densityDpToPx = density))

        // Short drag + fast rightward fling -> complete
        assertTrue(shouldCompleteSwipeBack(offsetX = 110f, velocityX = 1400f, containerWidthPx = width, densityDpToPx = density))

        // Moderate drag (28%) + moderate rightward speed -> combined projection completes
        assertTrue(shouldCompleteSwipeBack(offsetX = 310f, velocityX = 1000f, containerWidthPx = width, densityDpToPx = density))
    }

    @Test
    fun `swipe back exclusion registry ignores slider region and behind parallax aligns seamlessly`() {
        val registry = SwipeBackExclusionRegistry()
        val sliderToken = Any()
        registry.register(sliderToken, androidx.compose.ui.geometry.Rect(40f, 600f, 1040f, 920f))

        // Inside slider card -> excluded from swipe-back
        assertTrue(registry.isPointExcluded(androidx.compose.ui.geometry.Offset(320f, 760f)))
        // Above or below slider card -> allowed to trigger swipe-back
        assertFalse(registry.isPointExcluded(androidx.compose.ui.geometry.Offset(320f, 400f)))
        assertFalse(registry.isPointExcluded(androidx.compose.ui.geometry.Offset(320f, 1100f)))

        registry.unregister(sliderToken)
        assertFalse(registry.isPointExcluded(androidx.compose.ui.geometry.Offset(320f, 760f)))

        // Underlying screen parallax: -25% at progress=0, smoothly reaches 0px at progress=1
        assertEquals(-270f, computeBehindParallaxOffsetPx(0f, 1080f), 0.1f)
        assertEquals(-135f, computeBehindParallaxOffsetPx(0.5f, 1080f), 0.1f)
        assertEquals(0f, computeBehindParallaxOffsetPx(1f, 1080f), 0.01f)
    }

    @Test
    fun `sending message with scrollToLatestSignal docks immediately even when scrolled up and resizing viewport`() {
        val engine = RelativeScrollEngine(
            defaultItemHeightPx = 100,
            topPaddingPx = 20,
            bottomPaddingPx = 20,
        )
        val initial = makeChronologicalItems(60)
        val viewportBefore = 700
        engine.syncInLayout(initial, viewportHeightPx = viewportBefore, initialReadEventId = "e_15")

        // User scrolls up into older history
        engine.applyRelativeScroll(deltaY = 800f, viewportHeightPx = viewportBefore)
        assertFalse(engine.isNearLatest)

        // User sends a new message while clearing reply preview (viewport expands from 700 -> 820)
        val optimistic = ChatListItem.MessageItem(
            message = TimelineMessage(
                eventId = "optimistic_txt_1",
                roomId = "!room:matrix.org",
                senderId = "@bob:matrix.org",
                senderName = "Bob",
                isMine = true,
                timestamp = 1_700_900_000_000L,
                kind = MessageKind.Text(body = "Hello bottom"),
            ),
            groupPosition = BubbleGroupPosition.SINGLE,
            showSenderHeader = false,
            showAvatar = false,
            hasTail = true,
        )
        val viewportAfter = 820
        val updated = initial + optimistic
        engine.syncInLayout(
            newChronologicalItems = updated,
            viewportHeightPx = viewportAfter,
            initialReadEventId = "e_15",
            scrollToLatestSignal = 1L,
        )

        val visible = engine.computeVisibleWindow(viewportAfter)
        assertEquals("msg_optimistic_txt_1", visible.last().item.stableKey)
        // Must dock cleanly at viewportAfter - bottomPaddingPx (800f), never pushed off-screen by +deltaH
        assertEquals(800f, visible.last().bottomPx, 0.5f)
        assertTrue(engine.isNearLatest)
        assertFalse(engine.needsSync(updated, "e_15", 1L))
    }

    @Test
    fun `replacing optimistic outgoing message with real eventId preserves bottom dock and measured height without jumping back to initialReadEventId`() {
        val engine = RelativeScrollEngine(
            defaultItemHeightPx = 100,
            topPaddingPx = 20,
            bottomPaddingPx = 20,
        )
        val base = makeChronologicalItems(60)
        val viewportH = 600
        // Chat opened at read marker e_10 (plenty of unread below)
        engine.syncInLayout(base, viewportHeightPx = viewportH, initialReadEventId = "e_10")

        // User sends an optimistic message
        val optimistic = ChatListItem.MessageItem(
            message = TimelineMessage(
                eventId = "optimistic_txt_42",
                roomId = "!room:matrix.org",
                senderId = "@bob:matrix.org",
                senderName = "Bob",
                isMine = true,
                timestamp = 1_700_900_000_000L,
                kind = MessageKind.Text(body = "Multi-line\nsent message"),
            ),
            groupPosition = BubbleGroupPosition.SINGLE,
            showSenderHeader = false,
            showAvatar = false,
            hasTail = true,
        )
        engine.syncInLayout(
            newChronologicalItems = base + optimistic,
            viewportHeightPx = viewportH,
            initialReadEventId = "e_10",
            scrollToLatestSignal = 1L,
        )
        // Record real measured height of optimistic bubble (168px instead of 100px estimate)
        engine.recordMeasuredHeight("msg_optimistic_txt_42", actualHeightPx = 168, viewportHeightPx = viewportH)
        val visibleBeforeSwap = engine.computeVisibleWindow(viewportH)
        assertEquals("msg_optimistic_txt_42", visibleBeforeSwap.last().item.stableKey)
        assertEquals(580f, visibleBeforeSwap.last().bottomPx, 0.5f)
        assertEquals(168, visibleBeforeSwap.last().estimatedHeightPx)

        // SDK replaces optimistic_txt_42 with server event $real_server_42 -> old anchor key disappears
        val realEvent = optimistic.copy(
            message = optimistic.message.copy(eventId = "\$real_server_42"),
        )
        engine.syncInLayout(
            newChronologicalItems = base + realEvent,
            viewportHeightPx = viewportH,
            initialReadEventId = "e_10",
            scrollToLatestSignal = 1L,
        )

        val visibleAfterSwap = engine.computeVisibleWindow(viewportH)
        assertEquals("msg_\$real_server_42", visibleAfterSwap.last().item.stableKey)
        assertEquals(580f, visibleAfterSwap.last().bottomPx, 0.5f)
        // Inherited exact measured height -> 0px vertical jitter during swap
        assertEquals(168, visibleAfterSwap.last().estimatedHeightPx)
        assertTrue(engine.isNearLatest)
    }

    @Test
    fun `removing current anchor while browsing history falls back to neighboring message instead of initialReadEventId`() {
        val engine = RelativeScrollEngine(
            defaultItemHeightPx = 100,
            topPaddingPx = 20,
            bottomPaddingPx = 20,
        )
        val items = makeChronologicalItems(60)
        val viewportH = 600
        engine.syncInLayout(items, viewportHeightPx = viewportH, initialReadEventId = "e_5")

        // User scrolls into middle of history
        engine.applyRelativeScroll(deltaY = -2000f, viewportHeightPx = viewportH)
        val currentAnchorKey = engine.anchorKey!!
        assertNotEquals("msg_e_5", currentAnchorKey)
        assertFalse(engine.isNearLatest)

        // Current anchor item is removed from dataset
        val filtered = items.filterNot { it.stableKey == currentAnchorKey }
        engine.syncInLayout(filtered, viewportHeightPx = viewportH, initialReadEventId = "e_5")

        val visibleAfterRemoval = engine.computeVisibleWindow(viewportH)
        assertTrue(visibleAfterRemoval.none { it.item.stableKey == "msg_e_5" })
        assertFalse(engine.isNearLatest)
    }
}
