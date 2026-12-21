package com.vectogram.feature.chat

import android.content.Context

/**
 * Pure layout result for the shared bottom tray beneath the chat composer input bar.
 *
 * The IME and the emoji/sticker panel share the exact same bottom tray region anchored to the
 * bottom edge of the screen:
 * - Keyboard -> Panel: panel renders underneath at [panelTotalHeightPx] (matching the remembered
 *   keyboard height) while the IME slides down, revealing the panel with 0px composer movement.
 * - Panel -> Keyboard: panel stays in place at [panelTotalHeightPx] while the IME slides up over
 *   it; once the IME covers the panel (or settles), the panel closes silently with 0px movement.
 */
data class ComposerTrayLayout(
    val panelTotalHeightPx: Int,
    val showPanelContent: Boolean,
    val targetTrayHeightPx: Int,
    val shouldAnimateHeightChange: Boolean,
)

/**
 * Computes the shared bottom tray dimensions and animation policy for the chat composer.
 */
fun computeComposerBottomTrayLayout(
    bottomPanel: ChatBottomPanel,
    imeBottomPx: Int,
    previousImeBottomPx: Int,
    navBottomPx: Int,
    rememberedKeyboardHeightPx: Int,
    defaultPanelContentHeightPx: Int,
    isSwitchingToKeyboard: Boolean,
    isHidingKeyboardForPanel: Boolean,
): ComposerTrayLayout {
    val safeNav = navBottomPx.coerceAtLeast(0)
    val safeIme = imeBottomPx.coerceAtLeast(0)
    val safePrevIme = previousImeBottomPx.coerceAtLeast(0)

    val panelTotalHeightPx = if (rememberedKeyboardHeightPx > 0) {
        maxOf(rememberedKeyboardHeightPx, safeNav)
    } else {
        defaultPanelContentHeightPx.coerceAtLeast(0) + safeNav
    }

    val showPanelContent = bottomPanel != ChatBottomPanel.NONE
    val targetTrayHeightPx = if (showPanelContent) {
        maxOf(safeIme, panelTotalHeightPx, safeNav)
    } else {
        maxOf(safeIme, safeNav)
    }

    val imeDrivingNow = safeIme > safeNav
    val imeWasDriving = safePrevIme > safeNav
    val shouldAnimate = !imeDrivingNow &&
        !imeWasDriving &&
        !isSwitchingToKeyboard &&
        !isHidingKeyboardForPanel

    return ComposerTrayLayout(
        panelTotalHeightPx = panelTotalHeightPx,
        showPanelContent = showPanelContent,
        targetTrayHeightPx = targetTrayHeightPx,
        shouldAnimateHeightChange = shouldAnimate,
    )
}

/**
 * Returns true when an incoming IME height is a valid, full soft-keyboard height worth memorizing
 * (filtering out zero/navigation-bar heights, tiny floating bars, or bogus split-screen spikes).
 */
fun isValidKeyboardHeightPx(
    heightPx: Int,
    navBottomPx: Int,
    minKeyboardHeightPx: Int,
    maxKeyboardHeightPx: Int,
): Boolean {
    val lowerBound = maxOf(minKeyboardHeightPx, navBottomPx + (minKeyboardHeightPx / 2))
    val upperBound = maxKeyboardHeightPx.coerceAtLeast(lowerBound)
    return heightPx in lowerBound..upperBound
}

/**
 * Returns true when the sliding-in IME has sufficiently covered the open emoji/sticker panel
 * (or finished settling at its full height) so the panel can be silently dismissed without moving
 * the composer bar.
 */
fun shouldSilentlyDismissPanelForIme(
    bottomPanel: ChatBottomPanel,
    isHidingKeyboardForPanel: Boolean,
    imeBottomPx: Int,
    panelTotalHeightPx: Int,
    minValidKeyboardHeightPx: Int,
    imeSettled: Boolean,
): Boolean {
    if (bottomPanel == ChatBottomPanel.NONE || isHidingKeyboardForPanel) return false
    if (imeBottomPx < minValidKeyboardHeightPx) return false
    // Either the IME already covers the entire panel height, or the IME animation has settled
    // at a keyboard height slightly shorter than the initial default panel height.
    return imeBottomPx >= panelTotalHeightPx || imeSettled
}

/**
 * Process-wide + SharedPreferences-backed memory of the last observed system soft keyboard height
 * (stored separately for portrait and landscape orientations).
 */
object KeyboardHeightMemory {
    private const val PREFS_NAME = "vectogram_keyboard_metrics"
    private const val KEY_PORTRAIT_PX = "keyboard_height_px_portrait"
    private const val KEY_LANDSCAPE_PX = "keyboard_height_px_landscape"

    @Volatile
    private var portraitHeightPx: Int = 0

    @Volatile
    private var landscapeHeightPx: Int = 0

    @Volatile
    private var loadedFromDisk: Boolean = false

    fun get(context: Context, isLandscape: Boolean): Int {
        ensureLoaded(context)
        return if (isLandscape) landscapeHeightPx else portraitHeightPx
    }

    fun record(context: Context, isLandscape: Boolean, heightPx: Int) {
        if (heightPx <= 0) return
        ensureLoaded(context)
        val previous = if (isLandscape) landscapeHeightPx else portraitHeightPx
        if (previous == heightPx) return
        if (isLandscape) {
            landscapeHeightPx = heightPx
        } else {
            portraitHeightPx = heightPx
        }
        runCatching {
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putInt(if (isLandscape) KEY_LANDSCAPE_PX else KEY_PORTRAIT_PX, heightPx)
                .apply()
        }
    }

    private fun ensureLoaded(context: Context) {
        if (loadedFromDisk) return
        synchronized(this) {
            if (loadedFromDisk) return
            runCatching {
                val prefs = context.applicationContext
                    .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                portraitHeightPx = prefs.getInt(KEY_PORTRAIT_PX, 0).coerceAtLeast(0)
                landscapeHeightPx = prefs.getInt(KEY_LANDSCAPE_PX, 0).coerceAtLeast(0)
            }
            loadedFromDisk = true
        }
    }
}
