package com.vectogram.feature.chat

import com.vectogram.core.model.AppLanguage
import com.vectogram.core.model.AppThemeMode
import com.vectogram.core.model.AttachmentUploadRequest
import com.vectogram.core.model.AuthSessionState
import com.vectogram.core.model.CreateRoomRequest
import com.vectogram.core.model.DownloadProgress
import com.vectogram.core.model.LoginResult
import com.vectogram.core.model.MatrixClientRepository
import com.vectogram.core.model.MatrixUserProfile
import com.vectogram.core.model.MessageKind
import com.vectogram.core.model.PreferencesRepository
import com.vectogram.core.model.RoomSummary
import com.vectogram.core.model.StickerDiscoveryResult
import com.vectogram.core.model.StickerItem
import com.vectogram.core.model.StickerPack
import com.vectogram.core.model.StickerPackRef
import com.vectogram.core.model.StickerRepository
import com.vectogram.core.model.TimelineMessage
import com.vectogram.core.model.UserPreferences
import com.vectogram.core.model.VerificationState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModelTest {

    private val testDispatcher = StandardTestDispatcher()
    private lateinit var fakeMatrix: FakeMatrixClientRepository
    private lateinit var fakeStickers: FakeStickerRepository
    private lateinit var fakePrefs: FakePreferencesRepository

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        fakeMatrix = FakeMatrixClientRepository()
        fakeStickers = FakeStickerRepository()
        fakePrefs = FakePreferencesRepository()
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun createViewModel(): ChatViewModel = ChatViewModel(
        roomId = "!chat:matrix.org",
        matrixRepository = fakeMatrix,
        stickerRepository = fakeStickers,
        preferencesRepository = fakePrefs,
        draftDebounceMs = 200L,
        highlightDurationMs = 1000L,
    )

    @Test
    fun `reply flow sends markdown html with replyToEventId and clears state`() = runTest(testDispatcher) {
        val target = TimelineMessage(
            eventId = "$1",
            roomId = "!chat:matrix.org",
            senderId = "@alice:matrix.org",
            senderName = "Alice",
            isMine = false,
            timestamp = 1_700_000_000_000L,
            kind = MessageKind.Text("Original message"),
        )
        fakeMatrix.timelineFlow.value = listOf(target)
        val vm = createViewModel()
        advanceUntilIdle()

        vm.startReply(target)
        assertEquals("$1", vm.uiState.value.replyingTo?.eventId)

        vm.onComposerTextChanged("Check **this** out!")
        advanceTimeBy(250L)
        assertEquals("Check **this** out!", fakeMatrix.lastSavedDraft)

        vm.sendCurrentText()
        advanceUntilIdle()

        assertNull(vm.uiState.value.replyingTo)
        assertEquals("", vm.uiState.value.composerText)
        assertEquals(1, fakeMatrix.sentTextMessages.size)
        val sent = fakeMatrix.sentTextMessages.single()
        assertEquals("Check **this** out!", sent.plainText)
        assertEquals("Check <strong>this</strong> out!", sent.formattedHtml)
        assertEquals("$1", sent.replyToEventId)
        assertEquals("", fakeMatrix.lastSavedDraft)
    }

    @Test
    fun `edit flow pre-fills text and dispatches editMessage`() = runTest(testDispatcher) {
        val editable = TimelineMessage(
            eventId = "$2",
            roomId = "!chat:matrix.org",
            senderId = "@me:matrix.org",
            senderName = "Me",
            isMine = true,
            timestamp = 1_700_000_001_000L,
            kind = MessageKind.Text("typo here"),
            canEdit = true,
        )
        fakeMatrix.timelineFlow.value = listOf(editable)
        val vm = createViewModel()
        advanceUntilIdle()

        vm.startEdit(editable)
        assertEquals("$2", vm.uiState.value.editingMessage?.eventId)
        assertEquals("typo here", vm.uiState.value.composerText)

        vm.onComposerTextChanged("fixed `code`")
        vm.sendCurrentText()
        advanceUntilIdle()

        assertNull(vm.uiState.value.editingMessage)
        assertEquals("", vm.uiState.value.composerText)
        assertEquals(1, fakeMatrix.editedMessages.size)
        val edit = fakeMatrix.editedMessages.single()
        assertEquals("$2", edit.eventId)
        assertEquals("fixed `code`", edit.newPlainText)
        assertEquals("fixed <code>code</code>", edit.newFormattedHtml)
    }

    @Test
    fun `toggleReaction and triggerHighlight update state as expected`() = runTest(testDispatcher) {
        val target = TimelineMessage(
            eventId = "$9",
            roomId = "!chat:matrix.org",
            senderId = "@alice:matrix.org",
            senderName = "Alice",
            isMine = false,
            timestamp = 1_700_000_002_000L,
            kind = MessageKind.Text("Hello"),
        )
        fakeMatrix.timelineFlow.value = listOf(target)
        val vm = createViewModel()
        advanceUntilIdle()

        // Adding reaction increments usage count
        vm.toggleReaction("$9", "🔥")
        advanceUntilIdle()
        assertEquals(listOf("$9" to "🔥"), fakeMatrix.toggledReactions)
        assertEquals(1, fakePrefs.preferences.value.reactionEmojiCounts["🔥"])

        // Removing existing reaction does not increment usage count
        vm.toggleReaction("$9", "🔥")
        advanceUntilIdle()
        assertEquals(1, fakePrefs.preferences.value.reactionEmojiCounts["🔥"])

        vm.triggerHighlight("$9")
        assertEquals("$9", vm.uiState.value.highlightedEventId)
        advanceTimeBy(1100L)
        assertNull(vm.uiState.value.highlightedEventId)
    }

    @Test
    fun `optimistic ui immediately reflects outgoing message, reaction, edit, and redaction before network completes`() = runTest(testDispatcher) {
        val original = TimelineMessage(
            eventId = "$10",
            roomId = "!chat:matrix.org",
            senderId = "@me:matrix.org",
            senderName = "Me",
            isMine = true,
            timestamp = 1_700_000_000_000L,
            kind = MessageKind.Text("initial body"),
            canEdit = true,
            canRedact = true,
        )
        fakeMatrix.timelineFlow.value = listOf(original)
        val vm = createViewModel()
        advanceUntilIdle()

        // 1. Optimistic reaction toggle before advancing coroutines
        vm.toggleReaction("$10", "👍")
        val afterReact = vm.uiState.value.messages.first { it.eventId == "$10" }
        assertTrue(afterReact.reactions.any { it.key == "👍" && it.isSentByMe && it.count == 1 })

        // 2. Optimistic text send appears immediately before network coroutine runs
        vm.onComposerTextChanged("instant hello")
        vm.sendCurrentText()
        assertTrue(
            vm.uiState.value.messages.any {
                (it.kind as? MessageKind.Text)?.body == "instant hello" && it.isMine
            },
        )

        // 3. Optimistic edit updates text immediately
        vm.startEdit(original)
        vm.onComposerTextChanged("edited instantly")
        vm.sendCurrentText()
        val afterEdit = vm.uiState.value.messages.first { it.eventId == "$10" }
        assertEquals("edited instantly", (afterEdit.kind as MessageKind.Text).body)
        assertTrue(afterEdit.isEdited)

        // 4. Optimistic delete marks message redacted immediately
        vm.deleteMessage(original)
        val afterDelete = vm.uiState.value.messages.first { it.eventId == "$10" }
        assertTrue(afterDelete.kind is MessageKind.Redacted)

        advanceUntilIdle()
    }

    @Test
    fun `sendSticker uploads mxc first then sends with packRef and records usage`() = runTest(testDispatcher) {
        val vm = createViewModel()
        advanceUntilIdle()

        val packRef = StickerPackRef(
            shortName = "CatsPack",
            title = "Cute Cats",
            source = StickerPackRef.SOURCE_TELEGRAM,
            packUrl = StickerPackRef.telegramUrl("CatsPack"),
            stickerId = "cat_1",
            emoji = "🐱",
        )
        val sticker = StickerItem(
            id = "cat_1",
            body = "cat_1",
            emoji = "🐱",
            mxcUrl = null,
            remoteUrl = "https://cdn.telegram.org/cat_1.webp",
            packRef = packRef,
        )

        vm.sendSticker(sticker)
        advanceUntilIdle()

        assertEquals(listOf("cat_1"), fakeStickers.uploadedStickerIds)
        assertEquals(1, fakeMatrix.sentStickers.size)
        val sentSticker = fakeMatrix.sentStickers.single()
        assertEquals("mxc://matrix.org/uploaded_cat_1", sentSticker.mxcUrl)
        assertEquals("CatsPack", sentSticker.packRef.shortName)
        assertEquals(listOf("cat_1"), fakeStickers.recordedStickerIds)
    }

    @Test
    fun `tapping received sticker discovers Telegram pack and supports saving and removing`() = runTest(testDispatcher) {
        val discoveredPack = StickerPack(
            shortName = "TelegramDucks",
            title = "Telegram Ducks",
            source = StickerPackRef.SOURCE_TELEGRAM,
            packUrl = StickerPackRef.telegramUrl("TelegramDucks"),
            stickers = listOf(
                StickerItem(
                    id = "duck_1",
                    body = "duck_1",
                    emoji = "🦆",
                    remoteUrl = "https://t.me/duck1.webp",
                    packRef = StickerPackRef(shortName = "TelegramDucks", title = "Telegram Ducks"),
                ),
            ),
        )
        fakeStickers.nextDiscoveryResult = StickerDiscoveryResult.Found(
            pack = discoveredPack,
            fromTelegramServer = true,
        )

        val vm = createViewModel()
        advanceUntilIdle()

        vm.onStickerTapped(
            MessageKind.Sticker(
                body = "duck_1",
                mxcUrl = "mxc://matrix.org/duck1",
                emoji = "🦆",
                packInfo = StickerPackRef(shortName = "TelegramDucks", title = "Telegram Ducks"),
            ),
        )
        advanceUntilIdle()

        // Tapping a sticker opens single-sticker preview first
        val preview = vm.uiState.value.previewSticker
        assertEquals("mxc://matrix.org/duck1", preview?.mxcUrl)

        // Viewing the owning pack transitions from preview to 4-column pack discovery sheet
        vm.openStickerPackFromSticker(requireNotNull(preview))
        advanceUntilIdle()

        assertNull(vm.uiState.value.previewSticker)
        val loaded = vm.uiState.value.stickerDiscovery as StickerDiscoveryUiState.Loaded
        assertEquals("TelegramDucks", loaded.pack.shortName)
        assertTrue(loaded.fromTelegramServer)
        assertFalse(loaded.isSaved)

        vm.saveStickerPack(loaded.pack)
        advanceUntilIdle()

        val afterSave = vm.uiState.value.stickerDiscovery as StickerDiscoveryUiState.Loaded
        assertTrue(afterSave.isSaved)
        assertEquals(1, vm.uiState.value.savedStickerPacks.size)

        vm.removeStickerPack("TelegramDucks")
        advanceUntilIdle()

        val afterRemove = vm.uiState.value.stickerDiscovery as StickerDiscoveryUiState.Loaded
        assertFalse(afterRemove.isSaved)
        assertTrue(vm.uiState.value.savedStickerPacks.isEmpty())
    }

    @Test
    fun `discoverTelegramPackByInput transitions to UnsupportedFormat for TGS packs`() = runTest(testDispatcher) {
        fakeStickers.nextDiscoveryResult = StickerDiscoveryResult.UnsupportedFormat(
            query = "HotCherry",
            title = "Hot Cherry",
            formatName = "TGS",
            reason = "TGS animated sticker packs are not supported",
        )
        val vm = createViewModel()
        advanceUntilIdle()

        vm.discoverTelegramPackByInput("HotCherry")
        advanceUntilIdle()

        val state = vm.uiState.value.stickerDiscovery as StickerDiscoveryUiState.UnsupportedFormat
        assertEquals("HotCherry", state.query)
        assertEquals("Hot Cherry", state.title)
        assertEquals("TGS", state.formatName)
    }

    @Test
    fun `discoverTelegramPackByInput transitions to NotFound when pack missing`() = runTest(testDispatcher) {
        fakeStickers.nextDiscoveryResult = StickerDiscoveryResult.NotFound(
            query = "unknown_pack",
            reason = "Pack does not exist on Telegram",
        )
        val vm = createViewModel()
        advanceUntilIdle()

        vm.discoverTelegramPackByInput("unknown_pack")
        advanceUntilIdle()

        val state = vm.uiState.value.stickerDiscovery as StickerDiscoveryUiState.NotFound
        assertEquals("unknown_pack", state.query)
        assertEquals("Pack does not exist on Telegram", state.reason)
    }

    @Test
    fun `emoji selection appends to composer and records recent emoji`() = runTest(testDispatcher) {
        val vm = createViewModel()
        advanceUntilIdle()

        vm.onEmojiSelected("🎉")
        advanceUntilIdle()

        assertEquals("🎉", vm.uiState.value.composerText)
        assertEquals(listOf("🎉"), fakeStickers.recordedEmojis)
    }

    // ---- Test Fakes ----

    private data class SentText(
        val plainText: String,
        val formattedHtml: String?,
        val replyToEventId: String?,
    )

    private data class EditedText(
        val eventId: String,
        val newPlainText: String,
        val newFormattedHtml: String?,
    )

    private class FakeMatrixClientRepository : MatrixClientRepository {
        override val authState: StateFlow<AuthSessionState> = MutableStateFlow(AuthSessionState.LoggedOut)
        override val verificationState: StateFlow<VerificationState> = MutableStateFlow(VerificationState.Idle)
        override val rooms: StateFlow<List<RoomSummary>> = MutableStateFlow(emptyList())

        val roomFlow = MutableStateFlow<RoomSummary?>(
            RoomSummary(
                roomId = "!chat:matrix.org",
                name = "Vectogram Dev",
                isDirect = false,
                isEncrypted = true,
                memberCount = 5,
            ),
        )
        val timelineFlow = MutableStateFlow<List<TimelineMessage>>(emptyList())

        val sentTextMessages = mutableListOf<SentText>()
        val editedMessages = mutableListOf<EditedText>()
        val toggledReactions = mutableListOf<Pair<String, String>>()
        val sentStickers = mutableListOf<StickerItem>()
        var lastSavedDraft: String? = null

        override fun observeRoom(roomId: String): Flow<RoomSummary?> = roomFlow
        override fun observeTimeline(roomId: String): Flow<List<TimelineMessage>> = timelineFlow
        override suspend fun loadOlderMessages(roomId: String, pageSize: Int): Result<Boolean> = Result.success(false)
        override suspend fun markRoomAsRead(roomId: String, eventId: String?) = Unit
        override suspend fun saveDraft(roomId: String, text: String) {
            lastSavedDraft = text
        }

        override suspend fun sendTextMessage(
            roomId: String,
            plainText: String,
            formattedHtml: String?,
            replyToEventId: String?,
        ): Result<Unit> {
            sentTextMessages += SentText(plainText, formattedHtml, replyToEventId)
            return Result.success(Unit)
        }

        override suspend fun editMessage(
            roomId: String,
            eventId: String,
            newPlainText: String,
            newFormattedHtml: String?,
        ): Result<Unit> {
            editedMessages += EditedText(eventId, newPlainText, newFormattedHtml)
            return Result.success(Unit)
        }

        override suspend fun redactMessage(roomId: String, eventId: String, reason: String?): Result<Unit> =
            Result.success(Unit)

        override suspend fun toggleReaction(roomId: String, eventId: String, emoji: String): Result<Unit> {
            toggledReactions += eventId to emoji
            return Result.success(Unit)
        }

        override suspend fun sendAttachment(
            roomId: String,
            request: AttachmentUploadRequest,
            replyToEventId: String?,
        ): Result<Unit> = Result.success(Unit)

        override suspend fun sendSticker(
            roomId: String,
            sticker: StickerItem,
            replyToEventId: String?,
        ): Result<Unit> {
            sentStickers += sticker
            return Result.success(Unit)
        }

        override suspend fun uploadMediaBytes(bytes: ByteArray, fileName: String, mimeType: String): Result<String> =
            Result.success("mxc://matrix.org/file")

        override fun downloadMedia(
            mxcUrl: String,
            suggestedFileName: String,
            mimeType: String?,
        ): Flow<DownloadProgress> = flowOf(DownloadProgress.Downloaded("/tmp/$suggestedFileName", mimeType))

        override fun resolveMxcUrl(mxcUrl: String?, width: Int?, height: Int?): String? =
            mxcUrl?.replace("mxc://", "https://media.local/")

        override suspend fun restoreSession(): Boolean = false
        override suspend fun discoverHomeserver(input: String): Result<String> = Result.success(input)
        override suspend fun loginWithPassword(homeserver: String, username: String, password: String): LoginResult =
            LoginResult.Error("unused")
        override suspend fun logout() = Unit
        override suspend fun startInitialSync() = Unit
        override suspend fun recoverKeys(recoveryKey: String): Result<Unit> = Result.success(Unit)
        override suspend fun createRecoveryKey(): Result<String> = Result.success("key")
        override suspend fun resetRecoveryKey(): Result<String> = Result.success("key")
        override suspend fun refreshSecurityStatus(): Result<Unit> = Result.success(Unit)
        override suspend fun requestSelfVerification(): Result<Unit> = Result.success(Unit)
        override suspend fun requestUserVerification(userId: String): Result<Unit> = Result.success(Unit)
        override suspend fun acceptVerification(flowId: String): Result<Unit> = Result.success(Unit)
        override suspend fun startSasVerification(flowId: String): Result<Unit> = Result.success(Unit)
        override suspend fun confirmSasMatch(flowId: String): Result<Unit> = Result.success(Unit)
        override suspend fun mismatchSas(flowId: String): Result<Unit> = Result.success(Unit)
        override suspend fun cancelVerification(flowId: String): Result<Unit> = Result.success(Unit)
        override fun clearVerificationState() = Unit
        override suspend fun searchUsers(query: String, limit: Int): Result<List<MatrixUserProfile>> =
            Result.success(emptyList())
        override suspend fun createOrOpenDirectChat(userId: String): Result<String> = Result.success("!dm:m.org")
        override suspend fun createGroupRoom(request: CreateRoomRequest): Result<String> = Result.success("!grp:m.org")
        override suspend fun openSavedMessagesRoom(): Result<String> = Result.success("!saved:m.org")
        override suspend fun toggleRoomPinned(roomId: String): Result<Unit> = Result.success(Unit)
        override suspend fun toggleRoomMuted(roomId: String): Result<Unit> = Result.success(Unit)
        override suspend fun leaveRoom(roomId: String): Result<Unit> = Result.success(Unit)
        override suspend fun getAccountData(eventType: String): Result<String?> = Result.success(null)
        override suspend fun setAccountData(eventType: String, jsonContent: String): Result<Unit> = Result.success(Unit)
        override suspend fun getRoomImagePacks(roomId: String): Result<List<StickerPack>> = Result.success(emptyList())
    }

    private class FakeStickerRepository : StickerRepository {
        override val savedPacks = MutableStateFlow<List<StickerPack>>(emptyList())
        override val favoriteStickers = MutableStateFlow<List<StickerItem>>(emptyList())
        override val recentStickers = MutableStateFlow<List<StickerItem>>(emptyList())
        override val recentEmojis = MutableStateFlow<List<String>>(emptyList())

        var nextDiscoveryResult: StickerDiscoveryResult = StickerDiscoveryResult.NotFound("none", "none")
        val uploadedStickerIds = mutableListOf<String>()
        val recordedStickerIds = mutableListOf<String>()
        val recordedEmojis = mutableListOf<String>()

        override suspend fun syncFromMatrixAccountData() = Unit

        override suspend fun discoverStickerPackForSticker(sticker: StickerItem): StickerDiscoveryResult =
            nextDiscoveryResult

        override suspend fun discoverTelegramPackByNameOrUrl(input: String): StickerDiscoveryResult =
            nextDiscoveryResult

        override suspend fun saveStickerPack(pack: StickerPack): Result<StickerPack> {
            val saved = pack.copy(isSaved = true)
            savedPacks.value = savedPacks.value.filterNot { it.shortName == saved.shortName } + saved
            return Result.success(saved)
        }

        override suspend fun removeStickerPack(shortName: String): Result<Unit> {
            savedPacks.value = savedPacks.value.filterNot { it.shortName == shortName }
            return Result.success(Unit)
        }

        override suspend fun toggleFavoriteSticker(sticker: StickerItem): Result<Boolean> {
            val exists = favoriteStickers.value.any { it.id == sticker.id }
            favoriteStickers.value = if (exists) {
                favoriteStickers.value.filterNot { it.id == sticker.id }
            } else {
                favoriteStickers.value + sticker
            }
            return Result.success(!exists)
        }

        override suspend fun recordStickerUsed(sticker: StickerItem) {
            recordedStickerIds += sticker.id
        }

        override suspend fun recordEmojiUsed(emoji: String) {
            recordedEmojis += emoji
        }

        override suspend fun ensureStickerMxcUploaded(sticker: StickerItem): Result<StickerItem> {
            uploadedStickerIds += sticker.id
            return Result.success(sticker.copy(mxcUrl = "mxc://matrix.org/uploaded_${sticker.id}"))
        }
    }

    private class FakePreferencesRepository : PreferencesRepository {
        override val preferences = MutableStateFlow(UserPreferences())
        override suspend fun setThemeMode(mode: AppThemeMode) = Unit
        override suspend fun setLanguage(language: AppLanguage) = Unit
        override suspend fun setTelegramBotToken(token: String) = Unit
        override suspend fun setPreferSafPicker(enabled: Boolean) = Unit
        override suspend fun setAutoDownloadImages(enabled: Boolean) = Unit
        override suspend fun setSendByEnter(enabled: Boolean) = Unit
        override suspend fun recordReactionEmojiUsed(emoji: String) {
            val current = preferences.value.reactionEmojiCounts.toMutableMap()
            current[emoji] = (current[emoji] ?: 0) + 1
            preferences.value = preferences.value.copy(reactionEmojiCounts = current)
        }
    }
}
