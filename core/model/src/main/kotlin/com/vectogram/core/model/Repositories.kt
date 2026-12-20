package com.vectogram.core.model

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

interface MatrixClientRepository {
    val authState: StateFlow<AuthSessionState>
    val verificationState: StateFlow<VerificationState>
    val rooms: StateFlow<List<RoomSummary>>

    suspend fun restoreSession(): Boolean
    suspend fun discoverHomeserver(input: String): Result<String>
    suspend fun loginWithPassword(
        homeserver: String,
        username: String,
        password: String,
    ): LoginResult
    suspend fun logout()
    suspend fun startInitialSync()
    fun ensureSyncRunning() {}

    // Key Recovery & Cross-Signing Verification
    suspend fun recoverKeys(recoveryKey: String): Result<Unit>
    suspend fun createRecoveryKey(): Result<String>
    suspend fun resetRecoveryKey(): Result<String>
    suspend fun refreshSecurityStatus(): Result<Unit>

    suspend fun requestSelfVerification(): Result<Unit>
    suspend fun requestUserVerification(userId: String): Result<Unit>
    suspend fun acceptVerification(flowId: String): Result<Unit>
    suspend fun startSasVerification(flowId: String): Result<Unit>
    suspend fun confirmSasMatch(flowId: String): Result<Unit>
    suspend fun mismatchSas(flowId: String): Result<Unit>
    suspend fun cancelVerification(flowId: String): Result<Unit>
    fun clearVerificationState()

    // User Search & Room Management
    suspend fun searchUsers(query: String, limit: Int = 25): Result<List<MatrixUserProfile>>
    suspend fun createOrOpenDirectChat(userId: String): Result<String>
    suspend fun createGroupRoom(request: CreateRoomRequest): Result<String>
    suspend fun openSavedMessagesRoom(): Result<String>
    suspend fun toggleRoomPinned(roomId: String): Result<Unit>
    suspend fun toggleRoomMuted(roomId: String): Result<Unit>
    suspend fun leaveRoom(roomId: String): Result<Unit>
    suspend fun getRoomDetails(roomId: String): Result<RoomDetails> =
        Result.failure(UnsupportedOperationException("getRoomDetails not implemented"))
    suspend fun getUserProfile(userId: String): Result<MatrixUserProfile> =
        Result.failure(UnsupportedOperationException("getUserProfile not implemented"))
    fun getCachedRoomDetails(roomId: String): RoomDetails? = null
    fun getCachedUserProfile(userId: String): MatrixUserProfile? = null

    // Chat Timeline & Messaging
    fun observeRoom(roomId: String): Flow<RoomSummary?>
    fun observeTimeline(roomId: String): Flow<List<TimelineMessage>>
    suspend fun loadOlderMessages(roomId: String, pageSize: Int = 30): Result<Boolean>
    suspend fun getOwnLastReadEventId(roomId: String): String? = null
    suspend fun markRoomAsRead(roomId: String, eventId: String?)
    suspend fun saveDraft(roomId: String, text: String)

    suspend fun sendTextMessage(
        roomId: String,
        plainText: String,
        formattedHtml: String? = null,
        replyToEventId: String? = null,
    ): Result<Unit>

    suspend fun editMessage(
        roomId: String,
        eventId: String,
        newPlainText: String,
        newFormattedHtml: String? = null,
    ): Result<Unit>

    suspend fun redactMessage(
        roomId: String,
        eventId: String,
        reason: String? = null,
    ): Result<Unit>

    suspend fun toggleReaction(
        roomId: String,
        eventId: String,
        emoji: String,
    ): Result<Unit>

    suspend fun sendAttachment(
        roomId: String,
        request: AttachmentUploadRequest,
        replyToEventId: String? = null,
    ): Result<Unit>

    suspend fun sendSticker(
        roomId: String,
        sticker: StickerItem,
        replyToEventId: String? = null,
    ): Result<Unit>

    // Media & Account Data
    suspend fun uploadMediaBytes(
        bytes: ByteArray,
        fileName: String,
        mimeType: String,
    ): Result<String>

    fun downloadMedia(
        mxcUrl: String,
        suggestedFileName: String,
        mimeType: String? = null,
    ): Flow<DownloadProgress>

    fun resolveMxcUrl(
        mxcUrl: String?,
        width: Int? = null,
        height: Int? = null,
    ): String?

    suspend fun getAccountData(eventType: String): Result<String?>
    suspend fun setAccountData(eventType: String, jsonContent: String): Result<Unit>
    suspend fun getRoomImagePacks(roomId: String): Result<List<StickerPack>>
}

interface StickerRepository {
    val savedPacks: StateFlow<List<StickerPack>>
    val favoriteStickers: StateFlow<List<StickerItem>>
    val recentStickers: StateFlow<List<StickerItem>>
    val recentEmojis: StateFlow<List<String>>

    suspend fun syncFromMatrixAccountData()
    suspend fun discoverStickerPackForSticker(sticker: StickerItem): StickerDiscoveryResult
    suspend fun discoverTelegramPackByNameOrUrl(input: String): StickerDiscoveryResult
    suspend fun saveStickerPack(pack: StickerPack): Result<StickerPack>
    suspend fun removeStickerPack(shortName: String): Result<Unit>
    suspend fun toggleFavoriteSticker(sticker: StickerItem): Result<Boolean>
    suspend fun recordStickerUsed(sticker: StickerItem)
    suspend fun recordEmojiUsed(emoji: String)
    suspend fun ensureStickerMxcUploaded(sticker: StickerItem): Result<StickerItem>
}
