package com.vectogram.core.stickers

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.vectogram.core.model.MatrixClientRepository
import com.vectogram.core.model.PreferencesRepository
import com.vectogram.core.model.StickerDiscoveryResult
import com.vectogram.core.model.StickerItem
import com.vectogram.core.model.StickerPack
import com.vectogram.core.model.StickerPackRef
import com.vectogram.core.model.StickerRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

class DefaultStickerRepository internal constructor(
    private val storageDir: File,
    private val cacheDir: File,
    private val matrixRepository: MatrixClientRepository,
    private val preferencesRepository: PreferencesRepository,
    private val okHttpClient: OkHttpClient,
    private val discoveryService: TelegramStickerDiscoveryService,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : StickerRepository {

    constructor(
        context: Context,
        matrixRepository: MatrixClientRepository,
        preferencesRepository: PreferencesRepository,
        okHttpClient: OkHttpClient,
    ) : this(
        storageDir = File(context.applicationContext.filesDir, "datastore"),
        cacheDir = File(context.applicationContext.cacheDir, "vectogram_stickers"),
        matrixRepository = matrixRepository,
        preferencesRepository = preferencesRepository,
        okHttpClient = okHttpClient,
        discoveryService = TelegramStickerDiscoveryService(
            okHttpClient = okHttpClient,
            botTokenProvider = { preferencesRepository.preferences.value.telegramBotToken },
        ),
        ioDispatcher = Dispatchers.IO,
    )

    private val repoScope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val stateMutex = Mutex()
    private val initCompleted = CompletableDeferred<Unit>()

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    private val dataStore: DataStore<Preferences> by lazy {
        storageDir.mkdirs()
        val targetFile = File(storageDir, DATASTORE_FILE_NAME)
        val key = targetFile.canonicalPath
        dataStoreRegistry.getOrPut(key) {
            PreferenceDataStoreFactory.create(
                scope = CoroutineScope(SupervisorJob() + ioDispatcher),
                produceFile = { targetFile },
            )
        }
    }

    private val _savedPacks = MutableStateFlow<List<StickerPack>>(emptyList())
    override val savedPacks: StateFlow<List<StickerPack>> = _savedPacks.asStateFlow()

    private val _favoriteStickers = MutableStateFlow<List<StickerItem>>(emptyList())
    override val favoriteStickers: StateFlow<List<StickerItem>> = _favoriteStickers.asStateFlow()

    private val _recentStickers = MutableStateFlow<List<StickerItem>>(emptyList())
    override val recentStickers: StateFlow<List<StickerItem>> = _recentStickers.asStateFlow()

    private val _recentEmojis = MutableStateFlow<List<String>>(emptyList())
    override val recentEmojis: StateFlow<List<String>> = _recentEmojis.asStateFlow()

    // In-memory mirror of persisted remoteUrl -> mxcUrl upload cache
    private val uploadCache = LinkedHashMap<String, String>()

    init {
        cacheDir.mkdirs()
        repoScope.launch {
            loadPersistedState()
        }
    }

    private suspend fun loadPersistedState() {
        try {
            val prefs = dataStore.data.first()
            stateMutex.withLock {
                val packs = prefs[KEY_SAVED_PACKS]
                    ?.let { decodeJsonOrDefault(it, ListSerializer(StickerPack.serializer()), emptyList()) }
                    .orEmpty()
                    .map { it.copy(isSaved = true) }

                val favorites = prefs[KEY_FAVORITE_STICKERS]
                    ?.let { decodeJsonOrDefault(it, ListSerializer(StickerItem.serializer()), emptyList()) }
                    .orEmpty()

                val recents = prefs[KEY_RECENT_STICKERS]
                    ?.let { decodeJsonOrDefault(it, ListSerializer(StickerItem.serializer()), emptyList()) }
                    .orEmpty()

                val emojis = prefs[KEY_RECENT_EMOJIS]
                    ?.let { decodeJsonOrDefault(it, ListSerializer(String.serializer()), emptyList()) }
                    .orEmpty()

                val cachedUploads = prefs[KEY_UPLOAD_CACHE]
                    ?.let {
                        decodeJsonOrDefault(
                            it,
                            MapSerializer(String.serializer(), String.serializer()),
                            emptyMap(),
                        )
                    }
                    .orEmpty()

                uploadCache.clear()
                uploadCache.putAll(cachedUploads)
                learnUploadMappingsFromPacks(packs)
                learnUploadMappingsFromStickers(favorites)

                _savedPacks.value = packs
                _favoriteStickers.value = favorites
                _recentStickers.value = recents
                _recentEmojis.value = emojis
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            // Keep default empty state if DataStore cannot be read on first launch
        } finally {
            initCompleted.complete(Unit)
        }
    }

    private suspend fun ensureInitialized() {
        initCompleted.await()
    }

    override suspend fun syncFromMatrixAccountData() {
        ensureInitialized()

        val vectogramRaw = matrixRepository
            .getAccountData(MatrixStickerPackCodec.EVENT_TYPE_VECTOGRAM_PACKS)
            .getOrNull()
        val poniesRaw = matrixRepository
            .getAccountData(MatrixStickerPackCodec.EVENT_TYPE_PONIES_USER_EMOTES)
            .getOrNull()

        val vectogramData = vectogramRaw?.let { MatrixStickerPackCodec.decodeVectogramAccountData(it) }
            ?: VectogramStickerAccountData()
        val poniesPacks = poniesRaw?.let { MatrixStickerPackCodec.decodePoniesUserEmotes(it) }
            .orEmpty()

        if (vectogramData.packs.isEmpty() && vectogramData.favorites.isEmpty() && poniesPacks.isEmpty()) {
            return
        }

        stateMutex.withLock {
            val mergedByKey = linkedMapOf<String, StickerPack>()

            // Keep existing local saved packs first
            for (pack in _savedPacks.value) {
                mergedByKey[pack.shortName.lowercase()] = pack.copy(isSaved = true)
            }
            // Merge MSC2545 im.ponies.user_emotes
            for (pack in poniesPacks) {
                val key = pack.shortName.lowercase()
                val existing = mergedByKey[key]
                mergedByKey[key] = if (existing == null) {
                    pack.copy(isSaved = true)
                } else {
                    mergeTwoPacks(existing, pack).copy(isSaved = true)
                }
            }
            // Merge com.vectogram.sticker_packs (highest fidelity)
            for (pack in vectogramData.packs) {
                val key = pack.shortName.lowercase()
                val existing = mergedByKey[key]
                mergedByKey[key] = if (existing == null) {
                    pack.copy(isSaved = true)
                } else {
                    mergeTwoPacks(existing, pack).copy(isSaved = true)
                }
            }

            val mergedPacks = mergedByKey.values.toList()
            val mergedFavorites = mergeStickerLists(_favoriteStickers.value, vectogramData.favorites)

            learnUploadMappingsFromPacks(mergedPacks)
            learnUploadMappingsFromStickers(mergedFavorites)

            _savedPacks.value = mergedPacks
            _favoriteStickers.value = mergedFavorites
            persistAllLocked()
        }
    }

    override suspend fun discoverStickerPackForSticker(sticker: StickerItem): StickerDiscoveryResult {
        ensureInitialized()

        return when (val result = discoveryService.discoverPackForSticker(sticker)) {
            is StickerDiscoveryResult.Found -> {
                result.copy(pack = enrichDiscoveredPack(result.pack))
            }

            is StickerDiscoveryResult.UnsupportedFormat -> result

            is StickerDiscoveryResult.NotFound -> {
                val targetShortName = sticker.packRef.shortName.trim()
                val localMatch = if (targetShortName.isNotEmpty()) {
                    _savedPacks.value.firstOrNull {
                        it.shortName.equals(targetShortName, ignoreCase = true)
                    }
                } else {
                    null
                }
                if (localMatch != null) {
                    StickerDiscoveryResult.Found(
                        pack = localMatch.copy(isSaved = true),
                        fromTelegramServer = false,
                    )
                } else {
                    result
                }
            }
        }
    }

    override suspend fun discoverTelegramPackByNameOrUrl(input: String): StickerDiscoveryResult {
        ensureInitialized()
        return when (val result = discoveryService.discoverPackByNameOrUrl(input)) {
            is StickerDiscoveryResult.Found -> {
                result.copy(pack = enrichDiscoveredPack(result.pack))
            }

            is StickerDiscoveryResult.UnsupportedFormat -> result

            is StickerDiscoveryResult.NotFound -> result
        }
    }

    override suspend fun saveStickerPack(pack: StickerPack): Result<StickerPack> {
        ensureInitialized()
        return try {
            val canonicalPackUrl = pack.packUrl
                ?: if (pack.source == StickerPackRef.SOURCE_TELEGRAM) {
                    StickerPackRef.telegramUrl(pack.shortName)
                } else {
                    null
                }

            val normalizedStickers = pack.stickers.map { sticker ->
                sticker.copy(
                    packRef = sticker.packRef.copy(
                        shortName = pack.shortName,
                        title = pack.title,
                        source = pack.source,
                        packUrl = canonicalPackUrl ?: sticker.packRef.packUrl,
                        stickerId = sticker.packRef.stickerId ?: sticker.id,
                        emoji = sticker.packRef.emoji ?: sticker.emoji,
                    ),
                )
            }

            val uploadSemaphore = Semaphore(UPLOAD_CONCURRENCY)
            val newMappings = ConcurrentHashMap<String, String>()

            val uploadedStickers = coroutineScope {
                normalizedStickers.map { sticker ->
                    async(ioDispatcher) {
                        uploadSemaphore.withPermit {
                            uploadStickerIfNeeded(sticker, newMappings)
                        }
                    }
                }.awaitAll()
            }

            val savedPack = pack.copy(
                packUrl = canonicalPackUrl,
                thumbnailUrl = pack.thumbnailUrl
                    ?: uploadedStickers.firstOrNull()?.let { it.mxcUrl ?: it.remoteUrl },
                isSaved = true,
                stickers = uploadedStickers,
                updatedAt = System.currentTimeMillis(),
            )

            val snapshotPacks: List<StickerPack>
            val snapshotFavorites: List<StickerItem>

            stateMutex.withLock {
                uploadCache.putAll(newMappings)
                learnUploadMappingsFromPacks(listOf(savedPack))

                val updated = _savedPacks.value.toMutableList()
                val existingIndex = updated.indexOfFirst {
                    it.shortName.equals(savedPack.shortName, ignoreCase = true)
                }
                if (existingIndex >= 0) {
                    updated[existingIndex] = savedPack
                } else {
                    updated.add(0, savedPack)
                }
                _savedPacks.value = updated
                snapshotPacks = updated.toList()
                snapshotFavorites = _favoriteStickers.value
                persistAllLocked()
            }

            writeBackMatrixAccountData(snapshotPacks, snapshotFavorites)
            Result.success(savedPack)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    override suspend fun removeStickerPack(shortName: String): Result<Unit> {
        ensureInitialized()
        return try {
            val snapshotPacks: List<StickerPack>
            val snapshotFavorites: List<StickerItem>

            stateMutex.withLock {
                val filtered = _savedPacks.value.filterNot {
                    it.shortName.equals(shortName, ignoreCase = true)
                }
                _savedPacks.value = filtered
                snapshotPacks = filtered
                snapshotFavorites = _favoriteStickers.value
                persistAllLocked()
            }

            writeBackMatrixAccountData(snapshotPacks, snapshotFavorites)
            Result.success(Unit)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    override suspend fun toggleFavoriteSticker(sticker: StickerItem): Result<Boolean> {
        ensureInitialized()
        return try {
            val nowFavorite: Boolean
            val snapshotPacks: List<StickerPack>
            val snapshotFavorites: List<StickerItem>

            stateMutex.withLock {
                val current = _favoriteStickers.value.toMutableList()
                val existingIndex = current.indexOfFirst { isSameSticker(it, sticker) }
                if (existingIndex >= 0) {
                    current.removeAt(existingIndex)
                    nowFavorite = false
                } else {
                    current.add(0, sticker)
                    nowFavorite = true
                }
                _favoriteStickers.value = current
                snapshotPacks = _savedPacks.value
                snapshotFavorites = current.toList()
                persistAllLocked()
            }

            // Best-effort sync of favorites in com.vectogram.sticker_packs
            runCatching {
                matrixRepository.setAccountData(
                    MatrixStickerPackCodec.EVENT_TYPE_VECTOGRAM_PACKS,
                    MatrixStickerPackCodec.encodeVectogramPacks(snapshotPacks, snapshotFavorites),
                )
            }
            Result.success(nowFavorite)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    override suspend fun recordStickerUsed(sticker: StickerItem) {
        ensureInitialized()
        stateMutex.withLock {
            val updated = buildList {
                add(sticker)
                for (existing in _recentStickers.value) {
                    if (!isSameSticker(existing, sticker)) {
                        add(existing)
                    }
                    if (size >= MAX_RECENT_STICKERS) break
                }
            }
            _recentStickers.value = updated
            persistAllLocked()
        }
    }

    override suspend fun recordEmojiUsed(emoji: String) {
        val trimmed = emoji.trim()
        if (trimmed.isEmpty()) return
        ensureInitialized()
        stateMutex.withLock {
            val updated = buildList {
                add(trimmed)
                for (existing in _recentEmojis.value) {
                    if (existing != trimmed) {
                        add(existing)
                    }
                    if (size >= MAX_RECENT_EMOJIS) break
                }
            }
            _recentEmojis.value = updated
            persistAllLocked()
        }
    }

    override suspend fun ensureStickerMxcUploaded(sticker: StickerItem): Result<StickerItem> {
        ensureInitialized()

        // Already uploaded to Matrix
        if (isValidMxcUrl(sticker.mxcUrl)) {
            val remote = sticker.remoteUrl?.takeIf { it.isNotBlank() }
            if (remote != null) {
                stateMutex.withLock {
                    if (uploadCache[remote] != sticker.mxcUrl) {
                        uploadCache[remote] = sticker.mxcUrl!!
                        persistAllLocked()
                    }
                }
            }
            return Result.success(sticker)
        }

        // Check remoteUrl -> mxcUrl upload cache
        val remoteUrl = sticker.remoteUrl?.takeIf { it.isNotBlank() }
        if (remoteUrl != null) {
            val cachedMxc = stateMutex.withLock { uploadCache[remoteUrl] }
            if (isValidMxcUrl(cachedMxc)) {
                val updated = sticker.copy(mxcUrl = cachedMxc)
                propagateUploadedSticker(updated)
                return Result.success(updated)
            }
        }

        // Load from local cache file or download from remoteUrl, then upload to Matrix
        return withContext(ioDispatcher) {
            try {
                val loaded = loadOrDownloadStickerBytes(sticker)
                    .getOrElse { return@withContext Result.failure(it) }

                val mimeType = loaded.mimeType.ifBlank { sticker.mimeType.ifBlank { "image/webp" } }
                val fileName = buildStickerFileName(sticker, mimeType)

                val uploadedMxc = matrixRepository.uploadMediaBytes(
                    bytes = loaded.bytes,
                    fileName = fileName,
                    mimeType = mimeType,
                ).getOrElse { return@withContext Result.failure(it) }

                val updated = sticker.copy(
                    mxcUrl = uploadedMxc,
                    localCachePath = loaded.localFilePath ?: sticker.localCachePath,
                    mimeType = mimeType,
                )

                stateMutex.withLock {
                    if (remoteUrl != null) {
                        uploadCache[remoteUrl] = uploadedMxc
                    }
                    propagateUploadedStickerLocked(updated)
                    persistAllLocked()
                }

                Result.success(updated)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Result.failure(t)
            }
        }
    }

    // -------------------------------------------------------------------------
    // Internal helpers
    // -------------------------------------------------------------------------

    private suspend fun uploadStickerIfNeeded(
        sticker: StickerItem,
        newMappings: ConcurrentHashMap<String, String>,
    ): StickerItem {
        if (isValidMxcUrl(sticker.mxcUrl)) {
            sticker.remoteUrl?.takeIf { it.isNotBlank() }?.let { remote ->
                newMappings[remote] = sticker.mxcUrl!!
            }
            return sticker
        }

        val remoteUrl = sticker.remoteUrl?.takeIf { it.isNotBlank() }
        if (remoteUrl != null) {
            val cached = stateMutex.withLock { uploadCache[remoteUrl] } ?: newMappings[remoteUrl]
            if (isValidMxcUrl(cached)) {
                return sticker.copy(mxcUrl = cached)
            }
        }

        val loaded = loadOrDownloadStickerBytes(sticker).getOrNull() ?: return sticker
        val mimeType = loaded.mimeType.ifBlank { sticker.mimeType.ifBlank { "image/webp" } }
        val fileName = buildStickerFileName(sticker, mimeType)

        val uploadedMxc = matrixRepository.uploadMediaBytes(
            bytes = loaded.bytes,
            fileName = fileName,
            mimeType = mimeType,
        ).getOrNull()

        if (isValidMxcUrl(uploadedMxc)) {
            if (remoteUrl != null) {
                newMappings[remoteUrl] = uploadedMxc!!
            }
            return sticker.copy(
                mxcUrl = uploadedMxc,
                localCachePath = loaded.localFilePath ?: sticker.localCachePath,
                mimeType = mimeType,
            )
        }

        return sticker.copy(
            localCachePath = loaded.localFilePath ?: sticker.localCachePath,
        )
    }

    private fun loadOrDownloadStickerBytes(sticker: StickerItem): Result<LoadedStickerBytes> {
        // 1. Try existing localCachePath first
        val existingPath = sticker.localCachePath?.takeIf { it.isNotBlank() }
        if (existingPath != null) {
            val file = File(existingPath)
            if (file.isFile && file.length() > 0L) {
                return Result.success(
                    LoadedStickerBytes(
                        bytes = file.readBytes(),
                        mimeType = sticker.mimeType,
                        localFilePath = file.absolutePath,
                    ),
                )
            }
        }

        // 2. Try deterministic cache file for remoteUrl
        val remoteUrl = sticker.remoteUrl?.takeIf { it.isNotBlank() }
            ?: return Result.failure(
                IllegalStateException("Sticker '${sticker.id}' has neither mxcUrl, localCachePath, nor remoteUrl"),
            )

        val ext = extensionForMimeOrUrl(sticker.mimeType, remoteUrl)
        val cachedFile = File(cacheDir, "${sha256Hex(remoteUrl)}.$ext")
        if (cachedFile.isFile && cachedFile.length() > 0L) {
            return Result.success(
                LoadedStickerBytes(
                    bytes = cachedFile.readBytes(),
                    mimeType = sticker.mimeType,
                    localFilePath = cachedFile.absolutePath,
                ),
            )
        }

        // 3. Download from remoteUrl via OkHttp and cache locally
        val request = Request.Builder()
            .url(remoteUrl)
            .get()
            .build()

        return try {
            okHttpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    return Result.failure(
                        IllegalStateException("Failed to download sticker (${response.code}): $remoteUrl"),
                    )
                }
                val body = response.body
                    ?: return Result.failure(IllegalStateException("Empty sticker response: $remoteUrl"))
                val bytes = body.bytes()
                if (bytes.isEmpty()) {
                    return Result.failure(IllegalStateException("Downloaded 0 bytes for sticker: $remoteUrl"))
                }
                val contentType = response.header("Content-Type")
                    ?.substringBefore(';')
                    ?.trim()
                    ?.takeIf { it.isNotBlank() && it != "application/octet-stream" }
                    ?: sticker.mimeType
                val finalExt = extensionForMimeOrUrl(contentType, remoteUrl)
                cacheDir.mkdirs()
                val outFile = File(cacheDir, "${sha256Hex(remoteUrl)}.$finalExt")
                outFile.writeBytes(bytes)
                Result.success(
                    LoadedStickerBytes(
                        bytes = bytes,
                        mimeType = contentType,
                        localFilePath = outFile.absolutePath,
                    ),
                )
            }
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    private suspend fun writeBackMatrixAccountData(
        packs: List<StickerPack>,
        favorites: List<StickerItem>,
    ) {
        val vectogramJson = MatrixStickerPackCodec.encodeVectogramPacks(packs, favorites)
        val poniesJson = MatrixStickerPackCodec.encodePoniesUserEmotes(packs)

        runCatching {
            matrixRepository.setAccountData(
                MatrixStickerPackCodec.EVENT_TYPE_VECTOGRAM_PACKS,
                vectogramJson,
            )
        }
        runCatching {
            matrixRepository.setAccountData(
                MatrixStickerPackCodec.EVENT_TYPE_PONIES_USER_EMOTES,
                poniesJson,
            )
        }
    }

    private suspend fun enrichDiscoveredPack(pack: StickerPack): StickerPack {
        return stateMutex.withLock {
            val savedMatch = _savedPacks.value.firstOrNull {
                it.shortName.equals(pack.shortName, ignoreCase = true)
            }
            val savedById = savedMatch?.stickers?.associateBy { it.id }.orEmpty()
            val savedByRemote = savedMatch?.stickers
                ?.mapNotNull { item -> item.remoteUrl?.let { it to item } }
                ?.toMap()
                .orEmpty()

            val enrichedStickers = pack.stickers.map { item ->
                val matchedSaved = savedById[item.id] ?: item.remoteUrl?.let { savedByRemote[it] }
                val cachedMxc = item.mxcUrl?.takeIf { isValidMxcUrl(it) }
                    ?: matchedSaved?.mxcUrl?.takeIf { isValidMxcUrl(it) }
                    ?: item.remoteUrl?.let { uploadCache[it] }?.takeIf { isValidMxcUrl(it) }
                val cachedPath = item.localCachePath ?: matchedSaved?.localCachePath
                item.copy(
                    mxcUrl = cachedMxc,
                    localCachePath = cachedPath,
                )
            }

            pack.copy(
                isSaved = savedMatch != null,
                stickers = enrichedStickers,
            )
        }
    }

    private suspend fun propagateUploadedSticker(updated: StickerItem) {
        stateMutex.withLock {
            propagateUploadedStickerLocked(updated)
            persistAllLocked()
        }
    }

    private fun propagateUploadedStickerLocked(updated: StickerItem) {
        _savedPacks.value = _savedPacks.value.map { pack ->
            var changed = false
            val newStickers = pack.stickers.map { item ->
                if (isSameSticker(item, updated)) {
                    changed = true
                    item.copy(
                        mxcUrl = updated.mxcUrl ?: item.mxcUrl,
                        localCachePath = updated.localCachePath ?: item.localCachePath,
                    )
                } else {
                    item
                }
            }
            if (changed) pack.copy(stickers = newStickers) else pack
        }

        _favoriteStickers.value = _favoriteStickers.value.map { item ->
            if (isSameSticker(item, updated)) {
                item.copy(
                    mxcUrl = updated.mxcUrl ?: item.mxcUrl,
                    localCachePath = updated.localCachePath ?: item.localCachePath,
                )
            } else {
                item
            }
        }

        _recentStickers.value = _recentStickers.value.map { item ->
            if (isSameSticker(item, updated)) {
                item.copy(
                    mxcUrl = updated.mxcUrl ?: item.mxcUrl,
                    localCachePath = updated.localCachePath ?: item.localCachePath,
                )
            } else {
                item
            }
        }
    }

    private suspend fun persistAllLocked() {
        val packsJson = json.encodeToString(ListSerializer(StickerPack.serializer()), _savedPacks.value)
        val favoritesJson = json.encodeToString(ListSerializer(StickerItem.serializer()), _favoriteStickers.value)
        val recentsJson = json.encodeToString(ListSerializer(StickerItem.serializer()), _recentStickers.value)
        val emojisJson = json.encodeToString(ListSerializer(String.serializer()), _recentEmojis.value)
        val cacheJson = json.encodeToString(
            MapSerializer(String.serializer(), String.serializer()),
            uploadCache,
        )

        dataStore.edit { prefs ->
            prefs[KEY_SAVED_PACKS] = packsJson
            prefs[KEY_FAVORITE_STICKERS] = favoritesJson
            prefs[KEY_RECENT_STICKERS] = recentsJson
            prefs[KEY_RECENT_EMOJIS] = emojisJson
            prefs[KEY_UPLOAD_CACHE] = cacheJson
        }
    }

    private fun learnUploadMappingsFromPacks(packs: List<StickerPack>) {
        for (pack in packs) {
            learnUploadMappingsFromStickers(pack.stickers)
        }
    }

    private fun learnUploadMappingsFromStickers(stickers: List<StickerItem>) {
        for (sticker in stickers) {
            val remote = sticker.remoteUrl?.takeIf { it.isNotBlank() }
            val mxc = sticker.mxcUrl?.takeIf { isValidMxcUrl(it) }
            if (remote != null && mxc != null) {
                uploadCache[remote] = mxc
            }
        }
    }

    private fun mergeTwoPacks(base: StickerPack, incoming: StickerPack): StickerPack {
        val mergedStickers = mergeStickerLists(base.stickers, incoming.stickers)
        return base.copy(
            title = incoming.title.ifBlank { base.title },
            thumbnailUrl = incoming.thumbnailUrl ?: base.thumbnailUrl,
            source = incoming.source.ifBlank { base.source },
            packUrl = incoming.packUrl ?: base.packUrl,
            isSaved = base.isSaved || incoming.isSaved,
            stickers = mergedStickers,
            updatedAt = maxOf(base.updatedAt, incoming.updatedAt),
        )
    }

    private fun mergeStickerLists(
        first: List<StickerItem>,
        second: List<StickerItem>,
    ): List<StickerItem> {
        val result = first.toMutableList()
        for (candidate in second) {
            val idx = result.indexOfFirst { isSameSticker(it, candidate) }
            if (idx >= 0) {
                val existing = result[idx]
                result[idx] = existing.copy(
                    body = candidate.body.ifBlank { existing.body },
                    emoji = candidate.emoji.ifBlank { existing.emoji },
                    mxcUrl = candidate.mxcUrl ?: existing.mxcUrl,
                    remoteUrl = candidate.remoteUrl ?: existing.remoteUrl,
                    thumbnailUrl = candidate.thumbnailUrl ?: existing.thumbnailUrl,
                    localCachePath = candidate.localCachePath ?: existing.localCachePath,
                    mimeType = candidate.mimeType.ifBlank { existing.mimeType },
                    packRef = existing.packRef.copy(
                        title = candidate.packRef.title ?: existing.packRef.title,
                        packUrl = candidate.packRef.packUrl ?: existing.packRef.packUrl,
                        stickerId = candidate.packRef.stickerId ?: existing.packRef.stickerId,
                        emoji = candidate.packRef.emoji ?: existing.packRef.emoji,
                    ),
                )
            } else {
                result.add(candidate)
            }
        }
        return result
    }

    private fun isSameSticker(a: StickerItem, b: StickerItem): Boolean {
        if (!a.mxcUrl.isNullOrBlank() && a.mxcUrl == b.mxcUrl) return true
        if (!a.remoteUrl.isNullOrBlank() && a.remoteUrl == b.remoteUrl) return true
        return a.id == b.id && a.packRef.shortName.equals(b.packRef.shortName, ignoreCase = true)
    }

    private fun isValidMxcUrl(url: String?): Boolean {
        return !url.isNullOrBlank() && url.startsWith("mxc://", ignoreCase = true)
    }

    private fun buildStickerFileName(sticker: StickerItem, mimeType: String): String {
        val ext = extensionForMimeOrUrl(mimeType, sticker.remoteUrl)
        val safeId = sticker.id.replace(Regex("[^A-Za-z0-9_-]"), "_").ifBlank { "sticker" }
        return "$safeId.$ext"
    }

    private fun extensionForMimeOrUrl(mimeType: String?, url: String?): String {
        return when (mimeType?.lowercase()?.substringBefore(';')?.trim()) {
            "image/webp" -> "webp"
            "image/png" -> "png"
            "image/gif" -> "gif"
            "image/jpeg", "image/jpg" -> "jpg"
            "video/webm" -> "webm"
            "application/x-tgsticker" -> "tgs"
            else -> {
                val path = url?.substringBefore('?')?.substringBefore('#')?.lowercase().orEmpty()
                when {
                    path.endsWith(".png") -> "png"
                    path.endsWith(".gif") -> "gif"
                    path.endsWith(".jpg") || path.endsWith(".jpeg") -> "jpg"
                    path.endsWith(".webm") -> "webm"
                    path.endsWith(".tgs") -> "tgs"
                    else -> "webp"
                }
            }
        }
    }

    private fun sha256Hex(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun <T> decodeJsonOrDefault(
        raw: String,
        serializer: kotlinx.serialization.KSerializer<T>,
        default: T,
    ): T {
        if (raw.isBlank()) return default
        return runCatching { json.decodeFromString(serializer, raw) }.getOrDefault(default)
    }

    private data class LoadedStickerBytes(
        val bytes: ByteArray,
        val mimeType: String,
        val localFilePath: String?,
    )

    companion object {
        private const val DATASTORE_FILE_NAME = "vectogram_stickers.preferences_pb"
        private const val UPLOAD_CONCURRENCY = 4
        private const val MAX_RECENT_STICKERS = 48
        private const val MAX_RECENT_EMOJIS = 48

        private val KEY_SAVED_PACKS = stringPreferencesKey("saved_packs_json")
        private val KEY_FAVORITE_STICKERS = stringPreferencesKey("favorite_stickers_json")
        private val KEY_RECENT_STICKERS = stringPreferencesKey("recent_stickers_json")
        private val KEY_RECENT_EMOJIS = stringPreferencesKey("recent_emojis_json")
        private val KEY_UPLOAD_CACHE = stringPreferencesKey("remote_to_mxc_cache_json")

        private val dataStoreRegistry = ConcurrentHashMap<String, DataStore<Preferences>>()
    }
}
