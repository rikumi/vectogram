package com.vectogram.core.model

import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable

@Serializable
enum class AppThemeMode {
    WHITE,
    DARK_GRAY,
    PURE_BLACK,
}

@Serializable
enum class AppLanguage(val languageTag: String) {
    SYSTEM(""),
    ZH_CN("zh-CN"),
    ZH_TW("zh-TW"),
    EN("en"),
}

@Serializable
data class UserPreferences(
    val themeMode: AppThemeMode = AppThemeMode.WHITE,
    val language: AppLanguage = AppLanguage.SYSTEM,
    val telegramBotToken: String = "",
    val preferSafPicker: Boolean = true,
    val autoDownloadImages: Boolean = true,
    val sendByEnter: Boolean = false,
    val bubbleCornerRadiusDp: Int = 16,
    val renderBridgeUserSuffix: Boolean = true,
    val reactionEmojiCounts: Map<String, Int> = emptyMap(),
)

interface PreferencesRepository {
    val preferences: StateFlow<UserPreferences>
    suspend fun setThemeMode(mode: AppThemeMode)
    suspend fun setLanguage(language: AppLanguage)
    suspend fun setTelegramBotToken(token: String)
    suspend fun setPreferSafPicker(enabled: Boolean)
    suspend fun setAutoDownloadImages(enabled: Boolean)
    suspend fun setSendByEnter(enabled: Boolean)
    suspend fun setBubbleCornerRadiusDp(radiusDp: Int) {}
    suspend fun setRenderBridgeUserSuffix(enabled: Boolean) {}
    suspend fun recordReactionEmojiUsed(emoji: String) {}
}
