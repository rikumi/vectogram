package com.vectogram.core.matrix

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import com.vectogram.core.model.AppLanguage
import com.vectogram.core.model.AppThemeMode
import com.vectogram.core.model.PreferencesRepository
import com.vectogram.core.model.UserPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.IOException

class DataStorePreferencesRepository private constructor(
    private val dataStore: DataStore<Preferences>,
    scope: CoroutineScope,
) : PreferencesRepository {

    constructor(context: Context) : this(
        dataStore = getOrCreateDataStore(context.applicationContext),
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    )

    internal constructor(
        dataStore: DataStore<Preferences>,
    ) : this(
        dataStore = dataStore,
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    )

    override val preferences: StateFlow<UserPreferences> = dataStore.data
        .catch { error ->
            if (error is IOException) {
                emit(emptyPreferences())
            } else {
                throw error
            }
        }
        .map { prefs -> prefs.toUserPreferences() }
        .stateIn(
            scope = scope,
            started = SharingStarted.Eagerly,
            initialValue = UserPreferences(),
        )

    override suspend fun setThemeMode(mode: AppThemeMode) {
        dataStore.edit { prefs ->
            prefs[KEY_THEME_MODE] = mode.name
        }
    }

    override suspend fun setLanguage(language: AppLanguage) {
        dataStore.edit { prefs ->
            prefs[KEY_LANGUAGE] = language.name
        }
    }

    override suspend fun setTelegramBotToken(token: String) {
        dataStore.edit { prefs ->
            prefs[KEY_TELEGRAM_BOT_TOKEN] = token.trim()
        }
    }

    override suspend fun setPreferSafPicker(enabled: Boolean) {
        dataStore.edit { prefs ->
            prefs[KEY_PREFER_SAF_PICKER] = enabled
        }
    }

    override suspend fun setAutoDownloadImages(enabled: Boolean) {
        dataStore.edit { prefs ->
            prefs[KEY_AUTO_DOWNLOAD_IMAGES] = enabled
        }
    }

    override suspend fun setSendByEnter(enabled: Boolean) {
        dataStore.edit { prefs ->
            prefs[KEY_SEND_BY_ENTER] = enabled
        }
    }

    override suspend fun setBubbleCornerRadiusDp(radiusDp: Int) {
        dataStore.edit { prefs ->
            prefs[KEY_BUBBLE_CORNER_RADIUS_DP] = radiusDp.coerceIn(2, 24)
        }
    }

    override suspend fun setRenderBridgeUserSuffix(enabled: Boolean) {
        dataStore.edit { prefs ->
            prefs[KEY_RENDER_BRIDGE_USER_SUFFIX] = enabled
        }
    }

    override suspend fun recordReactionEmojiUsed(emoji: String) {
        val cleaned = emoji.trim()
        if (cleaned.isEmpty()) return
        dataStore.edit { prefs ->
            val current = decodeReactionCounts(prefs[KEY_REACTION_EMOJI_COUNTS]).toMutableMap()
            current[cleaned] = (current[cleaned] ?: 0) + 1
            val trimmed = if (current.size > MAX_TRACKED_REACTION_EMOJIS) {
                current.entries
                    .sortedByDescending { it.value }
                    .take(MAX_TRACKED_REACTION_EMOJIS)
                    .associate { it.key to it.value }
            } else {
                current
            }
            prefs[KEY_REACTION_EMOJI_COUNTS] = json.encodeToString(trimmed)
        }
    }

    private fun decodeReactionCounts(raw: String?): Map<String, Int> {
        if (raw.isNullOrBlank()) return emptyMap()
        return runCatching {
            json.decodeFromString<Map<String, Int>>(raw)
                .filter { (k, v) -> k.isNotBlank() && v > 0 }
        }.getOrDefault(emptyMap())
    }

    private fun Preferences.toUserPreferences(): UserPreferences {
        val themeMode = this[KEY_THEME_MODE]
            ?.let { raw -> runCatching { AppThemeMode.valueOf(raw) }.getOrNull() }
            ?: AppThemeMode.WHITE

        val language = this[KEY_LANGUAGE]
            ?.let { raw -> runCatching { AppLanguage.valueOf(raw) }.getOrNull() }
            ?: AppLanguage.SYSTEM

        return UserPreferences(
            themeMode = themeMode,
            language = language,
            telegramBotToken = this[KEY_TELEGRAM_BOT_TOKEN] ?: "",
            preferSafPicker = this[KEY_PREFER_SAF_PICKER] ?: true,
            autoDownloadImages = this[KEY_AUTO_DOWNLOAD_IMAGES] ?: true,
            sendByEnter = this[KEY_SEND_BY_ENTER] ?: false,
            bubbleCornerRadiusDp = (this[KEY_BUBBLE_CORNER_RADIUS_DP] ?: 16).coerceIn(2, 24),
            renderBridgeUserSuffix = this[KEY_RENDER_BRIDGE_USER_SUFFIX] ?: true,
            reactionEmojiCounts = decodeReactionCounts(this[KEY_REACTION_EMOJI_COUNTS]),
        )
    }

    companion object {
        private const val STORE_NAME = "vectogram_preferences"
        private const val MAX_TRACKED_REACTION_EMOJIS = 64
        private val json = Json { ignoreUnknownKeys = true }

        private val KEY_THEME_MODE = stringPreferencesKey("theme_mode")
        private val KEY_LANGUAGE = stringPreferencesKey("language")
        private val KEY_TELEGRAM_BOT_TOKEN = stringPreferencesKey("telegram_bot_token")
        private val KEY_PREFER_SAF_PICKER = booleanPreferencesKey("prefer_saf_picker")
        private val KEY_AUTO_DOWNLOAD_IMAGES = booleanPreferencesKey("auto_download_images")
        private val KEY_SEND_BY_ENTER = booleanPreferencesKey("send_by_enter")
        private val KEY_BUBBLE_CORNER_RADIUS_DP = intPreferencesKey("bubble_corner_radius_dp")
        private val KEY_RENDER_BRIDGE_USER_SUFFIX = booleanPreferencesKey("render_bridge_user_suffix")
        private val KEY_REACTION_EMOJI_COUNTS = stringPreferencesKey("reaction_emoji_counts")

        @Volatile
        private var cachedDataStore: DataStore<Preferences>? = null

        private fun getOrCreateDataStore(appContext: Context): DataStore<Preferences> {
            return cachedDataStore ?: synchronized(this) {
                cachedDataStore ?: PreferenceDataStoreFactory.create(
                    produceFile = { appContext.preferencesDataStoreFile(STORE_NAME) },
                ).also { cachedDataStore = it }
            }
        }
    }
}
