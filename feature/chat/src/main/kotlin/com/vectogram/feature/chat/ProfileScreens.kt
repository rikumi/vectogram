package com.vectogram.feature.chat

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import com.vectogram.core.design.BridgeAwareUserNameText
import com.vectogram.core.design.TelegramAvatar
import com.vectogram.core.design.VectogramIcons
import com.vectogram.core.design.VectogramSwitch
import com.vectogram.core.design.VectogramTheme
import com.vectogram.core.model.MatrixClientRepository
import com.vectogram.core.model.MatrixUserProfile
import com.vectogram.core.model.RoomDetails
import com.vectogram.core.model.RoomMemberProfile
import kotlinx.coroutines.launch
import com.vectogram.core.design.R as DesignR

/**
 * Telegram Android 12.1.1 style Group / Room Profile screen displaying room header,
 * topic, canonical alias, encryption status, notification/pin toggles, and searchable member list.
 */
@Composable
fun RoomProfileScreen(
    roomId: String,
    matrixRepository: MatrixClientRepository,
    onNavigateBack: () -> Unit,
    onOpenMemberProfile: (String) -> Unit,
    onLeftRoom: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = VectogramTheme.colors
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val copiedLabel = stringResource(DesignR.string.chat_copied)

    var details by remember(roomId) { mutableStateOf(matrixRepository.getCachedRoomDetails(roomId)) }
    var errorMessage by remember(roomId) { mutableStateOf<String?>(null) }
    var memberQuery by remember { mutableStateOf("") }
    var showLeaveDialog by remember { mutableStateOf(false) }
    var previewAvatarUrl by remember { mutableStateOf<String?>(null) }

    fun loadDetails() {
        scope.launch {
            errorMessage = null
            matrixRepository.getRoomDetails(roomId)
                .onSuccess { fetched -> details = fetched }
                .onFailure { err ->
                    if (details == null) {
                        errorMessage = err.message
                    }
                }
        }
    }

    LaunchedEffect(roomId) {
        loadDetails()
    }

    fun copyText(text: String) {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        clipboard?.setPrimaryClip(ClipData.newPlainText("vectogram", text))
        scope.launch { snackbarHostState.showSnackbar(copiedLabel) }
    }

    val currentDetails = details
    val filteredMembers = remember(currentDetails, memberQuery) {
        val all = currentDetails?.members.orEmpty()
        val q = memberQuery.trim().lowercase()
        if (q.isEmpty()) {
            all
        } else {
            all.filter { it.displayName.lowercase().contains(q) || it.userId.lowercase().contains(q) }
        }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = colors.surfaceElevated,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.topBarBackground)
                    .statusBarsPadding(),
            ) {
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
                    Text(
                        text = stringResource(DesignR.string.profile_room_title),
                        color = colors.topBarContent,
                        fontSize = 19.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = { loadDetails() }) {
                        Icon(
                            imageVector = VectogramIcons.Refresh,
                            contentDescription = stringResource(DesignR.string.common_retry),
                            tint = colors.topBarContent,
                        )
                    }
                }
                HorizontalDivider(thickness = 0.5.dp, color = colors.divider)
            }
        },
    ) { innerPadding ->
        if (currentDetails == null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .padding(24.dp),
                contentAlignment = Alignment.Center,
            ) {
                if (errorMessage != null) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = errorMessage ?: roomId,
                            color = colors.textSecondary,
                            fontSize = 14.sp,
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        TextButton(onClick = { loadDetails() }) {
                            Text(
                                text = stringResource(DesignR.string.common_retry),
                                color = colors.primaryAccent,
                            )
                        }
                    }
                }
            }
        } else {
            val summary = currentDetails.summary
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
                contentPadding = PaddingValues(bottom = 24.dp),
            ) {
                // Header card (Telegram 12.1.1 style)
                item(key = "header") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(colors.surface)
                            .padding(horizontal = 16.dp, vertical = 18.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val fullAvatar = summary.resolvedAvatarUrl
                            ?: matrixRepository.resolveMxcUrl(summary.avatarMxcUrl, 512, 512)
                        TelegramAvatar(
                            name = summary.name,
                            seed = summary.roomId,
                            avatarUrl = fullAvatar,
                            size = 68.dp,
                            isSavedMessages = summary.isSavedMessages,
                            modifier = Modifier.clickable(enabled = !fullAvatar.isNullOrBlank()) {
                                previewAvatarUrl = fullAvatar
                            },
                        )
                        Spacer(modifier = Modifier.width(16.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (summary.isEncrypted) {
                                    Icon(
                                        imageVector = VectogramIcons.Lock,
                                        contentDescription = null,
                                        tint = colors.verifiedGreen,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                }
                                Text(
                                    text = summary.name,
                                    color = colors.textPrimary,
                                    fontSize = 20.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = stringResource(
                                    DesignR.string.chat_members_count,
                                    currentDetails.members.size.coerceAtLeast(summary.memberCount),
                                ),
                                color = colors.textSecondary,
                                fontSize = 14.sp,
                            )
                        }
                    }
                    HorizontalDivider(thickness = 0.5.dp, color = colors.divider)
                }

                // Info section
                item(key = "info_section") {
                    Spacer(modifier = Modifier.height(10.dp))
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(colors.surface),
                    ) {
                        ProfileSectionTitle(stringResource(DesignR.string.profile_info_section))

                        ProfileInfoRow(
                            value = summary.topic?.takeIf { it.isNotBlank() }
                                ?: stringResource(DesignR.string.profile_topic_empty),
                            label = stringResource(DesignR.string.profile_topic_label),
                            mutedValue = summary.topic.isNullOrBlank(),
                            onClick = summary.topic?.takeIf { it.isNotBlank() }?.let { t -> { copyText(t) } },
                        )
                        HorizontalDivider(
                            thickness = 0.5.dp,
                            color = colors.divider,
                            modifier = Modifier.padding(start = 16.dp),
                        )

                        if (!currentDetails.canonicalAlias.isNullOrBlank()) {
                            ProfileInfoRow(
                                value = currentDetails.canonicalAlias!!,
                                label = stringResource(DesignR.string.profile_room_alias),
                                accentValue = true,
                                onClick = { copyText(currentDetails.canonicalAlias!!) },
                            )
                            HorizontalDivider(
                                thickness = 0.5.dp,
                                color = colors.divider,
                                modifier = Modifier.padding(start = 16.dp),
                            )
                        }

                        ProfileInfoRow(
                            value = summary.roomId,
                            label = stringResource(DesignR.string.profile_room_id),
                            onClick = { copyText(summary.roomId) },
                        )
                        HorizontalDivider(
                            thickness = 0.5.dp,
                            color = colors.divider,
                            modifier = Modifier.padding(start = 16.dp),
                        )

                        ProfileInfoRow(
                            value = stringResource(
                                if (summary.isEncrypted) {
                                    DesignR.string.profile_encryption_enabled
                                } else {
                                    DesignR.string.profile_encryption_disabled
                                },
                            ),
                            label = stringResource(DesignR.string.profile_encryption_label),
                            accentValue = summary.isEncrypted,
                        )
                        HorizontalDivider(
                            thickness = 0.5.dp,
                            color = colors.divider,
                            modifier = Modifier.padding(start = 16.dp),
                        )

                        // Notification switch (optimistic immediate flip + rollback on error)
                        val toggleMuteOptimistic: () -> Unit = {
                            val previous = currentDetails
                            val nextMuted = !summary.isMuted
                            details = currentDetails.copy(summary = summary.copy(isMuted = nextMuted))
                            scope.launch {
                                matrixRepository.toggleRoomMuted(roomId).onFailure {
                                    details = previous
                                }
                            }
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(onClick = toggleMuteOptimistic)
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = stringResource(DesignR.string.profile_notifications),
                                color = colors.textPrimary,
                                fontSize = 15.sp,
                                modifier = Modifier.weight(1f),
                            )
                            VectogramSwitch(
                                checked = !summary.isMuted,
                                onCheckedChange = { toggleMuteOptimistic() },
                            )
                        }
                        HorizontalDivider(
                            thickness = 0.5.dp,
                            color = colors.divider,
                            modifier = Modifier.padding(start = 16.dp),
                        )

                        // Pin switch (optimistic immediate flip + rollback on error)
                        val togglePinOptimistic: () -> Unit = {
                            val previous = currentDetails
                            val nextPinned = !summary.isPinned
                            details = currentDetails.copy(summary = summary.copy(isPinned = nextPinned))
                            scope.launch {
                                matrixRepository.toggleRoomPinned(roomId).onFailure {
                                    details = previous
                                }
                            }
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(onClick = togglePinOptimistic)
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = stringResource(DesignR.string.profile_pinned),
                                color = colors.textPrimary,
                                fontSize = 15.sp,
                                modifier = Modifier.weight(1f),
                            )
                            VectogramSwitch(
                                checked = summary.isPinned,
                                onCheckedChange = { togglePinOptimistic() },
                            )
                        }
                    }
                    HorizontalDivider(thickness = 0.5.dp, color = colors.divider)
                }

                // Members header & search
                item(key = "members_header") {
                    Spacer(modifier = Modifier.height(10.dp))
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(colors.surface),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "${stringResource(DesignR.string.profile_members_section)} (${currentDetails.members.size})",
                                color = colors.primaryAccent,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }

                        if (currentDetails.members.size > 6) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 4.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(colors.surfaceElevated)
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    imageVector = VectogramIcons.Search,
                                    contentDescription = null,
                                    tint = colors.textSecondary,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Box(modifier = Modifier.weight(1f)) {
                                    if (memberQuery.isEmpty()) {
                                        Text(
                                            text = stringResource(DesignR.string.profile_members_search_hint),
                                            color = colors.textHint,
                                            fontSize = 14.sp,
                                        )
                                    }
                                    BasicTextField(
                                        value = memberQuery,
                                        onValueChange = { memberQuery = it },
                                        singleLine = true,
                                        textStyle = TextStyle(
                                            color = colors.textPrimary,
                                            fontSize = 14.sp,
                                        ),
                                        cursorBrush = SolidColor(colors.primaryAccent),
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                }
                                if (memberQuery.isNotEmpty()) {
                                    Icon(
                                        imageVector = VectogramIcons.Close,
                                        contentDescription = null,
                                        tint = colors.textSecondary,
                                        modifier = Modifier
                                            .size(18.dp)
                                            .clickable { memberQuery = "" },
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.height(4.dp))
                        }
                    }
                }

                // Member rows
                items(
                    items = filteredMembers,
                    key = { it.userId },
                ) { member ->
                    RoomMemberRow(
                        member = member,
                        onClick = { onOpenMemberProfile(member.userId) },
                    )
                    HorizontalDivider(
                        thickness = 0.5.dp,
                        color = colors.divider,
                        modifier = Modifier
                            .background(colors.surface)
                            .padding(start = 72.dp),
                    )
                }

                // Leave group action
                item(key = "leave_action") {
                    Spacer(modifier = Modifier.height(12.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(colors.surface)
                            .clickable { showLeaveDialog = true }
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = VectogramIcons.Delete,
                            contentDescription = null,
                            tint = colors.danger,
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Text(
                            text = stringResource(DesignR.string.profile_leave_group),
                            color = colors.danger,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
            }
        }
    }

    if (showLeaveDialog) {
        AlertDialog(
            onDismissRequest = { showLeaveDialog = false },
            containerColor = colors.surface,
            title = {
                Text(
                    text = stringResource(DesignR.string.profile_leave_group),
                    color = colors.textPrimary,
                )
            },
            text = {
                Text(
                    text = stringResource(DesignR.string.profile_leave_confirm),
                    color = colors.textSecondary,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showLeaveDialog = false
                        scope.launch {
                            matrixRepository.leaveRoom(roomId)
                                .onSuccess { onLeftRoom() }
                                .onFailure { err ->
                                    snackbarHostState.showSnackbar(err.message ?: "Failed")
                                }
                        }
                    },
                ) {
                    Text(
                        text = stringResource(DesignR.string.common_confirm),
                        color = colors.danger,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { showLeaveDialog = false }) {
                    Text(
                        text = stringResource(DesignR.string.common_cancel),
                        color = colors.textSecondary,
                    )
                }
            },
        )
    }

    previewAvatarUrl?.let { url ->
        AvatarPreviewDialog(
            imageUrl = url,
            onDismiss = { previewAvatarUrl = null },
        )
    }
}

/**
 * Telegram Android 12.1.1 style User / Group Member Profile screen with direct message & verification actions.
 */
@Composable
fun UserProfileScreen(
    userId: String,
    matrixRepository: MatrixClientRepository,
    onNavigateBack: () -> Unit,
    onOpenDirectRoom: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = VectogramTheme.colors
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val copiedLabel = stringResource(DesignR.string.chat_copied)

    // Cache-first optimistic initialization: immediately show cached display name & avatar with zero spinner
    var profile by remember(userId) {
        mutableStateOf(
            matrixRepository.getCachedUserProfile(userId) ?: MatrixUserProfile(
                userId = userId,
                displayName = userId.removePrefix("@").substringBefore(':'),
            ),
        )
    }
    var isOpeningChat by remember { mutableStateOf(false) }
    var previewAvatarUrl by remember { mutableStateOf<String?>(null) }

    // Silently refresh remote profile in background without showing any loading spinner
    LaunchedEffect(userId) {
        matrixRepository.getUserProfile(userId)
            .onSuccess { remote ->
                val fallbackLocalpart = userId.removePrefix("@").substringBefore(':')
                val mergedName = when {
                    remote.displayName.isNotBlank() && remote.displayName != fallbackLocalpart -> remote.displayName
                    profile.displayName.isNotBlank() -> profile.displayName
                    else -> remote.displayName
                }
                profile = remote.copy(
                    displayName = mergedName,
                    avatarMxcUrl = remote.avatarMxcUrl ?: profile.avatarMxcUrl,
                    resolvedAvatarUrl = remote.resolvedAvatarUrl ?: profile.resolvedAvatarUrl,
                )
            }
    }

    fun copyText(text: String) {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        clipboard?.setPrimaryClip(ClipData.newPlainText("vectogram", text))
        scope.launch { snackbarHostState.showSnackbar(copiedLabel) }
    }

    val homeserver = remember(userId) {
        userId.substringAfter(':', missingDelimiterValue = "")
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = colors.surfaceElevated,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.topBarBackground)
                    .statusBarsPadding(),
            ) {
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
                    Text(
                        text = stringResource(DesignR.string.profile_user_title),
                        color = colors.topBarContent,
                        fontSize = 19.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
                HorizontalDivider(thickness = 0.5.dp, color = colors.divider)
            }
        },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(bottom = 24.dp),
        ) {
            item(key = "user_header") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(colors.surface)
                        .padding(horizontal = 20.dp, vertical = 22.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    val avatarUrl = profile.resolvedAvatarUrl
                        ?: matrixRepository.resolveMxcUrl(profile.avatarMxcUrl, 512, 512)
                    TelegramAvatar(
                        name = profile.displayName,
                        seed = profile.userId,
                        avatarUrl = avatarUrl,
                        size = 86.dp,
                        modifier = Modifier.clickable(enabled = !avatarUrl.isNullOrBlank()) {
                            previewAvatarUrl = avatarUrl
                        },
                    )
                    Spacer(modifier = Modifier.height(14.dp))
                    BridgeAwareUserNameText(
                        rawName = profile.displayName,
                        color = colors.textPrimary,
                        fontSize = 21.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        badgeSize = 18.dp,
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = profile.userId,
                        color = colors.textSecondary,
                        fontSize = 14.sp,
                    )

                    Spacer(modifier = Modifier.height(18.dp))

                    // Action buttons: Send Message + Cross-Verify
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Button(
                            onClick = {
                                if (isOpeningChat) return@Button
                                isOpeningChat = true
                                scope.launch {
                                    matrixRepository.createOrOpenDirectChat(userId)
                                        .onSuccess { dmRoomId -> onOpenDirectRoom(dmRoomId) }
                                        .onFailure { err ->
                                            snackbarHostState.showSnackbar(err.message ?: "Failed")
                                        }
                                    isOpeningChat = false
                                }
                            },
                            enabled = !isOpeningChat,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = colors.primaryAccent,
                                contentColor = colors.onAccent,
                            ),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(
                                imageVector = VectogramIcons.Messages,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = stringResource(DesignR.string.profile_send_message),
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Medium,
                            )
                        }

                        OutlinedButton(
                            onClick = {
                                scope.launch {
                                    matrixRepository.requestUserVerification(userId)
                                        .onFailure { err ->
                                            snackbarHostState.showSnackbar(err.message ?: "Failed")
                                        }
                                }
                            },
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(
                                imageVector = VectogramIcons.Lock,
                                contentDescription = null,
                                tint = colors.primaryAccent,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = stringResource(DesignR.string.profile_verify_user),
                                color = colors.primaryAccent,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Medium,
                            )
                        }
                    }
                }
                HorizontalDivider(thickness = 0.5.dp, color = colors.divider)
            }

            item(key = "user_info") {
                Spacer(modifier = Modifier.height(10.dp))
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(colors.surface),
                ) {
                    ProfileSectionTitle(stringResource(DesignR.string.profile_info_section))
                    ProfileInfoRow(
                        value = profile.userId,
                        label = stringResource(DesignR.string.profile_user_id),
                        accentValue = true,
                        onClick = { copyText(profile.userId) },
                    )
                    if (homeserver.isNotBlank()) {
                        HorizontalDivider(
                            thickness = 0.5.dp,
                            color = colors.divider,
                            modifier = Modifier.padding(start = 16.dp),
                        )
                        ProfileInfoRow(
                            value = homeserver,
                            label = stringResource(DesignR.string.profile_homeserver),
                            onClick = { copyText(homeserver) },
                        )
                    }
                }
                HorizontalDivider(thickness = 0.5.dp, color = colors.divider)
            }
        }
    }

    previewAvatarUrl?.let { url ->
        AvatarPreviewDialog(
            imageUrl = url,
            onDismiss = { previewAvatarUrl = null },
        )
    }
}

@Composable
private fun ProfileSectionTitle(title: String) {
    val colors = VectogramTheme.colors
    Text(
        text = title,
        color = colors.primaryAccent,
        fontSize = 14.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 4.dp),
    )
}

@Composable
private fun ProfileInfoRow(
    value: String,
    label: String,
    mutedValue: Boolean = false,
    accentValue: Boolean = false,
    onClick: (() -> Unit)? = null,
) {
    val colors = VectogramTheme.colors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 16.dp, vertical = 11.dp),
    ) {
        Text(
            text = value,
            color = when {
                accentValue -> colors.primaryAccent
                mutedValue -> colors.textHint
                else -> colors.textPrimary
            },
            fontSize = 15.sp,
            lineHeight = 20.sp,
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = label,
            color = colors.textSecondary,
            fontSize = 12.5.sp,
        )
    }
}

@Composable
private fun RoomMemberRow(
    member: RoomMemberProfile,
    onClick: () -> Unit,
) {
    val colors = VectogramTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.surface)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TelegramAvatar(
            name = member.displayName,
            seed = member.userId,
            avatarUrl = member.resolvedAvatarUrl,
            size = 44.dp,
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            BridgeAwareUserNameText(
                rawName = member.displayName,
                color = colors.textPrimary,
                fontSize = 15.5.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                badgeSize = 14.dp,
            )
            Text(
                text = member.userId,
                color = colors.textSecondary,
                fontSize = 13.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        val roleLabel = when {
            member.isOwner -> stringResource(DesignR.string.profile_role_owner)
            member.isAdmin -> stringResource(DesignR.string.profile_role_admin)
            else -> null
        }
        if (roleLabel != null) {
            Spacer(modifier = Modifier.width(8.dp))
            Surface(
                shape = RoundedCornerShape(6.dp),
                color = colors.primaryAccent.copy(alpha = 0.14f),
            ) {
                Text(
                    text = roleLabel,
                    color = colors.primaryAccent,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                )
            }
        }
    }
}

@Composable
private fun AvatarPreviewDialog(
    imageUrl: String,
    onDismiss: () -> Unit,
) {
    val imageLoader = rememberAnimatedImageLoader()
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.94f))
                .clickable(onClick = onDismiss),
            contentAlignment = Alignment.Center,
        ) {
            AsyncImage(
                model = imageUrl,
                imageLoader = imageLoader,
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
            )
            IconButton(
                onClick = onDismiss,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .statusBarsPadding()
                    .padding(12.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.5f)),
            ) {
                Icon(
                    imageVector = VectogramIcons.Close,
                    contentDescription = stringResource(DesignR.string.common_close),
                    tint = Color.White,
                )
            }
        }
    }
}
