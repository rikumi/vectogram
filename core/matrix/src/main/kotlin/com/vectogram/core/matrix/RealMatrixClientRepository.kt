package com.vectogram.core.matrix

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import com.vectogram.core.model.AttachmentType
import com.vectogram.core.model.AttachmentUploadRequest
import com.vectogram.core.model.AuthSessionState
import com.vectogram.core.model.CreateRoomRequest
import com.vectogram.core.model.DownloadProgress
import com.vectogram.core.model.InitialSyncStage
import com.vectogram.core.model.LoginResult
import com.vectogram.core.model.MatrixClientRepository
import com.vectogram.core.model.MatrixUserProfile
import com.vectogram.core.model.PreferencesRepository
import com.vectogram.core.model.RecoveryState
import com.vectogram.core.model.RoomDetails
import com.vectogram.core.model.RoomMemberProfile
import com.vectogram.core.model.RoomSummary
import com.vectogram.core.model.SasEmoji
import com.vectogram.core.model.StickerItem
import com.vectogram.core.model.StickerPack
import com.vectogram.core.model.TimelineMessage
import com.vectogram.core.model.UserSession
import com.vectogram.core.model.VerificationState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request
import org.matrix.rustcomponents.sdk.AttachmentKind
import org.matrix.rustcomponents.sdk.AudioInfo
import org.matrix.rustcomponents.sdk.Client
import org.matrix.rustcomponents.sdk.ClientBuilder
import org.matrix.rustcomponents.sdk.ComposerDraft
import org.matrix.rustcomponents.sdk.ComposerDraftType
import org.matrix.rustcomponents.sdk.CreateRoomParameters
import org.matrix.rustcomponents.sdk.EditedContent
import org.matrix.rustcomponents.sdk.EnableRecoveryProgress
import org.matrix.rustcomponents.sdk.EnableRecoveryProgressListener
import org.matrix.rustcomponents.sdk.EventOrTransactionId
import org.matrix.rustcomponents.sdk.FileInfo
import org.matrix.rustcomponents.sdk.FormattedBody
import org.matrix.rustcomponents.sdk.ImageInfo
import org.matrix.rustcomponents.sdk.MediaSource
import org.matrix.rustcomponents.sdk.MembershipState
import org.matrix.rustcomponents.sdk.Membership
import org.matrix.rustcomponents.sdk.MessageFormat
import org.matrix.rustcomponents.sdk.MessageType
import org.matrix.rustcomponents.sdk.ProgressWatcher
import org.matrix.rustcomponents.sdk.ReceiptThread
import org.matrix.rustcomponents.sdk.ReceiptType
import org.matrix.rustcomponents.sdk.RecoveryStateListener
import org.matrix.rustcomponents.sdk.Room
import org.matrix.rustcomponents.sdk.RoomList
import org.matrix.rustcomponents.sdk.RoomListDynamicEntriesController
import org.matrix.rustcomponents.sdk.RoomListEntriesDynamicFilterKind
import org.matrix.rustcomponents.sdk.RoomListEntriesListener
import org.matrix.rustcomponents.sdk.RoomListEntriesUpdate
import org.matrix.rustcomponents.sdk.RoomListLoadingState
import org.matrix.rustcomponents.sdk.RoomListLoadingStateListener
import org.matrix.rustcomponents.sdk.RoomListService
import org.matrix.rustcomponents.sdk.RoomListServiceState
import org.matrix.rustcomponents.sdk.RoomListServiceStateListener
import org.matrix.rustcomponents.sdk.RoomMember
import org.matrix.rustcomponents.sdk.RoomMessageEventContentWithoutRelation
import org.matrix.rustcomponents.sdk.RoomNotificationMode
import org.matrix.rustcomponents.sdk.RoomPreset
import org.matrix.rustcomponents.sdk.RoomVisibility
import org.matrix.rustcomponents.sdk.SessionVerificationController
import org.matrix.rustcomponents.sdk.SessionVerificationControllerDelegate
import org.matrix.rustcomponents.sdk.SessionVerificationData
import org.matrix.rustcomponents.sdk.SessionVerificationRequestDetails
import org.matrix.rustcomponents.sdk.SlidingSyncVersionBuilder
import org.matrix.rustcomponents.sdk.SyncListenerV2
import org.matrix.rustcomponents.sdk.SyncResponseV2
import org.matrix.rustcomponents.sdk.SyncService
import org.matrix.rustcomponents.sdk.SyncServiceState
import org.matrix.rustcomponents.sdk.SyncServiceStateObserver
import org.matrix.rustcomponents.sdk.SyncSettingsV2
import org.matrix.rustcomponents.sdk.TaskHandle
import org.matrix.rustcomponents.sdk.TextMessageContent
import org.matrix.rustcomponents.sdk.Timeline
import org.matrix.rustcomponents.sdk.TimelineDiff
import org.matrix.rustcomponents.sdk.TimelineItem
import org.matrix.rustcomponents.sdk.TimelineListener
import org.matrix.rustcomponents.sdk.TransmissionProgress
import org.matrix.rustcomponents.sdk.UploadParameters
import org.matrix.rustcomponents.sdk.UploadSource
import org.matrix.rustcomponents.sdk.VerificationStateListener
import org.matrix.rustcomponents.sdk.VideoInfo
import org.matrix.rustcomponents.sdk.messageEventContentFromHtml
import org.matrix.rustcomponents.sdk.messageEventContentNew
import uniffi.matrix_sdk.BackupDownloadStrategy
import uniffi.matrix_sdk.RoomMemberRole
import uniffi.matrix_sdk_crypto.DecryptionSettings
import uniffi.matrix_sdk_crypto.TrustRequirement
import uniffi.ruma_events.StateEventType
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.time.Duration
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import org.matrix.rustcomponents.sdk.RecoveryState as SdkRecoveryState
import org.matrix.rustcomponents.sdk.VerificationState as SdkVerificationState

class RealMatrixClientRepository(
    context: Context,
    private val preferencesRepository: PreferencesRepository,
    private val okHttpClient: OkHttpClient,
) : MatrixClientRepository {

    private val appContext = context.applicationContext
    private val sessionStorage = SessionStorage(appContext)
    private val homeserverDiscovery = HomeserverDiscovery(okHttpClient)
    private val json = Json { ignoreUnknownKeys = true }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val clientMutex = Mutex()
    private val roomListMutex = Mutex()
    private val timelineMapMutex = Mutex()
    private val verificationMutex = Mutex()

    private val _authState = MutableStateFlow<AuthSessionState>(AuthSessionState.Loading)
    override val authState: StateFlow<AuthSessionState> = _authState.asStateFlow()

    private val _verificationState = MutableStateFlow<VerificationState>(VerificationState.Idle)
    override val verificationState: StateFlow<VerificationState> = _verificationState.asStateFlow()

    private val _rooms = MutableStateFlow<List<RoomSummary>>(emptyList())
    override val rooms: StateFlow<List<RoomSummary>> = _rooms.asStateFlow()

    @Volatile
    private var matrixClient: Client? = null

    @Volatile
    private var syncService: SyncService? = null

    @Volatile
    private var roomListService: RoomListService? = null

    @Volatile
    private var allRoomsList: RoomList? = null

    @Volatile
    private var roomListController: RoomListDynamicEntriesController? = null

    @Volatile
    private var verificationController: SessionVerificationController? = null

    @Volatile
    private var currentFlowId: String = ""

    @Volatile
    private var pendingIncomingVerification: SessionVerificationRequestDetails? = null

    @Volatile
    private var currentHomeserverUrl: String? = null

    @Volatile
    private var currentUserId: String? = null

    @Volatile
    private var currentAccessTokenValue: String? = null

    @Volatile
    private var savedMessagesRoomId: String? = null

    private val activeTaskHandles = mutableListOf<TaskHandle>()
    private val liveRoomEntries = mutableListOf<Room>()
    private val localDrafts = ConcurrentHashMap<String, String>()
    private val roomTimelines = ConcurrentHashMap<String, RoomTimelineHolder>()
    private val subscribedRoomIds = ConcurrentHashMap.newKeySet<String>()
    private val mediaSourcesByMxc = ConcurrentHashMap<String, MediaSource>()
    private val userProfileCache = ConcurrentHashMap<String, MatrixUserProfile>()
    private val roomDetailsCache = ConcurrentHashMap<String, RoomDetails>()
    private val profileFetchSemaphore = Semaphore(permits = 4)
    private val sdkMediaFallbackSemaphore = Semaphore(permits = 4)
    private val attemptedRoomSenderFetches = ConcurrentHashMap.newKeySet<String>()
    private val attemptedGlobalProfileFetches = ConcurrentHashMap.newKeySet<String>()
    private val attemptedDirectRoomAvatarFetches = ConcurrentHashMap.newKeySet<String>()
    private var refreshRoomsJob: Job? = null
    private var syncRestartJob: Job? = null
    private var verificationControllerRetryJob: Job? = null
    private var syncRestartAttempts: Int = 0
    @Volatile
    private var lastSyncServiceState: SyncServiceState = SyncServiceState.IDLE

    private val mediaCacheDir: File by lazy {
        File(appContext.cacheDir, "vectogram_media").apply { mkdirs() }
    }

    private val uploadTempDir: File by lazy {
        File(appContext.cacheDir, "vectogram_uploads").apply { mkdirs() }
    }

    /**
     * Exposes the active Matrix access token for image loaders (e.g. Coil OkHttp interceptor)
     * that fetch authenticated Matrix media endpoints.
     */
    fun currentAccessToken(): String? {
        currentAccessTokenValue?.takeIf { it.isNotBlank() }?.let { return it }
        val fromClient = runCatching { matrixClient?.session()?.accessToken }
            .getOrNull()
            ?.takeIf { it.isNotBlank() }
        if (fromClient != null) {
            currentAccessTokenValue = fromClient
        }
        return fromClient
    }

    /**
     * Fetches media bytes through the Matrix Rust SDK as a fallback when direct HTTP requests
     * fail (e.g. federated media thumbnails, homeserver endpoint quirks, or SDK-cached avatars).
     */
    suspend fun fetchMediaBytesViaSdk(
        mxcUrl: String,
        width: Int? = null,
        height: Int? = null,
    ): ByteArray? = withContext(Dispatchers.IO) {
        val client = matrixClient ?: return@withContext null
        val trimmed = mxcUrl.trim()
        if (!trimmed.startsWith("mxc://", ignoreCase = true)) return@withContext null

        sdkMediaFallbackSemaphore.withPermit {
            val existingSource = mediaSourcesByMxc[trimmed]
            val tempSource = if (existingSource == null) {
                runCatching { MediaSource.fromUrl(trimmed) }.getOrNull()
            } else {
                null
            }
            val source = existingSource ?: tempSource ?: return@withPermit null
            try {
                if (width != null && height != null && width > 0 && height > 0) {
                    val w = width.toULong()
                    val h = height.toULong()
                    val cachedThumb = runCatching {
                        client.getCachedMediaThumbnail(source, w, h, false)
                    }.getOrNull()
                    if (cachedThumb != null && cachedThumb.isNotEmpty()) {
                        return@withPermit cachedThumb
                    }
                    val fetchedThumb = runCatching {
                        client.getMediaThumbnail(source, w, h, false)
                    }.getOrNull()
                    if (fetchedThumb != null && fetchedThumb.isNotEmpty()) {
                        return@withPermit fetchedThumb
                    }
                }
                val cachedContent = runCatching {
                    client.getCachedMediaContent(source)
                }.getOrNull()
                if (cachedContent != null && cachedContent.isNotEmpty()) {
                    return@withPermit cachedContent
                }
                runCatching {
                    client.getMediaContent(source, null)
                }.getOrNull()?.takeIf { it.isNotEmpty() }
            } finally {
                if (tempSource != null) {
                    runCatching { tempSource.destroy() }
                }
            }
        }
    }

    // -------------------------------------------------------------------------
    // Authentication & Session Lifecycle
    // -------------------------------------------------------------------------

    override suspend fun restoreSession(): Boolean = withContext(Dispatchers.IO) {
        runCatching { org.matrix.rustsdk.Android.ensureInitialized(appContext) }
        val restoredClient = clientMutex.withLock {
            // Reuse already-active client across Activity recreations (e.g. language switch)
            val existing = matrixClient
            if (existing != null && _authState.value is AuthSessionState.Ready) {
                return@withContext true
            }

            _authState.value = AuthSessionState.Loading
            val savedSession = sessionStorage.load()
            if (savedSession == null) {
                _authState.value = AuthSessionState.LoggedOut
                return@withContext false
            }

            // Populate credentials immediately so early image loads can attach Bearer auth
            currentAccessTokenValue = savedSession.accessToken
            currentHomeserverUrl = savedSession.homeserverUrl
            currentUserId = savedSession.userId

            runCatching {
                sessionStorage.ensureDirectories()
                val client = buildClient(savedSession.homeserverUrl)
                client.restoreSession(savedSession)
                attachClientLocked(client)
                client
            }.getOrElse { error ->
                android.util.Log.e("VectogramRestore", "Failed to restore Matrix session", error)
                _authState.value = AuthSessionState.LoggedOut
                return@withContext false
            }
        }

        // Fast-path: if cached rooms exist locally, enter chat list immediately and sync in background
        refreshRoomSummaries()
        if (_rooms.value.isNotEmpty()) {
            _authState.value = AuthSessionState.Ready(buildUserSession(restoredClient))
            scope.launch {
                runCatching { resumeBackgroundSync(restoredClient) }
            }
        } else {
            startInitialSync()
        }
        true
    }

    private suspend fun resumeBackgroundSync(client: Client) {
        val hs = currentHomeserverUrl ?: client.homeserver()
        setupEncryptionAndVerification(client)
        withTimeoutOrNull(4_000L) {
            runCatching { client.encryption().waitForE2eeInitializationTasks() }
        }
        loadSavedMessagesRoomIdFromAccountData(client)
        val slidingSyncOk = startSlidingSync(client, hs)
        if (!slidingSyncOk) {
            startLegacySyncV2(client, hs)
        }
        ensureVerificationControllerAsync(client)
        refreshRoomSummaries()
        val updatedSession = buildUserSession(client)
        if (_authState.value is AuthSessionState.Ready) {
            _authState.value = AuthSessionState.Ready(updatedSession)
        }
    }

    override suspend fun discoverHomeserver(input: String): Result<String> {
        return homeserverDiscovery.discover(input)
    }

    override suspend fun loginWithPassword(
        homeserver: String,
        username: String,
        password: String,
    ): LoginResult = withContext(Dispatchers.IO) {
        runCatching { org.matrix.rustsdk.Android.ensureInitialized(appContext) }
        val normalizedHs = discoverHomeserver(homeserver).getOrElse {
            return@withContext LoginResult.Error(it.message ?: "Homeserver discovery failed")
        }

        val cleanUser = username.trim()
        if (cleanUser.isEmpty() || password.isEmpty()) {
            return@withContext LoginResult.Error("Username and password are required")
        }

        clientMutex.withLock {
            runCatching {
                disposeCurrentClientLocked(clearStorage = true)
                sessionStorage.ensureDirectories()
                val client = buildClient(normalizedHs)
                client.login(cleanUser, password, "Vectogram Android", null)
                val session = client.session()
                sessionStorage.save(session)
                attachClientLocked(client)
                val userSession = buildUserSession(client)
                LoginResult.Success(userSession)
            }.getOrElse { error ->
                android.util.Log.e("VectogramLogin", "Login failed for $normalizedHs", error)
                _authState.value = AuthSessionState.LoggedOut
                LoginResult.Error(error.message ?: "Login failed")
            }
        }
    }

    override suspend fun logout() = withContext(Dispatchers.IO) {
        clientMutex.withLock {
            val client = matrixClient
            runCatching { client?.logout() }
            disposeCurrentClientLocked(clearStorage = true)
            _rooms.value = emptyList()
            _verificationState.value = VerificationState.Idle
            _authState.value = AuthSessionState.LoggedOut
        }
    }

    override suspend fun startInitialSync() = withContext(Dispatchers.IO) {
        val client = matrixClient ?: run {
            _authState.value = AuthSessionState.LoggedOut
            return@withContext
        }

        val hs = currentHomeserverUrl ?: client.homeserver()
        _authState.value = AuthSessionState.SyncingInitial(
            progress = 0.1f,
            stage = InitialSyncStage.CONNECTING,
            syncedRooms = 0,
            homeserver = hs,
        )

        // Setup E2EE listeners & verification controller
        _authState.value = AuthSessionState.SyncingInitial(
            progress = 0.25f,
            stage = InitialSyncStage.FETCHING_KEYS,
            syncedRooms = 0,
            homeserver = hs,
        )
        setupEncryptionAndVerification(client)
        withTimeoutOrNull(4_000L) {
            runCatching { client.encryption().waitForE2eeInitializationTasks() }
        }

        // Load saved messages room ID from account data (best effort)
        loadSavedMessagesRoomIdFromAccountData(client)

        _authState.value = AuthSessionState.SyncingInitial(
            progress = 0.45f,
            stage = InitialSyncStage.SYNCING_ROOMS,
            syncedRooms = 0,
            homeserver = hs,
        )

        // Try Sliding Sync via SyncService + RoomListService, with V2 fallback for older servers
        val slidingSyncOk = startSlidingSync(client, hs)
        if (!slidingSyncOk) {
            startLegacySyncV2(client, hs)
        }
        ensureVerificationControllerAsync(client)

        _authState.value = AuthSessionState.SyncingInitial(
            progress = 0.85f,
            stage = InitialSyncStage.DECRYPTING_TIMELINES,
            syncedRooms = _rooms.value.size,
            homeserver = hs,
        )

        refreshRoomSummaries()

        _authState.value = AuthSessionState.SyncingInitial(
            progress = 1.0f,
            stage = InitialSyncStage.COMPLETED,
            syncedRooms = _rooms.value.size,
            homeserver = hs,
        )

        val userSession = buildUserSession(client)
        _authState.value = AuthSessionState.Ready(userSession)
    }

    // -------------------------------------------------------------------------
    // Key Recovery & Cross-Signing Verification
    // -------------------------------------------------------------------------

    override suspend fun recoverKeys(recoveryKey: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val client = requireClient()
            val cleaned = recoveryKey.trim()
            require(cleaned.isNotEmpty()) { "Recovery key cannot be empty" }
            client.encryption().recover(cleaned)
            refreshSecurityStatusInternal(client)
        }
    }

    override suspend fun createRecoveryKey(): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val client = requireClient()
            val key = client.encryption().enableRecovery(
                waitForBackupsToUpload = true,
                key = null,
                progressListener = object : EnableRecoveryProgressListener {
                    override fun onUpdate(status: EnableRecoveryProgress) = Unit
                },
            )
            refreshSecurityStatusInternal(client)
            key
        }
    }

    override suspend fun resetRecoveryKey(): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val client = requireClient()
            val newKey = client.encryption().resetRecoveryKey()
            refreshSecurityStatusInternal(client)
            newKey
        }
    }

    override suspend fun refreshSecurityStatus(): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val client = requireClient()
            refreshSecurityStatusInternal(client)
        }
    }

    override suspend fun requestSelfVerification(): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val client = requireClient()
            val controller = ensureVerificationController(client)
            val ownId = client.userId()
            val flowId = "self_${System.currentTimeMillis()}"
            currentFlowId = flowId
            pendingIncomingVerification = null
            _verificationState.value = VerificationState.Requested(
                flowId = flowId,
                otherUserId = ownId,
                otherDeviceId = null,
                isIncoming = false,
            )
            runCatching {
                controller.requestDeviceVerification()
            }.recoverCatching { err ->
                if (err.message?.contains("ongoing", ignoreCase = true) == true) {
                    runCatching { controller.cancelVerification() }
                    controller.requestDeviceVerification()
                } else {
                    throw err
                }
            }.getOrThrow()
        }.onFailure { err ->
            android.util.Log.w("VectogramVerify", "requestSelfVerification failed", err)
            _verificationState.value = VerificationState.Failed(
                err.message?.takeIf { it.isNotBlank() } ?: "Verification request failed",
            )
        }
    }

    override suspend fun requestUserVerification(userId: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val client = requireClient()
            val controller = ensureVerificationController(client)
            val flowId = "user_${System.currentTimeMillis()}"
            currentFlowId = flowId
            pendingIncomingVerification = null
            _verificationState.value = VerificationState.Requested(
                flowId = flowId,
                otherUserId = userId,
                otherDeviceId = null,
                isIncoming = false,
            )
            runCatching {
                controller.requestUserVerification(userId)
            }.recoverCatching { err ->
                if (err.message?.contains("ongoing", ignoreCase = true) == true) {
                    runCatching { controller.cancelVerification() }
                    controller.requestUserVerification(userId)
                } else {
                    throw err
                }
            }.getOrThrow()
        }.onFailure { err ->
            android.util.Log.w("VectogramVerify", "requestUserVerification failed for $userId", err)
            _verificationState.value = VerificationState.Failed(
                err.message?.takeIf { it.isNotBlank() } ?: "Verification request failed",
            )
        }
    }

    override suspend fun acceptVerification(flowId: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val client = requireClient()
            val controller = ensureVerificationController(client)
            val incoming = pendingIncomingVerification
            val targetFlow = flowId.ifBlank { incoming?.flowId ?: currentFlowId }.ifBlank { "active" }
            currentFlowId = targetFlow

            if (incoming != null) {
                // Step 1: Register the incoming request as active on the Rust controller.
                runCatching {
                    controller.acknowledgeVerificationRequest(incoming.senderProfile.userId, targetFlow)
                }.recoverCatching { err ->
                    if (err.message?.contains("ongoing", ignoreCase = true) == true) {
                        runCatching { controller.cancelVerification() }
                        controller.acknowledgeVerificationRequest(incoming.senderProfile.userId, targetFlow)
                    } else {
                        throw err
                    }
                }.getOrThrow()
                pendingIncomingVerification = null
            }

            // Step 2: Actually send `m.key.verification.ready` (SAS v1) to the peer device.
            controller.acceptVerificationRequest()

            // Do not overwrite if peer immediately transitioned into ShowingSas / Completed.
            val current = _verificationState.value
            if (current !is VerificationState.ShowingSas &&
                current !is VerificationState.WaitingForOther &&
                current !is VerificationState.Completed
            ) {
                _verificationState.value = VerificationState.Ready(targetFlow)
            }
        }.onFailure { err ->
            android.util.Log.w("VectogramVerify", "acceptVerification failed", err)
            _verificationState.value = VerificationState.Failed(
                err.message?.takeIf { it.isNotBlank() } ?: "Failed to accept verification",
            )
        }
    }

    override suspend fun startSasVerification(flowId: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val client = requireClient()
            val controller = ensureVerificationController(client)
            if (flowId.isNotBlank()) currentFlowId = flowId
            controller.startSasVerification()
        }.onFailure { err ->
            android.util.Log.w("VectogramVerify", "startSasVerification failed", err)
            val current = _verificationState.value
            if (current !is VerificationState.ShowingSas && current !is VerificationState.Completed) {
                _verificationState.value = VerificationState.Failed(
                    err.message?.takeIf { it.isNotBlank() } ?: "Failed to start SAS verification",
                )
            }
        }
    }

    override suspend fun confirmSasMatch(flowId: String): Result<Unit> = withContext(Dispatchers.IO) {
        val previousState = _verificationState.value
        runCatching {
            val client = requireClient()
            val controller = ensureVerificationController(client)
            val activeFlow = flowId.ifBlank { currentFlowId }.ifBlank { "active" }
            if (_verificationState.value !is VerificationState.Completed) {
                _verificationState.value = VerificationState.WaitingForOther(activeFlow)
            }
            controller.approveVerification()
        }.onFailure { err ->
            android.util.Log.w("VectogramVerify", "confirmSasMatch failed", err)
            if (_verificationState.value is VerificationState.WaitingForOther) {
                _verificationState.value = previousState
            }
        }
    }

    override suspend fun mismatchSas(flowId: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val client = requireClient()
            val controller = ensureVerificationController(client)
            runCatching { controller.declineVerification() }
                .onFailure { runCatching { controller.cancelVerification() } }
            pendingIncomingVerification = null
            _verificationState.value = VerificationState.Cancelled("Emojis did not match")
        }
    }

    override suspend fun cancelVerification(flowId: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val client = matrixClient
            val controller = verificationController ?: client?.let { runCatching { ensureVerificationController(it) }.getOrNull() }
            val incoming = pendingIncomingVerification
            pendingIncomingVerification = null
            if (controller != null) {
                if (incoming != null) {
                    // Incoming request must be acknowledged before the SDK can send a cancel event.
                    runCatching {
                        controller.acknowledgeVerificationRequest(
                            incoming.senderProfile.userId,
                            flowId.ifBlank { incoming.flowId },
                        )
                    }
                }
                runCatching { controller.cancelVerification() }
            }
            _verificationState.value = VerificationState.Cancelled("Cancelled by user")
        }
    }

    override fun clearVerificationState() {
        pendingIncomingVerification = null
        currentFlowId = ""
        _verificationState.value = VerificationState.Idle
    }

    // -------------------------------------------------------------------------
    // User Search & Room Management
    // -------------------------------------------------------------------------

    override suspend fun searchUsers(
        query: String,
        limit: Int,
    ): Result<List<MatrixUserProfile>> = withContext(Dispatchers.IO) {
        runCatching {
            val client = requireClient()
            val trimmed = query.trim()
            if (trimmed.isEmpty()) return@runCatching emptyList()
            val results = client.searchUsers(trimmed, limit.coerceAtLeast(1).toULong())
            val hs = currentHomeserverUrl ?: client.homeserver()
            val profiles = results.results.map { profile ->
                MatrixUserProfile(
                    userId = profile.userId,
                    displayName = profile.displayName?.takeIf { it.isNotBlank() }
                        ?: profile.userId.removePrefix("@").substringBefore(':'),
                    avatarMxcUrl = profile.avatarUrl,
                    resolvedAvatarUrl = MatrixFormatUtils.resolveMxcUrl(hs, profile.avatarUrl, 128, 128),
                ).also { cacheUserProfile(it) }
            }
            // If user entered a full Matrix ID not returned by directory search, fetch profile directly
            if (profiles.none { it.userId.equals(trimmed, ignoreCase = true) } &&
                trimmed.startsWith("@") && trimmed.contains(':')
            ) {
                val directProfile = runCatching { client.getProfile(trimmed) }.getOrNull()
                if (directProfile != null) {
                    val direct = MatrixUserProfile(
                        userId = directProfile.userId,
                        displayName = directProfile.displayName?.takeIf { it.isNotBlank() }
                            ?: trimmed.removePrefix("@").substringBefore(':'),
                        avatarMxcUrl = directProfile.avatarUrl,
                        resolvedAvatarUrl = MatrixFormatUtils.resolveMxcUrl(hs, directProfile.avatarUrl, 128, 128),
                    ).also { cacheUserProfile(it) }
                    return@runCatching listOf(direct) + profiles
                }
            }
            profiles
        }
    }

    override suspend fun createOrOpenDirectChat(userId: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val client = requireClient()
            val trimmed = userId.trim()
            require(trimmed.isNotEmpty()) { "User ID cannot be empty" }

            // Reuse existing joined DM room if available
            val existing = runCatching {
                client.getDmRooms(trimmed).firstOrNull { it.membership() == Membership.JOINED }
                    ?: client.getDmRoom(trimmed)?.takeIf { it.membership() == Membership.JOINED }
            }.getOrNull()

            if (existing != null) {
                return@runCatching existing.id()
            }

            val roomId = client.createRoom(
                CreateRoomParameters(
                    name = null,
                    topic = null,
                    isEncrypted = true,
                    isDirect = true,
                    visibility = RoomVisibility.Private,
                    preset = RoomPreset.TRUSTED_PRIVATE_CHAT,
                    invite = listOf(trimmed),
                    avatar = null,
                    powerLevelContentOverride = null,
                    joinRuleOverride = null,
                    historyVisibilityOverride = null,
                    canonicalAlias = null,
                    isSpace = false,
                ),
            )
            scheduleRoomRefresh()
            roomId
        }
    }

    override suspend fun createGroupRoom(request: CreateRoomRequest): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val client = requireClient()
            val visibility = if (request.isPublic) RoomVisibility.Public else RoomVisibility.Private
            val preset = when {
                request.isPublic -> RoomPreset.PUBLIC_CHAT
                request.isDirect -> RoomPreset.TRUSTED_PRIVATE_CHAT
                else -> RoomPreset.PRIVATE_CHAT
            }
            val roomId = client.createRoom(
                CreateRoomParameters(
                    name = request.name.takeIf { it.isNotBlank() },
                    topic = request.topic.takeIf { it.isNotBlank() },
                    isEncrypted = request.isEncrypted && !request.isPublic,
                    isDirect = request.isDirect,
                    visibility = visibility,
                    preset = preset,
                    invite = request.inviteUserIds.ifEmpty { null },
                    avatar = null,
                    powerLevelContentOverride = null,
                    joinRuleOverride = null,
                    historyVisibilityOverride = null,
                    canonicalAlias = null,
                    isSpace = false,
                ),
            )
            scheduleRoomRefresh()
            roomId
        }
    }

    override suspend fun openSavedMessagesRoom(): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val client = requireClient()

            // 1. Check cached / account-data saved messages room ID
            val knownId = savedMessagesRoomId ?: loadSavedMessagesRoomIdFromAccountData(client)
            if (knownId != null) {
                val room = runCatching { client.getRoom(knownId) }.getOrNull()
                if (room != null && room.membership() == Membership.JOINED) {
                    return@runCatching knownId
                }
            }

            // 2. Scan existing rooms for a 1-member room titled "Saved Messages" or "收藏夹"
            val matched = client.rooms().firstOrNull { room ->
                room.membership() == Membership.JOINED &&
                    room.joinedMembersCount().toInt() == 1 &&
                    (room.rawName().equals("Saved Messages", ignoreCase = true) ||
                        room.rawName() == "收藏夹")
            }
            if (matched != null) {
                val id = matched.id()
                savedMessagesRoomId = id
                saveSavedMessagesRoomIdToAccountData(client, id)
                scheduleRoomRefresh()
                return@runCatching id
            }

            // 3. Create a new private encrypted Saved Messages room
            val roomId = client.createRoom(
                CreateRoomParameters(
                    name = "Saved Messages",
                    topic = "Personal saved messages & notes",
                    isEncrypted = true,
                    isDirect = false,
                    visibility = RoomVisibility.Private,
                    preset = RoomPreset.TRUSTED_PRIVATE_CHAT,
                    invite = null,
                    avatar = null,
                    powerLevelContentOverride = null,
                    joinRuleOverride = null,
                    historyVisibilityOverride = null,
                    canonicalAlias = null,
                    isSpace = false,
                ),
            )
            savedMessagesRoomId = roomId
            saveSavedMessagesRoomIdToAccountData(client, roomId)
            scheduleRoomRefresh()
            roomId
        }
    }

    override suspend fun toggleRoomPinned(roomId: String): Result<Unit> = withContext(Dispatchers.IO) {
        val previousRooms = _rooms.value
        val previousSummary = previousRooms.firstOrNull { it.roomId == roomId }
        val targetPinned = !(previousSummary?.isPinned ?: false)

        // Optimistic immediate UI update & re-sort
        if (previousSummary != null) {
            updateRoomSummaryOptimistically(roomId) { it.copy(isPinned = targetPinned) }
        }

        val result = runCatching {
            val room = requireRoom(roomId)
            room.setIsFavourite(targetPinned, null)
            scheduleRoomRefresh()
        }
        if (result.isFailure && previousSummary != null) {
            // Rollback on failure
            _rooms.value = previousRooms
            roomDetailsCache[roomId]?.let { cached ->
                roomDetailsCache[roomId] = cached.copy(summary = previousSummary)
            }
        }
        result
    }

    override suspend fun toggleRoomMuted(roomId: String): Result<Unit> = withContext(Dispatchers.IO) {
        val previousRooms = _rooms.value
        val previousSummary = previousRooms.firstOrNull { it.roomId == roomId }
        val targetMuted = !(previousSummary?.isMuted ?: false)

        // Optimistic immediate UI update
        if (previousSummary != null) {
            updateRoomSummaryOptimistically(roomId) { it.copy(isMuted = targetMuted) }
        }

        val result = runCatching {
            val client = requireClient()
            val room = requireRoom(roomId)
            val info = room.roomInfo()
            val notifSettings = client.getNotificationSettings()
            val isEncrypted = room.isEncrypted()
            val isOneToOne = info.joinedMembersCount.toInt() <= 2 && (info.isDirect || info.isDm)

            if (!targetMuted) {
                notifSettings.unmuteRoom(roomId, isEncrypted, isOneToOne)
            } else {
                notifSettings.setRoomNotificationMode(roomId, RoomNotificationMode.MUTE)
            }
            scheduleRoomRefresh()
        }
        if (result.isFailure && previousSummary != null) {
            _rooms.value = previousRooms
            roomDetailsCache[roomId]?.let { cached ->
                roomDetailsCache[roomId] = cached.copy(summary = previousSummary)
            }
        }
        result
    }

    override suspend fun leaveRoom(roomId: String): Result<Unit> = withContext(Dispatchers.IO) {
        val previousRooms = _rooms.value
        val previousDetails = roomDetailsCache.remove(roomId)
        // Optimistic removal from room list immediately
        _rooms.value = previousRooms.filterNot { it.roomId == roomId }

        val result = runCatching {
            val room = requireRoom(roomId)
            room.leave()
            closeRoomTimeline(roomId)
            if (savedMessagesRoomId == roomId) {
                savedMessagesRoomId = null
            }
            scheduleRoomRefresh()
        }
        if (result.isFailure) {
            _rooms.value = previousRooms
            if (previousDetails != null) {
                roomDetailsCache[roomId] = previousDetails
            }
        }
        result
    }

    override fun getCachedRoomDetails(roomId: String): RoomDetails? {
        val liveSummary = _rooms.value.firstOrNull { it.roomId == roomId }
        val cached = roomDetailsCache[roomId]
        if (cached != null) {
            return if (liveSummary != null) {
                cached.copy(
                    summary = cached.summary.copy(
                        name = liveSummary.name,
                        avatarMxcUrl = liveSummary.avatarMxcUrl ?: cached.summary.avatarMxcUrl,
                        resolvedAvatarUrl = liveSummary.resolvedAvatarUrl ?: cached.summary.resolvedAvatarUrl,
                        isPinned = liveSummary.isPinned,
                        isMuted = liveSummary.isMuted,
                        unreadCount = liveSummary.unreadCount,
                    ),
                )
            } else {
                cached
            }
        }
        val summary = liveSummary ?: return null
        val hs = currentHomeserverUrl
        val timelineMembers = roomTimelines[roomId]?.snapshotMemberProfiles(hs).orEmpty()
        return RoomDetails(
            summary = summary,
            canonicalAlias = null,
            members = timelineMembers,
        )
    }

    override fun getCachedUserProfile(userId: String): MatrixUserProfile? {
        if (userId.isBlank()) return null
        userProfileCache[userId]?.let { return it }

        // Check direct message room summary cache
        val dmRoom = _rooms.value.firstOrNull { it.isDirect && it.directUserId == userId }
        if (dmRoom != null && dmRoom.name.isNotBlank()) {
            val fromDm = MatrixUserProfile(
                userId = userId,
                displayName = dmRoom.name,
                avatarMxcUrl = dmRoom.avatarMxcUrl,
                resolvedAvatarUrl = dmRoom.resolvedAvatarUrl,
            )
            cacheUserProfile(fromDm)
            return fromDm
        }

        // Check cached members across open timelines
        val hs = currentHomeserverUrl
        for (holder in roomTimelines.values) {
            holder.findCachedUserProfile(userId, hs)?.let { found ->
                cacheUserProfile(found)
                return found
            }
        }
        return null
    }

    private fun cacheUserProfile(profile: MatrixUserProfile) {
        if (profile.userId.isBlank()) return
        val fallbackLocalpart = profile.userId.removePrefix("@").substringBefore(':')
        userProfileCache.compute(profile.userId) { _, existing ->
            if (existing == null) {
                profile
            } else {
                val bestName = when {
                    profile.displayName.isNotBlank() && profile.displayName != fallbackLocalpart -> profile.displayName
                    existing.displayName.isNotBlank() -> existing.displayName
                    else -> profile.displayName
                }
                val bestMxc = profile.avatarMxcUrl?.takeIf { it.isNotBlank() } ?: existing.avatarMxcUrl
                val bestResolved = profile.resolvedAvatarUrl?.takeIf { it.isNotBlank() } ?: existing.resolvedAvatarUrl
                MatrixUserProfile(
                    userId = profile.userId,
                    displayName = bestName,
                    avatarMxcUrl = bestMxc,
                    resolvedAvatarUrl = bestResolved,
                )
            }
        }
    }

    private fun updateRoomSummaryOptimistically(
        roomId: String,
        transform: (RoomSummary) -> RoomSummary,
    ) {
        val updated = _rooms.value.map { summary ->
            if (summary.roomId == roomId) transform(summary) else summary
        }.sortedWith(
            compareByDescending<RoomSummary> { it.isPinned }
                .thenByDescending { it.lastMessageTimestamp }
                .thenBy { it.name.lowercase() },
        )
        _rooms.value = updated
        val newSummary = updated.firstOrNull { it.roomId == roomId }
        if (newSummary != null) {
            roomDetailsCache[roomId]?.let { cached ->
                roomDetailsCache[roomId] = cached.copy(summary = newSummary)
            }
        }
    }

    override suspend fun getRoomDetails(roomId: String): Result<RoomDetails> = withContext(Dispatchers.IO) {
        runCatching {
            val room = requireRoom(roomId)
            val hs = currentHomeserverUrl ?: runCatching { requireClient().homeserver() }.getOrNull()
            val roomInfo = room.roomInfo()
            val summary = _rooms.value.firstOrNull { it.roomId == roomId }
                ?: TimelineMapper.mapRoomSummary(
                    roomInfo = roomInfo,
                    latestEvent = null,
                    draftText = localDrafts[roomId],
                    ownUserId = currentUserId.orEmpty(),
                    homeserverUrl = hs,
                    isSavedMessages = roomId == savedMessagesRoomId,
                )

            val membersIter = room.members()
            val rawMembers = mutableListOf<RoomMember>()
            try {
                while (true) {
                    val chunk = membersIter.nextChunk(250u) ?: break
                    if (chunk.isEmpty()) break
                    rawMembers.addAll(chunk)
                }
            } finally {
                runCatching { membersIter.destroy() }
            }

            roomTimelines[roomId]?.updateMembers(rawMembers)

            val mappedMembers = rawMembers
                .filter { it.membership is MembershipState.Join }
                .map { member ->
                    val role = member.suggestedRoleForPowerLevel
                    val isOwner = role == RoomMemberRole.CREATOR
                    val isAdmin = role == RoomMemberRole.ADMINISTRATOR || role == RoomMemberRole.MODERATOR
                    val powerLevelNumeric = when (role) {
                        RoomMemberRole.CREATOR -> 1000L
                        RoomMemberRole.ADMINISTRATOR -> 100L
                        RoomMemberRole.MODERATOR -> 50L
                        RoomMemberRole.USER -> 0L
                    }
                    val displayName = member.displayName?.takeIf { it.isNotBlank() }
                        ?: member.userId.removePrefix("@").substringBefore(':')
                    val resolvedAvatar = MatrixFormatUtils.resolveMxcUrl(hs, member.avatarUrl, 128, 128)
                    cacheUserProfile(
                        MatrixUserProfile(
                            userId = member.userId,
                            displayName = displayName,
                            avatarMxcUrl = member.avatarUrl,
                            resolvedAvatarUrl = MatrixFormatUtils.resolveMxcUrl(hs, member.avatarUrl, 256, 256)
                                ?: resolvedAvatar,
                        ),
                    )
                    RoomMemberProfile(
                        userId = member.userId,
                        displayName = displayName,
                        avatarMxcUrl = member.avatarUrl,
                        resolvedAvatarUrl = resolvedAvatar,
                        powerLevel = powerLevelNumeric,
                        isOwner = isOwner,
                        isAdmin = isAdmin,
                        membership = "join",
                    )
                }
                .sortedWith(
                    compareByDescending<RoomMemberProfile> { it.isOwner }
                        .thenByDescending { it.isAdmin }
                        .thenBy { it.displayName.lowercase() },
                )

            val enrichedSummary = summary.copy(
                topic = roomInfo.topic ?: summary.topic,
                memberCount = mappedMembers.size.coerceAtLeast(summary.memberCount),
            )
            RoomDetails(
                summary = enrichedSummary,
                canonicalAlias = roomInfo.canonicalAlias,
                members = mappedMembers,
            ).also {
                roomDetailsCache[roomId] = it
            }
        }
    }

    override suspend fun getUserProfile(userId: String): Result<MatrixUserProfile> = withContext(Dispatchers.IO) {
        runCatching {
            val cached = getCachedUserProfile(userId)
            val client = requireClient()
            val hs = currentHomeserverUrl ?: runCatching { client.homeserver() }.getOrNull()
            val remote = runCatching { client.getProfile(userId) }.getOrNull()
            val fallbackLocalpart = userId.removePrefix("@").substringBefore(':')
            val displayName = remote?.displayName?.takeIf { it.isNotBlank() }
                ?: cached?.displayName?.takeIf { it.isNotBlank() }
                ?: fallbackLocalpart
            val avatarMxc = remote?.avatarUrl?.takeIf { it.isNotBlank() } ?: cached?.avatarMxcUrl
            val resolved = MatrixFormatUtils.resolveMxcUrl(hs, avatarMxc, 256, 256)
                ?: cached?.resolvedAvatarUrl
            MatrixUserProfile(
                userId = userId,
                displayName = displayName,
                avatarMxcUrl = avatarMxc,
                resolvedAvatarUrl = resolved,
            ).also {
                cacheUserProfile(it)
            }
        }
    }

    // -------------------------------------------------------------------------
    // Chat Timeline & Messaging
    // -------------------------------------------------------------------------

    override fun observeRoom(roomId: String): Flow<RoomSummary?> {
        return rooms.map { list -> list.firstOrNull { it.roomId == roomId } }
    }

    override fun ensureSyncRunning() {
        val service = syncService ?: return
        val state = lastSyncServiceState
        if (state == SyncServiceState.RUNNING) {
            scope.launch { applyRoomSubscriptions() }
            return
        }
        scope.launch {
            runCatching {
                service.start()
                applyRoomSubscriptions()
                scheduleRoomRefresh()
            }
        }
    }

    private fun subscribeRoomForLiveUpdates(roomId: String) {
        if (roomId.isBlank()) return
        subscribedRoomIds.add(roomId)
        scope.launch {
            applyRoomSubscriptions()
            if (lastSyncServiceState != SyncServiceState.RUNNING) {
                runCatching { syncService?.start() }
            }
        }
    }

    private suspend fun applyRoomSubscriptions() {
        val rlService = roomListService ?: return
        val ids = subscribedRoomIds.toList()
        if (ids.isEmpty()) return
        runCatching {
            rlService.setRoomSubscriptions(ids)
        }.onFailure { err ->
            android.util.Log.w("VectogramSync", "setRoomSubscriptions failed for $ids", err)
        }
    }

    override fun observeTimeline(roomId: String): Flow<List<TimelineMessage>> {
        subscribeRoomForLiveUpdates(roomId)
        val holder = roomTimelines[roomId]
        if (holder != null) {
            return holder.messages.asStateFlow()
        }
        val stateFlow = MutableStateFlow<List<TimelineMessage>>(emptyList())
        scope.launch {
            runCatching {
                val created = getOrCreateTimelineHolder(roomId)
                subscribeRoomForLiveUpdates(roomId)
                created.messages.collect { messages ->
                    stateFlow.value = messages
                }
            }
        }
        return stateFlow.asStateFlow()
    }

    override suspend fun loadOlderMessages(roomId: String, pageSize: Int): Result<Boolean> = withContext(Dispatchers.IO) {
        runCatching {
            val holder = getOrCreateTimelineHolder(roomId)
            val count = pageSize.coerceIn(1, UShort.MAX_VALUE.toInt()).toUShort()
            val hitTimelineStart = holder.timeline.paginateBackwards(count)
            scope.launch {
                runCatching { holder.timeline.fetchMembers() }
            }
            !hitTimelineStart
        }
    }

    override suspend fun getOwnLastReadEventId(roomId: String): String? = withContext(Dispatchers.IO) {
        runCatching {
            val room = requireRoom(roomId)
            val ownId = currentUserId ?: runCatching { requireClient().userId() }.getOrNull()
            val holder = roomTimelines[roomId]

            // 1. Check public and private read receipts for our own user
            val publicReceipt = if (!ownId.isNullOrBlank()) {
                runCatching {
                    room.loadUserReceipt(ReceiptType.READ, ReceiptThread.Unthreaded, ownId)
                }.getOrNull()
            } else {
                null
            }
            val privateReceipt = if (!ownId.isNullOrBlank()) {
                runCatching {
                    room.loadUserReceipt(ReceiptType.READ_PRIVATE, ReceiptThread.Unthreaded, ownId)
                }.getOrNull()
            } else {
                null
            }

            // Pick the newer receipt if both public and private receipts exist
            val bestReceiptEventId = when {
                publicReceipt != null && privateReceipt != null -> {
                    val pubTs = publicReceipt.receipt.timestamp?.toLong() ?: 0L
                    val privTs = privateReceipt.receipt.timestamp?.toLong() ?: 0L
                    if (privTs > pubTs) privateReceipt.eventId else publicReceipt.eventId
                }
                publicReceipt != null -> publicReceipt.eventId
                privateReceipt != null -> privateReceipt.eventId
                else -> null
            }

            // 2. Fallback to m.fully_read marker from timeline
            bestReceiptEventId?.takeIf { it.isNotBlank() }
                ?: runCatching { holder?.timeline?.fullyReadEventId() }.getOrNull()?.takeIf { it.isNotBlank() }
                ?: runCatching { room.timeline().fullyReadEventId() }.getOrNull()?.takeIf { it.isNotBlank() }
        }.getOrNull()
    }

    override suspend fun markRoomAsRead(roomId: String, eventId: String?) = withContext(Dispatchers.IO) {
        // Optimistically clear unread badge immediately when marking latest message read
        val latestTimelineId = roomTimelines[roomId]?.messages?.value?.maxByOrNull { it.timestamp }?.eventId
        if (eventId.isNullOrBlank() || eventId == latestTimelineId) {
            updateRoomSummaryOptimistically(roomId) { it.copy(unreadCount = 0, highlightCount = 0) }
        }
        runCatching {
            val room = requireRoom(roomId)
            val holder = roomTimelines[roomId]
            if (!eventId.isNullOrBlank() && eventId.startsWith("$")) {
                if (holder != null) {
                    holder.timeline.sendReadReceipt(ReceiptType.READ, eventId)
                    runCatching { holder.timeline.sendReadReceipt(ReceiptType.FULLY_READ, eventId) }
                } else {
                    room.sendSingleReceipt(ReceiptType.READ, ReceiptThread.Unthreaded, eventId)
                    runCatching { room.markAsFullyReadUnchecked(eventId) }
                }
            } else {
                if (holder != null) {
                    holder.timeline.markAsRead(ReceiptType.READ)
                } else {
                    room.markAsRead(ReceiptType.READ)
                }
            }
            scheduleRoomRefresh()
        }
        Unit
    }

    override suspend fun saveDraft(roomId: String, text: String) = withContext(Dispatchers.IO) {
        if (text.isBlank()) {
            localDrafts.remove(roomId)
        } else {
            localDrafts[roomId] = text
        }
        runCatching {
            val room = requireRoom(roomId)
            if (text.isBlank()) {
                room.clearComposerDraft(null)
            } else {
                room.saveComposerDraft(
                    ComposerDraft(
                        plainText = text,
                        htmlText = null,
                        draftType = ComposerDraftType.NewMessage,
                        attachments = emptyList(),
                    ),
                    null,
                )
            }
        }
        // Update RoomSummary draft immediately
        _rooms.value = _rooms.value.map { summary ->
            if (summary.roomId == roomId) {
                summary.copy(draftText = text.takeIf { it.isNotBlank() })
            } else {
                summary
            }
        }
    }

    override suspend fun sendTextMessage(
        roomId: String,
        plainText: String,
        formattedHtml: String?,
        replyToEventId: String?,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            require(plainText.isNotBlank()) { "Message text cannot be blank" }
            val holder = getOrCreateTimelineHolder(roomId)
            val content = buildTextMessageContent(plainText, formattedHtml)
            if (!replyToEventId.isNullOrBlank()) {
                holder.timeline.sendReply(content, replyToEventId)
            } else {
                holder.timeline.send(content)
            }
            Unit
        }
    }

    override suspend fun editMessage(
        roomId: String,
        eventId: String,
        newPlainText: String,
        newFormattedHtml: String?,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            require(newPlainText.isNotBlank()) { "Edited message text cannot be blank" }
            val content = buildTextMessageContent(newPlainText, newFormattedHtml)
            val holder = roomTimelines[roomId]
            if (holder != null) {
                holder.timeline.edit(
                    eventOrTransactionId = toEventOrTransactionId(eventId),
                    newContent = EditedContent.RoomMessage(content),
                )
            } else {
                val room = requireRoom(roomId)
                room.edit(eventId, content)
            }
        }
    }

    override suspend fun redactMessage(
        roomId: String,
        eventId: String,
        reason: String?,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val holder = roomTimelines[roomId]
            if (holder != null) {
                holder.timeline.redactEvent(toEventOrTransactionId(eventId), reason)
            } else {
                val room = requireRoom(roomId)
                room.redact(eventId, reason)
            }
        }
    }

    override suspend fun toggleReaction(
        roomId: String,
        eventId: String,
        emoji: String,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            require(emoji.isNotBlank()) { "Reaction emoji cannot be blank" }
            val holder = getOrCreateTimelineHolder(roomId)
            holder.timeline.toggleReaction(toEventOrTransactionId(eventId), emoji)
            Unit
        }
    }

    override suspend fun sendAttachment(
        roomId: String,
        request: AttachmentUploadRequest,
        replyToEventId: String?,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val holder = getOrCreateTimelineHolder(roomId)
            val stagedDir = File(uploadTempDir, UUID.randomUUID().toString()).apply { mkdirs() }
            val safeFileName = sanitizeFileName(request.fileName.ifBlank { "attachment" })
            val tempFile = File(stagedDir, safeFileName)
            try {
                copyUriOrFileToTemp(request.uriString, tempFile)
                val actualSize = tempFile.length().takeIf { it > 0L } ?: request.sizeBytes

                // Auto-detect image bounds when missing
                var width = request.width
                var height = request.height
                if (request.attachmentType == AttachmentType.IMAGE && (width == null || height == null)) {
                    val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeFile(tempFile.absolutePath, opts)
                    if (opts.outWidth > 0 && opts.outHeight > 0) {
                        width = opts.outWidth
                        height = opts.outHeight
                    }
                }

                val caption = request.caption?.takeIf { it.isNotBlank() }
                val formattedCaption = caption?.let { text ->
                    MatrixFormatUtils.markdownToMatrixHtmlIfFormatted(text)?.let { html ->
                        FormattedBody(MessageFormat.Html, html)
                    }
                }

                val uploadParams = UploadParameters(
                    source = UploadSource.File(tempFile.absolutePath),
                    caption = caption,
                    formattedCaption = formattedCaption,
                    mentions = null,
                    inReplyTo = replyToEventId?.takeIf { it.isNotBlank() },
                    extraContentJson = null,
                )

                val kind: AttachmentKind = when (request.attachmentType) {
                    AttachmentType.IMAGE -> AttachmentKind.Image(
                        imageInfo = ImageInfo(
                            height = height?.toULong(),
                            width = width?.toULong(),
                            mimetype = request.mimeType,
                            size = actualSize.takeIf { it > 0L }?.toULong(),
                            thumbnailInfo = null,
                            thumbnailSource = null,
                            blurhash = null,
                            isAnimated = request.mimeType.equals("image/gif", ignoreCase = true) ||
                                request.mimeType.equals("image/webp", ignoreCase = true),
                        ),
                        thumbnailSource = null,
                    )

                    AttachmentType.VIDEO -> AttachmentKind.Video(
                        videoInfo = VideoInfo(
                            duration = request.durationMs?.takeIf { it > 0L }?.let { Duration.ofMillis(it) },
                            height = height?.toULong(),
                            width = width?.toULong(),
                            mimetype = request.mimeType,
                            size = actualSize.takeIf { it > 0L }?.toULong(),
                            thumbnailInfo = null,
                            thumbnailSource = null,
                            blurhash = null,
                            circle = false,
                        ),
                        thumbnailSource = null,
                    )

                    AttachmentType.AUDIO -> AttachmentKind.Audio(
                        audioInfo = AudioInfo(
                            duration = request.durationMs?.takeIf { it > 0L }?.let { Duration.ofMillis(it) },
                            size = actualSize.takeIf { it > 0L }?.toULong(),
                            mimetype = request.mimeType,
                        ),
                    )

                    AttachmentType.VOICE -> AttachmentKind.Voice(
                        audioInfo = AudioInfo(
                            duration = request.durationMs?.takeIf { it > 0L }?.let { Duration.ofMillis(it) },
                            size = actualSize.takeIf { it > 0L }?.toULong(),
                            mimetype = request.mimeType,
                        ),
                        waveform = emptyList(),
                    )

                    AttachmentType.FILE -> AttachmentKind.File(
                        fileInfo = FileInfo(
                            mimetype = request.mimeType,
                            size = actualSize.takeIf { it > 0L }?.toULong(),
                            thumbnailInfo = null,
                            thumbnailSource = null,
                        ),
                    )
                }

                val joinHandle = holder.timeline.sendAttachment(uploadParams, kind)
                joinHandle.join()
            } finally {
                stagedDir.deleteRecursively()
            }
        }
    }

    override suspend fun sendSticker(
        roomId: String,
        sticker: StickerItem,
        replyToEventId: String?,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val room = requireRoom(roomId)

            val resolvedMxcUrl = sticker.mxcUrl?.takeIf { it.startsWith("mxc://") } ?: run {
                val bytes = readStickerBytesForUpload(sticker)
                    ?: throw IllegalStateException("Sticker has no mxcUrl, local cache file, or downloadable remoteUrl")
                val mime = sticker.mimeType.ifBlank { "image/webp" }
                val ext = when (mime.lowercase().substringBefore(';').trim()) {
                    "video/webm" -> "webm"
                    "image/png" -> "png"
                    "image/gif" -> "gif"
                    "image/jpeg", "image/jpg" -> "jpg"
                    else -> "webp"
                }
                uploadMediaBytes(
                    bytes = bytes,
                    fileName = "${sticker.id.ifBlank { "sticker" }}.$ext",
                    mimeType = mime,
                ).getOrThrow()
            }

            val readySticker = sticker.copy(mxcUrl = resolvedMxcUrl)
            val contentJson = StickerEventCodec.encodeStickerEventJson(
                sticker = readySticker,
                replyToEventId = replyToEventId,
            )
            room.sendRaw(StickerEventCodec.EVENT_TYPE_STICKER, contentJson, null)
            Unit
        }
    }

    // -------------------------------------------------------------------------
    // Media & Account Data
    // -------------------------------------------------------------------------

    override suspend fun uploadMediaBytes(
        bytes: ByteArray,
        fileName: String,
        mimeType: String,
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val client = requireClient()
            require(bytes.isNotEmpty()) { "Cannot upload empty media bytes" }
            client.uploadMedia(mimeType.ifBlank { "application/octet-stream" }, bytes, null)
        }
    }

    override fun downloadMedia(
        mxcUrl: String,
        suggestedFileName: String,
        mimeType: String?,
    ): Flow<DownloadProgress> = flow {
        emit(DownloadProgress.Downloading(0f))
        val targetFile = buildMediaCacheFile(mxcUrl, suggestedFileName)
        if (targetFile.exists() && targetFile.length() > 0L) {
            emit(DownloadProgress.Downloaded(targetFile.absolutePath, mimeType))
            return@flow
        }

        // 0. Prefer Matrix Rust SDK getMediaContent(MediaSource) when available:
        //    transparently handles authenticated media AND decrypts E2EE attachments.
        val activeClient = matrixClient
        val mediaSource = mediaSourcesByMxc[mxcUrl]
        if (activeClient != null && mediaSource != null) {
            val sdkResult = runCatching {
                emit(DownloadProgress.Downloading(0.25f))
                val bytes = activeClient.getMediaContent(mediaSource, null)
                val partFile = File(targetFile.parentFile, "${targetFile.name}.${UUID.randomUUID()}.part")
                try {
                    partFile.writeBytes(bytes)
                    if (!partFile.renameTo(targetFile)) {
                        partFile.copyTo(targetFile, overwrite = true)
                        partFile.delete()
                    }
                } catch (t: Throwable) {
                    partFile.delete()
                    throw t
                }
                emit(DownloadProgress.Downloading(1f))
                targetFile.absolutePath
            }
            if (sdkResult.isSuccess) {
                emit(DownloadProgress.Downloaded(targetFile.absolutePath, mimeType))
                return@flow
            }
        }

        val homeserver = currentHomeserverUrl ?: matrixClient?.homeserver()
        val accessToken = currentAccessTokenValue

        // 1. Try authenticated Matrix media endpoint (_matrix/client/v1/media/download/...)
        //    with automatic fallback to legacy endpoint (_matrix/media/v3/download/...).
        val authUrl = MatrixFormatUtils.resolveMxcUrl(
            homeserverUrl = homeserver,
            mxcUrl = mxcUrl,
            useAuthenticatedEndpoint = true,
        )
        val legacyUrl = MatrixFormatUtils.resolveMxcUrl(
            homeserverUrl = homeserver,
            mxcUrl = mxcUrl,
            useAuthenticatedEndpoint = false,
        )

        val candidateUrls = listOfNotNull(authUrl, legacyUrl).distinct()
        var lastError: String? = null

        for (url in candidateUrls) {
            val downloaded = runCatching {
                downloadUrlToFile(
                    url = url,
                    accessToken = accessToken,
                    targetFile = targetFile,
                    onProgress = { progress -> emit(DownloadProgress.Downloading(progress)) },
                )
            }
            if (downloaded.isSuccess && downloaded.getOrNull() != null) {
                val detectedMime = downloaded.getOrNull()?.takeIf { it.isNotBlank() } ?: mimeType
                emit(DownloadProgress.Downloaded(targetFile.absolutePath, detectedMime))
                return@flow
            } else {
                lastError = downloaded.exceptionOrNull()?.message
            }
        }

        // 2. Fallback to Matrix Rust SDK media content fetch (handles encrypted / SDK-cached media)
        val client = matrixClient
        if (client != null && mxcUrl.startsWith("mxc://")) {
            val sdkResult = runCatching {
                val source = MediaSource.fromUrl(mxcUrl)
                val bytes = client.getMediaContent(
                    source,
                    object : ProgressWatcher {
                        override fun transmissionProgress(progress: TransmissionProgress) {
                            // Progress callback from FFI thread
                        }
                    },
                )
                val partFile = File(targetFile.parentFile, "${targetFile.name}.part")
                partFile.writeBytes(bytes)
                if (!partFile.renameTo(targetFile)) {
                    targetFile.writeBytes(bytes)
                    partFile.delete()
                }
            }
            if (sdkResult.isSuccess && targetFile.exists() && targetFile.length() > 0L) {
                emit(DownloadProgress.Downloaded(targetFile.absolutePath, mimeType))
                return@flow
            } else {
                lastError = sdkResult.exceptionOrNull()?.message ?: lastError
            }
        }

        emit(DownloadProgress.Failed(lastError ?: "Failed to download media"))
    }.flowOn(Dispatchers.IO)

    override fun resolveMxcUrl(
        mxcUrl: String?,
        width: Int?,
        height: Int?,
    ): String? {
        return MatrixFormatUtils.resolveMxcUrl(
            homeserverUrl = currentHomeserverUrl ?: matrixClient?.homeserver(),
            mxcUrl = mxcUrl,
            width = width,
            height = height,
            useAuthenticatedEndpoint = true,
        )
    }

    override suspend fun getAccountData(eventType: String): Result<String?> = withContext(Dispatchers.IO) {
        runCatching {
            val client = requireClient()
            client.accountData(eventType)
        }
    }

    override suspend fun setAccountData(eventType: String, jsonContent: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val client = requireClient()
            client.setAccountData(eventType, jsonContent)
        }
    }

    override suspend fun getRoomImagePacks(roomId: String): Result<List<StickerPack>> = withContext(Dispatchers.IO) {
        runCatching {
            val room = requireRoom(roomId)
            val hs = currentHomeserverUrl ?: matrixClient?.homeserver()
            val packsByKey = LinkedHashMap<String, StickerPack>()

            // 1. Native MSC2545 / im.ponies.room_emotes image packs from Matrix Rust SDK
            runCatching { room.roomImagePacks() }.getOrNull().orEmpty().forEach { sdkPack ->
                val mapped = TimelineMapper.mapImagePack(sdkPack, hs)
                if (mapped != null) {
                    packsByKey[mapped.shortName] = mapped
                }
            }

            // 2. Also inspect raw `m.room.image_pack` state events if any were missed
            runCatching { room.stateEvents(StateEventType.RoomImagePack) }.getOrNull().orEmpty()
                .forEach { stateEvent ->
                    val parsed = StickerEventCodec.parseRoomImagePackStateEvent(
                        stateKey = stateEvent.stateKey,
                        contentJson = stateEvent.contentJson,
                        homeserverUrl = hs,
                    )
                    if (parsed != null && !packsByKey.containsKey(parsed.shortName)) {
                        packsByKey[parsed.shortName] = parsed
                    }
                }

            packsByKey.values.toList()
        }
    }

    // -------------------------------------------------------------------------
    // Internal Helpers
    // -------------------------------------------------------------------------

    private suspend fun buildClient(homeserverUrl: String): Client {
        org.matrix.rustsdk.Android.ensureInitialized(appContext)
        val systemProxy = resolveSystemHttpProxy(homeserverUrl)

        suspend fun create(proxyUrl: String?): Client {
            val builder = ClientBuilder()
                .homeserverUrl(homeserverUrl)
                .sessionPaths(
                    dataPath = sessionStorage.dataDir.absolutePath,
                    cachePath = sessionStorage.cacheDir.absolutePath,
                )
                .slidingSyncVersionBuilder(SlidingSyncVersionBuilder.DISCOVER)
                .autoEnableBackups(true)
                .autoEnableCrossSigning(true)
                .backupDownloadStrategy(BackupDownloadStrategy.AFTER_DECRYPTION_FAILURE)
                .decryptionSettings(DecryptionSettings(TrustRequirement.UNTRUSTED))
                .enableAutomaticBackPagination(true)
            if (proxyUrl != null) {
                builder.httpSettings(
                    org.matrix.rustcomponents.sdk.HttpSettings(
                        proxy = proxyUrl,
                    ),
                )
            }
            return builder.build()
        }

        return if (systemProxy != null) {
            runCatching { create(systemProxy) }.getOrElse { err ->
                android.util.Log.w(
                    "VectogramClient",
                    "ClientBuilder failed with system proxy ($systemProxy), retrying without proxy: ${err.message}",
                )
                create(null)
            }
        } else {
            create(null)
        }
    }

    private fun resolveSystemHttpProxy(targetUrl: String): String? {
        return runCatching {
            val uri = java.net.URI(targetUrl)
            val proxies = java.net.ProxySelector.getDefault()?.select(uri).orEmpty()
            val proxy = proxies.firstOrNull { it.type() != java.net.Proxy.Type.DIRECT }
            val addr = proxy?.address() as? java.net.InetSocketAddress ?: return@runCatching null
            val rawHost = addr.hostString?.trim().orEmpty()
            if (rawHost.isEmpty() || addr.port !in 1..65535) return@runCatching null
            val formattedHost = if (rawHost.contains(':') && !rawHost.startsWith("[")) {
                "[$rawHost]"
            } else {
                rawHost
            }
            val scheme = if (proxy.type() == java.net.Proxy.Type.SOCKS) "socks5" else "http"
            "$scheme://$formattedHost:${addr.port}"
        }.getOrNull()
    }

    private fun attachClientLocked(client: Client) {
        matrixClient = client
        currentHomeserverUrl = client.homeserver()
        currentUserId = runCatching { client.userId() }.getOrNull()
        currentAccessTokenValue = runCatching { client.session().accessToken }.getOrNull()
    }

    private suspend fun disposeCurrentClientLocked(clearStorage: Boolean) {
        refreshRoomsJob?.cancel()
        refreshRoomsJob = null
        syncRestartJob?.cancel()
        syncRestartJob = null
        verificationControllerRetryJob?.cancel()
        verificationControllerRetryJob = null
        syncRestartAttempts = 0
        lastSyncServiceState = SyncServiceState.IDLE

        val handles = synchronized(activeTaskHandles) {
            activeTaskHandles.toList().also { activeTaskHandles.clear() }
        }
        handles.forEach { runCatching { it.cancel(); it.destroy() } }

        roomTimelines.keys.toList().forEach { closeRoomTimeline(it) }
        subscribedRoomIds.clear()
        userProfileCache.clear()
        roomDetailsCache.clear()
        attemptedRoomSenderFetches.clear()
        attemptedGlobalProfileFetches.clear()
        attemptedDirectRoomAvatarFetches.clear()
        roomListMutex.withLock { liveRoomEntries.clear() }

        runCatching { syncService?.stop() }
        runCatching { roomListController?.destroy() }
        runCatching { allRoomsList?.destroy() }
        runCatching { roomListService?.destroy() }
        runCatching { syncService?.destroy() }
        runCatching { verificationController?.setDelegate(null) }
        runCatching { verificationController?.destroy() }
        runCatching { matrixClient?.destroy() }

        roomListController = null
        allRoomsList = null
        roomListService = null
        syncService = null
        verificationController = null
        matrixClient = null
        currentHomeserverUrl = null
        currentUserId = null
        currentAccessTokenValue = null
        savedMessagesRoomId = null
        pendingIncomingVerification = null
        currentFlowId = ""
        localDrafts.clear()

        if (clearStorage) {
            sessionStorage.clearAll()
        }
    }

    private suspend fun startSlidingSync(client: Client, homeserver: String): Boolean {
        return runCatching {
            val service = client.syncService()
                .withRoomListTimelineLimit(20u)
                .finish()
            syncService = service
            syncRestartAttempts = 0

            val stateHandle = service.state(object : SyncServiceStateObserver {
                override fun onUpdate(state: SyncServiceState) {
                    lastSyncServiceState = state
                    when (state) {
                        SyncServiceState.RUNNING -> {
                            syncRestartAttempts = 0
                            syncRestartJob?.cancel()
                            scope.launch {
                                applyRoomSubscriptions()
                                if (verificationController == null) {
                                    runCatching { ensureVerificationController(client) }
                                }
                            }
                            scheduleRoomRefresh()
                        }
                        SyncServiceState.ERROR,
                        SyncServiceState.TERMINATED,
                        SyncServiceState.OFFLINE,
                        -> {
                            android.util.Log.w("VectogramSync", "SyncService entered $state, scheduling auto-restart")
                            scheduleSyncRestart(service)
                        }
                        SyncServiceState.IDLE -> Unit
                    }
                }
            })
            registerTaskHandle(stateHandle)

            val rlService = service.roomListService()
            roomListService = rlService

            val rlStateHandle = rlService.state(object : RoomListServiceStateListener {
                override fun onUpdate(state: RoomListServiceState) {
                    if (state == RoomListServiceState.RUNNING) {
                        scope.launch { applyRoomSubscriptions() }
                        scheduleRoomRefresh()
                    }
                }
            })
            registerTaskHandle(rlStateHandle)

            val allRooms = rlService.allRooms()
            allRoomsList = allRooms

            val loadingResult = allRooms.loadingState(object : RoomListLoadingStateListener {
                override fun onUpdate(state: RoomListLoadingState) {
                    if (state is RoomListLoadingState.Loaded) {
                        val currentAuth = _authState.value
                        if (currentAuth is AuthSessionState.SyncingInitial) {
                            _authState.value = currentAuth.copy(
                                progress = 0.75f,
                                stage = InitialSyncStage.SYNCING_ROOMS,
                                syncedRooms = state.maximumNumberOfRooms?.toInt() ?: _rooms.value.size,
                                homeserver = homeserver,
                            )
                        }
                        scheduleRoomRefresh()
                    }
                }
            })
            registerTaskHandle(loadingResult.stateStream)

            val entriesResult = allRooms.entriesWithDynamicAdapters(
                pageSize = 200u,
                listener = object : RoomListEntriesListener {
                    override fun onUpdate(roomEntriesUpdate: List<RoomListEntriesUpdate>) {
                        scope.launch {
                            applyRoomListUpdates(roomEntriesUpdate)
                        }
                    }
                },
            )
            val controller = entriesResult.controller()
            roomListController = controller
            controller.setFilter(
                RoomListEntriesDynamicFilterKind.All(
                    listOf(
                        RoomListEntriesDynamicFilterKind.NonLeft,
                        RoomListEntriesDynamicFilterKind.NonSpace,
                    ),
                ),
            )
            registerTaskHandle(entriesResult.entriesStream())

            // Apply subscriptions for any rooms already opened while sync was starting up
            applyRoomSubscriptions()
            service.start()

            // Wait briefly for initial room entries to arrive
            withTimeoutOrNull(5_000L) {
                while (liveRoomEntries.isEmpty() && client.rooms().isEmpty()) {
                    delay(150L)
                }
            }
            true
        }.getOrDefault(false)
    }

    private fun scheduleSyncRestart(service: SyncService) {
        if (syncService !== service) return
        if (syncRestartJob?.isActive == true) return
        syncRestartJob = scope.launch {
            val attempt = syncRestartAttempts.coerceAtMost(4)
            syncRestartAttempts += 1
            val backoffMs = (2_000L shl attempt).coerceAtMost(20_000L)
            delay(backoffMs)
            if (syncService !== service) return@launch
            if (lastSyncServiceState == SyncServiceState.RUNNING) return@launch
            runCatching {
                service.start()
                applyRoomSubscriptions()
            }.onFailure { err ->
                android.util.Log.w("VectogramSync", "SyncService restart attempt $attempt failed", err)
            }
        }
    }

    private suspend fun startLegacySyncV2(client: Client, homeserver: String) {
        runCatching {
            client.syncOnceV2(SyncSettingsV2(timeoutMs = 15_000uL, fullState = true))
        }
        val handle = client.syncV2(
            SyncSettingsV2(timeoutMs = 30_000uL, fullState = false),
            object : SyncListenerV2 {
                override fun onUpdate(response: SyncResponseV2) {
                    val currentAuth = _authState.value
                    if (currentAuth is AuthSessionState.SyncingInitial) {
                        _authState.value = currentAuth.copy(
                            progress = 0.75f,
                            stage = InitialSyncStage.SYNCING_ROOMS,
                            syncedRooms = client.rooms().size,
                            homeserver = homeserver,
                        )
                    }
                    scheduleRoomRefresh()
                }
            },
        )
        registerTaskHandle(handle)
    }

    private suspend fun applyRoomListUpdates(updates: List<RoomListEntriesUpdate>) {
        roomListMutex.withLock {
            for (update in updates) {
                when (update) {
                    is RoomListEntriesUpdate.Reset -> {
                        liveRoomEntries.clear()
                        liveRoomEntries.addAll(update.values)
                    }

                    is RoomListEntriesUpdate.Append -> {
                        liveRoomEntries.addAll(update.values)
                    }

                    is RoomListEntriesUpdate.Clear -> {
                        liveRoomEntries.clear()
                    }

                    is RoomListEntriesUpdate.PushFront -> {
                        liveRoomEntries.add(0, update.value)
                    }

                    is RoomListEntriesUpdate.PushBack -> {
                        liveRoomEntries.add(update.value)
                    }

                    is RoomListEntriesUpdate.PopFront -> {
                        if (liveRoomEntries.isNotEmpty()) liveRoomEntries.removeAt(0)
                    }

                    is RoomListEntriesUpdate.PopBack -> {
                        if (liveRoomEntries.isNotEmpty()) liveRoomEntries.removeAt(liveRoomEntries.lastIndex)
                    }

                    is RoomListEntriesUpdate.Insert -> {
                        val idx = update.index.toInt().coerceIn(0, liveRoomEntries.size)
                        liveRoomEntries.add(idx, update.value)
                    }

                    is RoomListEntriesUpdate.Set -> {
                        val idx = update.index.toInt()
                        if (idx in liveRoomEntries.indices) {
                            liveRoomEntries[idx] = update.value
                        }
                    }

                    is RoomListEntriesUpdate.Remove -> {
                        val idx = update.index.toInt()
                        if (idx in liveRoomEntries.indices) {
                            liveRoomEntries.removeAt(idx)
                        }
                    }

                    is RoomListEntriesUpdate.Truncate -> {
                        val len = update.length.toInt().coerceIn(0, liveRoomEntries.size)
                        while (liveRoomEntries.size > len) {
                            liveRoomEntries.removeAt(liveRoomEntries.lastIndex)
                        }
                    }
                }
            }
        }
        scheduleRoomRefresh()
    }

    private fun scheduleRoomRefresh() {
        refreshRoomsJob?.cancel()
        refreshRoomsJob = scope.launch {
            delay(80L)
            refreshRoomSummaries()
        }
    }

    private suspend fun refreshRoomSummaries() {
        val client = matrixClient ?: return
        val ownId = currentUserId ?: runCatching { client.userId() }.getOrNull().orEmpty()
        val hs = currentHomeserverUrl ?: client.homeserver()

        val roomSnapshot: List<Room> = roomListMutex.withLock {
            if (liveRoomEntries.isNotEmpty()) {
                liveRoomEntries.toList()
            } else {
                runCatching { client.rooms() }.getOrDefault(emptyList())
            }
        }

        val summaries = ArrayList<RoomSummary>(roomSnapshot.size)
        val seenIds = HashSet<String>(roomSnapshot.size)

        for (room in roomSnapshot) {
            val roomId = runCatching { room.id() }.getOrNull() ?: continue
            if (!seenIds.add(roomId)) continue
            if (runCatching { room.isSpace() }.getOrDefault(false)) continue
            val membership = runCatching { room.membership() }.getOrNull()
            if (membership == Membership.LEFT || membership == Membership.BANNED) continue

            val info = runCatching { room.roomInfo() }.getOrNull() ?: continue
            val latestEvent = runCatching { room.latestEvent() }.getOrNull()
            val draft = localDrafts[roomId]
                ?: runCatching { room.loadComposerDraft(null)?.plainText }.getOrNull()

            val isSaved = savedMessagesRoomId == roomId || (
                info.joinedMembersCount.toInt() == 1 &&
                    (info.rawName.equals("Saved Messages", ignoreCase = true) || info.rawName == "收藏夹")
                )
            if (isSaved && savedMessagesRoomId == null) {
                savedMessagesRoomId = roomId
            }

            var summary = TimelineMapper.mapRoomSummary(
                roomInfo = info,
                latestEvent = latestEvent,
                draftText = draft,
                ownUserId = ownId,
                homeserverUrl = hs,
                isSavedMessages = isSaved,
            )
            if (summary.isDirect && summary.avatarMxcUrl.isNullOrBlank()) {
                var targetUserId = summary.directUserId
                var fallbackMxc = targetUserId?.let { userProfileCache[it]?.avatarMxcUrl }
                if (fallbackMxc.isNullOrBlank()) {
                    val localMembers = runCatching { collectRoomMembers(room.membersNoSync()) }.getOrNull()
                    val peer = localMembers?.firstOrNull { it.userId != ownId }
                    if (peer != null) {
                        if (targetUserId.isNullOrBlank()) {
                            targetUserId = peer.userId
                        }
                        val peerMxc = peer.avatarUrl?.takeIf { it.isNotBlank() }
                        val peerName = peer.displayName?.takeIf { it.isNotBlank() }
                            ?: peer.userId.removePrefix("@").substringBefore(':')
                        cacheUserProfile(
                            MatrixUserProfile(
                                userId = peer.userId,
                                displayName = peerName,
                                avatarMxcUrl = peerMxc,
                                resolvedAvatarUrl = MatrixFormatUtils.resolveMxcUrl(hs, peerMxc, 128, 128),
                            ),
                        )
                        fallbackMxc = peerMxc ?: userProfileCache[peer.userId]?.avatarMxcUrl
                    }
                }
                if (!fallbackMxc.isNullOrBlank() || targetUserId != summary.directUserId) {
                    summary = summary.copy(
                        directUserId = targetUserId,
                        avatarMxcUrl = fallbackMxc ?: summary.avatarMxcUrl,
                        resolvedAvatarUrl = MatrixFormatUtils.resolveMxcUrl(hs, fallbackMxc, 128, 128)
                            ?: summary.resolvedAvatarUrl,
                    )
                }
                if (summary.avatarMxcUrl.isNullOrBlank() &&
                    !targetUserId.isNullOrBlank() &&
                    attemptedDirectRoomAvatarFetches.add(roomId)
                ) {
                    val uid = targetUserId
                    scope.launch {
                        fetchDirectPeerProfileAsync(room, uid, hs)
                    }
                }
            }
            if (summary.isDirect && !summary.directUserId.isNullOrBlank() && summary.name.isNotBlank()) {
                cacheUserProfile(
                    MatrixUserProfile(
                        userId = summary.directUserId!!,
                        displayName = summary.name,
                        avatarMxcUrl = summary.avatarMxcUrl,
                        resolvedAvatarUrl = summary.resolvedAvatarUrl,
                    ),
                )
            }
            summaries.add(summary)
        }

        // Pinned first, then latest message timestamp descending, then name ascending
        val sorted = summaries.sortedWith(
            compareByDescending<RoomSummary> { it.isPinned }
                .thenByDescending { it.lastMessageTimestamp }
                .thenBy { it.name.lowercase() },
        )
        _rooms.value = sorted
    }

    private suspend fun setupEncryptionAndVerification(client: Client) {
        val encryption = client.encryption()

        val verifyHandle = encryption.verificationStateListener(object : VerificationStateListener {
            override fun onUpdate(status: SdkVerificationState) {
                scope.launch {
                    updateAuthSessionSecurity(
                        isVerified = status == SdkVerificationState.VERIFIED,
                        recoveryState = mapRecoveryState(encryption.recoveryState()),
                    )
                    if (verificationController == null) {
                        runCatching { ensureVerificationController(client) }
                    }
                }
            }
        })
        registerTaskHandle(verifyHandle)

        val recoveryHandle = encryption.recoveryStateListener(object : RecoveryStateListener {
            override fun onUpdate(status: SdkRecoveryState) {
                scope.launch {
                    updateAuthSessionSecurity(
                        isVerified = encryption.verificationState() == SdkVerificationState.VERIFIED,
                        recoveryState = mapRecoveryState(status),
                    )
                }
            }
        })
        registerTaskHandle(recoveryHandle)

        ensureVerificationControllerAsync(client)
    }

    private fun ensureVerificationControllerAsync(client: Client) {
        if (verificationController != null) return
        if (verificationControllerRetryJob?.isActive == true) return
        verificationControllerRetryJob = scope.launch {
            val delaysMs = longArrayOf(0L, 1_500L, 3_500L, 6_000L)
            for (waitMs in delaysMs) {
                if (matrixClient !== client || verificationController != null) return@launch
                if (waitMs > 0L) delay(waitMs)
                val ok = runCatching { ensureVerificationController(client) }.isSuccess
                if (ok) return@launch
            }
        }
    }

    private suspend fun ensureVerificationController(client: Client): SessionVerificationController {
        verificationController?.let { return it }
        return verificationMutex.withLock {
            verificationController?.let { return@withLock it }
            val controller = runCatching {
                client.getSessionVerificationController()
            }.recoverCatching {
                // On fresh logins, own user identity may still be finishing E2EE initialization.
                withTimeoutOrNull(4_000L) {
                    runCatching { client.encryption().waitForE2eeInitializationTasks() }
                }
                client.getSessionVerificationController()
            }.getOrThrow()

            controller.setDelegate(object : SessionVerificationControllerDelegate {
                override fun didReceiveVerificationRequest(details: SessionVerificationRequestDetails) {
                    pendingIncomingVerification = details
                    currentFlowId = details.flowId
                    val deviceLabel = details.deviceDisplayName
                        ?.takeIf { it.isNotBlank() && it != details.deviceId }
                        ?.let { "$it (${details.deviceId})" }
                        ?: details.deviceId
                    _verificationState.value = VerificationState.Requested(
                        flowId = details.flowId,
                        otherUserId = details.senderProfile.userId,
                        otherDeviceId = deviceLabel,
                        isIncoming = true,
                    )
                }

                override fun didAcceptVerificationRequest() {
                    val activeFlow = currentFlowId.ifBlank { "active" }
                    val current = _verificationState.value
                    if (current !is VerificationState.ShowingSas &&
                        current !is VerificationState.WaitingForOther &&
                        current !is VerificationState.Completed
                    ) {
                        _verificationState.value = VerificationState.Ready(flowId = activeFlow)
                        // Automatically start SAS key exchange once the peer accepts our request,
                        // matching Element X / Telegram smooth verification UX.
                        scope.launch {
                            runCatching { controller.startSasVerification() }
                                .onFailure { err ->
                                    android.util.Log.w("VectogramVerify", "Auto startSasVerification failed", err)
                                }
                        }
                    }
                }

                override fun didStartSasVerification() {
                    val current = _verificationState.value
                    if (current !is VerificationState.ShowingSas &&
                        current !is VerificationState.WaitingForOther &&
                        current !is VerificationState.Completed
                    ) {
                        _verificationState.value = VerificationState.Ready(
                            flowId = currentFlowId.ifBlank { "active" },
                        )
                    }
                }

                override fun didReceiveVerificationData(data: SessionVerificationData) {
                    val activeFlow = currentFlowId.ifBlank { "active" }
                    when (data) {
                        is SessionVerificationData.Emojis -> {
                            val emojis = data.emojis.map { emoji ->
                                SasEmoji(
                                    symbol = emoji.symbol(),
                                    description = emoji.description(),
                                )
                            }
                            _verificationState.value = VerificationState.ShowingSas(
                                flowId = activeFlow,
                                emojis = emojis,
                            )
                        }

                        is SessionVerificationData.Decimals -> {
                            _verificationState.value = VerificationState.ShowingSas(
                                flowId = activeFlow,
                                emojis = emptyList(),
                                decimals = data.values.map { it.toInt() },
                            )
                        }
                    }
                }

                override fun didFail() {
                    pendingIncomingVerification = null
                    val cancelInfo = runCatching {
                        controller.sasCancelInfo() ?: controller.requestCancelInfo()
                    }.getOrNull()
                    val reason = cancelInfo?.reason?.takeIf { it.isNotBlank() } ?: "Verification failed"
                    _verificationState.value = VerificationState.Failed(reason)
                }

                override fun didCancel() {
                    pendingIncomingVerification = null
                    val cancelInfo = runCatching {
                        controller.sasCancelInfo() ?: controller.requestCancelInfo()
                    }.getOrNull()
                    val reason = cancelInfo?.reason?.takeIf { it.isNotBlank() } ?: "Verification cancelled"
                    _verificationState.value = VerificationState.Cancelled(reason)
                }

                override fun didFinish() {
                    pendingIncomingVerification = null
                    _verificationState.value = VerificationState.Completed
                    scope.launch {
                        withTimeoutOrNull(3_000L) {
                            runCatching { client.encryption().waitForE2eeInitializationTasks() }
                        }
                        runCatching { refreshSecurityStatusInternal(client) }
                        delay(1_200L)
                        runCatching { refreshSecurityStatusInternal(client) }
                    }
                }
            })
            verificationController = controller
            controller
        }
    }

    private suspend fun refreshSecurityStatusInternal(client: Client) {
        val encryption = client.encryption()
        val isVerified = encryption.verificationState() == SdkVerificationState.VERIFIED
        val recoveryState = mapRecoveryState(encryption.recoveryState())
        updateAuthSessionSecurity(isVerified = isVerified, recoveryState = recoveryState)
    }

    private fun updateAuthSessionSecurity(
        isVerified: Boolean,
        recoveryState: RecoveryState,
    ) {
        val current = _authState.value
        if (current is AuthSessionState.Ready) {
            _authState.value = AuthSessionState.Ready(
                current.session.copy(
                    isVerified = isVerified,
                    recoveryState = recoveryState,
                ),
            )
        }
    }

    private suspend fun buildUserSession(client: Client): UserSession {
        val userId = client.userId()
        val deviceId = client.deviceId()
        val homeserverUrl = client.homeserver()
        val displayName = runCatching { client.displayName() }.getOrNull()
            ?.takeIf { it.isNotBlank() }
            ?: userId.removePrefix("@").substringBefore(':')
        val avatarMxc = runCatching { client.cachedAvatarUrl() ?: client.avatarUrl() }.getOrNull()
        val encryption = client.encryption()
        val isVerified = runCatching {
            encryption.verificationState() == SdkVerificationState.VERIFIED
        }.getOrDefault(false)
        val recoveryState = runCatching {
            mapRecoveryState(encryption.recoveryState())
        }.getOrDefault(RecoveryState.UNKNOWN)

        return UserSession(
            userId = userId,
            displayName = displayName,
            avatarMxcUrl = avatarMxc,
            resolvedAvatarUrl = MatrixFormatUtils.resolveMxcUrl(homeserverUrl, avatarMxc, 128, 128),
            homeserverUrl = homeserverUrl,
            deviceId = deviceId,
            isVerified = isVerified,
            recoveryState = recoveryState,
        )
    }

    private fun mapRecoveryState(state: SdkRecoveryState): RecoveryState {
        return when (state) {
            SdkRecoveryState.UNKNOWN -> RecoveryState.UNKNOWN
            SdkRecoveryState.ENABLED -> RecoveryState.ENABLED
            SdkRecoveryState.DISABLED -> RecoveryState.DISABLED
            SdkRecoveryState.INCOMPLETE -> RecoveryState.INCOMPLETE
        }
    }

    private suspend fun getOrCreateTimelineHolder(roomId: String): RoomTimelineHolder {
        roomTimelines[roomId]?.let { return it }
        return timelineMapMutex.withLock {
            roomTimelines[roomId]?.let { return@withLock it }
            val room = requireRoom(roomId)
            val timeline = room.timeline()
            val ownId = currentUserId ?: runCatching { requireClient().userId() }.getOrDefault("")
            val hs = currentHomeserverUrl ?: runCatching { requireClient().homeserver() }.getOrNull()

            val holder = RoomTimelineHolder(
                roomId = roomId,
                timeline = timeline,
                ownUserId = ownId,
                homeserverUrl = hs,
                scope = scope,
                onMediaSourceDiscovered = { mxc, source -> mediaSourcesByMxc[mxc] = source },
                onUserProfileDiscovered = ::cacheUserProfile,
                onReplyDetailsMissing = { eventId ->
                    scope.launch {
                        runCatching { timeline.fetchDetailsForEvent(eventId) }
                    }
                },
                onSenderProfilesMissing = { missingUserIds ->
                    fetchMissingSenderProfiles(roomId, room, missingUserIds)
                },
            )
            holder.seedFromGlobalCache(userProfileCache)
            val handle = timeline.addListener(holder.listener)
            holder.listenerHandle = handle
            roomTimelines[roomId] = holder

            // Proactively load local cached room members first (instant, includes left members),
            // then fetch updated members from the homeserver.
            scope.launch {
                runCatching {
                    val cachedMembers = collectRoomMembers(room.membersNoSync())
                    if (cachedMembers.isNotEmpty()) {
                        holder.updateMembers(cachedMembers)
                    }
                }
                runCatching { timeline.fetchMembers() }
                runCatching {
                    val remoteMembers = collectRoomMembers(room.members())
                    if (remoteMembers.isNotEmpty()) {
                        holder.updateMembers(remoteMembers)
                    }
                }
            }
            holder
        }
    }

    private suspend fun collectRoomMembers(
        membersIter: org.matrix.rustcomponents.sdk.RoomMembersIterator,
    ): List<RoomMember> {
        val collected = mutableListOf<RoomMember>()
        try {
            while (true) {
                val chunk = membersIter.nextChunk(250u) ?: break
                if (chunk.isEmpty()) break
                collected.addAll(chunk)
            }
        } finally {
            runCatching { membersIter.destroy() }
        }
        return collected
    }

    private suspend fun fetchDirectPeerProfileAsync(
        room: Room,
        userId: String,
        homeserverUrl: String?,
    ) {
        val updated = resolveMemberOrGlobalProfile(room, userId, homeserverUrl) ?: return
        if (!updated.avatarMxcUrl.isNullOrBlank()) {
            scheduleRoomRefresh()
        }
    }

    private fun fetchMissingSenderProfiles(
        roomId: String,
        room: Room,
        missingUserIds: List<String>,
    ) {
        val holder = roomTimelines[roomId] ?: return
        val hs = currentHomeserverUrl ?: runCatching { matrixClient?.homeserver() }.getOrNull()
        val toFetch = ArrayList<String>()
        val immediateHits = HashMap<String, Pair<String?, String?>>()

        for (userId in missingUserIds) {
            if (userId.isBlank()) continue
            val globalCached = userProfileCache[userId]
            if (globalCached != null && !globalCached.avatarMxcUrl.isNullOrBlank()) {
                immediateHits[userId] = globalCached.displayName to globalCached.avatarMxcUrl
                continue
            }
            if (attemptedRoomSenderFetches.add("$roomId|$userId")) {
                toFetch.add(userId)
            }
        }

        if (immediateHits.isNotEmpty()) {
            holder.mergeProfilePairs(immediateHits, debounce = false)
        }

        for (userId in toFetch) {
            scope.launch {
                val resolved = resolveMemberOrGlobalProfile(room, userId, hs) ?: return@launch
                if (!resolved.avatarMxcUrl.isNullOrBlank() || resolved.displayName.isNotBlank()) {
                    holder.mergeProfilePairs(
                        mapOf(userId to (resolved.displayName to resolved.avatarMxcUrl)),
                        debounce = true,
                    )
                }
            }
        }
    }

    private suspend fun resolveMemberOrGlobalProfile(
        room: Room,
        userId: String,
        homeserverUrl: String?,
    ): MatrixUserProfile? = profileFetchSemaphore.withPermit {
        val client = matrixClient ?: return@withPermit null
        var displayName: String? = null
        var avatarMxc: String? = null

        val roomMember = runCatching { room.member(userId) }.getOrNull()
        if (roomMember != null) {
            displayName = roomMember.displayName?.takeIf { it.isNotBlank() }
            avatarMxc = roomMember.avatarUrl?.takeIf { it.isNotBlank() }
        }
        if (avatarMxc.isNullOrBlank()) {
            avatarMxc = runCatching { room.memberAvatarUrl(userId) }
                .getOrNull()
                ?.takeIf { it.isNotBlank() }
        }
        if (displayName.isNullOrBlank()) {
            displayName = runCatching { room.memberDisplayName(userId) }
                .getOrNull()
                ?.takeIf { it.isNotBlank() }
        }
        if (avatarMxc.isNullOrBlank() && attemptedGlobalProfileFetches.add(userId)) {
            val globalProfile = runCatching { client.getProfile(userId) }.getOrNull()
            if (globalProfile != null) {
                if (displayName.isNullOrBlank()) {
                    displayName = globalProfile.displayName?.takeIf { it.isNotBlank() }
                }
                avatarMxc = globalProfile.avatarUrl?.takeIf { it.isNotBlank() }
            }
        }
        if (displayName.isNullOrBlank() && avatarMxc.isNullOrBlank()) {
            return@withPermit null
        }
        val profile = MatrixUserProfile(
            userId = userId,
            displayName = displayName ?: userId.removePrefix("@").substringBefore(':'),
            avatarMxcUrl = avatarMxc,
            resolvedAvatarUrl = MatrixFormatUtils.resolveMxcUrl(homeserverUrl, avatarMxc, 128, 128),
        )
        cacheUserProfile(profile)
        profile
    }

    private fun closeRoomTimeline(roomId: String) {
        val holder = roomTimelines.remove(roomId) ?: return
        holder.close()
    }

    private fun requireClient(): Client {
        return matrixClient ?: throw IllegalStateException("Matrix client is not logged in")
    }

    private fun requireRoom(roomId: String): Room {
        val client = requireClient()
        return runCatching { roomListService?.room(roomId) }.getOrNull()
            ?: runCatching { client.getRoom(roomId) }.getOrNull()
            ?: throw IllegalArgumentException("Room not found: $roomId")
    }

    private fun buildTextMessageContent(
        plainText: String,
        formattedHtml: String?,
    ): RoomMessageEventContentWithoutRelation {
        val html = formattedHtml?.takeIf { it.isNotBlank() }
            ?: MatrixFormatUtils.markdownToMatrixHtmlIfFormatted(plainText)
        return if (html != null) {
            messageEventContentFromHtml(body = plainText, htmlBody = html)
        } else {
            messageEventContentNew(
                MessageType.Text(
                    TextMessageContent(body = plainText, formatted = null),
                ),
            )
        }
    }

    private fun toEventOrTransactionId(id: String): EventOrTransactionId {
        return if (id.startsWith("$")) {
            EventOrTransactionId.EventId(id)
        } else {
            EventOrTransactionId.TransactionId(id)
        }
    }

    private fun copyUriOrFileToTemp(uriString: String, targetFile: File) {
        val uri = Uri.parse(uriString)
        val inputStream = when {
            uri.scheme.equals("content", ignoreCase = true) -> {
                appContext.contentResolver.openInputStream(uri)
                    ?: throw IllegalStateException("Unable to open SAF URI: $uriString")
            }

            uri.scheme.equals("file", ignoreCase = true) -> {
                val path = uri.path ?: throw IllegalStateException("Invalid file URI: $uriString")
                File(path).inputStream()
            }

            else -> {
                val plainFile = File(uriString)
                if (plainFile.exists()) {
                    plainFile.inputStream()
                } else {
                    appContext.contentResolver.openInputStream(uri)
                        ?: throw IllegalStateException("Unable to read attachment source: $uriString")
                }
            }
        }
        inputStream.use { input ->
            FileOutputStream(targetFile).use { output ->
                input.copyTo(output, bufferSize = 16 * 1024)
            }
        }
    }

    private fun readStickerBytesForUpload(sticker: StickerItem): ByteArray? {
        sticker.localCachePath?.let { path ->
            val file = File(path)
            if (file.exists() && file.length() > 0L) {
                return file.readBytes()
            }
        }
        val remoteUrl = sticker.remoteUrl?.takeIf {
            it.startsWith("https://", ignoreCase = true) || it.startsWith("http://", ignoreCase = true)
        } ?: return null

        val request = Request.Builder().url(remoteUrl).get().build()
        return okHttpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return@use null
            response.body?.bytes()
        }
    }

    private suspend fun downloadUrlToFile(
        url: String,
        accessToken: String?,
        targetFile: File,
        onProgress: suspend (Float) -> Unit,
    ): String? {
        val reqBuilder = Request.Builder().url(url).get()
        if (!accessToken.isNullOrBlank()) {
            reqBuilder.header("Authorization", "Bearer $accessToken")
        }
        okHttpClient.newCall(reqBuilder.build()).execute().use { response ->
            if (!response.isSuccessful) {
                throw IllegalStateException("HTTP ${response.code} downloading $url")
            }
            val body = response.body ?: throw IllegalStateException("Empty response body")
            val contentLength = body.contentLength()
            val detectedMime = response.header("Content-Type")?.substringBefore(';')?.trim()
            val partFile = File(targetFile.parentFile, "${targetFile.name}.${UUID.randomUUID()}.part")

            try {
                body.byteStream().use { input ->
                    FileOutputStream(partFile).use { output ->
                        val buffer = ByteArray(16 * 1024)
                        var bytesReadTotal = 0L
                        var lastReported = 0f
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            output.write(buffer, 0, read)
                            bytesReadTotal += read
                            if (contentLength > 0L) {
                                val progress = (bytesReadTotal.toFloat() / contentLength.toFloat()).coerceIn(0f, 1f)
                                if (progress - lastReported >= 0.05f || progress >= 1f) {
                                    lastReported = progress
                                    onProgress(progress)
                                }
                            }
                        }
                    }
                }
                if (!partFile.renameTo(targetFile)) {
                    partFile.copyTo(targetFile, overwrite = true)
                    partFile.delete()
                }
                return detectedMime ?: ""
            } catch (t: Throwable) {
                partFile.delete()
                throw t
            }
        }
    }

    private fun buildMediaCacheFile(mxcUrl: String, suggestedFileName: String): File {
        val hash = sha256Hex(mxcUrl).take(24)
        val ext = suggestedFileName.substringAfterLast('.', "")
            .filter { it.isLetterOrDigit() }
            .take(10)
        val fileName = if (ext.isNotEmpty()) "${hash}.$ext" else hash
        return File(mediaCacheDir, fileName)
    }

    private fun sanitizeFileName(name: String): String {
        return name.replace(Regex("[/\\\\:*?\"<>|]"), "_").trim().ifBlank { "file" }
    }

    private fun sha256Hex(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray())
        return digest.joinToString("") { "%02x".format(it) }
    }

    private suspend fun loadSavedMessagesRoomIdFromAccountData(client: Client): String? {
        val raw = runCatching { client.accountData(ACCOUNT_DATA_SAVED_MESSAGES) }.getOrNull()
            ?: return null
        val parsedId = runCatching {
            json.parseToJsonElement(raw).jsonObject["room_id"]?.jsonPrimitive?.contentOrNull
        }.getOrNull()
        if (!parsedId.isNullOrBlank()) {
            savedMessagesRoomId = parsedId
        }
        return parsedId
    }

    private suspend fun saveSavedMessagesRoomIdToAccountData(client: Client, roomId: String) {
        val payload = buildJsonObject { put("room_id", roomId) }.toString()
        runCatching { client.setAccountData(ACCOUNT_DATA_SAVED_MESSAGES, payload) }
    }

    private fun registerTaskHandle(handle: TaskHandle) {
        synchronized(activeTaskHandles) {
            activeTaskHandles.add(handle)
        }
    }

    private class RoomTimelineHolder(
        private val roomId: String,
        val timeline: Timeline,
        private val ownUserId: String,
        private val homeserverUrl: String?,
        private val scope: CoroutineScope,
        private val onMediaSourceDiscovered: (String, MediaSource) -> Unit,
        private val onUserProfileDiscovered: (MatrixUserProfile) -> Unit,
        private val onReplyDetailsMissing: (String) -> Unit,
        private val onSenderProfilesMissing: (List<String>) -> Unit,
    ) {
        private val lock = Any()
        private val rawItems = mutableListOf<TimelineItem>()
        private val memberProfiles = HashMap<String, Pair<String?, String?>>()
        private val requestedReplyDetails = ConcurrentHashMap.newKeySet<String>()
        private val requestedSenderProfiles = ConcurrentHashMap.newKeySet<String>()
        private var debouncedRemapJob: Job? = null
        val messages = MutableStateFlow<List<TimelineMessage>>(emptyList())
        var listenerHandle: TaskHandle? = null

        fun seedFromGlobalCache(globalCache: Map<String, MatrixUserProfile>) {
            synchronized(lock) {
                for ((uid, profile) in globalCache) {
                    val name = profile.displayName.takeIf {
                        it.isNotBlank() && it != uid.removePrefix("@").substringBefore(':')
                    }
                    val avatar = profile.avatarMxcUrl?.takeIf { it.isNotBlank() }
                    if (name != null || avatar != null) {
                        mergeProfileLocked(uid, name, avatar)
                    }
                }
            }
        }

        private fun mergeProfileLocked(userId: String, incomingName: String?, incomingAvatar: String?): Boolean {
            val cleanName = incomingName?.takeIf { it.isNotBlank() }
            val cleanAvatar = incomingAvatar?.takeIf { it.isNotBlank() }
            val existing = memberProfiles[userId]
            val mergedName = cleanName ?: existing?.first
            val mergedAvatar = cleanAvatar ?: existing?.second
            val merged = mergedName to mergedAvatar
            if (existing != merged) {
                memberProfiles[userId] = merged
                return true
            }
            return false
        }

        fun mergeProfilePairs(
            profiles: Map<String, Pair<String?, String?>>,
            debounce: Boolean,
        ) {
            var changed = false
            synchronized(lock) {
                for ((uid, pair) in profiles) {
                    if (mergeProfileLocked(uid, pair.first, pair.second)) {
                        changed = true
                    }
                }
                if (!changed || rawItems.isEmpty()) return
                if (!debounce) {
                    val mapped = remapLocked()
                    cacheProfilesFromMessages(mapped)
                    messages.value = mapped
                    return
                }
            }
            debouncedRemapJob?.cancel()
            debouncedRemapJob = scope.launch {
                delay(120L)
                val mapped = synchronized(lock) {
                    if (rawItems.isEmpty()) return@launch
                    remapLocked()
                }
                cacheProfilesFromMessages(mapped)
                messages.value = mapped
            }
        }

        private fun remapLocked(): List<TimelineMessage> {
            return TimelineMapper.mapTimelineItems(
                roomId = roomId,
                items = rawItems,
                ownUserId = ownUserId,
                homeserverUrl = homeserverUrl,
                memberProfiles = HashMap(memberProfiles),
                onMediaSourceDiscovered = onMediaSourceDiscovered,
                onReplyDetailsMissing = ::requestReplyDetailsOnce,
            )
        }

        private fun detectAndRequestMissingSenders(mapped: List<TimelineMessage>) {
            val missing = LinkedHashSet<String>()
            for (msg in mapped) {
                if (msg.senderAvatarUrl.isNullOrBlank() && msg.senderId.isNotBlank()) {
                    if (requestedSenderProfiles.add(msg.senderId)) {
                        missing.add(msg.senderId)
                    }
                }
            }
            if (missing.isNotEmpty()) {
                onSenderProfilesMissing(missing.toList())
            }
        }

        fun snapshotMemberProfiles(hs: String?): List<RoomMemberProfile> = synchronized(lock) {
            memberProfiles.entries.map { (uid, pair) ->
                val name = pair.first?.takeIf { it.isNotBlank() } ?: uid.removePrefix("@").substringBefore(':')
                val avatarMxc = pair.second
                RoomMemberProfile(
                    userId = uid,
                    displayName = name,
                    avatarMxcUrl = avatarMxc,
                    resolvedAvatarUrl = MatrixFormatUtils.resolveMxcUrl(hs ?: homeserverUrl, avatarMxc, 128, 128),
                )
            }.sortedBy { it.displayName.lowercase() }
        }

        fun findCachedUserProfile(userId: String, hs: String?): MatrixUserProfile? {
            synchronized(lock) {
                memberProfiles[userId]?.let { (name, avatarMxc) ->
                    val display = name?.takeIf { it.isNotBlank() } ?: userId.removePrefix("@").substringBefore(':')
                    return MatrixUserProfile(
                        userId = userId,
                        displayName = display,
                        avatarMxcUrl = avatarMxc,
                        resolvedAvatarUrl = MatrixFormatUtils.resolveMxcUrl(hs ?: homeserverUrl, avatarMxc, 256, 256),
                    )
                }
            }
            val msg = messages.value.lastOrNull { it.senderId == userId } ?: return null
            return MatrixUserProfile(
                userId = userId,
                displayName = msg.senderName,
                avatarMxcUrl = null,
                resolvedAvatarUrl = msg.senderAvatarUrl,
            )
        }

        private fun cacheProfilesFromMessages(mapped: List<TimelineMessage>) {
            val seen = HashSet<String>()
            for (i in mapped.lastIndex downTo 0) {
                val msg = mapped[i]
                if (!seen.add(msg.senderId)) continue
                onUserProfileDiscovered(
                    MatrixUserProfile(
                        userId = msg.senderId,
                        displayName = msg.senderName,
                        avatarMxcUrl = null,
                        resolvedAvatarUrl = msg.senderAvatarUrl,
                    ),
                )
            }
        }

        private fun requestReplyDetailsOnce(eventId: String) {
            if (requestedReplyDetails.add(eventId)) {
                onReplyDetailsMissing(eventId)
            }
        }

        fun updateMembers(members: List<RoomMember>) {
            val mapped = synchronized(lock) {
                var changed = false
                for (member in members) {
                    val incomingName = member.displayName?.takeIf { it.isNotBlank() }
                    val incomingAvatar = member.avatarUrl?.takeIf { it.isNotBlank() }
                    if (mergeProfileLocked(member.userId, incomingName, incomingAvatar)) {
                        changed = true
                    }
                    val merged = memberProfiles[member.userId]
                    onUserProfileDiscovered(
                        MatrixUserProfile(
                            userId = member.userId,
                            displayName = merged?.first ?: member.userId.removePrefix("@").substringBefore(':'),
                            avatarMxcUrl = merged?.second,
                            resolvedAvatarUrl = MatrixFormatUtils.resolveMxcUrl(homeserverUrl, merged?.second, 128, 128),
                        ),
                    )
                }
                if (!changed || rawItems.isEmpty()) return
                remapLocked()
            }
            cacheProfilesFromMessages(mapped)
            messages.value = mapped
            detectAndRequestMissingSenders(mapped)
        }

        val listener = object : TimelineListener {
            override fun onUpdate(diff: List<TimelineDiff>) {
                val mapped = synchronized(lock) {
                    for (change in diff) {
                        when (change) {
                            is TimelineDiff.Reset -> {
                                rawItems.clear()
                                rawItems.addAll(change.values)
                            }

                            is TimelineDiff.Append -> {
                                rawItems.addAll(change.values)
                            }

                            is TimelineDiff.Clear -> {
                                rawItems.clear()
                            }

                            is TimelineDiff.PushFront -> {
                                rawItems.add(0, change.value)
                            }

                            is TimelineDiff.PushBack -> {
                                rawItems.add(change.value)
                            }

                            is TimelineDiff.PopFront -> {
                                if (rawItems.isNotEmpty()) rawItems.removeAt(0)
                            }

                            is TimelineDiff.PopBack -> {
                                if (rawItems.isNotEmpty()) rawItems.removeAt(rawItems.lastIndex)
                            }

                            is TimelineDiff.Insert -> {
                                val idx = change.index.toInt().coerceIn(0, rawItems.size)
                                rawItems.add(idx, change.value)
                            }

                            is TimelineDiff.Set -> {
                                val idx = change.index.toInt()
                                if (idx in rawItems.indices) {
                                    rawItems[idx] = change.value
                                }
                            }

                            is TimelineDiff.Remove -> {
                                val idx = change.index.toInt()
                                if (idx in rawItems.indices) {
                                    rawItems.removeAt(idx)
                                }
                            }

                            is TimelineDiff.Truncate -> {
                                val len = change.length.toInt().coerceIn(0, rawItems.size)
                                while (rawItems.size > len) {
                                    rawItems.removeAt(rawItems.lastIndex)
                                }
                            }
                        }
                    }
                    remapLocked()
                }
                cacheProfilesFromMessages(mapped)
                messages.value = mapped
                detectAndRequestMissingSenders(mapped)
            }
        }

        fun close() {
            debouncedRemapJob?.cancel()
            debouncedRemapJob = null
            runCatching { listenerHandle?.cancel(); listenerHandle?.destroy() }
            listenerHandle = null
            runCatching { timeline.destroy() }
        }
    }

    companion object {
        const val ACCOUNT_DATA_SAVED_MESSAGES = "com.vectogram.saved_messages"
    }
}
