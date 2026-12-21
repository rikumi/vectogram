package com.vectogram.feature.chat

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.vectogram.core.model.AttachmentUploadRequest
import com.vectogram.core.model.AuthSessionState
import com.vectogram.core.model.DeliveryStatus
import com.vectogram.core.model.DownloadProgress
import com.vectogram.core.model.MatrixClientRepository
import com.vectogram.core.model.MessageKind
import com.vectogram.core.model.PreferencesRepository
import com.vectogram.core.model.ReactionItem
import com.vectogram.core.model.ReplyPreview
import com.vectogram.core.model.RoomSummary
import com.vectogram.core.model.StickerDiscoveryResult
import com.vectogram.core.model.StickerItem
import com.vectogram.core.model.StickerPack
import com.vectogram.core.model.StickerPackRef
import com.vectogram.core.model.StickerRepository
import com.vectogram.core.model.TimelineMessage
import com.vectogram.core.model.UserPreferences
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class ChatBottomPanel {
    NONE,
    EMOJI,
    STICKERS,
}

sealed interface StickerDiscoveryUiState {
    data object Hidden : StickerDiscoveryUiState
    data class Loading(val query: String) : StickerDiscoveryUiState
    data class Loaded(
        val pack: StickerPack,
        val fromTelegramServer: Boolean,
        val isSaved: Boolean,
    ) : StickerDiscoveryUiState

    data class UnsupportedFormat(
        val query: String,
        val title: String?,
        val formatName: String,
        val reason: String,
    ) : StickerDiscoveryUiState

    data class NotFound(
        val query: String,
        val reason: String,
    ) : StickerDiscoveryUiState
}

data class ImageLightboxState(
    val mxcUrl: String,
    val displayUrl: String?,
    val localPath: String?,
    val fileName: String,
    val mimeType: String,
    val caption: String?,
)

sealed interface ChatNotice {
    data object Copied : ChatNotice
    data object PackSaved : ChatNotice
    data object StickerSaved : ChatNotice
    data class Error(val message: String) : ChatNotice
}

data class ChatUiState(
    val roomId: String,
    val room: RoomSummary? = null,
    val messages: List<TimelineMessage> = emptyList(),
    val displayItems: List<ChatListItem> = emptyList(),
    val composerText: String = "",
    val replyingTo: TimelineMessage? = null,
    val editingMessage: TimelineMessage? = null,
    val highlightedEventId: String? = null,
    val activeContextMessage: TimelineMessage? = null,
    val lightboxImage: ImageLightboxState? = null,
    val previewSticker: StickerItem? = null,
    val downloads: Map<String, DownloadProgress> = emptyMap(),
    val bottomPanel: ChatBottomPanel = ChatBottomPanel.NONE,
    val stickerDiscovery: StickerDiscoveryUiState = StickerDiscoveryUiState.Hidden,
    val showStickerImportDialog: Boolean = false,
    val savedStickerPacks: List<StickerPack> = emptyList(),
    val favoriteStickers: List<StickerItem> = emptyList(),
    val recentStickers: List<StickerItem> = emptyList(),
    val recentEmojis: List<String> = emptyList(),
    val preferences: UserPreferences = UserPreferences(),
    val isLoadingOlder: Boolean = false,
    val hasMoreHistory: Boolean = true,
    val isSending: Boolean = false,
    val initialReadEventId: String? = null,
    val initialReadResolved: Boolean = false,
    val scrollToLatestSignal: Long = 0L,
    val notice: ChatNotice? = null,
)

class ChatViewModel(
    private val roomId: String,
    private val matrixRepository: MatrixClientRepository,
    private val stickerRepository: StickerRepository,
    private val preferencesRepository: PreferencesRepository,
    private val draftDebounceMs: Long = 350L,
    private val highlightDurationMs: Long = 1600L,
) : ViewModel() {

    private val _uiState = MutableStateFlow(ChatUiState(roomId = roomId))
    val uiState: StateFlow<ChatUiState> = _uiState.asStateFlow()

    private var draftInitialized = false
    private var draftSaveJob: Job? = null
    private var highlightJob: Job? = null
    private var discoveryJob: Job? = null
    private val activeDownloadJobs = mutableMapOf<String, Job>()
    private var lastMarkedReadEventId: String? = null
    private var lastMarkedReadTimestamp: Long = 0L
    private var markReadJob: Job? = null
    private var readLocatePagesLoaded: Int = 0

    // Optimistic UI overlay state (zero-latency reactions, edits, redactions, and outgoing echoes)
    private var rawTimelineMessages: List<TimelineMessage> = emptyList()
    private val optimisticReactions = linkedMapOf<Pair<String, String>, Boolean>()
    private val optimisticEdits = linkedMapOf<String, Pair<String, String?>>()
    private val optimisticRedactions = linkedSetOf<String>()
    private val pendingOutgoingMessages = mutableListOf<PendingOptimisticMessage>()
    private var optimisticCounter: Long = 0L

    private data class PendingOptimisticMessage(
        val tempId: String,
        val message: TimelineMessage,
        val matchBody: String? = null,
        val matchStickerMxc: String? = null,
    )

    init {
        loadInitialReadMarker()
        observeRoom()
        observeTimeline()
        observeStickers()
        observePreferences()
    }

    private fun loadInitialReadMarker() {
        viewModelScope.launch {
            val readEventId = runCatching { matrixRepository.getOwnLastReadEventId(roomId) }.getOrNull()
            _uiState.update { state ->
                state.copy(
                    initialReadEventId = readEventId,
                    initialReadResolved = true,
                )
            }
            if (!readEventId.isNullOrBlank()) {
                maybePaginateToFindReadEvent(readEventId)
            }
        }
    }

    private fun maybePaginateToFindReadEvent(targetEventId: String) {
        viewModelScope.launch {
            // If there are unread messages beyond the initially cached page, pull up to 3 pages
            // so we can position the viewport right below the user's last read message.
            while (readLocatePagesLoaded < 3) {
                val current = _uiState.value
                if (current.messages.any { it.eventId == targetEventId }) break
                if (!current.hasMoreHistory) break
                if (current.isLoadingOlder) {
                    delay(120L)
                    continue
                }
                readLocatePagesLoaded += 1
                _uiState.update { it.copy(isLoadingOlder = true) }
                val hasMore = matrixRepository.loadOlderMessages(roomId, pageSize = 40)
                    .getOrDefault(false)
                _uiState.update { it.copy(isLoadingOlder = false, hasMoreHistory = hasMore) }
                delay(80L)
            }
        }
    }

    private fun observeRoom() {
        viewModelScope.launch {
            matrixRepository.observeRoom(roomId).collectLatest { room ->
                _uiState.update { state ->
                    val draftFromRoom = room?.draftText
                    val shouldRestoreDraft = !draftInitialized && !draftFromRoom.isNullOrEmpty() && state.composerText.isEmpty()
                    if (room != null) draftInitialized = true
                    val merged = computeMergedTimelineLocked(rawTimelineMessages)
                    state.copy(
                        room = room,
                        composerText = if (shouldRestoreDraft) draftFromRoom.orEmpty() else state.composerText,
                        messages = merged,
                        displayItems = buildChatListItems(
                            messages = merged,
                            isDirectChat = room?.isDirect == true,
                        ),
                    )
                }
            }
        }
    }

    private fun observeTimeline() {
        viewModelScope.launch {
            matrixRepository.observeTimeline(roomId).collectLatest { timeline ->
                rawTimelineMessages = timeline
                reconcileOptimisticOverlays(timeline)
                publishMergedTimeline()
            }
        }
    }

    private fun publishMergedTimeline(
        incrementScrollToLatest: Boolean = false,
        transform: (ChatUiState) -> ChatUiState = { it },
    ) {
        val isDirect = _uiState.value.room?.isDirect == true
        val merged = computeMergedTimelineLocked(rawTimelineMessages)
        val items = buildChatListItems(messages = merged, isDirectChat = isDirect)
        _uiState.update { state ->
            val updated = transform(state)
            updated.copy(
                messages = merged,
                displayItems = items,
                scrollToLatestSignal = if (incrementScrollToLatest) {
                    updated.scrollToLatestSignal + 1L
                } else {
                    updated.scrollToLatestSignal
                },
            )
        }
    }

    private fun reconcileOptimisticOverlays(timeline: List<TimelineMessage>) {
        val byId = timeline.associateBy { it.eventId }

        // Drop converged optimistic redactions
        optimisticRedactions.removeAll { id ->
            val msg = byId[id]
            msg == null || msg.kind is MessageKind.Redacted
        }

        // Drop converged optimistic edits
        val editIter = optimisticEdits.entries.iterator()
        while (editIter.hasNext()) {
            val (id, desired) = editIter.next()
            val msg = byId[id]
            val currentText = (msg?.kind as? MessageKind.Text)?.body
            if (msg == null || currentText == desired.first) {
                editIter.remove()
            }
        }

        // Drop converged optimistic reactions
        val reactIter = optimisticReactions.entries.iterator()
        while (reactIter.hasNext()) {
            val (key, desiredSentByMe) = reactIter.next()
            val msg = byId[key.first] ?: continue
            val currentSentByMe = msg.reactions.any { it.key == key.second && it.isSentByMe }
            if (currentSentByMe == desiredSentByMe) {
                reactIter.remove()
            }
        }

        // Drop pending optimistic outgoing messages once SDK local echo or remote event appears
        pendingOutgoingMessages.removeAll { pending ->
            timeline.any { real ->
                real.isMine &&
                    kotlin.math.abs(real.timestamp - pending.message.timestamp) <= 120_000L &&
                    when {
                        pending.matchBody != null -> {
                            val realBody = (real.kind as? MessageKind.Text)?.body
                            realBody != null && stripPlainReplyFallback(realBody, real.replyTo != null) == pending.matchBody
                        }
                        pending.matchStickerMxc != null -> {
                            val realMxc = (real.kind as? MessageKind.Sticker)?.mxcUrl
                            realMxc != null && realMxc == pending.matchStickerMxc
                        }
                        else -> false
                    }
            }
        }
    }

    private fun computeMergedTimelineLocked(raw: List<TimelineMessage>): List<TimelineMessage> {
        val hasOverlays = optimisticRedactions.isNotEmpty() ||
            optimisticEdits.isNotEmpty() ||
            optimisticReactions.isNotEmpty() ||
            pendingOutgoingMessages.isNotEmpty()
        if (!hasOverlays) return raw

        val result = ArrayList<TimelineMessage>(raw.size + pendingOutgoingMessages.size)
        for (msg in raw) {
            var updated = msg
            if (msg.eventId in optimisticRedactions) {
                updated = updated.copy(kind = MessageKind.Redacted)
            } else {
                val edit = optimisticEdits[msg.eventId]
                if (edit != null && updated.kind is MessageKind.Text) {
                    updated = updated.copy(
                        kind = MessageKind.Text(body = edit.first, formattedHtml = edit.second),
                        isEdited = true,
                    )
                }
            }

            // Apply any pending reaction toggles on this message
            val matchingReactions = optimisticReactions.entries.filter { it.key.first == msg.eventId }
            if (matchingReactions.isNotEmpty()) {
                val mutableReactions = updated.reactions.toMutableList()
                for ((key, desiredSentByMe) in matchingReactions) {
                    val emoji = key.second
                    val idx = mutableReactions.indexOfFirst { it.key == emoji }
                    if (desiredSentByMe) {
                        if (idx >= 0) {
                            val existing = mutableReactions[idx]
                            if (!existing.isSentByMe) {
                                mutableReactions[idx] = existing.copy(
                                    count = existing.count + 1,
                                    isSentByMe = true,
                                )
                            }
                        } else {
                            mutableReactions += ReactionItem(
                                key = emoji,
                                count = 1,
                                isSentByMe = true,
                            )
                        }
                    } else if (idx >= 0) {
                        val existing = mutableReactions[idx]
                        if (existing.isSentByMe) {
                            val nextCount = existing.count - 1
                            if (nextCount <= 0) {
                                mutableReactions.removeAt(idx)
                            } else {
                                mutableReactions[idx] = existing.copy(
                                    count = nextCount,
                                    isSentByMe = false,
                                )
                            }
                        }
                    }
                }
                updated = updated.copy(reactions = mutableReactions)
            }
            result += updated
        }

        for (pending in pendingOutgoingMessages) {
            result += pending.message
        }
        return result
    }

    private fun currentOwnIdentity(): Pair<String, String> {
        val session = (matrixRepository.authState.value as? AuthSessionState.Ready)?.session
        val userId = session?.userId ?: "@me:local"
        val displayName = session?.displayName?.ifBlank { userId.removePrefix("@").substringBefore(':') } ?: "Me"
        return userId to displayName
    }

    private fun buildPlainReplyPreview(target: TimelineMessage): ReplyPreview {
        val preview = when (val kind = target.kind) {
            is MessageKind.Text -> stripPlainReplyFallback(kind.body, target.replyTo != null)
            is MessageKind.Image -> kind.body.ifBlank { "Photo" }
            is MessageKind.Video -> kind.body.ifBlank { "Video" }
            is MessageKind.Audio -> kind.body.ifBlank { "Audio" }
            is MessageKind.File -> kind.fileName.ifBlank { "File" }
            is MessageKind.Sticker -> kind.emoji?.takeIf { it.isNotBlank() } ?: kind.body.ifBlank { "Sticker" }
            is MessageKind.Notice -> kind.body
            is MessageKind.Redacted -> "Deleted message"
            is MessageKind.UnableToDecrypt -> "Encrypted message"
        }
        return ReplyPreview(
            eventId = target.eventId,
            senderId = target.senderId,
            senderName = target.senderName,
            bodyPreview = preview,
            isSticker = target.kind is MessageKind.Sticker,
        )
    }

    /**
     * Advances the room's read receipt only up to the bottom-most message actually visible to the user,
     * preserving unread history below the viewport until the user scrolls through it.
     */
    fun onVisibleBottomMessageChanged(message: TimelineMessage) {
        val state = _uiState.value
        if (!state.initialReadResolved) return
        if (message.eventId == lastMarkedReadEventId) return
        if (message.timestamp < lastMarkedReadTimestamp) return

        // Do not overwrite a newer initial read marker with an older visible message
        val initialReadId = state.initialReadEventId
        if (!initialReadId.isNullOrBlank()) {
            val initialMsg = state.messages.firstOrNull { it.eventId == initialReadId }
            if (initialMsg != null && message.timestamp < initialMsg.timestamp) {
                return
            }
        }

        lastMarkedReadEventId = message.eventId
        lastMarkedReadTimestamp = message.timestamp
        markReadJob?.cancel()
        markReadJob = viewModelScope.launch {
            delay(350L)
            runCatching { matrixRepository.markRoomAsRead(roomId, message.eventId) }
        }
    }

    private fun observeStickers() {
        viewModelScope.launch {
            stickerRepository.savedPacks.collectLatest { packs ->
                _uiState.update { state ->
                    val updatedDiscovery = when (val current = state.stickerDiscovery) {
                        is StickerDiscoveryUiState.Loaded -> current.copy(
                            isSaved = packs.any { it.shortName.equals(current.pack.shortName, ignoreCase = true) },
                        )
                        else -> current
                    }
                    state.copy(
                        savedStickerPacks = packs,
                        stickerDiscovery = updatedDiscovery,
                    )
                }
            }
        }
        viewModelScope.launch {
            stickerRepository.favoriteStickers.collectLatest { favs ->
                _uiState.update { it.copy(favoriteStickers = favs) }
            }
        }
        viewModelScope.launch {
            stickerRepository.recentStickers.collectLatest { recent ->
                _uiState.update { it.copy(recentStickers = recent) }
            }
        }
        viewModelScope.launch {
            stickerRepository.recentEmojis.collectLatest { emojis ->
                _uiState.update { it.copy(recentEmojis = emojis) }
            }
        }
    }

    private fun observePreferences() {
        viewModelScope.launch {
            preferencesRepository.preferences.collectLatest { prefs ->
                _uiState.update { it.copy(preferences = prefs) }
            }
        }
    }

    fun onComposerTextChanged(newText: String) {
        draftInitialized = true
        _uiState.update { it.copy(composerText = newText) }
        if (_uiState.value.editingMessage == null) {
            scheduleDraftSave(newText)
        }
    }

    private fun scheduleDraftSave(text: String) {
        draftSaveJob?.cancel()
        draftSaveJob = viewModelScope.launch {
            if (draftDebounceMs > 0L) delay(draftDebounceMs)
            runCatching { matrixRepository.saveDraft(roomId, text) }
        }
    }

    fun sendCurrentText() {
        val state = _uiState.value
        val plain = state.composerText.trim()
        if (plain.isEmpty()) return

        val formattedHtml = markdownToMatrixHtml(plain)
        val editing = state.editingMessage
        val replyTarget = state.replyingTo

        draftSaveJob?.cancel()

        if (editing != null) {
            // Optimistically update edited message body immediately
            optimisticEdits[editing.eventId] = plain to formattedHtml
            publishMergedTimeline {
                it.copy(
                    composerText = "",
                    replyingTo = null,
                    editingMessage = null,
                )
            }

            viewModelScope.launch {
                val result = matrixRepository.editMessage(
                    roomId = roomId,
                    eventId = editing.eventId,
                    newPlainText = plain,
                    newFormattedHtml = formattedHtml,
                )
                if (result.isFailure) {
                    optimisticEdits.remove(editing.eventId)
                    publishMergedTimeline()
                    result.exceptionOrNull()?.message?.let { err ->
                        _uiState.update { it.copy(notice = ChatNotice.Error(err)) }
                    }
                }
            }
            return
        }

        // Optimistically insert local outgoing message immediately (zero waiting for server round-trip)
        val tempId = "optimistic_txt_${++optimisticCounter}_${System.currentTimeMillis()}"
        val (ownId, ownName) = currentOwnIdentity()
        val optimisticMsg = TimelineMessage(
            eventId = tempId,
            roomId = roomId,
            senderId = ownId,
            senderName = ownName,
            isMine = true,
            timestamp = System.currentTimeMillis(),
            kind = MessageKind.Text(body = plain, formattedHtml = formattedHtml),
            status = DeliveryStatus.SENDING,
            replyTo = replyTarget?.let(::buildPlainReplyPreview),
            canEdit = true,
            canRedact = true,
        )
        pendingOutgoingMessages += PendingOptimisticMessage(
            tempId = tempId,
            message = optimisticMsg,
            matchBody = plain,
        )
        publishMergedTimeline(incrementScrollToLatest = true) {
            it.copy(
                composerText = "",
                replyingTo = null,
                editingMessage = null,
            )
        }

        viewModelScope.launch {
            val result = matrixRepository.sendTextMessage(
                roomId = roomId,
                plainText = plain,
                formattedHtml = formattedHtml,
                replyToEventId = replyTarget?.eventId,
            )
            runCatching { matrixRepository.saveDraft(roomId, "") }
            if (result.isFailure) {
                pendingOutgoingMessages.removeAll { it.tempId == tempId }
                publishMergedTimeline()
                result.exceptionOrNull()?.message?.let { err ->
                    _uiState.update { it.copy(notice = ChatNotice.Error(err)) }
                }
            }
        }
    }

    fun startReply(message: TimelineMessage) {
        _uiState.update {
            it.copy(
                replyingTo = message,
                editingMessage = null,
                activeContextMessage = null,
            )
        }
    }

    fun cancelReply() {
        _uiState.update { it.copy(replyingTo = null) }
    }

    fun startEdit(message: TimelineMessage) {
        val textBody = (message.kind as? MessageKind.Text)?.body ?: return
        val cleanBody = stripPlainReplyFallback(textBody, message.replyTo != null)
        _uiState.update {
            it.copy(
                editingMessage = message,
                replyingTo = null,
                composerText = cleanBody,
                activeContextMessage = null,
            )
        }
    }

    fun cancelEdit() {
        _uiState.update {
            it.copy(
                editingMessage = null,
                composerText = "",
            )
        }
    }

    fun deleteMessage(message: TimelineMessage) {
        _uiState.update { it.copy(activeContextMessage = null) }
        // Optimistically mark as deleted immediately
        optimisticRedactions.add(message.eventId)
        publishMergedTimeline()

        viewModelScope.launch {
            val result = matrixRepository.redactMessage(roomId, message.eventId)
            if (result.isFailure) {
                optimisticRedactions.remove(message.eventId)
                publishMergedTimeline()
                result.exceptionOrNull()?.message?.let { err ->
                    _uiState.update { it.copy(notice = ChatNotice.Error(err)) }
                }
            }
        }
    }

    fun toggleReaction(eventId: String, emoji: String) {
        val cleanedEmoji = emoji.trim()
        if (cleanedEmoji.isEmpty()) return
        _uiState.update { it.copy(activeContextMessage = null) }
        // Compute desired optimistic toggle state immediately
        val currentMsg = _uiState.value.messages.firstOrNull { it.eventId == eventId }
        val currentlySentByMe = currentMsg?.reactions?.any { it.key == cleanedEmoji && it.isSentByMe } == true
        val desiredSentByMe = !currentlySentByMe
        val key = eventId to cleanedEmoji
        optimisticReactions[key] = desiredSentByMe
        publishMergedTimeline()

        viewModelScope.launch {
            if (desiredSentByMe) {
                runCatching { preferencesRepository.recordReactionEmojiUsed(cleanedEmoji) }
            }
            val result = matrixRepository.toggleReaction(roomId, eventId, cleanedEmoji)
            if (result.isFailure) {
                optimisticReactions.remove(key)
                publishMergedTimeline()
                result.exceptionOrNull()?.message?.let { err ->
                    _uiState.update { it.copy(notice = ChatNotice.Error(err)) }
                }
            }
        }
    }

    fun openContextMenu(message: TimelineMessage) {
        _uiState.update { it.copy(activeContextMessage = message) }
    }

    fun dismissContextMenu() {
        _uiState.update { it.copy(activeContextMessage = null) }
    }

    fun triggerHighlight(eventId: String) {
        highlightJob?.cancel()
        _uiState.update { it.copy(highlightedEventId = eventId) }
        highlightJob = viewModelScope.launch {
            delay(highlightDurationMs)
            _uiState.update { current ->
                if (current.highlightedEventId == eventId) {
                    current.copy(highlightedEventId = null)
                } else {
                    current
                }
            }
        }
    }

    fun setBottomPanel(panel: ChatBottomPanel) {
        _uiState.update { it.copy(bottomPanel = panel) }
    }

    fun toggleBottomPanel(panel: ChatBottomPanel) {
        _uiState.update { state ->
            state.copy(
                bottomPanel = if (state.bottomPanel == panel) ChatBottomPanel.NONE else panel,
            )
        }
    }

    fun onEmojiSelected(emoji: String) {
        onComposerTextChanged(_uiState.value.composerText + emoji)
        viewModelScope.launch {
            runCatching { stickerRepository.recordEmojiUsed(emoji) }
        }
    }

    fun sendSticker(sticker: StickerItem) {
        val replyTarget = _uiState.value.replyingTo
        val replyToId = replyTarget?.eventId

        val tempId = "optimistic_stk_${++optimisticCounter}_${System.currentTimeMillis()}"
        val (ownId, ownName) = currentOwnIdentity()
        val initialResolved = sticker.mxcUrl?.let { matrixRepository.resolveMxcUrl(it) } ?: sticker.remoteUrl
        val optimisticStickerMsg = TimelineMessage(
            eventId = tempId,
            roomId = roomId,
            senderId = ownId,
            senderName = ownName,
            isMine = true,
            timestamp = System.currentTimeMillis(),
            kind = MessageKind.Sticker(
                body = sticker.emoji ?: sticker.packRef.title ?: "Sticker",
                mxcUrl = sticker.mxcUrl ?: sticker.remoteUrl.orEmpty(),
                resolvedUrl = initialResolved,
                mimeType = sticker.mimeType,
                width = sticker.width,
                height = sticker.height,
                emoji = sticker.emoji,
                packInfo = sticker.packRef,
            ),
            status = DeliveryStatus.SENDING,
            replyTo = replyTarget?.let(::buildPlainReplyPreview),
            canRedact = true,
        )
        pendingOutgoingMessages += PendingOptimisticMessage(
            tempId = tempId,
            message = optimisticStickerMsg,
            matchStickerMxc = sticker.mxcUrl,
        )
        publishMergedTimeline(incrementScrollToLatest = true) {
            it.copy(replyingTo = null, activeContextMessage = null)
        }

        viewModelScope.launch {
            val uploadedResult = stickerRepository.ensureStickerMxcUploaded(sticker)
            val uploadedSticker = uploadedResult.getOrElse { err ->
                pendingOutgoingMessages.removeAll { it.tempId == tempId }
                publishMergedTimeline()
                _uiState.update {
                    it.copy(notice = ChatNotice.Error(err.message ?: "Sticker upload failed"))
                }
                return@launch
            }
            // Update matchStickerMxc once uploaded so incoming server echo reconciles cleanly
            val idx = pendingOutgoingMessages.indexOfFirst { it.tempId == tempId }
            if (idx >= 0) {
                pendingOutgoingMessages[idx] = pendingOutgoingMessages[idx].copy(
                    matchStickerMxc = uploadedSticker.mxcUrl,
                )
            }
            val sendResult = matrixRepository.sendSticker(
                roomId = roomId,
                sticker = uploadedSticker,
                replyToEventId = replyToId,
            )
            if (sendResult.isSuccess) {
                runCatching { stickerRepository.recordStickerUsed(uploadedSticker) }
            } else {
                pendingOutgoingMessages.removeAll { it.tempId == tempId }
                publishMergedTimeline()
                sendResult.exceptionOrNull()?.message?.let { err ->
                    _uiState.update { it.copy(notice = ChatNotice.Error(err)) }
                }
            }
        }
    }

    fun sendAttachment(request: AttachmentUploadRequest) {
        val replyToId = _uiState.value.replyingTo?.eventId
        _uiState.update {
            it.copy(
                replyingTo = null,
                scrollToLatestSignal = it.scrollToLatestSignal + 1L,
            )
        }
        viewModelScope.launch {
            val result = matrixRepository.sendAttachment(
                roomId = roomId,
                request = request,
                replyToEventId = replyToId,
            )
            result.exceptionOrNull()?.message?.let { err ->
                _uiState.update { it.copy(notice = ChatNotice.Error(err)) }
            }
        }
    }

    fun downloadMedia(
        mxcUrl: String,
        suggestedFileName: String,
        mimeType: String? = null,
        onDownloaded: ((DownloadProgress.Downloaded) -> Unit)? = null,
    ) {
        val existing = _uiState.value.downloads[mxcUrl]
        if (existing is DownloadProgress.Downloaded) {
            onDownloaded?.invoke(existing)
            return
        }
        if (activeDownloadJobs[mxcUrl]?.isActive == true) return

        activeDownloadJobs[mxcUrl] = viewModelScope.launch {
            matrixRepository.downloadMedia(
                mxcUrl = mxcUrl,
                suggestedFileName = suggestedFileName,
                mimeType = mimeType,
            ).collect { progress ->
                _uiState.update { state ->
                    state.copy(downloads = state.downloads + (mxcUrl to progress))
                }
                if (progress is DownloadProgress.Downloaded) {
                    onDownloaded?.invoke(progress)
                }
            }
        }
    }

    fun openImageLightbox(image: MessageKind.Image) {
        val displayUrl = image.localPath
            ?: image.resolvedUrl
            ?: matrixRepository.resolveMxcUrl(image.mxcUrl)
            ?: image.thumbnailUrl
        val fileName = image.body.takeIf { it.isNotBlank() && !it.contains('/') } ?: "image.jpg"
        _uiState.update {
            it.copy(
                lightboxImage = ImageLightboxState(
                    mxcUrl = image.mxcUrl,
                    displayUrl = displayUrl,
                    localPath = image.localPath,
                    fileName = fileName,
                    mimeType = image.mimeType ?: "image/jpeg",
                    caption = image.body.takeIf { it.isNotBlank() },
                ),
            )
        }
    }

    fun dismissImageLightbox() {
        _uiState.update { it.copy(lightboxImage = null) }
    }

    /**
     * Tapping a sticker inside the chat timeline opens a single-sticker preview sheet
     * (sticker preview on top, Save Sticker & optional View Pack buttons below).
     */
    fun onStickerTapped(stickerKind: MessageKind.Sticker) {
        val stickerItem = stickerKind.toStickerItem()
        _uiState.update {
            it.copy(
                activeContextMessage = null,
                previewSticker = stickerItem,
            )
        }
        if (stickerItem.isVideoWebm && !stickerItem.mxcUrl.isNullOrBlank()) {
            downloadMedia(
                mxcUrl = stickerItem.mxcUrl!!,
                suggestedFileName = "${stickerItem.id.ifBlank { "sticker" }}.webm",
                mimeType = "video/webm",
            )
        }
    }

    fun dismissStickerPreview() {
        _uiState.update { it.copy(previewSticker = null) }
    }

    fun openStickerPackFromSticker(sticker: StickerItem) {
        val query = sticker.packRef.title?.takeIf { it.isNotBlank() }
            ?: sticker.packRef.shortName
        discoveryJob?.cancel()
        _uiState.update {
            it.copy(
                activeContextMessage = null,
                previewSticker = null,
                stickerDiscovery = StickerDiscoveryUiState.Loading(query = query),
            )
        }
        discoveryJob = viewModelScope.launch {
            val result = stickerRepository.discoverStickerPackForSticker(sticker)
            applyDiscoveryResult(result)
        }
    }

    fun openStickerPackForMessageSticker(stickerKind: MessageKind.Sticker) {
        openStickerPackFromSticker(stickerKind.toStickerItem())
    }

    fun discoverTelegramPackByInput(input: String) {
        val trimmed = input.trim()
        if (trimmed.isEmpty()) return
        discoveryJob?.cancel()
        _uiState.update {
            it.copy(
                showStickerImportDialog = false,
                previewSticker = null,
                stickerDiscovery = StickerDiscoveryUiState.Loading(query = trimmed),
            )
        }
        discoveryJob = viewModelScope.launch {
            val result = stickerRepository.discoverTelegramPackByNameOrUrl(trimmed)
            applyDiscoveryResult(result)
        }
    }

    private fun applyDiscoveryResult(result: StickerDiscoveryResult) {
        _uiState.update { state ->
            when (result) {
                is StickerDiscoveryResult.Found -> {
                    val isSaved = result.pack.isSaved ||
                        state.savedStickerPacks.any {
                            it.shortName.equals(result.pack.shortName, ignoreCase = true)
                        }
                    state.copy(
                        stickerDiscovery = StickerDiscoveryUiState.Loaded(
                            pack = result.pack,
                            fromTelegramServer = result.fromTelegramServer,
                            isSaved = isSaved,
                        ),
                    )
                }

                is StickerDiscoveryResult.UnsupportedFormat -> {
                    state.copy(
                        stickerDiscovery = StickerDiscoveryUiState.UnsupportedFormat(
                            query = result.query,
                            title = result.title,
                            formatName = result.formatName,
                            reason = result.reason,
                        ),
                    )
                }

                is StickerDiscoveryResult.NotFound -> {
                    state.copy(
                        stickerDiscovery = StickerDiscoveryUiState.NotFound(
                            query = result.query,
                            reason = result.reason,
                        ),
                    )
                }
            }
        }
    }

    fun dismissStickerDiscovery() {
        discoveryJob?.cancel()
        _uiState.update { it.copy(stickerDiscovery = StickerDiscoveryUiState.Hidden) }
    }

    fun setShowStickerImportDialog(show: Boolean) {
        _uiState.update { it.copy(showStickerImportDialog = show) }
    }

    fun saveStickerPack(pack: StickerPack) {
        viewModelScope.launch {
            val result = stickerRepository.saveStickerPack(pack)
            _uiState.update { state ->
                if (result.isSuccess) {
                    val savedPack = result.getOrNull() ?: pack.copy(isSaved = true)
                    val updatedDiscovery = when (val disc = state.stickerDiscovery) {
                        is StickerDiscoveryUiState.Loaded -> {
                            if (disc.pack.shortName.equals(savedPack.shortName, ignoreCase = true)) {
                                disc.copy(pack = savedPack, isSaved = true)
                            } else {
                                disc
                            }
                        }
                        else -> disc
                    }
                    state.copy(
                        stickerDiscovery = updatedDiscovery,
                        notice = ChatNotice.PackSaved,
                    )
                } else {
                    state.copy(
                        notice = result.exceptionOrNull()?.message?.let { ChatNotice.Error(it) }
                            ?: state.notice,
                    )
                }
            }
        }
    }

    fun removeStickerPack(shortName: String) {
        viewModelScope.launch {
            val result = stickerRepository.removeStickerPack(shortName)
            _uiState.update { state ->
                if (result.isSuccess) {
                    val updatedDiscovery = when (val disc = state.stickerDiscovery) {
                        is StickerDiscoveryUiState.Loaded -> {
                            if (disc.pack.shortName.equals(shortName, ignoreCase = true)) {
                                disc.copy(isSaved = false)
                            } else {
                                disc
                            }
                        }
                        else -> disc
                    }
                    state.copy(stickerDiscovery = updatedDiscovery)
                } else {
                    state.copy(
                        notice = result.exceptionOrNull()?.message?.let { ChatNotice.Error(it) }
                            ?: state.notice,
                    )
                }
            }
        }
    }

    fun toggleFavoriteSticker(sticker: StickerItem) {
        _uiState.update { it.copy(activeContextMessage = null) }
        viewModelScope.launch {
            val result = stickerRepository.toggleFavoriteSticker(sticker)
            result.fold(
                onSuccess = { isNowSaved ->
                    if (isNowSaved) {
                        _uiState.update { it.copy(notice = ChatNotice.StickerSaved) }
                    }
                },
                onFailure = { err ->
                    err.message?.let { msg ->
                        _uiState.update { it.copy(notice = ChatNotice.Error(msg)) }
                    }
                },
            )
        }
    }

    fun loadOlderMessages() {
        val state = _uiState.value
        if (state.isLoadingOlder || !state.hasMoreHistory) return
        _uiState.update { it.copy(isLoadingOlder = true) }
        viewModelScope.launch {
            val result = matrixRepository.loadOlderMessages(roomId)
            _uiState.update { current ->
                current.copy(
                    isLoadingOlder = false,
                    hasMoreHistory = result.getOrDefault(current.hasMoreHistory),
                    notice = result.exceptionOrNull()?.message?.let { ChatNotice.Error(it) } ?: current.notice,
                )
            }
        }
    }

    fun togglePinRoom() {
        viewModelScope.launch {
            matrixRepository.toggleRoomPinned(roomId)
        }
    }

    fun toggleMuteRoom() {
        viewModelScope.launch {
            matrixRepository.toggleRoomMuted(roomId)
        }
    }

    fun leaveRoom(onLeft: () -> Unit) {
        viewModelScope.launch {
            val result = matrixRepository.leaveRoom(roomId)
            if (result.isSuccess) {
                onLeft()
            } else {
                result.exceptionOrNull()?.message?.let { err ->
                    _uiState.update { it.copy(notice = ChatNotice.Error(err)) }
                }
            }
        }
    }

    fun notifyCopied() {
        _uiState.update { it.copy(notice = ChatNotice.Copied) }
    }

    fun notifyError(message: String) {
        _uiState.update { it.copy(notice = ChatNotice.Error(message)) }
    }

    fun consumeNotice() {
        _uiState.update { it.copy(notice = null) }
    }

    fun resolveMxcUrl(mxcUrl: String?, width: Int? = null, height: Int? = null): String? =
        matrixRepository.resolveMxcUrl(mxcUrl, width, height)

    companion object {
        fun factory(
            roomId: String,
            matrixRepository: MatrixClientRepository,
            stickerRepository: StickerRepository,
            preferencesRepository: PreferencesRepository,
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return ChatViewModel(
                    roomId = roomId,
                    matrixRepository = matrixRepository,
                    stickerRepository = stickerRepository,
                    preferencesRepository = preferencesRepository,
                ) as T
            }
        }
    }
}

fun MessageKind.Sticker.toStickerItem(): StickerItem {
    val fallbackPack = packInfo ?: StickerPackRef(
        shortName = body.trim().ifBlank { mxcUrl.substringAfterLast('/') },
        title = body.takeIf { it.isNotBlank() },
        source = StickerPackRef.SOURCE_TELEGRAM,
        emoji = emoji,
    )
    return StickerItem(
        id = packInfo?.stickerId ?: mxcUrl.ifBlank { body },
        body = body.ifBlank { emoji ?: "sticker" },
        emoji = emoji ?: packInfo?.emoji ?: "🙂",
        mxcUrl = mxcUrl.takeIf { it.isNotBlank() },
        remoteUrl = resolvedUrl,
        width = width ?: 512,
        height = height ?: 512,
        mimeType = mimeType ?: "image/webp",
        packRef = fallbackPack,
    )
}
