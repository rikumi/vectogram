package com.vectogram.feature.chat

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.res.Configuration
import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imeAnimationTarget
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.vectogram.core.design.BridgeAwareUserNameText
import com.vectogram.core.design.SwipeBackBlockerEffect
import com.vectogram.core.design.VectogramIcons
import com.vectogram.core.design.VectogramTheme
import com.vectogram.core.design.TelegramAvatar
import com.vectogram.core.design.rememberSafMediaController
import com.vectogram.core.model.DownloadProgress
import com.vectogram.core.model.MatrixClientRepository
import com.vectogram.core.model.MessageKind
import com.vectogram.core.model.PreferencesRepository
import com.vectogram.core.model.ReplyPreview
import com.vectogram.core.model.RoomSummary
import com.vectogram.core.model.StickerRepository
import com.vectogram.core.model.TimelineMessage
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt
import com.vectogram.core.design.R as DesignR

private val TelegramSenderNamePalette = listOf(
    Color(0xFFE17076),
    Color(0xFFE59A4B),
    Color(0xFF9B7CEB),
    Color(0xFF5BB764),
    Color(0xFF47B3B8),
    Color(0xFF4A9BE8),
    Color(0xFFD969B0),
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ChatScreen(
    roomId: String,
    matrixRepository: MatrixClientRepository,
    stickerRepository: StickerRepository,
    preferencesRepository: PreferencesRepository,
    onNavigateBack: () -> Unit,
    onOpenSecuritySettings: () -> Unit = {},
    onOpenRoomProfile: (String) -> Unit = {},
    onOpenUserProfile: (String) -> Unit = {},
) {
    val chatViewModel: ChatViewModel = viewModel(
        key = "chat_$roomId",
        factory = ChatViewModel.factory(
            roomId = roomId,
            matrixRepository = matrixRepository,
            stickerRepository = stickerRepository,
            preferencesRepository = preferencesRepository,
        ),
    )
    val uiState by chatViewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val keyboardController = LocalSoftwareKeyboardController.current
    val snackbarHostState = remember { SnackbarHostState() }
    val scrollEngine = remember(roomId) {
        RelativeScrollEngine(
            defaultItemHeightPx = with(density) { 64.dp.roundToPx() },
            topPaddingPx = with(density) { 10.dp.roundToPx() },
            bottomPaddingPx = with(density) { 10.dp.roundToPx() },
        )
    }
    val chronologicalItems = remember(uiState.displayItems) {
        uiState.displayItems.asReversed()
    }
    var showAttachSheet by remember { mutableStateOf(false) }
    var activeVideoPlayer by remember { mutableStateOf<InAppVideoPlayerState?>(null) }
    var activeContextBounds by remember { mutableStateOf<Rect?>(null) }
    var activeContextListItem by remember { mutableStateOf<ChatListItem.MessageItem?>(null) }

    val safController = rememberSafMediaController(
        onAttachmentReady = { request ->
            chatViewModel.sendAttachment(request)
        },
    )

    val copiedMessage = stringResource(DesignR.string.chat_copied)
    val packSavedMessage = stringResource(DesignR.string.stickers_pack_saved)
    val stickerSavedMessage = stringResource(DesignR.string.stickers_saved_notice)

    LaunchedEffect(uiState.notice) {
        val notice = uiState.notice ?: return@LaunchedEffect
        val text = when (notice) {
            ChatNotice.Copied -> copiedMessage
            ChatNotice.PackSaved -> packSavedMessage
            ChatNotice.StickerSaved -> stickerSavedMessage
            is ChatNotice.Error -> notice.message
        }
        snackbarHostState.showSnackbar(text)
        chatViewModel.consumeNotice()
    }

    fun copyToClipboard(text: String) {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        clipboard?.setPrimaryClip(ClipData.newPlainText("vectogram", text))
        chatViewModel.notifyCopied()
    }

    fun exportCachedFileToSaf(
        mxcUrl: String,
        localPath: String?,
        fileName: String,
        mimeType: String,
    ) {
        val cached = localPath ?: (uiState.downloads[mxcUrl] as? DownloadProgress.Downloaded)?.localFilePath
        if (cached != null) {
            safController.saveDocumentViaSaf(fileName, mimeType) { destUri ->
                scope.launch {
                    val result = copyCachedFileToSafUri(context, cached, destUri)
                    result.exceptionOrNull()?.message?.let { chatViewModel.notifyError(it) }
                }
            }
        } else {
            chatViewModel.downloadMedia(
                mxcUrl = mxcUrl,
                suggestedFileName = fileName,
                mimeType = mimeType,
                onDownloaded = { downloaded ->
                    safController.saveDocumentViaSaf(fileName, downloaded.mimeType ?: mimeType) { destUri ->
                        scope.launch {
                            val result = copyCachedFileToSafUri(context, downloaded.localFilePath, destUri)
                            result.exceptionOrNull()?.message?.let { chatViewModel.notifyError(it) }
                        }
                    }
                },
            )
        }
    }

    fun openOrDownloadVideoPlayer(
        video: MessageKind.Video,
        isSilentGif: Boolean = false,
    ) {
        val fileName = video.body.ifBlank { "video.mp4" }
        val mime = video.mimeType ?: "video/mp4"
        val aspect = if (video.width != null && video.height != null && video.width!! > 0 && video.height!! > 0) {
            video.width!!.toFloat() / video.height!!.toFloat()
        } else {
            16f / 9f
        }
        val cached = video.localPath ?: (uiState.downloads[video.mxcUrl] as? DownloadProgress.Downloaded)?.localFilePath
        if (cached != null && java.io.File(cached).exists()) {
            activeVideoPlayer = InAppVideoPlayerState(
                filePath = cached,
                title = fileName,
                mimeType = mime,
                isSilentGif = isSilentGif,
                aspectRatio = aspect,
            )
        } else {
            chatViewModel.downloadMedia(
                mxcUrl = video.mxcUrl,
                suggestedFileName = fileName,
                mimeType = mime,
                onDownloaded = { downloaded ->
                    activeVideoPlayer = InAppVideoPlayerState(
                        filePath = downloaded.localFilePath,
                        title = fileName,
                        mimeType = downloaded.mimeType ?: mime,
                        isSilentGif = isSilentGif,
                        aspectRatio = aspect,
                    )
                },
            )
        }
    }

    fun openOrDownloadAttachment(
        mxcUrl: String,
        localPath: String?,
        fileName: String,
        mimeType: String?,
    ) {
        val cached = localPath ?: (uiState.downloads[mxcUrl] as? DownloadProgress.Downloaded)?.localFilePath
        if (cached != null) {
            openCachedFileViaFileProvider(context, cached, mimeType)
                .exceptionOrNull()?.message?.let { chatViewModel.notifyError(it) }
        } else {
            chatViewModel.downloadMedia(
                mxcUrl = mxcUrl,
                suggestedFileName = fileName,
                mimeType = mimeType,
                onDownloaded = { downloaded ->
                    openCachedFileViaFileProvider(context, downloaded.localFilePath, downloaded.mimeType ?: mimeType)
                        .exceptionOrNull()?.message?.let { chatViewModel.notifyError(it) }
                },
            )
        }
    }

    fun jumpToRepliedMessage(eventId: String) {
        if (scrollEngine.jumpToEvent(eventId)) {
            chatViewModel.triggerHighlight(eventId)
        }
    }

    val colors = VectogramTheme.colors
    val focusManager = LocalFocusManager.current
    val configuration = LocalConfiguration.current
    val isLandscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    val screenHeightPx = with(density) { configuration.screenHeightDp.dp.roundToPx() }
    val minValidKeyboardPx = with(density) { 150.dp.roundToPx() }
    val maxValidKeyboardPx = (screenHeightPx * 0.70f).roundToInt().coerceAtLeast(minValidKeyboardPx)
    val defaultPanelContentHeightPx = with(density) { 292.dp.roundToPx() }

    val navBottomPx = WindowInsets.navigationBars.getBottom(density)
    val imeBottomPx = WindowInsets.ime.getBottom(density)
    val imeTargetBottomPx = WindowInsets.imeAnimationTarget.getBottom(density)

    var rememberedKeyboardHeightPx by remember(isLandscape) {
        mutableIntStateOf(KeyboardHeightMemory.get(context, isLandscape))
    }
    var lastOpenedPanelTab by remember { mutableStateOf(ChatBottomPanel.EMOJI) }
    var isSwitchingToKeyboard by remember { mutableStateOf(false) }
    var isHidingKeyboardForPanel by remember { mutableStateOf(false) }
    var previousImeBottomPx by remember { mutableIntStateOf(imeBottomPx) }
    val inputFocusRequester = remember { FocusRequester() }

    SideEffect {
        previousImeBottomPx = imeBottomPx
    }

    if (uiState.bottomPanel != ChatBottomPanel.NONE) {
        lastOpenedPanelTab = uiState.bottomPanel
    }

    fun recordKeyboardHeightIfValid(candidatePx: Int) {
        if (isValidKeyboardHeightPx(candidatePx, navBottomPx, minValidKeyboardPx, maxValidKeyboardPx)) {
            if (rememberedKeyboardHeightPx != candidatePx) {
                rememberedKeyboardHeightPx = candidatePx
                KeyboardHeightMemory.record(context, isLandscape, candidatePx)
            }
        }
    }

    // Immediately capture the target soft-keyboard height on API 30+ as soon as IME animation starts,
    // so even an instant switch to the panel uses the exact real keyboard height.
    LaunchedEffect(imeTargetBottomPx, isLandscape) {
        recordKeyboardHeightIfValid(imeTargetBottomPx)
    }

    // Also capture the settled IME height for API 24-29 and whenever the user changes keyboard
    // height (e.g., expanding toolbar or switching IME).
    LaunchedEffect(imeBottomPx, isLandscape) {
        if (isValidKeyboardHeightPx(imeBottomPx, navBottomPx, minValidKeyboardPx, maxValidKeyboardPx)) {
            delay(80L)
            recordKeyboardHeightIfValid(imeBottomPx)
        }
    }

    val trayLayout = computeComposerBottomTrayLayout(
        bottomPanel = uiState.bottomPanel,
        imeBottomPx = imeBottomPx,
        previousImeBottomPx = previousImeBottomPx,
        navBottomPx = navBottomPx,
        rememberedKeyboardHeightPx = rememberedKeyboardHeightPx,
        defaultPanelContentHeightPx = defaultPanelContentHeightPx,
        isSwitchingToKeyboard = isSwitchingToKeyboard,
        isHidingKeyboardForPanel = isHidingKeyboardForPanel,
    )

    // Clear keyboard->panel transition flag once the IME finishes sliding out.
    LaunchedEffect(imeBottomPx, isHidingKeyboardForPanel) {
        if (!isHidingKeyboardForPanel) return@LaunchedEffect
        if (imeBottomPx <= navBottomPx) {
            isHidingKeyboardForPanel = false
        } else {
            delay(450L)
            isHidingKeyboardForPanel = false
        }
    }

    // Panel -> Keyboard handoff: keep the panel stationary under the sliding-in IME until the IME
    // covers the panel (or settles at its full height), then silently dismiss the panel with 0px shift.
    LaunchedEffect(
        imeBottomPx,
        uiState.bottomPanel,
        isHidingKeyboardForPanel,
        trayLayout.panelTotalHeightPx,
    ) {
        if (uiState.bottomPanel == ChatBottomPanel.NONE || isHidingKeyboardForPanel) return@LaunchedEffect
        if (shouldSilentlyDismissPanelForIme(
                bottomPanel = uiState.bottomPanel,
                isHidingKeyboardForPanel = false,
                imeBottomPx = imeBottomPx,
                panelTotalHeightPx = trayLayout.panelTotalHeightPx,
                minValidKeyboardHeightPx = minValidKeyboardPx,
                imeSettled = false,
            )
        ) {
            recordKeyboardHeightIfValid(imeBottomPx)
            isSwitchingToKeyboard = false
            chatViewModel.setBottomPanel(ChatBottomPanel.NONE)
        } else if (imeBottomPx >= minValidKeyboardPx) {
            delay(110L)
            if (shouldSilentlyDismissPanelForIme(
                    bottomPanel = uiState.bottomPanel,
                    isHidingKeyboardForPanel = isHidingKeyboardForPanel,
                    imeBottomPx = imeBottomPx,
                    panelTotalHeightPx = trayLayout.panelTotalHeightPx,
                    minValidKeyboardHeightPx = minValidKeyboardPx,
                    imeSettled = true,
                )
            ) {
                recordKeyboardHeightIfValid(imeBottomPx)
                isSwitchingToKeyboard = false
                chatViewModel.setBottomPanel(ChatBottomPanel.NONE)
            }
        }
    }

    // Fallback when requesting the keyboard on a device with a hardware keyboard (no soft IME pops up).
    LaunchedEffect(isSwitchingToKeyboard, imeBottomPx) {
        if (isSwitchingToKeyboard && imeBottomPx <= navBottomPx) {
            delay(450L)
            isSwitchingToKeyboard = false
            if (uiState.bottomPanel != ChatBottomPanel.NONE) {
                chatViewModel.setBottomPanel(ChatBottomPanel.NONE)
            }
        }
    }

    fun requestSwitchPanelToKeyboard() {
        if (uiState.bottomPanel == ChatBottomPanel.NONE) return
        isHidingKeyboardForPanel = false
        isSwitchingToKeyboard = true
        inputFocusRequester.requestFocus()
        keyboardController?.show()
    }

    // Pressing Back collapses the emoji/sticker panel first instead of leaving the chat screen.
    BackHandler(enabled = uiState.bottomPanel != ChatBottomPanel.NONE) {
        isSwitchingToKeyboard = false
        isHidingKeyboardForPanel = false
        chatViewModel.setBottomPanel(ChatBottomPanel.NONE)
    }

    val swipeBackEnabled = uiState.activeContextMessage == null &&
        uiState.lightboxImage == null &&
        uiState.previewSticker == null &&
        activeVideoPlayer == null &&
        !showAttachSheet &&
        !uiState.showStickerImportDialog &&
        uiState.stickerDiscovery is StickerDiscoveryUiState.Hidden

    SwipeBackBlockerEffect(blocked = !swipeBackEnabled)

    Box(modifier = Modifier.fillMaxSize()) {
        Scaffold(
            containerColor = colors.chatBackground,
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
            topBar = {
                ChatTopBar(
                    roomId = roomId,
                    room = uiState.room,
                    onNavigateBack = {
                        isSwitchingToKeyboard = false
                        isHidingKeyboardForPanel = false
                        keyboardController?.hide()
                        focusManager.clearFocus(force = true)
                        chatViewModel.setBottomPanel(ChatBottomPanel.NONE)
                        onNavigateBack()
                    },
                    onOpenProfile = {
                        val currentRoom = uiState.room
                        val dmUser = currentRoom?.directUserId
                        if (currentRoom?.isDirect == true && !dmUser.isNullOrBlank()) {
                            onOpenUserProfile(dmUser)
                        } else {
                            onOpenRoomProfile(roomId)
                        }
                    },
                    onTogglePin = chatViewModel::togglePinRoom,
                    onToggleMute = chatViewModel::toggleMuteRoom,
                    onOpenImportStickers = { chatViewModel.setShowStickerImportDialog(true) },
                    onLoadOlder = chatViewModel::loadOlderMessages,
                    onLeaveRoom = { chatViewModel.leaveRoom(onNavigateBack) },
                )
            },
            bottomBar = {
                ChatComposerArea(
                    composerText = uiState.composerText,
                    replyingTo = uiState.replyingTo,
                    editingMessage = uiState.editingMessage,
                    bottomPanel = uiState.bottomPanel,
                    trayLayout = trayLayout,
                    navBottomPx = navBottomPx,
                    imeBottomPx = imeBottomPx,
                    inputFocusRequester = inputFocusRequester,
                    sendByEnter = uiState.preferences.sendByEnter,
                    isSending = uiState.isSending,
                    savedStickerPacks = uiState.savedStickerPacks,
                    favoriteStickers = uiState.favoriteStickers,
                    recentStickers = uiState.recentStickers,
                    recentEmojis = uiState.recentEmojis,
                    resolveMxcUrl = { mxc -> chatViewModel.resolveMxcUrl(mxc) },
                    onTextChanged = chatViewModel::onComposerTextChanged,
                    onSendText = chatViewModel::sendCurrentText,
                    onCancelReply = chatViewModel::cancelReply,
                    onCancelEdit = chatViewModel::cancelEdit,
                    onInputActivated = {
                        if (uiState.bottomPanel != ChatBottomPanel.NONE) {
                            requestSwitchPanelToKeyboard()
                        }
                    },
                    onToggleEmojiStickerPanel = {
                        if (uiState.bottomPanel == ChatBottomPanel.NONE) {
                            val currentImePx = maxOf(imeBottomPx, imeTargetBottomPx)
                            val imeCurrentlyVisible = currentImePx > navBottomPx
                            if (imeCurrentlyVisible) {
                                recordKeyboardHeightIfValid(currentImePx)
                                isHidingKeyboardForPanel = true
                                isSwitchingToKeyboard = false
                            } else {
                                isHidingKeyboardForPanel = false
                                isSwitchingToKeyboard = false
                            }
                            chatViewModel.setBottomPanel(lastOpenedPanelTab)
                            if (imeCurrentlyVisible) {
                                // Hide IME without clearing input focus so cursor remains active
                                // and keyboard slides off to reveal the stationary panel underneath.
                                keyboardController?.hide()
                            }
                        } else {
                            // Panel is open (icon shows Keyboard) -> slide keyboard up over panel
                            requestSwitchPanelToKeyboard()
                        }
                    },
                    onSelectBottomPanelTab = { tab ->
                        lastOpenedPanelTab = tab
                        chatViewModel.setBottomPanel(tab)
                    },
                    onOpenAttachSheet = {
                        isSwitchingToKeyboard = false
                        isHidingKeyboardForPanel = false
                        focusManager.clearFocus(force = true)
                        keyboardController?.hide()
                        chatViewModel.setBottomPanel(ChatBottomPanel.NONE)
                        showAttachSheet = true
                    },
                    onEmojiSelected = chatViewModel::onEmojiSelected,
                    onStickerSelected = chatViewModel::sendSticker,
                    onStickerLongPress = chatViewModel::toggleFavoriteSticker,
                    onOpenImportStickerPack = { chatViewModel.setShowStickerImportDialog(true) },
                )
            },
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
            ) {
                TelegramChatWallpaper(
                    backgroundColor = colors.chatBackground,
                    patternTint = colors.chatPatternTint,
                )

                val todayLabel = stringResource(DesignR.string.chat_today)
                val yesterdayLabel = stringResource(DesignR.string.chat_yesterday)
                val isDirect = uiState.room?.isDirect == true

                InfiniteChatViewport(
                    chronologicalItems = chronologicalItems,
                    engine = scrollEngine,
                    isLoadingOlder = uiState.isLoadingOlder,
                    hasMoreHistory = uiState.hasMoreHistory,
                    onLoadOlder = chatViewModel::loadOlderMessages,
                    initialReadEventId = uiState.initialReadEventId,
                    scrollToLatestSignal = uiState.scrollToLatestSignal,
                    onVisibleBottomMessageChanged = chatViewModel::onVisibleBottomMessageChanged,
                    modifier = Modifier.fillMaxSize(),
                ) { item ->
                    when (item) {
                        is ChatListItem.DateHeader -> {
                            DateDividerCapsule(
                                label = resolveDateLabel(
                                    timestampMs = item.timestamp,
                                    todayLabel = todayLabel,
                                    yesterdayLabel = yesterdayLabel,
                                ),
                            )
                        }

                        is ChatListItem.MessageItem -> {
                            val message = item.message
                            val isHighlighted = uiState.highlightedEventId == message.eventId
                            val topSpacing = when (item.groupPosition) {
                                BubbleGroupPosition.SINGLE,
                                BubbleGroupPosition.FIRST,
                                -> 5.dp
                                BubbleGroupPosition.MIDDLE,
                                BubbleGroupPosition.LAST,
                                -> 1.5.dp
                            }

                            var rowBoundsInRoot by remember(message.eventId) { mutableStateOf<Rect?>(null) }
                            val openContextForItem: () -> Unit = {
                                if (message.kind !is MessageKind.Notice) {
                                    activeContextBounds = rowBoundsInRoot
                                    activeContextListItem = item
                                    chatViewModel.openContextMenu(message)
                                }
                            }

                            val rowContent: @Composable () -> Unit = {
                                MessageBubbleRow(
                                    item = item,
                                    isDirectChat = isDirect,
                                    isHighlighted = isHighlighted,
                                    autoDownloadImages = uiState.preferences.autoDownloadImages,
                                    bubbleCornerRadiusDp = uiState.preferences.bubbleCornerRadiusDp,
                                    downloads = uiState.downloads,
                                    resolveMxcUrl = chatViewModel::resolveMxcUrl,
                                    onMessageClick = openContextForItem,
                                    onMessageLongClick = openContextForItem,
                                    onReplyQuoteClick = { replyEventId ->
                                        jumpToRepliedMessage(replyEventId)
                                    },
                                    onToggleReaction = { emoji ->
                                        chatViewModel.toggleReaction(message.eventId, emoji)
                                    },
                                    onCopyCode = ::copyToClipboard,
                                    onOpenImageLightbox = chatViewModel::openImageLightbox,
                                    onOpenOrDownloadVideo = { video, isSilentGif ->
                                        openOrDownloadVideoPlayer(video = video, isSilentGif = isSilentGif)
                                    },
                                    onAutoCacheVideo = { video ->
                                        chatViewModel.downloadMedia(
                                            mxcUrl = video.mxcUrl,
                                            suggestedFileName = video.body.ifBlank { "video.mp4" },
                                            mimeType = video.mimeType ?: "video/mp4",
                                        )
                                    },
                                    onSaveVideoViaSaf = { video ->
                                        exportCachedFileToSaf(
                                            mxcUrl = video.mxcUrl,
                                            localPath = video.localPath,
                                            fileName = video.body.ifBlank { "video.mp4" },
                                            mimeType = video.mimeType ?: "video/mp4",
                                        )
                                    },
                                    onDownloadAudio = { audio, onReady ->
                                        chatViewModel.downloadMedia(
                                            mxcUrl = audio.mxcUrl,
                                            suggestedFileName = audio.body.ifBlank { "voice.ogg" },
                                            mimeType = audio.mimeType ?: "audio/ogg",
                                            onDownloaded = { onReady(it.localFilePath) },
                                        )
                                    },
                                    onOpenOrDownloadFile = { file ->
                                        openOrDownloadAttachment(
                                            mxcUrl = file.mxcUrl,
                                            localPath = file.localPath,
                                            fileName = file.fileName.ifBlank { "document" },
                                            mimeType = file.mimeType,
                                        )
                                    },
                                    onSaveFileViaSaf = { file ->
                                        exportCachedFileToSaf(
                                            mxcUrl = file.mxcUrl,
                                            localPath = file.localPath,
                                            fileName = file.fileName.ifBlank { "document" },
                                            mimeType = file.mimeType ?: "application/octet-stream",
                                        )
                                    },
                                    onStickerTap = chatViewModel::onStickerTapped,
                                    onOpenSecuritySettings = onOpenSecuritySettings,
                                    onSenderClick = onOpenUserProfile,
                                )
                            }

                            Box(modifier = Modifier.padding(top = topSpacing)) {
                                Box(
                                    modifier = Modifier.onGloballyPositioned { coords ->
                                        rowBoundsInRoot = coords.boundsInRoot()
                                    },
                                ) {
                                    if (message.kind is MessageKind.Notice || message.kind is MessageKind.Redacted) {
                                        rowContent()
                                    } else {
                                        SwipeToReplyRow(
                                            key = message.eventId,
                                            onSwipeReplyTriggered = { chatViewModel.startReply(message) },
                                            content = rowContent,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // Message Long-Press / Tap Reaction & Action Context Overlay
        val activeContext = uiState.activeContextMessage
        if (activeContext != null) {
            val stickerKind = activeContext.kind as? MessageKind.Sticker
            val stickerItem = remember(stickerKind) { stickerKind?.toStickerItem() }
            val isFavorited = stickerItem != null &&
                uiState.favoriteStickers.any { it.id == stickerItem.id }

            val copyableText = when (val kind = activeContext.kind) {
                is MessageKind.Text -> stripPlainReplyFallback(kind.body, activeContext.replyTo != null)
                is MessageKind.Image -> kind.body.takeIf { it.isNotBlank() }
                is MessageKind.Video -> kind.body.takeIf { it.isNotBlank() }
                is MessageKind.File -> kind.fileName.takeIf { it.isNotBlank() }
                else -> null
            }

            val savableAttachment: (() -> Unit)? = when (val kind = activeContext.kind) {
                is MessageKind.Image -> ({
                    chatViewModel.dismissContextMenu()
                    exportCachedFileToSaf(
                        mxcUrl = kind.mxcUrl,
                        localPath = kind.localPath,
                        fileName = kind.body.ifBlank { "image.jpg" },
                        mimeType = kind.mimeType ?: "image/jpeg",
                    )
                })
                is MessageKind.Video -> ({
                    chatViewModel.dismissContextMenu()
                    exportCachedFileToSaf(
                        mxcUrl = kind.mxcUrl,
                        localPath = kind.localPath,
                        fileName = kind.body.ifBlank { "video.mp4" },
                        mimeType = kind.mimeType ?: "video/mp4",
                    )
                })
                is MessageKind.Audio -> ({
                    chatViewModel.dismissContextMenu()
                    exportCachedFileToSaf(
                        mxcUrl = kind.mxcUrl,
                        localPath = kind.localPath,
                        fileName = kind.body.ifBlank { "audio.ogg" },
                        mimeType = kind.mimeType ?: "audio/ogg",
                    )
                })
                is MessageKind.File -> ({
                    chatViewModel.dismissContextMenu()
                    exportCachedFileToSaf(
                        mxcUrl = kind.mxcUrl,
                        localPath = kind.localPath,
                        fileName = kind.fileName.ifBlank { "file" },
                        mimeType = kind.mimeType ?: "application/octet-stream",
                    )
                })
                else -> null
            }

            val spotlightItem = remember(activeContext, activeContextListItem, uiState.displayItems) {
                val matched = uiState.displayItems.firstOrNull {
                    it is ChatListItem.MessageItem && it.message.eventId == activeContext.eventId
                } as? ChatListItem.MessageItem
                matched ?: activeContextListItem?.takeIf { it.message.eventId == activeContext.eventId }
                    ?: ChatListItem.MessageItem(
                        message = activeContext,
                        groupPosition = BubbleGroupPosition.SINGLE,
                        showSenderHeader = uiState.room?.isDirect != true && !activeContext.isMine,
                        showAvatar = uiState.room?.isDirect != true && !activeContext.isMine,
                        hasTail = true,
                    )
            }
            val dismissContextOverlay: () -> Unit = {
                activeContextBounds = null
                activeContextListItem = null
                chatViewModel.dismissContextMenu()
            }

            MessageContextOverlay(
                message = activeContext,
                anchorBoundsInRoot = activeContextBounds,
                isStickerFavorited = isFavorited,
                reactionEmojiCounts = uiState.preferences.reactionEmojiCounts,
                onDismiss = dismissContextOverlay,
                onSelectReaction = { emoji ->
                    chatViewModel.toggleReaction(activeContext.eventId, emoji)
                    activeContextBounds = null
                    activeContextListItem = null
                },
                onReply = {
                    activeContextBounds = null
                    activeContextListItem = null
                    chatViewModel.startReply(activeContext)
                },
                onCopy = copyableText?.let { text ->
                    {
                        dismissContextOverlay()
                        copyToClipboard(text)
                    }
                },
                onCopySource = {
                    dismissContextOverlay()
                    copyToClipboard(formatMessageSourceJson(activeContext))
                },
                onToggleFavoriteSticker = stickerItem?.let { item ->
                    {
                        activeContextBounds = null
                        activeContextListItem = null
                        chatViewModel.toggleFavoriteSticker(item)
                    }
                },
                onViewStickerPack = stickerKind?.let { kind ->
                    {
                        activeContextBounds = null
                        activeContextListItem = null
                        chatViewModel.openStickerPackForMessageSticker(kind)
                    }
                },
                onSaveAttachmentViaSaf = savableAttachment?.let { saveAction ->
                    {
                        activeContextBounds = null
                        activeContextListItem = null
                        saveAction()
                    }
                },
                onEdit = if (activeContext.canEdit && activeContext.kind is MessageKind.Text) {
                    {
                        activeContextBounds = null
                        activeContextListItem = null
                        chatViewModel.startEdit(activeContext)
                    }
                } else {
                    null
                },
                onDelete = if (activeContext.canRedact && activeContext.kind !is MessageKind.Redacted) {
                    {
                        activeContextBounds = null
                        activeContextListItem = null
                        chatViewModel.deleteMessage(activeContext)
                    }
                } else {
                    null
                },
                spotlightMessageContent = {
                    MessageBubbleRow(
                        item = spotlightItem,
                        isDirectChat = uiState.room?.isDirect == true,
                        isHighlighted = false,
                        autoDownloadImages = uiState.preferences.autoDownloadImages,
                        bubbleCornerRadiusDp = uiState.preferences.bubbleCornerRadiusDp,
                        downloads = uiState.downloads,
                        resolveMxcUrl = chatViewModel::resolveMxcUrl,
                        onMessageClick = dismissContextOverlay,
                        onMessageLongClick = {},
                        onReplyQuoteClick = {},
                        onToggleReaction = {},
                        onCopyCode = ::copyToClipboard,
                        onOpenImageLightbox = {},
                        onOpenOrDownloadVideo = { _, _ -> },
                        onAutoCacheVideo = {},
                        onSaveVideoViaSaf = {},
                        onDownloadAudio = { _, _ -> },
                        onOpenOrDownloadFile = {},
                        onSaveFileViaSaf = {},
                        onStickerTap = {},
                        onOpenSecuritySettings = {},
                        onSenderClick = {},
                    )
                },
            )
        }

        // Full-Screen In-App Video Player Dialog (zero FileProvider/external player crash)
        val videoPlayerState = activeVideoPlayer
        if (videoPlayerState != null) {
            InAppVideoPlayerDialog(
                state = videoPlayerState,
                onDismiss = { activeVideoPlayer = null },
                onSaveViaSaf = {
                    safController.saveDocumentViaSaf(
                        fileName = videoPlayerState.title,
                        mimeType = videoPlayerState.mimeType,
                    ) { destUri ->
                        scope.launch {
                            val result = copyCachedFileToSafUri(context, videoPlayerState.filePath, destUri)
                            result.exceptionOrNull()?.message?.let { chatViewModel.notifyError(it) }
                        }
                    }
                },
            )
        }

        // Full-Screen Zoomable Image Lightbox with SAF Save As
        val lightbox = uiState.lightboxImage
        if (lightbox != null) {
            ImageLightboxDialog(
                state = lightbox,
                downloadProgress = uiState.downloads[lightbox.mxcUrl],
                onDismiss = chatViewModel::dismissImageLightbox,
                onSaveViaSaf = {
                    exportCachedFileToSaf(
                        mxcUrl = lightbox.mxcUrl,
                        localPath = lightbox.localPath,
                        fileName = lightbox.fileName,
                        mimeType = lightbox.mimeType,
                    )
                },
            )
        }

        // Privacy-safe SAF Attachment Sheet
        if (showAttachSheet) {
            SafAttachmentBottomSheet(
                safController = safController,
                onDismiss = { showAttachSheet = false },
            )
        }

        // Single Sticker Preview Modal Sheet (tap sticker in chat -> preview on top, Save below)
        val previewSticker = uiState.previewSticker
        if (previewSticker != null) {
            val isSavedFav = uiState.favoriteStickers.any { fav ->
                fav.id == previewSticker.id ||
                    (!fav.mxcUrl.isNullOrBlank() && fav.mxcUrl == previewSticker.mxcUrl) ||
                    (!fav.remoteUrl.isNullOrBlank() && fav.remoteUrl == previewSticker.remoteUrl)
            }
            val cachedWebmPath = previewSticker.mxcUrl?.let { mxc ->
                (uiState.downloads[mxc] as? DownloadProgress.Downloaded)?.localFilePath
            } ?: previewSticker.localCachePath
            SingleStickerPreviewSheet(
                sticker = previewSticker,
                isSavedFavorite = isSavedFav,
                cachedLocalPath = cachedWebmPath,
                resolveMxcUrl = { mxc -> chatViewModel.resolveMxcUrl(mxc) },
                onDismiss = chatViewModel::dismissStickerPreview,
                onToggleSaveSticker = chatViewModel::toggleFavoriteSticker,
                onViewStickerPack = chatViewModel::openStickerPackFromSticker,
            )
        }

        // Telegram Sticker Pack Discovery Modal Sheet
        StickerPackDiscoverySheet(
            state = uiState.stickerDiscovery,
            favoriteStickers = uiState.favoriteStickers,
            resolveMxcUrl = { mxc -> chatViewModel.resolveMxcUrl(mxc) },
            onDismiss = chatViewModel::dismissStickerDiscovery,
            onSavePack = chatViewModel::saveStickerPack,
            onRemovePack = chatViewModel::removeStickerPack,
            onToggleFavoriteSticker = chatViewModel::toggleFavoriteSticker,
            onSendSticker = chatViewModel::sendSticker,
            onRetryDiscoverByName = chatViewModel::discoverTelegramPackByInput,
        )

        // Manual Telegram Sticker Pack Import Dialog (+ button in sticker bar)
        if (uiState.showStickerImportDialog) {
            TelegramStickerImportDialog(
                onDismiss = { chatViewModel.setShowStickerImportDialog(false) },
                onDiscover = chatViewModel::discoverTelegramPackByInput,
            )
        }
    }
}

/**
 * Telegram Android 12.1.1 classic 56dp chat header bar.
 */
@Composable
private fun ChatTopBar(
    roomId: String,
    room: RoomSummary?,
    onNavigateBack: () -> Unit,
    onOpenProfile: () -> Unit,
    onTogglePin: () -> Unit,
    onToggleMute: () -> Unit,
    onOpenImportStickers: () -> Unit,
    onLoadOlder: () -> Unit,
    onLeaveRoom: () -> Unit,
) {
    val colors = VectogramTheme.colors
    var menuExpanded by remember { mutableStateOf(false) }

    Surface(
        color = colors.topBarBackground,
        shadowElevation = 2.dp,
    ) {
        Column(modifier = Modifier.statusBarsPadding()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(56.dp)
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onNavigateBack) {
                    Icon(
                        imageVector = VectogramIcons.Back,
                        contentDescription = stringResource(DesignR.string.common_back),
                        tint = colors.topBarContent,
                    )
                }

                Row(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(onClick = onOpenProfile)
                        .padding(vertical = 4.dp, horizontal = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TelegramAvatar(
                        name = room?.name ?: roomId,
                        seed = roomId,
                        avatarUrl = room?.resolvedAvatarUrl,
                        size = 42.dp,
                        isSavedMessages = room?.isSavedMessages == true,
                    )

                    Spacer(modifier = Modifier.width(12.dp))

                    Column(modifier = Modifier.weight(1f)) {
                    BridgeAwareUserNameText(
                        rawName = if (room?.isSavedMessages == true) {
                            stringResource(DesignR.string.drawer_saved_messages)
                        } else {
                            room?.name?.ifBlank { roomId } ?: roomId
                        },
                        color = colors.topBarContent,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        badgeSize = 16.dp,
                    )

                    val isOnlineDirect = room?.isDirect == true && room.isOnline
                    val subtitleText = when {
                        room == null -> ""
                        isOnlineDirect -> stringResource(DesignR.string.chat_online)
                        !room.isDirect -> stringResource(DesignR.string.chat_members_count, room.memberCount.coerceAtLeast(1))
                        room.isEncrypted -> stringResource(DesignR.string.chat_direct_encrypted)
                        else -> room.directUserId.orEmpty()
                    }

                    if (subtitleText.isNotEmpty() || room?.isEncrypted == true) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            if (room?.isEncrypted == true) {
                                Icon(
                                    imageVector = VectogramIcons.Lock,
                                    contentDescription = stringResource(DesignR.string.chat_direct_encrypted),
                                    tint = colors.verifiedGreen,
                                    modifier = Modifier.size(12.dp),
                                )
                            }
                            if (subtitleText.isNotEmpty()) {
                                Text(
                                    text = subtitleText,
                                    color = if (isOnlineDirect) colors.primaryAccent else colors.topBarSubtitle,
                                    fontSize = 12.5.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                    }
                }

                Box {
                    IconButton(onClick = { menuExpanded = true }) {
                        Icon(
                            imageVector = VectogramIcons.More,
                            contentDescription = stringResource(DesignR.string.common_more),
                            tint = colors.topBarContent,
                        )
                    }
                    DropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false },
                        containerColor = colors.surface,
                    ) {
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = if (room?.isPinned == true) {
                                        stringResource(DesignR.string.chats_unpin)
                                    } else {
                                        stringResource(DesignR.string.chats_pin)
                                    },
                                    color = colors.textPrimary,
                                )
                            },
                            leadingIcon = {
                                Icon(
                                    imageVector = if (room?.isPinned == true) VectogramIcons.Unpin else VectogramIcons.Pin,
                                    contentDescription = null,
                                    tint = colors.textSecondary,
                                    modifier = Modifier.size(18.dp),
                                )
                            },
                            onClick = {
                                menuExpanded = false
                                onTogglePin()
                            },
                        )
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = if (room?.isMuted == true) {
                                        stringResource(DesignR.string.chats_unmute)
                                    } else {
                                        stringResource(DesignR.string.chats_mute)
                                    },
                                    color = colors.textPrimary,
                                )
                            },
                            leadingIcon = {
                                Icon(
                                    imageVector = if (room?.isMuted == true) VectogramIcons.VolumeUp else VectogramIcons.VolumeOff,
                                    contentDescription = null,
                                    tint = colors.textSecondary,
                                    modifier = Modifier.size(18.dp),
                                )
                            },
                            onClick = {
                                menuExpanded = false
                                onToggleMute()
                            },
                        )
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = stringResource(DesignR.string.stickers_import_title),
                                    color = colors.textPrimary,
                                )
                            },
                            leadingIcon = {
                                Icon(
                                    imageVector = VectogramIcons.StickerFold,
                                    contentDescription = null,
                                    tint = colors.primaryAccent,
                                    modifier = Modifier.size(18.dp),
                                )
                            },
                            onClick = {
                                menuExpanded = false
                                onOpenImportStickers()
                            },
                        )
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = stringResource(DesignR.string.chat_load_older),
                                    color = colors.textPrimary,
                                )
                            },
                            leadingIcon = {
                                Icon(
                                    imageVector = VectogramIcons.Refresh,
                                    contentDescription = null,
                                    tint = colors.textSecondary,
                                    modifier = Modifier.size(18.dp),
                                )
                            },
                            onClick = {
                                menuExpanded = false
                                onLoadOlder()
                            },
                        )
                        HorizontalDivider(color = colors.divider)
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = stringResource(DesignR.string.chats_leave),
                                    color = colors.danger,
                                )
                            },
                            leadingIcon = {
                                Icon(
                                    imageVector = VectogramIcons.Delete,
                                    contentDescription = null,
                                    tint = colors.danger,
                                    modifier = Modifier.size(18.dp),
                                )
                            },
                            onClick = {
                                menuExpanded = false
                                onLeaveRoom()
                            },
                        )
                    }
                }
            }
            HorizontalDivider(color = colors.divider, thickness = 0.5.dp)
        }
    }
}

@Composable
private fun DateDividerCapsule(label: String) {
    val colors = VectogramTheme.colors
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(14.dp))
                .background(colors.datePillBackground)
                .padding(horizontal = 12.dp, vertical = 4.dp),
        ) {
            Text(
                text = label,
                color = colors.datePillText,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
            )
        }
    }
}

/**
 * Telegram Android 12.1.1 Swipe-to-Reply wrapper:
 * Left horizontal drag with rubber-band damping, right-side circular Reply indicator scaling/fading in,
 * haptic feedback (`LongPress`) at threshold, spring snap-back on release, and reply activation.
 */
@Composable
private fun SwipeToReplyRow(
    key: String,
    onSwipeReplyTriggered: () -> Unit,
    content: @Composable () -> Unit,
) {
    val colors = VectogramTheme.colors
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()

    val maxDragPx = with(density) { 78.dp.toPx() }
    val thresholdPx = with(density) { 52.dp.toPx() }
    val offsetX = remember(key) { Animatable(0f) }
    var thresholdCrossed by remember(key) { mutableStateOf(false) }

    val progress = (abs(offsetX.value) / thresholdPx).coerceIn(0f, 1f)

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .pointerInput(key) {
                val touchSlop = viewConfiguration.touchSlop
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val pointerId = down.id
                    var totalDx = 0f
                    var totalDy = 0f
                    var lockedLeftSwipe = false
                    thresholdCrossed = false

                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == pointerId } ?: break
                        if (!change.pressed) break

                        val delta = change.positionChange()
                        if (!lockedLeftSwipe) {
                            if (change.isConsumed) break
                            totalDx += delta.x
                            totalDy += delta.y

                            if (abs(totalDy) > touchSlop && abs(totalDy) >= abs(totalDx)) {
                                // Vertical scroll -> yield
                                break
                            }
                            if (totalDx > touchSlop && totalDx > abs(totalDy)) {
                                // Rightward swipe -> yield untouched to InteractiveSwipeBackContainer!
                                break
                            }
                            if (totalDx < -touchSlop && abs(totalDx) > abs(totalDy) * 1.15f) {
                                lockedLeftSwipe = true
                                change.consume()
                                val initial = (totalDx + touchSlop).coerceIn(-maxDragPx, 0f)
                                scope.launch { offsetX.snapTo(initial) }
                            }
                        } else {
                            change.consume()
                            val current = offsetX.value
                            val resistance = (1f - (abs(current) / maxDragPx).coerceIn(0f, 0.85f))
                            val next = (current + delta.x * resistance).coerceIn(-maxDragPx, 0f)
                            scope.launch { offsetX.snapTo(next) }
                            if (!thresholdCrossed && abs(next) >= thresholdPx) {
                                thresholdCrossed = true
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            }
                        }
                    }

                    if (lockedLeftSwipe) {
                        val shouldReply = thresholdCrossed
                        thresholdCrossed = false
                        scope.launch {
                            offsetX.animateTo(
                                targetValue = 0f,
                                animationSpec = spring(
                                    dampingRatio = Spring.DampingRatioMediumBouncy,
                                    stiffness = Spring.StiffnessMedium,
                                ),
                            )
                        }
                        if (shouldReply) {
                            onSwipeReplyTriggered()
                        }
                    }
                }
            },
    ) {
        // Right-side circular reply icon scaling and fading in during left swipe
        if (progress > 0.02f) {
            val iconScale = 0.5f + progress * 0.55f
            val reached = progress >= 0.98f
            Box(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .padding(end = 10.dp)
                    .size(34.dp)
                    .scale(iconScale)
                    .alpha(progress)
                    .clip(CircleShape)
                    .background(
                        if (reached) colors.primaryAccent else colors.datePillBackground,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = VectogramIcons.Reply,
                    contentDescription = stringResource(DesignR.string.action_reply),
                    tint = Color.White,
                    modifier = Modifier.size(18.dp),
                )
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .offset { IntOffset(offsetX.value.roundToInt(), 0) },
        ) {
            content()
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MessageBubbleRow(
    item: ChatListItem.MessageItem,
    isDirectChat: Boolean,
    isHighlighted: Boolean,
    autoDownloadImages: Boolean,
    bubbleCornerRadiusDp: Int,
    downloads: Map<String, DownloadProgress>,
    resolveMxcUrl: (String?) -> String?,
    onMessageClick: () -> Unit,
    onMessageLongClick: () -> Unit,
    onReplyQuoteClick: (String) -> Unit,
    onToggleReaction: (String) -> Unit,
    onCopyCode: (String) -> Unit,
    onOpenImageLightbox: (MessageKind.Image) -> Unit,
    onOpenOrDownloadVideo: (MessageKind.Video, Boolean) -> Unit,
    onAutoCacheVideo: (MessageKind.Video) -> Unit,
    onSaveVideoViaSaf: (MessageKind.Video) -> Unit,
    onDownloadAudio: (MessageKind.Audio, (String) -> Unit) -> Unit,
    onOpenOrDownloadFile: (MessageKind.File) -> Unit,
    onSaveFileViaSaf: (MessageKind.File) -> Unit,
    onStickerTap: (MessageKind.Sticker) -> Unit,
    onOpenSecuritySettings: () -> Unit,
    onSenderClick: (String) -> Unit = {},
) {
    val colors = VectogramTheme.colors
    val message = item.message
    val messageKind = message.kind

    // Asynchronous off-main-thread rich text & timestamp preparation to keep scroll frame-rate smooth
    val preparedCacheKey = remember(message) { AsyncMessageRenderCache.cacheKeyFor(message) }
    var preparedRender by remember(preparedCacheKey) {
        mutableStateOf(AsyncMessageRenderCache.peek(message))
    }
    LaunchedEffect(preparedCacheKey) {
        if (preparedRender == null) {
            preparedRender = AsyncMessageRenderCache.prepare(message)
        }
    }
    val timeLabel = preparedRender?.timeLabel ?: remember(message.timestamp) { formatMessageTime(message.timestamp) }

    val flashBg by animateColorAsState(
        targetValue = if (isHighlighted) colors.highlightFlash else Color.Transparent,
        animationSpec = tween(durationMillis = 360),
        label = "highlightFlash",
    )

    // System / Notice pill centered
    if (messageKind is MessageKind.Notice) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(flashBg)
                .padding(vertical = 4.dp),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(14.dp))
                    .background(colors.datePillBackground)
                    .padding(horizontal = 12.dp, vertical = 4.dp),
            ) {
                Text(
                    text = messageKind.body,
                    color = colors.datePillText,
                    fontSize = 12.sp,
                )
            }
        }
        return
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(flashBg),
        horizontalArrangement = if (message.isMine) Arrangement.End else Arrangement.Start,
        verticalAlignment = Alignment.Bottom,
    ) {
        // Group chat incoming avatar at bottom-left of sender group
        if (!isDirectChat && !message.isMine) {
            if (item.showAvatar) {
                TelegramAvatar(
                    name = message.senderName,
                    seed = message.senderId,
                    avatarUrl = message.senderAvatarUrl,
                    size = 32.dp,
                    modifier = Modifier
                        .padding(end = 6.dp, bottom = 1.dp)
                        .clickable { onSenderClick(message.senderId) },
                )
            } else {
                Spacer(modifier = Modifier.width(38.dp))
            }
        }

        // Inspect cached video files to distinguish silent short videos (auto-play GIF sticker style)
        // from videos with audio tracks (tap-to-play video bubble).
        val videoKind = messageKind as? MessageKind.Video
        val videoDownloadProgress = if (videoKind != null) {
            downloads[videoKind.mxcUrl] ?: DownloadProgress.Idle
        } else {
            DownloadProgress.Idle
        }
        val videoLocalPath = remember(videoKind?.localPath, videoDownloadProgress) {
            videoKind?.localPath ?: (videoDownloadProgress as? DownloadProgress.Downloaded)?.localFilePath
        }
        var inspectedVideoInfo by remember(videoLocalPath) {
            mutableStateOf(VideoTrackInspector.peekCached(videoLocalPath))
        }

        if (videoKind != null) {
            LaunchedEffect(videoKind.mxcUrl, videoLocalPath, autoDownloadImages) {
                if (videoLocalPath == null &&
                    autoDownloadImages &&
                    videoDownloadProgress is DownloadProgress.Idle &&
                    videoKind.isShortVideoCandidate()
                ) {
                    onAutoCacheVideo(videoKind)
                }
            }
            LaunchedEffect(videoLocalPath) {
                if (!videoLocalPath.isNullOrBlank() && inspectedVideoInfo == null) {
                    inspectedVideoInfo = VideoTrackInspector.inspect(videoLocalPath)
                }
            }
        }

        val renderAsSilentVideoSticker = videoKind != null && (
            inspectedVideoInfo?.hasAudio == false ||
                (inspectedVideoInfo == null && (
                    videoKind.mimeType.equals("video/webm", ignoreCase = true) ||
                        videoKind.body.endsWith(".webm", ignoreCase = true) ||
                        videoKind.body.endsWith(".gif", ignoreCase = true)
                    ))
            )

        val bubbleAlignStart = if (!message.isMine) BubbleTailWidth else 0.dp
        val bubbleAlignEnd = if (message.isMine) BubbleTailWidth else 0.dp

        Column(
            horizontalAlignment = if (message.isMine) Alignment.End else Alignment.Start,
            modifier = Modifier.widthIn(max = 310.dp),
        ) {
            if (messageKind is MessageKind.Sticker) {
                // Transparent bubble-less sticker rendering aligned with standard bubbles
                Column(
                    horizontalAlignment = if (message.isMine) Alignment.End else Alignment.Start,
                    modifier = Modifier.padding(start = bubbleAlignStart, end = bubbleAlignEnd),
                ) {
                    if (message.replyTo != null) {
                        val standaloneReplyCorner = computeStandaloneReplyCardCornerRadiusDp(bubbleCornerRadiusDp).dp
                        Surface(
                            shape = RoundedCornerShape(standaloneReplyCorner),
                            color = if (message.isMine) colors.outgoingBubble else colors.incomingBubble,
                            modifier = Modifier
                                .padding(bottom = 4.dp)
                                .widthIn(max = 220.dp),
                        ) {
                            ReplyQuoteInsideBubble(
                                reply = message.replyTo!!,
                                isMine = message.isMine,
                                bubbleCornerRadiusDp = bubbleCornerRadiusDp,
                                onClick = { onReplyQuoteClick(message.replyTo!!.eventId) },
                                onLongClick = onMessageLongClick,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                            )
                        }
                    }

                    val cachedStickerPath = (downloads[messageKind.mxcUrl] as? DownloadProgress.Downloaded)?.localFilePath
                    StickerBubbleContent(
                        sticker = messageKind,
                        resolvedUrl = messageKind.resolvedUrl ?: resolveMxcUrl(messageKind.mxcUrl),
                        timeLabel = timeLabel,
                        isMine = message.isMine,
                        isEdited = message.isEdited,
                        status = message.status,
                        onTapSticker = { onStickerTap(messageKind) },
                        onLongPressSticker = onMessageLongClick,
                        cachedLocalPath = cachedStickerPath,
                        onAutoCacheWebmSticker = {
                            onAutoCacheVideo(
                                MessageKind.Video(
                                    body = messageKind.body.ifBlank { "sticker.webm" },
                                    mxcUrl = messageKind.mxcUrl,
                                    mimeType = "video/webm",
                                    width = messageKind.width,
                                    height = messageKind.height,
                                ),
                            )
                        },
                    )
                }
            } else if (renderAsSilentVideoSticker) {
                val silentVideo = requireNotNull(videoKind)
                // Silent short video -> GIF-like auto-play in transparent sticker form, aligned with bubbles
                Column(
                    horizontalAlignment = if (message.isMine) Alignment.End else Alignment.Start,
                    modifier = Modifier.padding(start = bubbleAlignStart, end = bubbleAlignEnd),
                ) {
                    if (item.showSenderHeader) {
                        val senderColor = TelegramSenderNamePalette[
                            abs(message.senderId.hashCode()) % TelegramSenderNamePalette.size
                        ]
                        BridgeAwareUserNameText(
                            rawName = message.senderName,
                            color = senderColor,
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            badgeSize = 13.dp,
                            modifier = Modifier
                                .combinedClickable(
                                    onClick = { onSenderClick(message.senderId) },
                                    onLongClick = onMessageLongClick,
                                )
                                .padding(bottom = 3.dp),
                        )
                    }
                    if (message.replyTo != null) {
                        val standaloneReplyCorner = computeStandaloneReplyCardCornerRadiusDp(bubbleCornerRadiusDp).dp
                        Surface(
                            shape = RoundedCornerShape(standaloneReplyCorner),
                            color = if (message.isMine) colors.outgoingBubble else colors.incomingBubble,
                            modifier = Modifier
                                .padding(bottom = 4.dp)
                                .widthIn(max = 220.dp),
                        ) {
                            ReplyQuoteInsideBubble(
                                reply = message.replyTo!!,
                                isMine = message.isMine,
                                bubbleCornerRadiusDp = bubbleCornerRadiusDp,
                                onClick = { onReplyQuoteClick(message.replyTo!!.eventId) },
                                onLongClick = onMessageLongClick,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                            )
                        }
                    }

                    SilentAutoPlayVideoBubble(
                        video = silentVideo,
                        localFilePath = videoLocalPath,
                        inspectedInfo = inspectedVideoInfo,
                        thumbnailUrl = silentVideo.thumbnailUrl ?: silentVideo.resolvedUrl ?: resolveMxcUrl(silentVideo.mxcUrl),
                        downloadProgress = videoDownloadProgress,
                        timeLabel = timeLabel,
                        isMine = message.isMine,
                        isEdited = message.isEdited,
                        status = message.status,
                        onTapOpenPlayer = { onOpenOrDownloadVideo(silentVideo, true) },
                        onLongPress = onMessageLongClick,
                    )
                }
            } else {
                // Standard Telegram 12.1.1 bubble with user-configurable corner radius
                val bubbleColor = if (message.isMine) colors.outgoingBubble else colors.incomingBubble
                val bubbleTextColor = if (message.isMine) colors.outgoingBubbleText else colors.incomingBubbleText
                val clampedCorner = bubbleCornerRadiusDp.coerceIn(2, 24)
                val groupedCorner = (clampedCorner * 0.32f).coerceIn(2f, 7f)
                val bubbleShape = remember(message.isMine, item.groupPosition, item.hasTail, clampedCorner) {
                    TelegramBubbleShape(
                        isMine = message.isMine,
                        groupPosition = item.groupPosition,
                        hasTail = item.hasTail,
                        outerCorner = clampedCorner.dp,
                        groupedCorner = groupedCorner.dp,
                    )
                }

                val isMediaBubble = message.kind is MessageKind.Image || message.kind is MessageKind.Video

                Surface(
                    shape = bubbleShape,
                    color = bubbleColor,
                    shadowElevation = if (colors.isDark) 0.dp else 0.7.dp,
                    modifier = Modifier
                        .combinedClickable(
                            onClick = onMessageClick,
                            onLongClick = onMessageLongClick,
                        ),
                ) {
                    TelegramBubbleContentLayout(
                        modifier = Modifier
                            .padding(start = bubbleAlignStart, end = bubbleAlignEnd)
                            .padding(
                                start = if (isMediaBubble) 4.dp else 10.dp,
                                end = if (isMediaBubble) 4.dp else 9.dp,
                                top = if (isMediaBubble) 4.dp else 5.5.dp,
                                bottom = if (isMediaBubble) 4.dp else 3.dp,
                            ),
                        header = if (item.showSenderHeader) {
                            {
                                val senderColor = TelegramSenderNamePalette[
                                    abs(message.senderId.hashCode()) % TelegramSenderNamePalette.size
                                ]
                                BridgeAwareUserNameText(
                                    rawName = message.senderName,
                                    color = senderColor,
                                    fontSize = 13.sp,
                                    lineHeight = 16.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    badgeSize = 13.dp,
                                    modifier = Modifier
                                        .combinedClickable(
                                            onClick = { onSenderClick(message.senderId) },
                                            onLongClick = onMessageLongClick,
                                        )
                                        .padding(
                                            start = if (isMediaBubble) 6.dp else 0.dp,
                                            bottom = 1.5.dp,
                                        ),
                                )
                            }
                        } else {
                            null
                        },
                        reply = if (message.replyTo != null) {
                            {
                                ReplyQuoteInsideBubble(
                                    reply = message.replyTo!!,
                                    isMine = message.isMine,
                                    bubbleCornerRadiusDp = bubbleCornerRadiusDp,
                                    onClick = { onReplyQuoteClick(message.replyTo!!.eventId) },
                                    onLongClick = onMessageLongClick,
                                    modifier = Modifier
                                        .padding(
                                            horizontal = if (isMediaBubble) 4.dp else 0.dp,
                                            vertical = 2.dp,
                                        )
                                        .padding(bottom = 3.dp),
                                )
                            }
                        } else {
                            null
                        },
                        body = {
                            when (val kind = message.kind) {
                                is MessageKind.Text -> {
                                    RichMessageWithInlineMeta(
                                        plainBody = kind.body,
                                        formattedHtml = kind.formattedHtml,
                                        hasReplyHeader = message.replyTo != null,
                                        isMine = message.isMine,
                                        textColor = bubbleTextColor,
                                        onCopyCode = onCopyCode,
                                        precomputedBlocks = preparedRender?.blocks,
                                        isAsyncPending = preparedRender == null,
                                        onBubbleClick = onMessageClick,
                                        onBubbleLongClick = onMessageLongClick,
                                        metaContent = {
                                            MessageMetaRow(
                                                timeLabel = timeLabel,
                                                isMine = message.isMine,
                                                isEdited = message.isEdited,
                                                status = message.status,
                                            )
                                        },
                                    )
                                }

                                is MessageKind.Image -> {
                                    ImageAttachmentBubbleContent(
                                        image = kind,
                                        resolvedUrl = kind.resolvedUrl ?: resolveMxcUrl(kind.mxcUrl),
                                        autoDownload = autoDownloadImages,
                                        timeLabel = timeLabel,
                                        isMine = message.isMine,
                                        isEdited = message.isEdited,
                                        status = message.status,
                                        onOpenLightbox = { onOpenImageLightbox(kind) },
                                        onLongClick = onMessageLongClick,
                                        bubbleCornerRadiusDp = bubbleCornerRadiusDp,
                                    )
                                }

                                is MessageKind.Video -> {
                                    VideoAttachmentBubbleContent(
                                        video = kind,
                                        thumbnailUrl = kind.thumbnailUrl ?: kind.resolvedUrl ?: resolveMxcUrl(kind.mxcUrl),
                                        downloadProgress = downloads[kind.mxcUrl] ?: DownloadProgress.Idle,
                                        timeLabel = timeLabel,
                                        isMine = message.isMine,
                                        isEdited = message.isEdited,
                                        status = message.status,
                                        onPlayOrDownload = { onOpenOrDownloadVideo(kind, false) },
                                        onSaveViaSaf = { onSaveVideoViaSaf(kind) },
                                        onLongClick = onMessageLongClick,
                                        bubbleCornerRadiusDp = bubbleCornerRadiusDp,
                                    )
                                }

                                is MessageKind.Audio -> {
                                    AudioAttachmentBubbleContent(
                                        audio = kind,
                                        downloadProgress = downloads[kind.mxcUrl] ?: DownloadProgress.Idle,
                                        timeLabel = timeLabel,
                                        isMine = message.isMine,
                                        isEdited = message.isEdited,
                                        status = message.status,
                                        onRequestDownload = { onReady -> onDownloadAudio(kind, onReady) },
                                    )
                                }

                                is MessageKind.File -> {
                                    FileAttachmentBubbleContent(
                                        file = kind,
                                        downloadProgress = downloads[kind.mxcUrl] ?: DownloadProgress.Idle,
                                        timeLabel = timeLabel,
                                        isMine = message.isMine,
                                        isEdited = message.isEdited,
                                        status = message.status,
                                        onPrimaryClick = { onOpenOrDownloadFile(kind) },
                                        onSaveViaSaf = { onSaveFileViaSaf(kind) },
                                        onLongClick = onMessageLongClick,
                                    )
                                }

                                is MessageKind.Redacted -> {
                                    Column {
                                        Text(
                                            text = stringResource(DesignR.string.chat_deleted_message),
                                            color = if (message.isMine) colors.outgoingBubbleTime else colors.incomingBubbleTime,
                                            fontSize = 14.sp,
                                            fontStyle = FontStyle.Italic,
                                        )
                                        MessageMetaRow(
                                            timeLabel = timeLabel,
                                            isMine = message.isMine,
                                            isEdited = false,
                                            status = message.status,
                                            modifier = Modifier.align(Alignment.End),
                                        )
                                    }
                                }

                                is MessageKind.UnableToDecrypt -> {
                                    Column {
                                        Row(
                                            modifier = Modifier
                                                .combinedClickable(
                                                    onClick = onOpenSecuritySettings,
                                                    onLongClick = onMessageLongClick,
                                                )
                                                .padding(vertical = 2.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Icon(
                                                imageVector = VectogramIcons.Lock,
                                                contentDescription = null,
                                                tint = colors.warningBannerText,
                                                modifier = Modifier.size(16.dp),
                                            )
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Text(
                                                text = stringResource(DesignR.string.chat_unable_to_decrypt),
                                                color = bubbleTextColor.copy(alpha = 0.85f),
                                                fontSize = 13.5.sp,
                                                fontStyle = FontStyle.Italic,
                                            )
                                        }
                                        MessageMetaRow(
                                            timeLabel = timeLabel,
                                            isMine = message.isMine,
                                            isEdited = false,
                                            status = message.status,
                                            modifier = Modifier.align(Alignment.End),
                                        )
                                    }
                                }

                                is MessageKind.Sticker,
                                is MessageKind.Notice,
                                -> Unit
                            }
                        },
                    )
                }
            }

            // Pill-shaped Reaction badges beneath bubble / sticker / silent video
            if (message.reactions.isNotEmpty()) {
                MessageReactionsRow(
                    reactions = message.reactions,
                    onToggleReaction = onToggleReaction,
                    modifier = Modifier.padding(
                        start = bubbleAlignStart,
                        end = bubbleAlignEnd,
                        top = 4.dp,
                    ),
                )
            }
        }
    }
}

/**
 * Unified bubble content layout that computes the maximum width across sender header, reply quote,
 * and message body, then passes that width as `minWidth` to the body (and reply quote) so the
 * timestamp is strictly anchored at the bottom-right corner of the entire bubble.
 */
@Composable
private fun TelegramBubbleContentLayout(
    header: (@Composable () -> Unit)?,
    reply: (@Composable () -> Unit)?,
    body: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    Layout(
        modifier = modifier,
        content = {
            if (header != null) header()
            if (reply != null) reply()
            body()
        },
    ) { measurables, constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        var cursor = 0
        val headerMeasurable = if (header != null) measurables[cursor++] else null
        val replyMeasurable = if (reply != null) measurables[cursor++] else null
        val bodyMeasurable = measurables[cursor]

        val headerPlaceable = headerMeasurable?.measure(loose)
        val headerW = headerPlaceable?.width ?: 0

        val initialReplyW = replyMeasurable?.maxIntrinsicWidth(constraints.maxHeight)
            ?.coerceAtMost(constraints.maxWidth) ?: 0

        val minWidthForBody = maxOf(headerW, initialReplyW).coerceAtMost(constraints.maxWidth)
        val bodyPlaceable = bodyMeasurable.measure(
            constraints.copy(minWidth = minWidthForBody, minHeight = 0),
        )

        val totalWidth = maxOf(headerW, initialReplyW, bodyPlaceable.width)
            .coerceIn(constraints.minWidth, constraints.maxWidth)

        val replyPlaceable = replyMeasurable?.measure(
            constraints.copy(minWidth = totalWidth, maxWidth = totalWidth, minHeight = 0),
        )

        val totalHeight = (headerPlaceable?.height ?: 0) +
            (replyPlaceable?.height ?: 0) +
            bodyPlaceable.height

        layout(totalWidth, totalHeight) {
            var y = 0
            headerPlaceable?.let {
                it.placeRelative(0, y)
                y += it.height
            }
            replyPlaceable?.let {
                it.placeRelative(0, y)
                y += it.height
            }
            bodyPlaceable.placeRelative(0, y)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ReplyQuoteInsideBubble(
    reply: ReplyPreview,
    isMine: Boolean,
    bubbleCornerRadiusDp: Int = 16,
    onClick: () -> Unit,
    onLongClick: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val colors = VectogramTheme.colors
    val barColor = if (isMine) colors.outgoingReplyBar else colors.incomingReplyBar
    val textColor = if (isMine) colors.outgoingBubbleText else colors.incomingBubbleText
    val quoteCornerDp = computeReplyQuoteCornerRadiusDp(bubbleCornerRadiusDp).dp

    Row(
        modifier = modifier
            .clip(RoundedCornerShape(quoteCornerDp))
            .background(barColor.copy(alpha = 0.13f))
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick,
            )
            .padding(end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .width(3.dp)
                .height(34.dp)
                .background(barColor),
        )
        Spacer(modifier = Modifier.width(7.dp))
        Column(modifier = Modifier.padding(vertical = 3.dp)) {
            BridgeAwareUserNameText(
                rawName = reply.senderName,
                color = barColor,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                badgeSize = 12.dp,
            )
            Text(
                text = reply.bodyPreview,
                color = textColor.copy(alpha = 0.8f),
                fontSize = 12.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
