package com.vectogram.feature.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyboardPanelControllerTest {

    @Test
    fun `panel uses default height plus navigation bar before keyboard is ever opened`() {
        val layout = computeComposerBottomTrayLayout(
            bottomPanel = ChatBottomPanel.EMOJI,
            imeBottomPx = 0,
            previousImeBottomPx = 0,
            navBottomPx = 72,
            rememberedKeyboardHeightPx = 0,
            defaultPanelContentHeightPx = 876,
            isSwitchingToKeyboard = false,
            isHidingKeyboardForPanel = false,
        )

        assertEquals(948, layout.panelTotalHeightPx)
        assertEquals(948, layout.targetTrayHeightPx)
        assertTrue(layout.showPanelContent)
        assertTrue(layout.shouldAnimateHeightChange)
    }

    @Test
    fun `panel adopts remembered keyboard height once keyboard has been opened`() {
        val layout = computeComposerBottomTrayLayout(
            bottomPanel = ChatBottomPanel.STICKERS,
            imeBottomPx = 0,
            previousImeBottomPx = 0,
            navBottomPx = 72,
            rememberedKeyboardHeightPx = 990,
            defaultPanelContentHeightPx = 876,
            isSwitchingToKeyboard = false,
            isHidingKeyboardForPanel = false,
        )

        assertEquals(990, layout.panelTotalHeightPx)
        assertEquals(990, layout.targetTrayHeightPx)
        assertTrue(layout.showPanelContent)
    }

    @Test
    fun `keyboard to panel handoff keeps composer height completely stationary while IME slides out`() {
        val keyboardHeight = 960
        val navHeight = 64

        // Simulate IME sliding from 960px down to 0px while panel is already open underneath
        val frames = listOf(960, 780, 520, 260, 64, 0)
        var prevIme = keyboardHeight
        for (ime in frames) {
            val layout = computeComposerBottomTrayLayout(
                bottomPanel = ChatBottomPanel.EMOJI,
                imeBottomPx = ime,
                previousImeBottomPx = prevIme,
                navBottomPx = navHeight,
                rememberedKeyboardHeightPx = keyboardHeight,
                defaultPanelContentHeightPx = 876,
                isSwitchingToKeyboard = false,
                isHidingKeyboardForPanel = true,
            )
            assertEquals("Composer tray height must stay locked at keyboard height", keyboardHeight, layout.targetTrayHeightPx)
            assertTrue(layout.showPanelContent)
            assertFalse("No competing Compose animation during IME slide-out", layout.shouldAnimateHeightChange)
            prevIme = ime
        }
    }

    @Test
    fun `panel to keyboard handoff keeps composer stationary while IME slides over panel then silently dismisses panel`() {
        val keyboardHeight = 960
        val navHeight = 64
        val minValidKeyboard = 450

        // IME slides up from 0 -> 960 over the open panel
        val slideUpFrames = listOf(0, 180, 480, 760, 960)
        var prevIme = 0
        for (ime in slideUpFrames) {
            val layout = computeComposerBottomTrayLayout(
                bottomPanel = ChatBottomPanel.STICKERS,
                imeBottomPx = ime,
                previousImeBottomPx = prevIme,
                navBottomPx = navHeight,
                rememberedKeyboardHeightPx = keyboardHeight,
                defaultPanelContentHeightPx = 876,
                isSwitchingToKeyboard = true,
                isHidingKeyboardForPanel = false,
            )
            assertEquals("Tray height must stay locked at 960px while IME slides over panel", keyboardHeight, layout.targetTrayHeightPx)
            assertFalse(layout.shouldAnimateHeightChange)

            val shouldDismiss = shouldSilentlyDismissPanelForIme(
                bottomPanel = ChatBottomPanel.STICKERS,
                isHidingKeyboardForPanel = false,
                imeBottomPx = ime,
                panelTotalHeightPx = layout.panelTotalHeightPx,
                minValidKeyboardHeightPx = minValidKeyboard,
                imeSettled = false,
            )
            if (ime < keyboardHeight) {
                assertFalse("Panel must stay underneath until IME fully covers it", shouldDismiss)
            } else {
                assertTrue("Panel should silently dismiss once IME reaches full panel height", shouldDismiss)
            }
            prevIme = ime
        }

        // After silent dismissal, tray height with NONE panel + IME at 960px is still 960px (0px shift!)
        val afterDismiss = computeComposerBottomTrayLayout(
            bottomPanel = ChatBottomPanel.NONE,
            imeBottomPx = keyboardHeight,
            previousImeBottomPx = keyboardHeight,
            navBottomPx = navHeight,
            rememberedKeyboardHeightPx = keyboardHeight,
            defaultPanelContentHeightPx = 876,
            isSwitchingToKeyboard = false,
            isHidingKeyboardForPanel = false,
        )
        assertEquals(keyboardHeight, afterDismiss.targetTrayHeightPx)
        assertFalse(afterDismiss.showPanelContent)
    }

    @Test
    fun `panel dismissal is blocked while keyboard is sliding out to reveal panel`() {
        assertFalse(
            shouldSilentlyDismissPanelForIme(
                bottomPanel = ChatBottomPanel.EMOJI,
                isHidingKeyboardForPanel = true,
                imeBottomPx = 960,
                panelTotalHeightPx = 960,
                minValidKeyboardHeightPx = 450,
                imeSettled = true,
            ),
        )
    }

    @Test
    fun `panel dismisses once settled even if real keyboard is shorter than initial default height`() {
        // Default panel was 948px before keyboard was ever opened; real keyboard settled at 780px
        assertFalse(
            shouldSilentlyDismissPanelForIme(
                bottomPanel = ChatBottomPanel.EMOJI,
                isHidingKeyboardForPanel = false,
                imeBottomPx = 780,
                panelTotalHeightPx = 948,
                minValidKeyboardHeightPx = 450,
                imeSettled = false,
            ),
        )
        assertTrue(
            shouldSilentlyDismissPanelForIme(
                bottomPanel = ChatBottomPanel.EMOJI,
                isHidingKeyboardForPanel = false,
                imeBottomPx = 780,
                panelTotalHeightPx = 948,
                minValidKeyboardHeightPx = 450,
                imeSettled = true,
            ),
        )
    }

    @Test
    fun `keyboard height validation rejects nav bar and mid-animation low frames`() {
        assertFalse(isValidKeyboardHeightPx(heightPx = 0, navBottomPx = 72, minKeyboardHeightPx = 450, maxKeyboardHeightPx = 1600))
        assertFalse(isValidKeyboardHeightPx(heightPx = 72, navBottomPx = 72, minKeyboardHeightPx = 450, maxKeyboardHeightPx = 1600))
        assertFalse(isValidKeyboardHeightPx(heightPx = 280, navBottomPx = 72, minKeyboardHeightPx = 450, maxKeyboardHeightPx = 1600))
        assertTrue(isValidKeyboardHeightPx(heightPx = 920, navBottomPx = 72, minKeyboardHeightPx = 450, maxKeyboardHeightPx = 1600))
        assertFalse(isValidKeyboardHeightPx(heightPx = 1900, navBottomPx = 72, minKeyboardHeightPx = 450, maxKeyboardHeightPx = 1600))
    }
}
