package com.vectogram.feature.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredHeight
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs
import kotlin.math.roundToInt
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.vectogram.core.design.LocalRenderBridgeUserSuffix
import com.vectogram.core.design.VectogramIcons
import com.vectogram.core.design.parseBridgeUserName
import com.vectogram.core.design.VectogramTheme
import com.vectogram.core.design.SafMediaController
import com.vectogram.core.model.MessageKind
import com.vectogram.core.model.StickerItem
import com.vectogram.core.model.StickerPack
import com.vectogram.core.model.TimelineMessage
import java.io.File
import com.vectogram.core.design.R as DesignR

private data class EmojiCategory(
    val icon: String,
    val emojis: List<String>,
)

private val BuiltInEmojiCategories: List<EmojiCategory> = listOf(
    EmojiCategory(
        icon = "😀",
        emojis = listOf(
            "😀", "😃", "😄", "😁", "😆", "😅", "😂", "🤣",
            "😊", "😇", "🙂", "🙃", "😉", "😌", "😍", "🥰",
            "😘", "😗", "😙", "😚", "😋", "😛", "😝", "😜",
            "🤪", "🤨", "🧐", "🤓", "😎", "🤩", "🥳", "😏",
            "😒", "😞", "😔", "😟", "😕", "🙁", "😣", "😖",
            "😫", "😩", "🥺", "😢", "😭", "😤", "😠", "😡",
            "🤬", "🤯", "😳", "🥵", "🥶", "😱", "😨", "😰",
            "🤔", "🤭", "🤫", "🤥", "😶", "😐", "😑", "😴",
        ),
    ),
    EmojiCategory(
        icon = "👍",
        emojis = listOf(
            "👍", "👎", "👌", "🤌", "🤏", "✌️", "🤞", "🤟",
            "🤘", "🤙", "👈", "👉", "👆", "👇", "☝️", "👋",
            "🤚", "🖐️", "✋", "🖖", "👏", "🙌", "👐", "🤲",
            "🤝", "🙏", "✍️", "💪", "🫡", "🫶", "👀", "🧠",
        ),
    ),
    EmojiCategory(
        icon = "❤️",
        emojis = listOf(
            "❤️", "🧡", "💛", "💚", "💙", "💜", "🖤", "🤍",
            "🤎", "💔", "❤️‍🔥", "💕", "💞", "💓", "💗", "💖",
            "💘", "💝", "✨", "⭐", "🌟", "💫", "🔥", "💥",
            "🎉", "🎊", "🎈", "🎁", "🏆", "🥇", "💯", "✅",
        ),
    ),
    EmojiCategory(
        icon = "🐱",
        emojis = listOf(
            "🐶", "🐱", "🐭", "🐹", "🐰", "🦊", "🐻", "🐼",
            "🐨", "🐯", "🦁", "🐮", "🐷", "🐸", "🐵", "🐧",
            "🐦", "🐤", "🦆", "🦉", "🐺", "🐝", "🦋", "🐢",
            "🌸", "🌹", "🌺", "🌻", "🌼", "🍀", "🌈", "☀️",
        ),
    ),
    EmojiCategory(
        icon = "☕",
        emojis = listOf(
            "🍎", "🍊", "🍋", "🍉", "🍇", "🍓", "🍒", "🍑",
            "🍔", "🍟", "🍕", "🌭", "🌮", "🍣", "🍜", "🥟",
            "🍰", "🎂", "🧁", "🍩", "🍪", "🍫", "🍿", "🍦",
            "☕", "🍵", "🧋", "🍺", "🍷", "🥂", "🧃", "🥤",
        ),
    ),
    EmojiCategory(
        icon = "🚀",
        emojis = listOf(
            "🚀", "✈️", "🚗", "🚕", "🚆", "🚢", "🚲", "🏠",
            "💻", "📱", "⌨️", "🖥️", "📷", "🎧", "🎮", "📚",
            "📝", "📌", "📎", "🔒", "🔑", "💡", "⚡", "🔔",
            "🎵", "🎶", "🎬", "🎨", "⚽", "🏀", "🎯", "🧩",
        ),
    ),
)

@Composable
fun ChatComposerArea(
    composerText: String,
    replyingTo: TimelineMessage?,
    editingMessage: TimelineMessage?,
    bottomPanel: ChatBottomPanel,
    trayLayout: ComposerTrayLayout,
    navBottomPx: Int,
    imeBottomPx: Int,
    inputFocusRequester: FocusRequester,
    sendByEnter: Boolean,
    isSending: Boolean,
    savedStickerPacks: List<StickerPack>,
    favoriteStickers: List<StickerItem>,
    recentStickers: List<StickerItem>,
    recentEmojis: List<String>,
    resolveMxcUrl: (String?) -> String?,
    onTextChanged: (String) -> Unit,
    onSendText: () -> Unit,
    onCancelReply: () -> Unit,
    onCancelEdit: () -> Unit,
    onInputActivated: () -> Unit = {},
    onToggleEmojiStickerPanel: () -> Unit,
    onSelectBottomPanelTab: (ChatBottomPanel) -> Unit,
    onOpenAttachSheet: () -> Unit,
    onEmojiSelected: (String) -> Unit,
    onStickerSelected: (StickerItem) -> Unit,
    onStickerLongPress: (StickerItem) -> Unit,
    onOpenImportStickerPack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = VectogramTheme.colors
    val density = LocalDensity.current

    // Keep track of last non-NONE panel tab so collapsing animation stays filled while sliding down.
    var lastRenderedTab by remember { mutableStateOf(ChatBottomPanel.EMOJI) }
    if (bottomPanel != ChatBottomPanel.NONE) {
        lastRenderedTab = bottomPanel
    }

    // Immediate frame-locked height when IME is driving or during keyboard<->panel handoff;
    // smooth 190ms slide only when independently opening/closing the panel with no keyboard.
    val trayHeightAnim = remember { Animatable(trayLayout.targetTrayHeightPx.toFloat()) }
    LaunchedEffect(trayLayout.targetTrayHeightPx, trayLayout.shouldAnimateHeightChange) {
        val target = trayLayout.targetTrayHeightPx.toFloat()
        if (!trayLayout.shouldAnimateHeightChange) {
            trayHeightAnim.snapTo(target)
        } else if (abs(trayHeightAnim.value - target) > 0.5f) {
            trayHeightAnim.animateTo(
                targetValue = target,
                animationSpec = tween(durationMillis = 190, easing = FastOutSlowInEasing),
            )
        }
    }

    val displayedTrayHeightPx = if (!trayLayout.shouldAnimateHeightChange) {
        trayLayout.targetTrayHeightPx
    } else {
        trayHeightAnim.value.roundToInt().coerceAtLeast(navBottomPx)
    }
    val displayedTrayHeightDp = with(density) { displayedTrayHeightPx.toDp() }
    val panelTotalHeightDp = with(density) { trayLayout.panelTotalHeightPx.toDp() }
    val navBottomDp = with(density) { navBottomPx.toDp() }

    val renderPanelInsideTray = trayLayout.showPanelContent ||
        (imeBottomPx <= navBottomPx && displayedTrayHeightPx > navBottomPx + 2)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(colors.inputBarBackground),
    ) {
        HorizontalDivider(color = colors.divider, thickness = 0.5.dp)

        // Reply or Edit preview bar
        AnimatedVisibility(
            visible = replyingTo != null || editingMessage != null,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut(),
        ) {
            val isEditing = editingMessage != null
            val targetMessage = editingMessage ?: replyingTo
            val renderBridgeSuffix = LocalRenderBridgeUserSuffix.current
            if (targetMessage != null) {
                val replySenderDisplay = parseBridgeUserName(
                    rawName = targetMessage.senderName,
                    enabled = renderBridgeSuffix,
                ).displayName
                ComposerBanner(
                    icon = if (isEditing) VectogramIcons.Edit else VectogramIcons.Reply,
                    title = if (isEditing) {
                        stringResource(DesignR.string.chat_editing_message)
                    } else {
                        stringResource(DesignR.string.chat_reply_to, replySenderDisplay)
                    },
                    snippet = previewTextForMessage(targetMessage),
                    onClose = if (isEditing) onCancelEdit else onCancelReply,
                )
            }
        }

        // Telegram 12.1.1 bottom input row
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 6.dp, vertical = 6.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            IconButton(
                onClick = onToggleEmojiStickerPanel,
                modifier = Modifier.size(42.dp),
            ) {
                Icon(
                    imageVector = if (bottomPanel != ChatBottomPanel.NONE) {
                        VectogramIcons.Keyboard
                    } else {
                        VectogramIcons.Emoji
                    },
                    contentDescription = stringResource(DesignR.string.picker_tab_emoji),
                    tint = if (bottomPanel != ChatBottomPanel.NONE) colors.primaryAccent else colors.textSecondary,
                    modifier = Modifier.size(24.dp),
                )
            }

            val textFieldInteractionSource = remember { MutableInteractionSource() }
            LaunchedEffect(textFieldInteractionSource) {
                textFieldInteractionSource.interactions.collect { interaction ->
                    if (interaction is PressInteraction.Press) {
                        onInputActivated()
                    }
                }
            }

            var wasInputFocused by remember { mutableStateOf(false) }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .padding(vertical = 8.dp, horizontal = 4.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (composerText.isEmpty()) {
                    Text(
                        text = stringResource(DesignR.string.chat_message_hint),
                        color = colors.textHint,
                        fontSize = 16.sp,
                    )
                }
                BasicTextField(
                    value = composerText,
                    onValueChange = onTextChanged,
                    interactionSource = textFieldInteractionSource,
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(inputFocusRequester)
                        .onFocusChanged { focusState ->
                            val nowFocused = focusState.isFocused
                            if (nowFocused && !wasInputFocused) {
                                onInputActivated()
                            }
                            wasInputFocused = nowFocused
                        },
                    textStyle = TextStyle(
                        color = colors.textPrimary,
                        fontSize = 16.sp,
                        lineHeight = 22.sp,
                    ),
                    maxLines = 5,
                    cursorBrush = SolidColor(colors.primaryAccent),
                    keyboardOptions = KeyboardOptions(
                        imeAction = if (sendByEnter) ImeAction.Send else ImeAction.Default,
                    ),
                    keyboardActions = KeyboardActions(
                        onSend = {
                            if (sendByEnter && composerText.isNotBlank()) {
                                onSendText()
                            }
                        },
                    ),
                )
            }

            // Attachment paperclip (privacy-safe SAF)
            if (editingMessage == null) {
                IconButton(
                    onClick = onOpenAttachSheet,
                    modifier = Modifier.size(42.dp),
                ) {
                    Icon(
                        imageVector = VectogramIcons.AttachPaperclip,
                        contentDescription = stringResource(DesignR.string.attach_title),
                        tint = colors.textSecondary,
                        modifier = Modifier.size(23.dp),
                    )
                }
            }

            val canSend = composerText.isNotBlank() && !isSending
            Box(
                modifier = Modifier
                    .padding(start = 2.dp, end = 2.dp)
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(if (canSend) colors.primaryAccent else colors.surfaceElevated)
                    .clickable(enabled = canSend, onClick = onSendText),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = if (editingMessage != null) VectogramIcons.Check else VectogramIcons.Send,
                    contentDescription = if (editingMessage != null) {
                        stringResource(DesignR.string.common_save)
                    } else {
                        stringResource(DesignR.string.chat_message_hint)
                    },
                    tint = if (canSend) colors.onAccent else colors.textHint,
                    modifier = Modifier.size(20.dp),
                )
            }
        }

        // Shared bottom tray anchored directly to screen bottom (occupied by IME, panel, or nav bar).
        // Because IME and emoji/sticker panel share this exact slot height, switching between them
        // keeps the composer bar stationary while the system keyboard slides over/off the panel.
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(displayedTrayHeightDp)
                .background(
                    if (renderPanelInsideTray) colors.stickerPanelBackground else colors.inputBarBackground,
                )
                .clipToBounds(),
            contentAlignment = Alignment.TopCenter,
        ) {
            if (renderPanelInsideTray) {
                EmojiAndStickerPanel(
                    activeTab = if (lastRenderedTab == ChatBottomPanel.STICKERS) {
                        ChatBottomPanel.STICKERS
                    } else {
                        ChatBottomPanel.EMOJI
                    },
                    panelTotalHeight = panelTotalHeightDp,
                    bottomInset = navBottomDp,
                    savedPacks = savedStickerPacks,
                    favoriteStickers = favoriteStickers,
                    recentStickers = recentStickers,
                    recentEmojis = recentEmojis,
                    resolveMxcUrl = resolveMxcUrl,
                    onSelectTab = onSelectBottomPanelTab,
                    onEmojiSelected = onEmojiSelected,
                    onStickerSelected = onStickerSelected,
                    onStickerLongPress = onStickerLongPress,
                    onOpenImportStickerPack = onOpenImportStickerPack,
                )
            }
        }
    }
}

@Composable
private fun ComposerBanner(
    icon: ImageVector,
    title: String,
    snippet: String,
    onClose: () -> Unit,
) {
    val colors = VectogramTheme.colors
    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = colors.primaryAccent,
                modifier = Modifier.size(20.dp),
            )
            Spacer(modifier = Modifier.width(10.dp))
            Box(
                modifier = Modifier
                    .width(2.5.dp)
                    .height(32.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(colors.primaryAccent),
            )
            Spacer(modifier = Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    color = colors.primaryAccent,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = snippet,
                    color = colors.textSecondary,
                    fontSize = 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(
                onClick = onClose,
                modifier = Modifier.size(32.dp),
            ) {
                Icon(
                    imageVector = VectogramIcons.Close,
                    contentDescription = stringResource(DesignR.string.common_close),
                    tint = colors.textSecondary,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
        HorizontalDivider(color = colors.divider, thickness = 0.5.dp)
    }
}

@Composable
fun previewTextForMessage(message: TimelineMessage): String = when (val kind = message.kind) {
    is MessageKind.Text -> stripPlainReplyFallback(kind.body, message.replyTo != null)
    is MessageKind.Image -> kind.body.ifBlank { stringResource(DesignR.string.attach_photo_label) }
    is MessageKind.Video -> kind.body.ifBlank { stringResource(DesignR.string.attach_video_label) }
    is MessageKind.Audio -> if (kind.isVoice) {
        stringResource(DesignR.string.attach_voice_label)
    } else {
        kind.body.ifBlank { stringResource(DesignR.string.attach_audio_label) }
    }
    is MessageKind.File -> kind.fileName.ifBlank { stringResource(DesignR.string.attach_file_label) }
    is MessageKind.Sticker -> "${kind.emoji.orEmpty()} ${stringResource(DesignR.string.attach_sticker_label)}".trim()
    is MessageKind.Notice -> kind.body
    is MessageKind.Redacted -> stringResource(DesignR.string.chat_deleted_message)
    is MessageKind.UnableToDecrypt -> stringResource(DesignR.string.chat_unable_to_decrypt)
}

@Composable
private fun EmojiAndStickerPanel(
    activeTab: ChatBottomPanel,
    panelTotalHeight: Dp,
    bottomInset: Dp,
    savedPacks: List<StickerPack>,
    favoriteStickers: List<StickerItem>,
    recentStickers: List<StickerItem>,
    recentEmojis: List<String>,
    resolveMxcUrl: (String?) -> String?,
    onSelectTab: (ChatBottomPanel) -> Unit,
    onEmojiSelected: (String) -> Unit,
    onStickerSelected: (StickerItem) -> Unit,
    onStickerLongPress: (StickerItem) -> Unit,
    onOpenImportStickerPack: () -> Unit,
) {
    val colors = VectogramTheme.colors

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .requiredHeight(panelTotalHeight)
            .background(colors.stickerPanelBackground),
    ) {
        HorizontalDivider(color = colors.divider, thickness = 0.5.dp)

        // Top tab bar: Emoji | Stickers
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PickerTabPill(
                label = stringResource(DesignR.string.picker_tab_emoji),
                selected = activeTab == ChatBottomPanel.EMOJI,
                onClick = { onSelectTab(ChatBottomPanel.EMOJI) },
            )
            Spacer(modifier = Modifier.width(8.dp))
            PickerTabPill(
                label = stringResource(DesignR.string.picker_tab_stickers),
                selected = activeTab == ChatBottomPanel.STICKERS,
                onClick = { onSelectTab(ChatBottomPanel.STICKERS) },
            )
        }

        if (activeTab == ChatBottomPanel.EMOJI) {
            EmojiPickerBody(
                recentEmojis = recentEmojis,
                bottomInset = bottomInset,
                onEmojiSelected = onEmojiSelected,
            )
        } else {
            StickerPickerBody(
                savedPacks = savedPacks,
                favoriteStickers = favoriteStickers,
                recentStickers = recentStickers,
                bottomInset = bottomInset,
                resolveMxcUrl = resolveMxcUrl,
                onStickerSelected = onStickerSelected,
                onStickerLongPress = onStickerLongPress,
                onOpenImportStickerPack = onOpenImportStickerPack,
            )
        }
    }
}

@Composable
private fun PickerTabPill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val colors = VectogramTheme.colors
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(16.dp))
            .background(if (selected) colors.primaryAccent.copy(alpha = 0.16f) else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = if (selected) colors.primaryAccent else colors.textSecondary,
            fontSize = 13.5.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
        )
    }
}

@Composable
private fun EmojiPickerBody(
    recentEmojis: List<String>,
    bottomInset: Dp,
    onEmojiSelected: (String) -> Unit,
) {
    val colors = VectogramTheme.colors
    val categories = remember(recentEmojis) {
        buildList {
            if (recentEmojis.isNotEmpty()) {
                add(EmojiCategory(icon = "🕒", emojis = recentEmojis.distinct()))
            }
            addAll(BuiltInEmojiCategories)
        }
    }
    var selectedCategoryIndex by remember(categories.size) { mutableIntStateOf(0) }
    val safeIndex = selectedCategoryIndex.coerceIn(0, categories.lastIndex)

    Column(modifier = Modifier.fillMaxSize()) {
        // Category bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 10.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            categories.forEachIndexed { idx, cat ->
                val active = idx == safeIndex
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(
                            if (active) colors.primaryAccent.copy(alpha = 0.18f) else Color.Transparent,
                        )
                        .clickable { selectedCategoryIndex = idx },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(text = cat.icon, fontSize = 18.sp)
                }
            }
        }

        // 8-column Emoji grid
        LazyVerticalGrid(
            columns = GridCells.Fixed(8),
            contentPadding = PaddingValues(start = 8.dp, end = 8.dp, top = 6.dp, bottom = 6.dp + bottomInset),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            items(categories[safeIndex].emojis) { emoji ->
                Box(
                    modifier = Modifier
                        .aspectRatio(1f)
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { onEmojiSelected(emoji) },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = emoji,
                        fontSize = 24.sp,
                    )
                }
            }
        }
    }
}

private const val STICKER_TAB_FAVORITES = -2
private const val STICKER_TAB_RECENT = -1

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun StickerPickerBody(
    savedPacks: List<StickerPack>,
    favoriteStickers: List<StickerItem>,
    recentStickers: List<StickerItem>,
    bottomInset: Dp,
    resolveMxcUrl: (String?) -> String?,
    onStickerSelected: (StickerItem) -> Unit,
    onStickerLongPress: (StickerItem) -> Unit,
    onOpenImportStickerPack: () -> Unit,
) {
    val colors = VectogramTheme.colors
    val context = LocalContext.current
    val imageLoader = rememberAnimatedImageLoader()

    var selectedTab by remember(savedPacks.size) {
        mutableIntStateOf(
            when {
                savedPacks.isNotEmpty() -> 0
                recentStickers.isNotEmpty() -> STICKER_TAB_RECENT
                favoriteStickers.isNotEmpty() -> STICKER_TAB_FAVORITES
                else -> STICKER_TAB_FAVORITES
            },
        )
    }

    val currentStickers: List<StickerItem> = when {
        selectedTab == STICKER_TAB_FAVORITES -> favoriteStickers
        selectedTab == STICKER_TAB_RECENT -> recentStickers
        selectedTab in savedPacks.indices -> savedPacks[selectedTab].stickers
        else -> emptyList()
    }

    Column(modifier = Modifier.fillMaxSize()) {
        // Horizontal sticker pack strip: Favorites, Recent, Saved Packs..., + Import from Telegram
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 10.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            StickerStripIconTab(
                icon = VectogramIcons.FavoritesFilled,
                contentDescription = stringResource(DesignR.string.stickers_favorites),
                selected = selectedTab == STICKER_TAB_FAVORITES,
                onClick = { selectedTab = STICKER_TAB_FAVORITES },
            )
            StickerStripIconTab(
                icon = VectogramIcons.Recent,
                contentDescription = stringResource(DesignR.string.stickers_recent),
                selected = selectedTab == STICKER_TAB_RECENT,
                onClick = { selectedTab = STICKER_TAB_RECENT },
            )

            savedPacks.forEachIndexed { idx, pack ->
                val active = selectedTab == idx
                val coverSticker = pack.stickers.firstOrNull()
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(
                            if (active) colors.primaryAccent.copy(alpha = 0.2f) else colors.surfaceElevated,
                        )
                        .then(
                            if (active) {
                                Modifier.border(1.5.dp, colors.primaryAccent, RoundedCornerShape(10.dp))
                            } else {
                                Modifier
                            },
                        )
                        .clickable { selectedTab = idx },
                    contentAlignment = Alignment.Center,
                ) {
                    if (coverSticker != null) {
                        StickerMediaContent(
                            sticker = coverSticker,
                            resolveMxcUrl = resolveMxcUrl,
                            playVideo = false,
                            showVideoBadge = false,
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(4.dp),
                        )
                    } else if (!pack.thumbnailUrl.isNullOrBlank()) {
                        AsyncImage(
                            model = ImageRequest.Builder(context).data(pack.thumbnailUrl).crossfade(false).build(),
                            imageLoader = imageLoader,
                            contentDescription = pack.title,
                            contentScale = ContentScale.Fit,
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(4.dp),
                        )
                    } else {
                        Text(
                            text = pack.title.take(2).uppercase(),
                            color = colors.textPrimary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }

            // + Import Telegram Sticker Pack button
            StickerStripIconTab(
                icon = VectogramIcons.AddCircle,
                contentDescription = stringResource(DesignR.string.stickers_import_title),
                selected = false,
                tintOverride = colors.primaryAccent,
                onClick = onOpenImportStickerPack,
            )
        }

        if (currentStickers.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(start = 24.dp, end = 24.dp, bottom = bottomInset),
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = stringResource(DesignR.string.stickers_empty),
                        color = colors.textSecondary,
                        fontSize = 13.sp,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    TextButton(onClick = onOpenImportStickerPack) {
                        Icon(
                            imageVector = VectogramIcons.Add,
                            contentDescription = null,
                            tint = colors.primaryAccent,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = stringResource(DesignR.string.stickers_import_title),
                            color = colors.primaryAccent,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
            }
        } else {
            // 4-column sticker grid
            LazyVerticalGrid(
                columns = GridCells.Fixed(4),
                contentPadding = PaddingValues(start = 10.dp, end = 10.dp, top = 8.dp, bottom = 8.dp + bottomInset),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                items(
                    items = currentStickers,
                    key = { "${it.packRef.shortName}_${it.id}" },
                ) { sticker ->
                    Box(
                        modifier = Modifier
                            .aspectRatio(1f)
                            .clip(RoundedCornerShape(10.dp))
                            .combinedClickable(
                                onClick = { onStickerSelected(sticker) },
                                onLongClick = { onStickerLongPress(sticker) },
                            )
                            .padding(4.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        StickerMediaContent(
                            sticker = sticker,
                            resolveMxcUrl = resolveMxcUrl,
                            playVideo = false,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun StickerStripIconTab(
    icon: ImageVector,
    contentDescription: String,
    selected: Boolean,
    tintOverride: Color? = null,
    onClick: () -> Unit,
) {
    val colors = VectogramTheme.colors
    Box(
        modifier = Modifier
            .size(38.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) colors.primaryAccent.copy(alpha = 0.2f) else Color.Transparent)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = tintOverride ?: if (selected) colors.primaryAccent else colors.textSecondary,
            modifier = Modifier.size(20.dp),
        )
    }
}

/**
 * Privacy-safe SAF Attachment & Camera bottom sheet (zero storage/camera runtime permissions).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SafAttachmentBottomSheet(
    safController: SafMediaController,
    onDismiss: () -> Unit,
) {
    val colors = VectogramTheme.colors

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = colors.surface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
        ) {
            Text(
                text = stringResource(DesignR.string.attach_title),
                color = colors.textPrimary,
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(modifier = Modifier.height(18.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                AttachOptionCircle(
                    icon = VectogramIcons.Image,
                    label = stringResource(DesignR.string.attach_pick_media_saf),
                    circleColor = Color(0xFF4BA3F2),
                    modifier = Modifier.weight(1f),
                    onClick = {
                        onDismiss()
                        safController.pickVisualMediaSaf()
                    },
                )
                AttachOptionCircle(
                    icon = VectogramIcons.Camera,
                    label = stringResource(DesignR.string.attach_take_photo),
                    circleColor = Color(0xFF54C178),
                    modifier = Modifier.weight(1f),
                    onClick = {
                        onDismiss()
                        safController.takePhotoSafely()
                    },
                )
                AttachOptionCircle(
                    icon = VectogramIcons.Play,
                    label = stringResource(DesignR.string.attach_record_video),
                    circleColor = Color(0xFFF28B50),
                    modifier = Modifier.weight(1f),
                    onClick = {
                        onDismiss()
                        safController.recordVideoSafely()
                    },
                )
                AttachOptionCircle(
                    icon = VectogramIcons.File,
                    label = stringResource(DesignR.string.attach_pick_file),
                    circleColor = Color(0xFF8C7AE6),
                    modifier = Modifier.weight(1f),
                    onClick = {
                        onDismiss()
                        safController.pickAnyFileSaf()
                    },
                )
            }
        }
    }
}

@Composable
private fun AttachOptionCircle(
    icon: ImageVector,
    label: String,
    circleColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = VectogramTheme.colors
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 6.dp, horizontal = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .size(54.dp)
                .clip(CircleShape)
                .background(circleColor),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = Color.White,
                modifier = Modifier.size(25.dp),
            )
        }
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = label,
            color = colors.textPrimary,
            fontSize = 11.5.sp,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            lineHeight = 14.sp,
        )
    }
}

@Composable
fun TelegramStickerImportDialog(
    onDismiss: () -> Unit,
    onDiscover: (String) -> Unit,
) {
    val colors = VectogramTheme.colors
    var input by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.surface,
        title = {
            Text(
                text = stringResource(DesignR.string.stickers_import_title),
                color = colors.textPrimary,
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
            )
        },
        text = {
            OutlinedTextField(
                value = input,
                onValueChange = { input = it },
                singleLine = true,
                placeholder = {
                    Text(
                        text = stringResource(DesignR.string.stickers_import_hint),
                        color = colors.textHint,
                        fontSize = 14.sp,
                    )
                },
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            TextButton(
                enabled = input.isNotBlank(),
                onClick = { onDiscover(input.trim()) },
            ) {
                Text(
                    text = stringResource(DesignR.string.stickers_import_action),
                    color = colors.primaryAccent,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(
                    text = stringResource(DesignR.string.common_cancel),
                    color = colors.textSecondary,
                )
            }
        },
    )
}
