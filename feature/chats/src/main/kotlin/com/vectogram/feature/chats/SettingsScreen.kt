package com.vectogram.feature.chats

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vectogram.core.design.VectogramIcons
import com.vectogram.core.design.VectogramSwitch
import com.vectogram.core.design.VectogramTheme
import com.vectogram.core.design.excludeFromSwipeBack
import com.vectogram.core.design.R as DesignR
import com.vectogram.core.design.TelegramAvatar
import com.vectogram.core.design.colorsForTheme
import com.vectogram.core.model.AppLanguage
import com.vectogram.core.model.AppThemeMode

/**
 * Telegram Android 12.1.1 style Settings screen:
 * account overview, White / Dark Gray / Pure Black visual theme preview cards,
 * Simplified Chinese / Traditional Chinese / English / Follow System language picker,
 * privacy-safe SAF picker toggle, auto-download toggle, optional Telegram Bot Token,
 * and entries for Encryption & Verification and Sticker Packs Management.
 */
@Composable
fun SettingsScreen(
    viewModel: ChatsViewModel,
    onBack: () -> Unit,
    onLanguageSelected: (AppLanguage) -> Unit,
    onOpenSecurity: () -> Unit,
    onOpenStickers: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val colors = VectogramTheme.colors
    val prefs = uiState.preferences
    val session = uiState.session

    var botTokenDraft by remember { mutableStateOf(prefs.telegramBotToken) }
    LaunchedEffect(prefs.telegramBotToken) {
        botTokenDraft = prefs.telegramBotToken
    }

    Scaffold(
        modifier = modifier,
        containerColor = colors.surfaceElevated,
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
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = VectogramIcons.Back,
                            contentDescription = stringResource(DesignR.string.common_back),
                            tint = colors.topBarContent,
                            modifier = Modifier.size(23.dp),
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = stringResource(DesignR.string.settings_title),
                        color = colors.topBarContent,
                        fontSize = 20.sp,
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
            contentPadding = PaddingValues(bottom = 32.dp),
        ) {
            // 1. Account overview card
            item(key = "settings_account_overview") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(colors.surface),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TelegramAvatar(
                            name = session?.displayName?.ifBlank { session.userId }
                                ?: stringResource(DesignR.string.app_name),
                            seed = session?.userId ?: "vectogram",
                            avatarUrl = session?.resolvedAvatarUrl,
                            size = 64.dp,
                        )
                        Spacer(modifier = Modifier.width(14.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = session?.displayName?.ifBlank { session.userId }
                                    ?: stringResource(DesignR.string.app_name),
                                color = colors.textPrimary,
                                fontSize = 18.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (!session?.userId.isNullOrBlank()) {
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = session.userId,
                                    color = colors.textSecondary,
                                    fontSize = 13.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (session != null) {
                                Spacer(modifier = Modifier.height(6.dp))
                                val badgeColor = if (session.isVerified) {
                                    colors.verifiedGreen
                                } else {
                                    colors.warningBannerText
                                }
                                Row(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(badgeColor.copy(alpha = 0.14f))
                                        .clickable(onClick = onOpenSecurity)
                                        .padding(horizontal = 8.dp, vertical = 3.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Icon(
                                        imageVector = if (session.isVerified) {
                                            VectogramIcons.Lock
                                        } else {
                                            VectogramIcons.Unlock
                                        },
                                        contentDescription = null,
                                        tint = badgeColor,
                                        modifier = Modifier.size(13.dp),
                                    )
                                    Text(
                                        text = stringResource(
                                            if (session.isVerified) {
                                                DesignR.string.security_verified_badge
                                            } else {
                                                DesignR.string.security_unverified_badge
                                            },
                                        ),
                                        color = badgeColor,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Medium,
                                    )
                                }
                            }
                        }
                    }

                    if (session != null) {
                        HorizontalDivider(thickness = 0.5.dp, color = colors.divider)
                        SettingsSectionHeader(title = stringResource(DesignR.string.settings_account))
                        SettingsInfoRow(
                            label = stringResource(DesignR.string.settings_homeserver),
                            value = session.homeserverUrl,
                        )
                        HorizontalDivider(
                            modifier = Modifier.padding(start = 16.dp),
                            thickness = 0.5.dp,
                            color = colors.divider,
                        )
                        SettingsInfoRow(
                            label = stringResource(DesignR.string.settings_device_id),
                            value = session.deviceId,
                        )
                    }
                }
                Spacer(modifier = Modifier.height(10.dp))
            }

            // 2. Appearance: Visual Theme Preview Cards + Language Picker
            item(key = "settings_appearance_section") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(colors.surface)
                        .padding(bottom = 8.dp),
                ) {
                    SettingsSectionHeader(title = stringResource(DesignR.string.settings_appearance))

                    Text(
                        text = stringResource(DesignR.string.settings_theme),
                        color = colors.textPrimary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    )

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        ThemePreviewCard(
                            mode = AppThemeMode.WHITE,
                            label = stringResource(DesignR.string.theme_white),
                            selected = prefs.themeMode == AppThemeMode.WHITE,
                            onClick = { viewModel.setThemeMode(AppThemeMode.WHITE) },
                            modifier = Modifier.weight(1f),
                        )
                        ThemePreviewCard(
                            mode = AppThemeMode.DARK_GRAY,
                            label = stringResource(DesignR.string.theme_dark_gray),
                            selected = prefs.themeMode == AppThemeMode.DARK_GRAY,
                            onClick = { viewModel.setThemeMode(AppThemeMode.DARK_GRAY) },
                            modifier = Modifier.weight(1f),
                        )
                        ThemePreviewCard(
                            mode = AppThemeMode.PURE_BLACK,
                            label = stringResource(DesignR.string.theme_pure_black),
                            selected = prefs.themeMode == AppThemeMode.PURE_BLACK,
                            onClick = { viewModel.setThemeMode(AppThemeMode.PURE_BLACK) },
                            modifier = Modifier.weight(1f),
                        )
                    }

                    HorizontalDivider(
                        modifier = Modifier.padding(top = 4.dp),
                        thickness = 0.5.dp,
                        color = colors.divider,
                    )

                    // Message Bubble Corner Radius Slider + Live Preview (excluded from swipe-back)
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .excludeFromSwipeBack()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = stringResource(DesignR.string.settings_bubble_corner_radius),
                                color = colors.textPrimary,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = "${prefs.bubbleCornerRadiusDp} dp",
                                color = colors.primaryAccent,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }

                        Spacer(modifier = Modifier.height(10.dp))

                        // Live preview box matching chat background and current corner radius
                        val previewCorner = prefs.bubbleCornerRadiusDp.dp
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(colors.chatBackground)
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(previewCorner))
                                    .background(colors.incomingBubble)
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                            ) {
                                Text(
                                    text = stringResource(DesignR.string.settings_bubble_preview_incoming),
                                    color = colors.incomingBubbleText,
                                    fontSize = 14.sp,
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .align(Alignment.End)
                                    .clip(RoundedCornerShape(previewCorner))
                                    .background(colors.outgoingBubble)
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                            ) {
                                Text(
                                    text = stringResource(DesignR.string.settings_bubble_preview_outgoing),
                                    color = colors.outgoingBubbleText,
                                    fontSize = 14.sp,
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(4.dp))

                        Slider(
                            value = prefs.bubbleCornerRadiusDp.toFloat(),
                            onValueChange = { value ->
                                viewModel.setBubbleCornerRadiusDp(value.toInt())
                            },
                            valueRange = 2f..22f,
                            steps = 19,
                            colors = SliderDefaults.colors(
                                thumbColor = colors.primaryAccent,
                                activeTrackColor = colors.primaryAccent,
                                inactiveTrackColor = colors.divider,
                            ),
                        )
                    }

                    HorizontalDivider(
                        thickness = 0.5.dp,
                        color = colors.divider,
                    )

                    SettingsSwitchRow(
                        title = stringResource(DesignR.string.settings_bridge_suffix),
                        subtitle = stringResource(DesignR.string.settings_bridge_suffix_desc),
                        checked = prefs.renderBridgeUserSuffix,
                        onCheckedChange = viewModel::setRenderBridgeUserSuffix,
                    )

                    HorizontalDivider(
                        thickness = 0.5.dp,
                        color = colors.divider,
                    )

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = VectogramIcons.Translate,
                            contentDescription = null,
                            tint = colors.primaryAccent,
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Text(
                            text = stringResource(DesignR.string.settings_language),
                            color = colors.textPrimary,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }

                    val languageOptions = listOf(
                        AppLanguage.SYSTEM to DesignR.string.lang_system,
                        AppLanguage.ZH_CN to DesignR.string.lang_zh_cn,
                        AppLanguage.ZH_TW to DesignR.string.lang_zh_tw,
                        AppLanguage.EN to DesignR.string.lang_en,
                    )
                    languageOptions.forEachIndexed { index, (language, labelRes) ->
                        LanguageOptionRow(
                            label = stringResource(labelRes),
                            selected = prefs.language == language,
                            onClick = {
                                viewModel.setLanguage(language)
                                onLanguageSelected(language)
                            },
                        )
                        if (index < languageOptions.lastIndex) {
                            HorizontalDivider(
                                modifier = Modifier.padding(start = 16.dp),
                                thickness = 0.5.dp,
                                color = colors.divider,
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.height(10.dp))
            }

            // 3. Privacy & Media (Auto-load images)
            item(key = "settings_privacy_section") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(colors.surface),
                ) {
                    SettingsSectionHeader(title = stringResource(DesignR.string.settings_privacy))

                    SettingsSwitchRow(
                        title = stringResource(DesignR.string.settings_auto_download),
                        subtitle = null,
                        checked = prefs.autoDownloadImages,
                        onCheckedChange = viewModel::setAutoDownloadImages,
                    )
                }
                Spacer(modifier = Modifier.height(10.dp))
            }

            // 4. Telegram Sticker Discovery Optional Bot Token
            item(key = "settings_stickers_token_section") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(colors.surface)
                        .padding(bottom = 16.dp),
                ) {
                    SettingsSectionHeader(title = stringResource(DesignR.string.settings_telegram_stickers))

                    Column(modifier = Modifier.padding(horizontal = 16.dp)) {
                        OutlinedTextField(
                            value = botTokenDraft,
                            onValueChange = { botTokenDraft = it },
                            label = {
                                Text(text = stringResource(DesignR.string.settings_telegram_bot_token))
                            },
                            singleLine = true,
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = colors.primaryAccent,
                                unfocusedBorderColor = colors.divider,
                                focusedLabelColor = colors.primaryAccent,
                                unfocusedLabelColor = colors.textSecondary,
                                focusedTextColor = colors.textPrimary,
                                unfocusedTextColor = colors.textPrimary,
                                cursorColor = colors.primaryAccent,
                            ),
                            modifier = Modifier.fillMaxWidth(),
                        )

                        Spacer(modifier = Modifier.height(6.dp))

                        Text(
                            text = stringResource(DesignR.string.settings_telegram_bot_token_desc),
                            color = colors.textSecondary,
                            fontSize = 12.sp,
                            lineHeight = 17.sp,
                        )

                        Spacer(modifier = Modifier.height(10.dp))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                        ) {
                            Button(
                                onClick = { viewModel.setTelegramBotToken(botTokenDraft) },
                                enabled = botTokenDraft.trim() != prefs.telegramBotToken,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = colors.primaryAccent,
                                    contentColor = colors.onAccent,
                                ),
                                shape = RoundedCornerShape(10.dp),
                            ) {
                                Text(
                                    text = stringResource(DesignR.string.common_save),
                                    fontWeight = FontWeight.Medium,
                                )
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.height(10.dp))
            }

            // 5. Security & Sticker Packs Management navigation entries
            item(key = "settings_navigation_entries") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(colors.surface),
                ) {
                    SettingsNavigationRow(
                        icon = if (session?.isVerified == true) VectogramIcons.Lock else VectogramIcons.Unlock,
                        iconTint = if (session?.isVerified == true) {
                            colors.verifiedGreen
                        } else {
                            colors.warningBannerText
                        },
                        title = stringResource(DesignR.string.drawer_security),
                        trailingBadge = if (session != null && !session.isVerified) {
                            stringResource(DesignR.string.security_unverified_badge)
                        } else {
                            null
                        },
                        trailingBadgeColor = colors.danger,
                        onClick = onOpenSecurity,
                    )

                    HorizontalDivider(
                        modifier = Modifier.padding(start = 56.dp),
                        thickness = 0.5.dp,
                        color = colors.divider,
                    )

                    SettingsNavigationRow(
                        icon = VectogramIcons.StickerFold,
                        iconTint = colors.primaryAccent,
                        title = stringResource(DesignR.string.drawer_stickers),
                        trailingBadge = uiState.savedStickerPacks.size.takeIf { it > 0 }?.toString(),
                        trailingBadgeColor = colors.textSecondary,
                        onClick = onOpenStickers,
                    )
                }
            }
        }
    }
}

@Composable
private fun SettingsSectionHeader(title: String) {
    val colors = VectogramTheme.colors
    Text(
        text = title,
        color = colors.primaryAccent,
        fontSize = 13.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 6.dp),
    )
}

@Composable
private fun SettingsInfoRow(
    label: String,
    value: String,
) {
    val colors = VectogramTheme.colors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp),
    ) {
        Text(
            text = value,
            color = colors.textPrimary,
            fontSize = 15.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = label,
            color = colors.textSecondary,
            fontSize = 12.sp,
        )
    }
}

@Composable
private fun ThemePreviewCard(
    mode: AppThemeMode,
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val currentColors = VectogramTheme.colors
    val preview = colorsForTheme(mode)
    val borderColor = if (selected) currentColors.primaryAccent else currentColors.divider

    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(92.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(preview.chatBackground)
                .border(
                    width = if (selected) 2.dp else 1.dp,
                    color = borderColor,
                    shape = RoundedCornerShape(12.dp),
                ),
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                // Mini Telegram top bar
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(18.dp)
                        .background(preview.topBarBackground)
                        .padding(horizontal = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(preview.primaryAccent),
                    )
                    Box(
                        modifier = Modifier
                            .width(26.dp)
                            .height(4.dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(preview.topBarContent.copy(alpha = 0.65f)),
                    )
                }

                // Mini chat bubbles
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 8.dp, vertical = 9.dp),
                    verticalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    // Incoming bubble
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(0.68f)
                            .height(18.dp)
                            .clip(RoundedCornerShape(8.dp, 8.dp, 8.dp, 3.dp))
                            .background(preview.incomingBubble),
                    )
                    // Outgoing bubble
                    Box(
                        modifier = Modifier.fillMaxWidth(),
                        contentAlignment = Alignment.CenterEnd,
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(0.68f)
                                .height(18.dp)
                                .clip(RoundedCornerShape(8.dp, 8.dp, 3.dp, 8.dp))
                                .background(preview.outgoingBubble),
                        )
                    }
                }
            }

            if (selected) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(6.dp)
                        .size(20.dp)
                        .clip(CircleShape)
                        .background(currentColors.primaryAccent),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = VectogramIcons.Check,
                        contentDescription = null,
                        tint = currentColors.onAccent,
                        modifier = Modifier.size(13.dp),
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(6.dp))

        Text(
            text = label,
            color = if (selected) currentColors.primaryAccent else currentColors.textPrimary,
            fontSize = 13.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun LanguageOptionRow(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val colors = VectogramTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            color = if (selected) colors.primaryAccent else colors.textPrimary,
            fontSize = 15.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            modifier = Modifier.weight(1f),
        )
        if (selected) {
            Icon(
                imageVector = VectogramIcons.Check,
                contentDescription = null,
                tint = colors.primaryAccent,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@Composable
private fun SettingsSwitchRow(
    title: String,
    subtitle: String?,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val colors = VectogramTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                color = colors.textPrimary,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
            )
            if (!subtitle.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(3.dp))
                Text(
                    text = subtitle,
                    color = colors.textSecondary,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                )
            }
        }
        Spacer(modifier = Modifier.width(12.dp))
        VectogramSwitch(
            checked = checked,
            onCheckedChange = onCheckedChange,
        )
    }
}

@Composable
private fun SettingsNavigationRow(
    icon: ImageVector,
    iconTint: Color,
    title: String,
    trailingBadge: String?,
    trailingBadgeColor: Color,
    onClick: () -> Unit,
) {
    val colors = VectogramTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = iconTint,
            modifier = Modifier.size(22.dp),
        )
        Spacer(modifier = Modifier.width(18.dp))
        Text(
            text = title,
            color = colors.textPrimary,
            fontSize = 15.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.weight(1f),
        )
        if (!trailingBadge.isNullOrBlank()) {
            Text(
                text = trailingBadge,
                color = trailingBadgeColor,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
            )
            Spacer(modifier = Modifier.width(6.dp))
        }
        Icon(
            imageVector = VectogramIcons.ChevronForward,
            contentDescription = null,
            tint = colors.textHint,
            modifier = Modifier.size(18.dp),
        )
    }
}
