package com.vectogram.feature.chats

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.vectogram.core.model.AppLanguage
import com.vectogram.core.model.AppThemeMode
import com.vectogram.core.model.AuthSessionState
import com.vectogram.core.model.CreateRoomRequest
import com.vectogram.core.model.MatrixClientRepository
import com.vectogram.core.model.MatrixUserProfile
import com.vectogram.core.model.PreferencesRepository
import com.vectogram.core.model.RoomSummary
import com.vectogram.core.model.StickerDiscoveryResult
import com.vectogram.core.model.StickerItem
import com.vectogram.core.model.StickerPack
import com.vectogram.core.model.StickerRepository
import com.vectogram.core.model.UserPreferences
import com.vectogram.core.model.UserSession
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Pure room sorter following Telegram Android 12.1.1 rules:
 * pinned chats stay at the top; both pinned and unpinned sections are sorted
 * by latest message timestamp descending, with deterministic name/id tie-breaking.
 */
fun sortRooms(rooms: List<RoomSummary>): List<RoomSummary> =
    rooms.sortedWith(
        compareByDescending<RoomSummary> { it.isPinned }
            .thenByDescending { it.lastMessageTimestamp }
            .thenBy { it.name.lowercase() }
            .thenBy { it.roomId },
    )

/**
 * Synchronous local filter for chats by room name, direct user ID, topic, or last preview.
 */
fun filterRooms(rooms: List<RoomSummary>, query: String): List<RoomSummary> {
    val trimmed = query.trim()
    if (trimmed.isEmpty()) return rooms
    return rooms.filter { room ->
        room.name.contains(trimmed, ignoreCase = true) ||
            (room.directUserId?.contains(trimmed, ignoreCase = true) == true) ||
            (room.topic?.contains(trimmed, ignoreCase = true) == true) ||
            room.lastMessagePreview.contains(trimmed, ignoreCase = true)
    }
}

/**
 * Returns true if [input] looks like a full Matrix user ID (`@localpart:domain`).
 */
fun isLikelyMatrixUserId(input: String): Boolean {
    val trimmed = input.trim()
    if (!trimmed.startsWith("@") || trimmed.any { it.isWhitespace() }) return false
    val colonIndex = trimmed.indexOf(':')
    return colonIndex > 1 && colonIndex < trimmed.lastIndex
}

data class NewGroupFormState(
    val name: String = "",
    val topic: String = "",
    val isEncrypted: Boolean = true,
    val selectedMembers: List<MatrixUserProfile> = emptyList(),
    val memberQuery: String = "",
    val memberSearchResults: List<MatrixUserProfile> = emptyList(),
    val isSearchingMembers: Boolean = false,
    val isCreating: Boolean = false,
    val errorMessage: String? = null,
) {
    val canCreate: Boolean
        get() = name.trim().isNotEmpty() && !isCreating

    val directAddMemberId: String?
        get() {
            val candidate = memberQuery.trim()
            if (!isLikelyMatrixUserId(candidate)) return null
            return candidate.takeIf { id -> selectedMembers.none { it.userId.equals(id, ignoreCase = true) } }
        }
}

sealed interface StickerPackDiscoveryUiState {
    data object Idle : StickerPackDiscoveryUiState
    data class Loading(val query: String) : StickerPackDiscoveryUiState
    data class Found(
        val pack: StickerPack,
        val fromTelegramServer: Boolean,
    ) : StickerPackDiscoveryUiState
    data class UnsupportedFormat(
        val query: String,
        val title: String?,
        val formatName: String,
        val reason: String,
    ) : StickerPackDiscoveryUiState
    data class NotFound(
        val query: String,
        val reason: String,
    ) : StickerPackDiscoveryUiState
}

data class ChatsUiState(
    val session: UserSession? = null,
    val authState: AuthSessionState = AuthSessionState.Loading,
    val rooms: List<RoomSummary> = emptyList(),
    val filteredRooms: List<RoomSummary> = emptyList(),
    val searchQuery: String = "",
    val isSearchActive: Boolean = false,
    val remoteUsers: List<MatrixUserProfile> = emptyList(),
    val isSearchingUsers: Boolean = false,
    val searchError: String? = null,
    val isBusy: Boolean = false,
    val errorMessage: String? = null,
    val preferences: UserPreferences = UserPreferences(),
    val savedStickerPacks: List<StickerPack> = emptyList(),
    val stickerQuery: String = "",
    val stickerDiscovery: StickerPackDiscoveryUiState = StickerPackDiscoveryUiState.Idle,
    val isSavingStickerPack: Boolean = false,
    val newGroupForm: NewGroupFormState = NewGroupFormState(),
) {
    val directConnectUserId: String?
        get() = searchQuery.trim().takeIf { isLikelyMatrixUserId(it) }
}

private data class LocalChatsState(
    val searchQuery: String = "",
    val isSearchActive: Boolean = false,
    val remoteUsers: List<MatrixUserProfile> = emptyList(),
    val isSearchingUsers: Boolean = false,
    val searchError: String? = null,
    val isBusy: Boolean = false,
    val errorMessage: String? = null,
    val stickerQuery: String = "",
    val stickerDiscovery: StickerPackDiscoveryUiState = StickerPackDiscoveryUiState.Idle,
    val isSavingStickerPack: Boolean = false,
    val newGroupForm: NewGroupFormState = NewGroupFormState(),
)

class ChatsViewModel(
    private val matrixRepository: MatrixClientRepository,
    private val preferencesRepository: PreferencesRepository,
    private val stickerRepository: StickerRepository,
) : ViewModel() {

    private val localState = MutableStateFlow(LocalChatsState())

    private var userSearchJob: Job? = null
    private var groupMemberSearchJob: Job? = null

    val uiState: StateFlow<ChatsUiState> = combine(
        matrixRepository.authState,
        matrixRepository.rooms,
        preferencesRepository.preferences,
        stickerRepository.savedPacks,
        localState,
    ) { authState, rawRooms, preferences, savedPacks, local ->
        val sortedRooms = sortRooms(rawRooms)
        val filtered = filterRooms(sortedRooms, local.searchQuery)
        val session = (authState as? AuthSessionState.Ready)?.session
        ChatsUiState(
            session = session,
            authState = authState,
            rooms = sortedRooms,
            filteredRooms = filtered,
            searchQuery = local.searchQuery,
            isSearchActive = local.isSearchActive,
            remoteUsers = local.remoteUsers,
            isSearchingUsers = local.isSearchingUsers,
            searchError = local.searchError,
            isBusy = local.isBusy,
            errorMessage = local.errorMessage,
            preferences = preferences,
            savedStickerPacks = savedPacks,
            stickerQuery = local.stickerQuery,
            stickerDiscovery = local.stickerDiscovery,
            isSavingStickerPack = local.isSavingStickerPack,
            newGroupForm = local.newGroupForm,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = ChatsUiState(
            session = (matrixRepository.authState.value as? AuthSessionState.Ready)?.session,
            authState = matrixRepository.authState.value,
            rooms = sortRooms(matrixRepository.rooms.value),
            filteredRooms = sortRooms(matrixRepository.rooms.value),
            preferences = preferencesRepository.preferences.value,
            savedStickerPacks = stickerRepository.savedPacks.value,
        ),
    )

    fun onSearchActiveChange(active: Boolean) {
        if (!active) {
            userSearchJob?.cancel()
            localState.update {
                it.copy(
                    isSearchActive = false,
                    searchQuery = "",
                    remoteUsers = emptyList(),
                    isSearchingUsers = false,
                    searchError = null,
                )
            }
        } else {
            localState.update { it.copy(isSearchActive = true) }
        }
    }

    fun onSearchQueryChange(query: String) {
        userSearchJob?.cancel()
        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            localState.update {
                it.copy(
                    searchQuery = query,
                    remoteUsers = emptyList(),
                    isSearchingUsers = false,
                    searchError = null,
                )
            }
            return
        }

        localState.update {
            it.copy(
                searchQuery = query,
                isSearchingUsers = true,
                searchError = null,
            )
        }

        userSearchJob = viewModelScope.launch {
            delay(USER_SEARCH_DEBOUNCE_MS)
            val result = matrixRepository.searchUsers(trimmed)
            result.fold(
                onSuccess = { users ->
                    localState.update {
                        it.copy(
                            remoteUsers = users,
                            isSearchingUsers = false,
                            searchError = null,
                        )
                    }
                },
                onFailure = { error ->
                    localState.update {
                        it.copy(
                            remoteUsers = emptyList(),
                            isSearchingUsers = false,
                            searchError = error.message,
                        )
                    }
                },
            )
        }
    }

    fun togglePin(roomId: String) {
        viewModelScope.launch {
            matrixRepository.toggleRoomPinned(roomId).onFailure { error ->
                localState.update { it.copy(errorMessage = error.message) }
            }
        }
    }

    fun toggleMute(roomId: String) {
        viewModelScope.launch {
            matrixRepository.toggleRoomMuted(roomId).onFailure { error ->
                localState.update { it.copy(errorMessage = error.message) }
            }
        }
    }

    fun leaveRoom(roomId: String) {
        viewModelScope.launch {
            localState.update { it.copy(isBusy = true, errorMessage = null) }
            matrixRepository.leaveRoom(roomId).fold(
                onSuccess = {
                    localState.update { it.copy(isBusy = false) }
                },
                onFailure = { error ->
                    localState.update { it.copy(isBusy = false, errorMessage = error.message) }
                },
            )
        }
    }

    fun openDirectChat(userId: String, onOpened: (String) -> Unit) {
        val trimmed = userId.trim()
        if (trimmed.isEmpty()) return
        viewModelScope.launch {
            localState.update { it.copy(isBusy = true, errorMessage = null) }
            matrixRepository.createOrOpenDirectChat(trimmed).fold(
                onSuccess = { roomId ->
                    onSearchActiveChange(false)
                    localState.update { it.copy(isBusy = false) }
                    onOpened(roomId)
                },
                onFailure = { error ->
                    localState.update { it.copy(isBusy = false, errorMessage = error.message) }
                },
            )
        }
    }

    fun openSavedMessages(onOpened: (String) -> Unit) {
        viewModelScope.launch {
            localState.update { it.copy(isBusy = true, errorMessage = null) }
            matrixRepository.openSavedMessagesRoom().fold(
                onSuccess = { roomId ->
                    localState.update { it.copy(isBusy = false) }
                    onOpened(roomId)
                },
                onFailure = { error ->
                    localState.update { it.copy(isBusy = false, errorMessage = error.message) }
                },
            )
        }
    }

    fun cycleThemeMode() {
        val current = uiState.value.preferences.themeMode
        val next = when (current) {
            AppThemeMode.WHITE -> AppThemeMode.DARK_GRAY
            AppThemeMode.DARK_GRAY -> AppThemeMode.PURE_BLACK
            AppThemeMode.PURE_BLACK -> AppThemeMode.WHITE
        }
        setThemeMode(next)
    }

    fun setThemeMode(mode: AppThemeMode) {
        viewModelScope.launch {
            preferencesRepository.setThemeMode(mode)
        }
    }

    fun setLanguage(language: AppLanguage) {
        viewModelScope.launch {
            preferencesRepository.setLanguage(language)
        }
    }

    fun setPreferSafPicker(enabled: Boolean) {
        viewModelScope.launch {
            preferencesRepository.setPreferSafPicker(enabled)
        }
    }

    fun setAutoDownloadImages(enabled: Boolean) {
        viewModelScope.launch {
            preferencesRepository.setAutoDownloadImages(enabled)
        }
    }

    fun setBubbleCornerRadiusDp(radiusDp: Int) {
        viewModelScope.launch {
            preferencesRepository.setBubbleCornerRadiusDp(radiusDp.coerceIn(2, 24))
        }
    }

    fun setRenderBridgeUserSuffix(enabled: Boolean) {
        viewModelScope.launch {
            preferencesRepository.setRenderBridgeUserSuffix(enabled)
        }
    }

    fun setTelegramBotToken(token: String) {
        viewModelScope.launch {
            preferencesRepository.setTelegramBotToken(token.trim())
        }
    }

    fun logout(onLoggedOut: () -> Unit = {}) {
        viewModelScope.launch {
            localState.update { it.copy(isBusy = true, errorMessage = null) }
            matrixRepository.logout()
            localState.update { it.copy(isBusy = false) }
            onLoggedOut()
        }
    }

    // --- New Group Form ---

    fun onGroupNameChange(name: String) {
        localState.update { state ->
            state.copy(
                newGroupForm = state.newGroupForm.copy(
                    name = name,
                    errorMessage = null,
                ),
            )
        }
    }

    fun onGroupTopicChange(topic: String) {
        localState.update { state ->
            state.copy(
                newGroupForm = state.newGroupForm.copy(
                    topic = topic,
                    errorMessage = null,
                ),
            )
        }
    }

    fun onGroupEncryptedChange(encrypted: Boolean) {
        localState.update { state ->
            state.copy(
                newGroupForm = state.newGroupForm.copy(isEncrypted = encrypted),
            )
        }
    }

    fun onGroupMemberQueryChange(query: String) {
        groupMemberSearchJob?.cancel()
        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            localState.update { state ->
                state.copy(
                    newGroupForm = state.newGroupForm.copy(
                        memberQuery = query,
                        memberSearchResults = emptyList(),
                        isSearchingMembers = false,
                    ),
                )
            }
            return
        }

        localState.update { state ->
            state.copy(
                newGroupForm = state.newGroupForm.copy(
                    memberQuery = query,
                    isSearchingMembers = true,
                ),
            )
        }

        groupMemberSearchJob = viewModelScope.launch {
            delay(USER_SEARCH_DEBOUNCE_MS)
            val result = matrixRepository.searchUsers(trimmed)
            result.fold(
                onSuccess = { users ->
                    localState.update { state ->
                        state.copy(
                            newGroupForm = state.newGroupForm.copy(
                                memberSearchResults = users,
                                isSearchingMembers = false,
                            ),
                        )
                    }
                },
                onFailure = {
                    localState.update { state ->
                        state.copy(
                            newGroupForm = state.newGroupForm.copy(
                                memberSearchResults = emptyList(),
                                isSearchingMembers = false,
                            ),
                        )
                    }
                },
            )
        }
    }

    fun toggleGroupMember(user: MatrixUserProfile) {
        localState.update { state ->
            val current = state.newGroupForm.selectedMembers
            val exists = current.any { it.userId.equals(user.userId, ignoreCase = true) }
            val updated = if (exists) {
                current.filterNot { it.userId.equals(user.userId, ignoreCase = true) }
            } else {
                current + user
            }
            state.copy(
                newGroupForm = state.newGroupForm.copy(selectedMembers = updated),
            )
        }
    }

    fun addGroupMemberById(userId: String) {
        val trimmed = userId.trim()
        if (!isLikelyMatrixUserId(trimmed)) return
        val fallbackName = trimmed.removePrefix("@").substringBefore(":").ifBlank { trimmed }
        toggleGroupMember(MatrixUserProfile(userId = trimmed, displayName = fallbackName))
        onGroupMemberQueryChange("")
    }

    fun removeGroupMember(userId: String) {
        localState.update { state ->
            state.copy(
                newGroupForm = state.newGroupForm.copy(
                    selectedMembers = state.newGroupForm.selectedMembers.filterNot {
                        it.userId.equals(userId, ignoreCase = true)
                    },
                ),
            )
        }
    }

    fun resetNewGroupForm() {
        groupMemberSearchJob?.cancel()
        localState.update { it.copy(newGroupForm = NewGroupFormState()) }
    }

    fun createGroup(onCreated: (String) -> Unit) {
        val form = uiState.value.newGroupForm
        val trimmedName = form.name.trim()
        if (trimmedName.isEmpty() || form.isCreating) return

        viewModelScope.launch {
            localState.update { state ->
                state.copy(
                    newGroupForm = state.newGroupForm.copy(
                        isCreating = true,
                        errorMessage = null,
                    ),
                )
            }
            val request = CreateRoomRequest(
                name = trimmedName,
                topic = form.topic.trim(),
                inviteUserIds = form.selectedMembers.map { it.userId },
                isDirect = false,
                isEncrypted = form.isEncrypted,
                isPublic = false,
            )
            matrixRepository.createGroupRoom(request).fold(
                onSuccess = { roomId ->
                    resetNewGroupForm()
                    onCreated(roomId)
                },
                onFailure = { error ->
                    localState.update { state ->
                        state.copy(
                            newGroupForm = state.newGroupForm.copy(
                                isCreating = false,
                                errorMessage = error.message,
                            ),
                        )
                    }
                },
            )
        }
    }

    // --- Sticker Pack Discovery & Management ---

    fun onStickerQueryChange(query: String) {
        localState.update { it.copy(stickerQuery = query) }
    }

    fun discoverStickerPack(inputOverride: String? = null) {
        val query = (inputOverride ?: localState.value.stickerQuery).trim()
        if (query.isEmpty()) return

        viewModelScope.launch {
            localState.update {
                it.copy(
                    stickerQuery = query,
                    stickerDiscovery = StickerPackDiscoveryUiState.Loading(query),
                )
            }
            when (val result = stickerRepository.discoverTelegramPackByNameOrUrl(query)) {
                is StickerDiscoveryResult.Found -> {
                    localState.update {
                        it.copy(
                            stickerDiscovery = StickerPackDiscoveryUiState.Found(
                                pack = result.pack,
                                fromTelegramServer = result.fromTelegramServer,
                            ),
                        )
                    }
                }
                is StickerDiscoveryResult.UnsupportedFormat -> {
                    localState.update {
                        it.copy(
                            stickerDiscovery = StickerPackDiscoveryUiState.UnsupportedFormat(
                                query = result.query,
                                title = result.title,
                                formatName = result.formatName,
                                reason = result.reason,
                            ),
                        )
                    }
                }
                is StickerDiscoveryResult.NotFound -> {
                    localState.update {
                        it.copy(
                            stickerDiscovery = StickerPackDiscoveryUiState.NotFound(
                                query = result.query,
                                reason = result.reason,
                            ),
                        )
                    }
                }
            }
        }
    }

    fun saveStickerPack(pack: StickerPack) {
        viewModelScope.launch {
            localState.update { it.copy(isSavingStickerPack = true, errorMessage = null) }
            stickerRepository.saveStickerPack(pack).fold(
                onSuccess = { saved ->
                    localState.update { state ->
                        val updatedDiscovery = when (val disc = state.stickerDiscovery) {
                            is StickerPackDiscoveryUiState.Found -> {
                                if (disc.pack.shortName == saved.shortName) {
                                    disc.copy(pack = saved.copy(isSaved = true))
                                } else {
                                    disc
                                }
                            }
                            else -> disc
                        }
                        state.copy(
                            isSavingStickerPack = false,
                            stickerDiscovery = updatedDiscovery,
                        )
                    }
                },
                onFailure = { error ->
                    localState.update {
                        it.copy(
                            isSavingStickerPack = false,
                            errorMessage = error.message,
                        )
                    }
                },
            )
        }
    }

    fun removeStickerPack(shortName: String) {
        viewModelScope.launch {
            localState.update { it.copy(isSavingStickerPack = true, errorMessage = null) }
            stickerRepository.removeStickerPack(shortName).fold(
                onSuccess = {
                    localState.update { state ->
                        val updatedDiscovery = when (val disc = state.stickerDiscovery) {
                            is StickerPackDiscoveryUiState.Found -> {
                                if (disc.pack.shortName == shortName) {
                                    disc.copy(pack = disc.pack.copy(isSaved = false))
                                } else {
                                    disc
                                }
                            }
                            else -> disc
                        }
                        state.copy(
                            isSavingStickerPack = false,
                            stickerDiscovery = updatedDiscovery,
                        )
                    }
                },
                onFailure = { error ->
                    localState.update {
                        it.copy(
                            isSavingStickerPack = false,
                            errorMessage = error.message,
                        )
                    }
                },
            )
        }
    }

    fun syncStickerPacks() {
        viewModelScope.launch {
            stickerRepository.syncFromMatrixAccountData()
        }
    }

    fun resolveStickerImageModel(sticker: StickerItem): String? {
        if (sticker.isVideoWebm) {
            if (!sticker.thumbnailUrl.isNullOrBlank()) return sticker.thumbnailUrl
            return matrixRepository.resolveMxcUrl(sticker.mxcUrl, width = 256, height = 256)
        }
        if (!sticker.localCachePath.isNullOrBlank()) return sticker.localCachePath
        if (!sticker.remoteUrl.isNullOrBlank()) return sticker.remoteUrl
        return matrixRepository.resolveMxcUrl(sticker.mxcUrl, width = 256, height = 256)
    }

    fun clearError() {
        localState.update {
            it.copy(
                errorMessage = null,
                newGroupForm = it.newGroupForm.copy(errorMessage = null),
            )
        }
    }

    companion object {
        const val USER_SEARCH_DEBOUNCE_MS = 300L

        fun factory(
            matrixRepository: MatrixClientRepository,
            preferencesRepository: PreferencesRepository,
            stickerRepository: StickerRepository,
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                if (modelClass.isAssignableFrom(ChatsViewModel::class.java)) {
                    return ChatsViewModel(
                        matrixRepository = matrixRepository,
                        preferencesRepository = preferencesRepository,
                        stickerRepository = stickerRepository,
                    ) as T
                }
                throw IllegalArgumentException("Unknown ViewModel class: ${modelClass.name}")
            }
        }
    }
}
