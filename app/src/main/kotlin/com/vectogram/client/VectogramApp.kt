package com.vectogram.client

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.vectogram.core.design.LocalRenderBridgeUserSuffix
import com.vectogram.core.design.TelegramSlideNavigationHost
import com.vectogram.core.design.VectogramTheme
import com.vectogram.core.design.rememberTelegramBackStack
import com.vectogram.core.model.AppLanguage
import com.vectogram.core.model.AuthSessionState
import com.vectogram.feature.auth.AuthViewModel
import com.vectogram.feature.auth.CrossVerificationOverlay
import com.vectogram.feature.auth.InitialSyncScreen
import com.vectogram.feature.auth.KeyRecoveryScreen
import com.vectogram.feature.auth.LoginScreen
import com.vectogram.feature.auth.SecurityCenterScreen
import com.vectogram.feature.chat.ChatScreen
import com.vectogram.feature.chat.RoomProfileScreen
import com.vectogram.feature.chat.UserProfileScreen
import com.vectogram.feature.chats.ChatListScreen
import com.vectogram.feature.chats.ChatsViewModel
import com.vectogram.feature.chats.NewChatScreen
import com.vectogram.feature.chats.NewGroupScreen
import com.vectogram.feature.chats.SettingsScreen
import com.vectogram.feature.chats.StickerPacksManageScreen

private sealed interface VectogramRoute {
    data object Chats : VectogramRoute
    data class Chat(val roomId: String) : VectogramRoute
    data class RoomProfile(val roomId: String) : VectogramRoute
    data class UserProfile(val userId: String) : VectogramRoute
    data object NewChat : VectogramRoute
    data object NewGroup : VectogramRoute
    data object Settings : VectogramRoute
    data object Security : VectogramRoute
    data object KeyRecovery : VectogramRoute
    data object Stickers : VectogramRoute
}

@Composable
fun VectogramApp(
    container: AppContainer,
    onApplyLanguage: (AppLanguage) -> Unit,
) {
    val preferences by container.preferencesRepository.preferences.collectAsStateWithLifecycle()
    val authState by container.matrixRepository.authState.collectAsStateWithLifecycle()
    var allowSyncInBackground by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        container.matrixRepository.restoreSession()
    }

    LaunchedEffect(authState) {
        when (authState) {
            is AuthSessionState.LoggedOut -> allowSyncInBackground = false
            is AuthSessionState.Ready -> {
                allowSyncInBackground = false
                container.stickerRepository.syncFromMatrixAccountData()
            }
            else -> Unit
        }
    }

    VectogramTheme(themeMode = preferences.themeMode) {
        CompositionLocalProvider(
            LocalRenderBridgeUserSuffix provides preferences.renderBridgeUserSuffix,
        ) {
            val authViewModel: AuthViewModel = viewModel(
                factory = AuthViewModel.factory(
                    matrixRepository = container.matrixRepository,
                    preferencesRepository = container.preferencesRepository,
                ),
            )

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(VectogramTheme.colors.windowBackground),
            ) {
                when (val state = authState) {
                    is AuthSessionState.Loading -> {
                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center,
                        ) {
                            CircularProgressIndicator(color = VectogramTheme.colors.primaryAccent)
                        }
                    }

                    is AuthSessionState.LoggedOut -> {
                        LoginScreen(
                            viewModel = authViewModel,
                            onLanguageSelected = onApplyLanguage,
                        )
                    }

                    is AuthSessionState.SyncingInitial -> {
                        if (!allowSyncInBackground) {
                            InitialSyncScreen(
                                syncState = state,
                                onSkipToBackground = { allowSyncInBackground = true },
                            )
                        } else {
                            AuthenticatedNavigationHost(
                                container = container,
                                authViewModel = authViewModel,
                                onApplyLanguage = onApplyLanguage,
                            )
                        }
                    }

                    is AuthSessionState.Ready -> {
                        AuthenticatedNavigationHost(
                            container = container,
                            authViewModel = authViewModel,
                            onApplyLanguage = onApplyLanguage,
                        )
                    }
                }

                // Global SAS cross-verification overlay accessible from any authenticated screen
                if (authState is AuthSessionState.Ready || authState is AuthSessionState.SyncingInitial) {
                    CrossVerificationOverlay(viewModel = authViewModel)
                }
            }
        }
    }
}

@Composable
private fun AuthenticatedNavigationHost(
    container: AppContainer,
    authViewModel: AuthViewModel,
    onApplyLanguage: (AppLanguage) -> Unit,
) {
    val backStack = rememberTelegramBackStack<VectogramRoute>(VectogramRoute.Chats)
    val chatsViewModel: ChatsViewModel = viewModel(
        factory = ChatsViewModel.factory(
            matrixRepository = container.matrixRepository,
            preferencesRepository = container.preferencesRepository,
            stickerRepository = container.stickerRepository,
        ),
    )

    TelegramSlideNavigationHost(
        backStack = backStack,
        modifier = Modifier.fillMaxSize(),
    ) { route ->
        when (route) {
            VectogramRoute.Chats -> {
                ChatListScreen(
                    viewModel = chatsViewModel,
                    onOpenRoom = { roomId -> backStack.push(VectogramRoute.Chat(roomId)) },
                    onOpenNewChat = { backStack.push(VectogramRoute.NewChat) },
                    onOpenNewGroup = { backStack.push(VectogramRoute.NewGroup) },
                    onOpenSettings = { backStack.push(VectogramRoute.Settings) },
                    onOpenSecurity = { backStack.push(VectogramRoute.Security) },
                    onOpenStickers = { backStack.push(VectogramRoute.Stickers) },
                    onLoggedOut = { /* authState automatically transitions to LoggedOut */ },
                )
            }

            is VectogramRoute.Chat -> {
                ChatScreen(
                    roomId = route.roomId,
                    matrixRepository = container.matrixRepository,
                    stickerRepository = container.stickerRepository,
                    preferencesRepository = container.preferencesRepository,
                    onNavigateBack = { backStack.pop() },
                    onOpenSecuritySettings = { backStack.push(VectogramRoute.Security) },
                    onOpenRoomProfile = { targetRoomId ->
                        backStack.push(VectogramRoute.RoomProfile(targetRoomId))
                    },
                    onOpenUserProfile = { targetUserId ->
                        backStack.push(VectogramRoute.UserProfile(targetUserId))
                    },
                )
            }

            is VectogramRoute.RoomProfile -> {
                RoomProfileScreen(
                    roomId = route.roomId,
                    matrixRepository = container.matrixRepository,
                    onNavigateBack = { backStack.pop() },
                    onOpenMemberProfile = { userId ->
                        backStack.push(VectogramRoute.UserProfile(userId))
                    },
                    onLeftRoom = { backStack.popToRoot() },
                )
            }

            is VectogramRoute.UserProfile -> {
                UserProfileScreen(
                    userId = route.userId,
                    matrixRepository = container.matrixRepository,
                    onNavigateBack = { backStack.pop() },
                    onOpenDirectRoom = { dmRoomId ->
                        backStack.pushReplacingAboveRoot(VectogramRoute.Chat(dmRoomId))
                    },
                )
            }

            VectogramRoute.NewChat -> {
                NewChatScreen(
                    viewModel = chatsViewModel,
                    onBack = { backStack.pop() },
                    onOpenRoom = { roomId ->
                        backStack.pushReplacingAboveRoot(VectogramRoute.Chat(roomId))
                    },
                    onOpenNewGroup = { backStack.push(VectogramRoute.NewGroup) },
                )
            }

            VectogramRoute.NewGroup -> {
                NewGroupScreen(
                    viewModel = chatsViewModel,
                    onBack = { backStack.pop() },
                    onGroupCreated = { roomId ->
                        backStack.pushReplacingAboveRoot(VectogramRoute.Chat(roomId))
                    },
                )
            }

            VectogramRoute.Settings -> {
                SettingsScreen(
                    viewModel = chatsViewModel,
                    onBack = { backStack.pop() },
                    onLanguageSelected = onApplyLanguage,
                    onOpenSecurity = { backStack.push(VectogramRoute.Security) },
                    onOpenStickers = { backStack.push(VectogramRoute.Stickers) },
                )
            }

            VectogramRoute.Security -> {
                SecurityCenterScreen(
                    viewModel = authViewModel,
                    onNavigateBack = { backStack.pop() },
                    onOpenKeyRecovery = { backStack.push(VectogramRoute.KeyRecovery) },
                    showVerificationOverlay = false,
                )
            }

            VectogramRoute.KeyRecovery -> {
                KeyRecoveryScreen(
                    viewModel = authViewModel,
                    onNavigateBack = { backStack.pop() },
                )
            }

            VectogramRoute.Stickers -> {
                StickerPacksManageScreen(
                    viewModel = chatsViewModel,
                    onBack = { backStack.pop() },
                )
            }
        }
    }
}
