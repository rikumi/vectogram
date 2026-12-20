package com.vectogram.feature.chat

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vectogram.core.design.VectogramIcons
import com.vectogram.core.design.VectogramTheme
import com.vectogram.core.model.MessageKind
import com.vectogram.core.model.ReactionItem
import com.vectogram.core.model.TimelineMessage
import kotlin.math.roundToInt
import com.vectogram.core.design.R as DesignR

val QuickReactionEmojis: List<String> = listOf("👍", "❤️", "🔥", "😂", "😮", "😢", "🎉")

/**
 * Pure placement coordinates for Telegram-style anchored context menu with spotlighted message.
 */
data class ContextMenuPlacement(
    val messageTopPx: Int,
    val reactionTopPx: Int?,
    val menuTopPx: Int,
    val menuAboveMessage: Boolean,
)

/**
 * Computes non-overlapping vertical positions so the action menu appears directly below or above
 * the selected message while keeping the spotlighted message fully unobstructed and inside safe bounds.
 */
fun computeContextMenuPlacement(
    anchorTopPx: Int,
    anchorHeightPx: Int,
    reactionHeightPx: Int,
    menuHeightPx: Int,
    safeTopPx: Int,
    safeBottomPx: Int,
    gapPx: Int,
): ContextMenuPlacement {
    val safeHeight = (safeBottomPx - safeTopPx).coerceAtLeast(1)
    val hasReactions = reactionHeightPx > 0
    val reactionBlockH = if (hasReactions) reactionHeightPx + gapPx else 0
    val totalStackedH = reactionBlockH + anchorHeightPx + gapPx + menuHeightPx

    val anchorBottomPx = anchorTopPx + anchorHeightPx
    val spaceBelow = safeBottomPx - anchorBottomPx
    val spaceAbove = anchorTopPx - safeTopPx

    // Case 1: Enough room below the message -> menu below message, reactions above message
    if (spaceBelow >= menuHeightPx + gapPx) {
        val minMsgTop = safeTopPx + reactionBlockH
        val maxMsgTop = (safeBottomPx - anchorHeightPx - gapPx - menuHeightPx).coerceAtLeast(minMsgTop)
        val msgTop = anchorTopPx.coerceIn(minMsgTop, maxMsgTop)
        val reactTop = if (hasReactions) (msgTop - gapPx - reactionHeightPx).coerceAtLeast(safeTopPx) else null
        val menuTop = (msgTop + anchorHeightPx + gapPx).coerceAtMost(safeBottomPx - menuHeightPx)
        return ContextMenuPlacement(
            messageTopPx = msgTop,
            reactionTopPx = reactTop,
            menuTopPx = menuTop,
            menuAboveMessage = false,
        )
    }

    // Case 2: Not enough room below, enough room above -> menu above message, reactions above menu
    if (spaceAbove >= menuHeightPx + gapPx + reactionBlockH) {
        val maxMsgTop = (safeBottomPx - anchorHeightPx).coerceAtLeast(safeTopPx + menuHeightPx + gapPx + reactionBlockH)
        val minMsgTop = safeTopPx + menuHeightPx + gapPx + reactionBlockH
        val msgTop = anchorTopPx.coerceIn(minMsgTop, maxMsgTop)
        val menuTop = msgTop - gapPx - menuHeightPx
        val reactTop = if (hasReactions) (menuTop - gapPx - reactionHeightPx).coerceAtLeast(safeTopPx) else null
        return ContextMenuPlacement(
            messageTopPx = msgTop,
            reactionTopPx = reactTop,
            menuTopPx = menuTop,
            menuAboveMessage = true,
        )
    }

    // Case 3: Entire stack fits in safe viewport -> shift minimally to fit with menu below/above
    if (totalStackedH <= safeHeight) {
        val preferAbove = spaceAbove > spaceBelow
        return if (preferAbove) {
            val msgTop = (safeBottomPx - anchorHeightPx).coerceAtLeast(safeTopPx + reactionBlockH + menuHeightPx + gapPx)
            val menuTop = msgTop - gapPx - menuHeightPx
            val reactTop = if (hasReactions) (menuTop - gapPx - reactionHeightPx).coerceAtLeast(safeTopPx) else null
            ContextMenuPlacement(
                messageTopPx = msgTop,
                reactionTopPx = reactTop,
                menuTopPx = menuTop,
                menuAboveMessage = true,
            )
        } else {
            val minMsgTop = safeTopPx + reactionBlockH
            val maxMsgTop = (safeBottomPx - anchorHeightPx - gapPx - menuHeightPx).coerceAtLeast(minMsgTop)
            val msgTop = anchorTopPx.coerceIn(minMsgTop, maxMsgTop)
            val reactTop = if (hasReactions) (msgTop - gapPx - reactionHeightPx).coerceAtLeast(safeTopPx) else null
            val menuTop = msgTop + anchorHeightPx + gapPx
            ContextMenuPlacement(
                messageTopPx = msgTop,
                reactionTopPx = reactTop,
                menuTopPx = menuTop,
                menuAboveMessage = false,
            )
        }
    }

    // Case 4: Very tall message taller than remaining space -> pin menu cleanly at bottom/top edge
    return if (spaceAbove > spaceBelow) {
        val reactTop = if (hasReactions) safeTopPx else null
        val menuTop = safeTopPx + reactionBlockH
        val msgTop = (menuTop + menuHeightPx + gapPx).coerceAtMost(safeBottomPx - (anchorHeightPx / 3).coerceAtLeast(40))
        ContextMenuPlacement(
            messageTopPx = msgTop,
            reactionTopPx = reactTop,
            menuTopPx = menuTop,
            menuAboveMessage = true,
        )
    } else {
        val menuTop = (safeBottomPx - menuHeightPx).coerceAtLeast(safeTopPx)
        val msgTop = (menuTop - gapPx - anchorHeightPx).coerceAtLeast(safeTopPx + reactionBlockH)
        val reactTop = if (hasReactions) (msgTop - gapPx - reactionHeightPx).coerceAtLeast(safeTopPx) else null
        ContextMenuPlacement(
            messageTopPx = msgTop,
            reactionTopPx = reactTop,
            menuTopPx = menuTop,
            menuAboveMessage = false,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MessageReactionsRow(
    reactions: List<ReactionItem>,
    onToggleReaction: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (reactions.isEmpty()) return
    val colors = VectogramTheme.colors

    FlowRow(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        reactions.forEach { reaction ->
            val bg = if (reaction.isSentByMe) colors.reactionChipSelectedBg else colors.reactionChipBg
            val fg = if (reaction.isSentByMe) colors.reactionChipSelectedText else colors.reactionChipText
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(14.dp))
                    .background(bg)
                    .clickable { onToggleReaction(reaction.key) }
                    .padding(horizontal = 8.dp, vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = reaction.key,
                    fontSize = 13.5.sp,
                )
                Text(
                    text = reaction.count.toString(),
                    color = fg,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

/**
 * Telegram Android 12.1.1 spotlighted message context menu:
 * - Dims the background while re-rendering the selected message above the scrim at full brightness.
 * - Anchors the reaction pill and action menu card directly above/below the selected message.
 */
@Composable
fun MessageContextOverlay(
    message: TimelineMessage,
    anchorBoundsInRoot: Rect?,
    isStickerFavorited: Boolean,
    onDismiss: () -> Unit,
    onSelectReaction: (String) -> Unit,
    onReply: () -> Unit,
    onCopy: (() -> Unit)?,
    onCopySource: (() -> Unit)? = null,
    onToggleFavoriteSticker: (() -> Unit)?,
    onViewStickerPack: (() -> Unit)?,
    onSaveAttachmentViaSaf: (() -> Unit)?,
    onEdit: (() -> Unit)?,
    onDelete: (() -> Unit)?,
    spotlightMessageContent: (@Composable () -> Unit)? = null,
) {
    val colors = VectogramTheme.colors
    val density = LocalDensity.current
    val statusBarTopPx = WindowInsets.statusBars.getTop(density)
    val navBarBottomPx = WindowInsets.navigationBars.getBottom(density)
    val myReactions = remember(message.reactions) {
        message.reactions.filter { it.isSentByMe }.mapTo(mutableSetOf()) { it.key }
    }
    val showReactions = message.kind !is MessageKind.Redacted && message.kind !is MessageKind.Notice

    val enterProgress = remember(message.eventId) { Animatable(0f) }
    BackHandler(onBack = onDismiss)
    LaunchedEffect(message.eventId) {
        enterProgress.animateTo(
            targetValue = 1f,
            animationSpec = tween(durationMillis = 170, easing = FastOutSlowInEasing),
        )
    }

    val p = enterProgress.value

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.44f * p))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onDismiss,
            ),
    ) {
        val horizontalMarginPx = with(density) { 8.dp.roundToPx() }
        val menuEdgeMarginPx = with(density) { 14.dp.roundToPx() }
        val gapPx = with(density) { 8.dp.roundToPx() }
        val safeEdgePadPx = with(density) { 10.dp.roundToPx() }

        Layout(
            modifier = Modifier.fillMaxSize(),
            content = {
                // Slot 0: Spotlighted selected message rendered ABOVE the dark scrim (never dimmed)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = onDismiss,
                        ),
                ) {
                    spotlightMessageContent?.invoke()
                }

                // Slot 1: Floating quick emoji reaction pill (zero-size when hidden)
                if (showReactions) {
                    Surface(
                        shape = RoundedCornerShape(26.dp),
                        color = colors.surface,
                        shadowElevation = 8.dp,
                        modifier = Modifier
                            .graphicsLayer {
                                alpha = p
                                val s = 0.90f + 0.10f * p
                                scaleX = s
                                scaleY = s
                            }
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = {},
                            ),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            QuickReactionEmojis.forEach { emoji ->
                                val selected = emoji in myReactions
                                Box(
                                    modifier = Modifier
                                        .size(38.dp)
                                        .clip(CircleShape)
                                        .background(
                                            if (selected) colors.primaryAccent.copy(alpha = 0.2f) else Color.Transparent,
                                        )
                                        .clickable { onSelectReaction(emoji) },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = emoji,
                                        fontSize = 22.sp,
                                    )
                                }
                            }
                        }
                    }
                } else {
                    Box(modifier = Modifier.size(0.dp))
                }

                // Slot 2: Action menu card anchored above/below the message
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = colors.surface,
                    shadowElevation = 8.dp,
                    modifier = Modifier
                        .widthIn(min = 216.dp, max = 272.dp)
                        .graphicsLayer {
                            alpha = p
                            val s = 0.92f + 0.08f * p
                            scaleX = s
                            scaleY = s
                        }
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = {},
                        ),
                ) {
                    Column(modifier = Modifier.padding(vertical = 4.dp)) {
                        ContextActionRow(
                            icon = VectogramIcons.Reply,
                            label = stringResource(DesignR.string.action_reply),
                            tint = colors.textPrimary,
                            onClick = onReply,
                        )

                        if (onCopy != null) {
                            ContextActionRow(
                                icon = VectogramIcons.Copy,
                                label = stringResource(DesignR.string.action_copy),
                                tint = colors.textPrimary,
                                onClick = onCopy,
                            )
                        }

                        if (onCopySource != null) {
                            ContextActionRow(
                                icon = VectogramIcons.Info,
                                label = stringResource(DesignR.string.action_copy_source),
                                tint = colors.textPrimary,
                                onClick = onCopySource,
                            )
                        }

                        if (onToggleFavoriteSticker != null) {
                            ContextActionRow(
                                icon = if (isStickerFavorited) VectogramIcons.FavoritesFilled else VectogramIcons.Favorites,
                                label = if (isStickerFavorited) {
                                    stringResource(DesignR.string.action_remove_fav_sticker)
                                } else {
                                    stringResource(DesignR.string.action_save_sticker)
                                },
                                tint = colors.textPrimary,
                                onClick = onToggleFavoriteSticker,
                            )
                        }

                        if (onViewStickerPack != null) {
                            ContextActionRow(
                                icon = VectogramIcons.StickerFold,
                                label = stringResource(DesignR.string.action_view_sticker_pack),
                                tint = colors.primaryAccent,
                                onClick = onViewStickerPack,
                            )
                        }

                        if (onSaveAttachmentViaSaf != null) {
                            ContextActionRow(
                                icon = VectogramIcons.Download,
                                label = stringResource(DesignR.string.action_save_as),
                                tint = colors.textPrimary,
                                onClick = onSaveAttachmentViaSaf,
                            )
                        }

                        if (onEdit != null) {
                            ContextActionRow(
                                icon = VectogramIcons.Edit,
                                label = stringResource(DesignR.string.action_edit),
                                tint = colors.textPrimary,
                                onClick = onEdit,
                            )
                        }

                        if (onDelete != null) {
                            HorizontalDivider(
                                color = colors.divider,
                                modifier = Modifier.padding(vertical = 2.dp),
                            )
                            ContextActionRow(
                                icon = VectogramIcons.Delete,
                                label = stringResource(DesignR.string.action_delete),
                                tint = colors.danger,
                                onClick = onDelete,
                            )
                        }
                    }
                }
            },
        ) { measurables, constraints ->
            val maxW = constraints.maxWidth
            val maxH = constraints.maxHeight
            val loose = constraints.copy(minWidth = 0, minHeight = 0)

            val msgPlaceable = measurables[0].measure(
                constraints.copy(minWidth = maxW, maxWidth = maxW, minHeight = 0),
            )
            val reactPlaceable = measurables[1].measure(
                loose.copy(maxWidth = (maxW - menuEdgeMarginPx * 2).coerceAtLeast(0)),
            )
            val menuPlaceable = measurables[2].measure(
                loose.copy(maxWidth = (maxW - menuEdgeMarginPx * 2).coerceAtLeast(0)),
            )

            val safeTop = statusBarTopPx + safeEdgePadPx
            val safeBottom = (maxH - navBarBottomPx - safeEdgePadPx).coerceAtLeast(safeTop + 100)

            val rawAnchorTop = anchorBoundsInRoot?.top?.roundToInt()
                ?: ((maxH - msgPlaceable.height) / 2)
            val anchorHeight = msgPlaceable.height.coerceAtLeast(
                anchorBoundsInRoot?.height?.roundToInt() ?: 0,
            )

            val placement = computeContextMenuPlacement(
                anchorTopPx = rawAnchorTop,
                anchorHeightPx = anchorHeight,
                reactionHeightPx = if (showReactions) reactPlaceable.height else 0,
                menuHeightPx = menuPlaceable.height,
                safeTopPx = safeTop,
                safeBottomPx = safeBottom,
                gapPx = gapPx,
            )

            // Smoothly interpolate message from its exact original Y to the adjusted Y (0 movement when space fits!)
            val animatedMsgTop = (rawAnchorTop + (placement.messageTopPx - rawAnchorTop) * p).roundToInt()

            val menuX = if (message.isMine) {
                (maxW - menuEdgeMarginPx - menuPlaceable.width).coerceAtLeast(menuEdgeMarginPx)
            } else {
                menuEdgeMarginPx.coerceAtMost((maxW - menuPlaceable.width - menuEdgeMarginPx).coerceAtLeast(0))
            }

            val reactX = if (message.isMine) {
                (maxW - menuEdgeMarginPx - reactPlaceable.width).coerceAtLeast(menuEdgeMarginPx)
            } else {
                menuEdgeMarginPx.coerceAtMost((maxW - reactPlaceable.width - menuEdgeMarginPx).coerceAtLeast(0))
            }

            @Suppress("UNUSED_VARIABLE")
            val unusedMargin = horizontalMarginPx

            layout(maxW, maxH) {
                // Draw message spotlight first, then reaction pill & menu above it
                if (spotlightMessageContent != null) {
                    msgPlaceable.placeRelative(x = 0, y = animatedMsgTop)
                }
                placement.reactionTopPx?.let { reactY ->
                    reactPlaceable.placeRelative(x = reactX, y = reactY)
                }
                menuPlaceable.placeRelative(x = menuX, y = placement.menuTopPx)
            }
        }
    }
}

@Composable
private fun ContextActionRow(
    icon: ImageVector,
    label: String,
    tint: Color,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(20.dp),
        )
        Spacer(modifier = Modifier.width(14.dp))
        Text(
            text = label,
            color = tint,
            fontSize = 15.sp,
            fontWeight = FontWeight.Normal,
        )
    }
}
