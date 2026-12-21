package com.vectogram.feature.chat

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vectogram.core.design.VectogramIcons
import com.vectogram.core.design.VectogramTheme
import com.vectogram.core.model.MessageKind
import com.vectogram.core.model.ReactionItem
import com.vectogram.core.model.TimelineMessage
import kotlin.math.roundToInt
import com.vectogram.core.design.R as DesignR

val QuickReactionEmojis: List<String> = DefaultQuickReactionEmojis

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
    reactionEmojiCounts: Map<String, Int> = emptyMap(),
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
    val quickReactions = remember(reactionEmojiCounts) {
        buildQuickReactionEmojis(reactionEmojiCounts)
    }
    val showReactions = message.kind !is MessageKind.Redacted && message.kind !is MessageKind.Notice
    var isReactionPickerExpanded by remember(message.eventId) { mutableStateOf(false) }

    val enterProgress = remember(message.eventId) { Animatable(0f) }
    BackHandler {
        if (isReactionPickerExpanded) {
            isReactionPickerExpanded = false
        } else {
            onDismiss()
        }
    }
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
                onClick = {
                    if (isReactionPickerExpanded) {
                        isReactionPickerExpanded = false
                    } else {
                        onDismiss()
                    }
                },
            ),
    ) {
        if (isReactionPickerExpanded && showReactions) {
            ExpandedReactionPickerSheet(
                reactionEmojiCounts = reactionEmojiCounts,
                myReactions = myReactions,
                onSelectReaction = onSelectReaction,
                onCollapse = { isReactionPickerExpanded = false },
                modifier = Modifier.align(Alignment.BottomCenter),
            )
            return@Box
        }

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
                            modifier = Modifier.padding(start = 6.dp, end = 6.dp, top = 5.dp, bottom = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(
                                modifier = Modifier
                                    .weight(1f, fill = false)
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                quickReactions.forEach { emoji ->
                                    val selected = emoji in myReactions
                                    Box(
                                        modifier = Modifier
                                            .size(36.dp)
                                            .clip(CircleShape)
                                            .background(
                                                if (selected) colors.primaryAccent.copy(alpha = 0.2f) else Color.Transparent,
                                            )
                                            .clickable { onSelectReaction(emoji) },
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(
                                            text = emoji,
                                            fontSize = 21.sp,
                                        )
                                    }
                                }
                            }
                            Spacer(modifier = Modifier.width(4.dp))
                            Box(
                                modifier = Modifier
                                    .size(32.dp)
                                    .clip(CircleShape)
                                    .background(colors.surfaceElevated)
                                    .clickable { isReactionPickerExpanded = true },
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = VectogramIcons.ChevronForward,
                                    contentDescription = stringResource(DesignR.string.reaction_more_emojis),
                                    tint = colors.textSecondary,
                                    modifier = Modifier
                                        .size(16.dp)
                                        .rotate(90f),
                                )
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

@Composable
private fun ExpandedReactionPickerSheet(
    reactionEmojiCounts: Map<String, Int>,
    myReactions: Set<String>,
    onSelectReaction: (String) -> Unit,
    onCollapse: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = VectogramTheme.colors
    val recommendedEmojis = remember(reactionEmojiCounts) {
        buildRecommendedReactionEmojis(reactionEmojiCounts)
    }
    var customEmojiText by remember { mutableStateOf("") }

    Surface(
        shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
        color = colors.surface,
        shadowElevation = 12.dp,
        modifier = modifier
            .fillMaxWidth()
            .fillMaxHeight(0.62f)
            .navigationBarsPadding()
            .imePadding()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {},
            ),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Drag handle indicator
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp, bottom = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .width(36.dp)
                        .height(4.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(colors.divider),
                )
            }

            // Custom emoji input row + collapse arrow button
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(18.dp))
                        .background(colors.surfaceElevated)
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    if (customEmojiText.isEmpty()) {
                        Text(
                            text = stringResource(DesignR.string.reaction_custom_emoji_hint),
                            color = colors.textHint,
                            fontSize = 14.sp,
                        )
                    }
                    BasicTextField(
                        value = customEmojiText,
                        onValueChange = { input ->
                            customEmojiText = input.take(16)
                        },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        textStyle = TextStyle(
                            color = colors.textPrimary,
                            fontSize = 15.sp,
                        ),
                        cursorBrush = SolidColor(colors.primaryAccent),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                        keyboardActions = KeyboardActions(
                            onSend = {
                                val trimmed = customEmojiText.trim()
                                if (trimmed.isNotEmpty()) {
                                    onSelectReaction(trimmed)
                                }
                            },
                        ),
                    )
                }

                if (customEmojiText.isNotBlank()) {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(colors.primaryAccent)
                            .clickable {
                                val trimmed = customEmojiText.trim()
                                if (trimmed.isNotEmpty()) {
                                    onSelectReaction(trimmed)
                                }
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = VectogramIcons.Check,
                            contentDescription = stringResource(DesignR.string.common_confirm),
                            tint = colors.onAccent,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }

                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(colors.surfaceElevated)
                        .clickable(onClick = onCollapse),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = VectogramIcons.ChevronForward,
                        contentDescription = stringResource(DesignR.string.common_close),
                        tint = colors.textSecondary,
                        modifier = Modifier
                            .size(16.dp)
                            .rotate(-90f),
                    )
                }
            }

            HorizontalDivider(
                color = colors.divider,
                thickness = 0.5.dp,
                modifier = Modifier.padding(top = 6.dp),
            )

            LazyVerticalGrid(
                columns = GridCells.Fixed(7),
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                // Section 1: Telegram-supported emojis ("建议使用")
                item(
                    key = "header_recommended",
                    span = { GridItemSpan(maxLineSpan) },
                ) {
                    ReactionSectionHeader(
                        title = stringResource(DesignR.string.reaction_section_recommended),
                    )
                }

                items(
                    items = recommendedEmojis,
                    key = { emoji -> "rec_$emoji" },
                ) { emoji ->
                    ReactionGridCell(
                        emoji = emoji,
                        selected = emoji in myReactions,
                        onClick = { onSelectReaction(emoji) },
                    )
                }

                // Section 2: All other emojis ("所有表情")
                item(
                    key = "header_all",
                    span = { GridItemSpan(maxLineSpan) },
                ) {
                    ReactionSectionHeader(
                        title = stringResource(DesignR.string.reaction_section_all),
                        modifier = Modifier.padding(top = 10.dp),
                    )
                }

                items(
                    items = AllOtherReactionEmojis,
                    key = { emoji -> "all_$emoji" },
                ) { emoji ->
                    ReactionGridCell(
                        emoji = emoji,
                        selected = emoji in myReactions,
                        onClick = { onSelectReaction(emoji) },
                    )
                }
            }
        }
    }
}

@Composable
private fun ReactionSectionHeader(
    title: String,
    modifier: Modifier = Modifier,
) {
    val colors = VectogramTheme.colors
    Text(
        text = title,
        color = colors.textSecondary,
        fontSize = 13.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 6.dp, vertical = 6.dp),
    )
}

@Composable
private fun ReactionGridCell(
    emoji: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val colors = VectogramTheme.colors
    Box(
        modifier = Modifier
            .size(44.dp)
            .clip(CircleShape)
            .background(
                if (selected) colors.primaryAccent.copy(alpha = 0.2f) else Color.Transparent,
            )
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = emoji,
            fontSize = 24.sp,
        )
    }
}
