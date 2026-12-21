package com.vectogram.core.stickers

import com.vectogram.core.model.StickerDiscoveryResult
import com.vectogram.core.model.StickerItem
import com.vectogram.core.model.StickerPack
import com.vectogram.core.model.StickerPackRef
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

class TelegramStickerDiscoveryService(
    private val okHttpClient: OkHttpClient,
    private val botTokenProvider: () -> String,
    private val telegramWebBaseUrl: String = DEFAULT_TELEGRAM_WEB_BASE_URL,
    private val telegramApiBaseUrl: String = DEFAULT_TELEGRAM_API_BASE_URL,
    private val fstikApiBaseUrl: String? = if (telegramWebBaseUrl == DEFAULT_TELEGRAM_WEB_BASE_URL) {
        DEFAULT_FSTIK_API_BASE_URL
    } else {
        null
    },
) {
    private val json = Json {
        ignoreUnknownKeys = true
    }

    private sealed interface FetchOutcome {
        data class Pack(val pack: StickerPack) : FetchOutcome
        data class UnsupportedTgs(val title: String?, val reason: String) : FetchOutcome
        data class Failure(val reason: String) : FetchOutcome
    }

    /**
     * Discover a Telegram sticker pack by URL (`https://t.me/addstickers/Animals`,
     * `http://telegram.me/addstickers/Animals`, `tg://addstickers?set=Animals`) or short name (`Animals`).
     *
     * Strategy 1: If a Telegram Bot Token is configured, query `<apiBase>/bot<TOKEN>/getStickerSet`
     * and resolve each sticker file via `getFile`.
     * Strategy 2: Query public Telegram sticker index (`api.fstik.app`) to retrieve full static (WebP)
     * and video (WebM) sticker lists without requiring a bot token, and detect unsupported TGS packs.
     * Strategy 3: Fetch `<webBase>/addstickers/<shortName>` HTML as a final fallback (never returns
     * an empty pack with 0 stickers).
     */
    suspend fun discoverPackByNameOrUrl(input: String): StickerDiscoveryResult {
        val trimmed = input.trim()
        val shortName = extractShortName(trimmed)
            ?: return StickerDiscoveryResult.NotFound(
                query = trimmed,
                reason = "Invalid Telegram sticker pack URL or short name",
            )

        val token = botTokenProvider().trim()
        val failureReasons = mutableListOf<String>()

        if (token.isNotEmpty()) {
            when (val botOutcome = discoverViaBotApi(shortName, token)) {
                is FetchOutcome.Pack -> {
                    return StickerDiscoveryResult.Found(
                        pack = botOutcome.pack,
                        fromTelegramServer = true,
                    )
                }

                is FetchOutcome.UnsupportedTgs -> {
                    return StickerDiscoveryResult.UnsupportedFormat(
                        query = shortName,
                        title = botOutcome.title,
                        formatName = "TGS",
                        reason = botOutcome.reason,
                    )
                }

                is FetchOutcome.Failure -> {
                    failureReasons += "Bot API: ${botOutcome.reason}"
                }
            }
        }

        val fstikBase = fstikApiBaseUrl?.trim()?.trimEnd('/')?.takeIf { it.isNotEmpty() }
        if (fstikBase != null) {
            when (val fstikOutcome = discoverViaFstikApi(shortName, fstikBase)) {
                is FetchOutcome.Pack -> {
                    return StickerDiscoveryResult.Found(
                        pack = fstikOutcome.pack,
                        fromTelegramServer = true,
                    )
                }

                is FetchOutcome.UnsupportedTgs -> {
                    return StickerDiscoveryResult.UnsupportedFormat(
                        query = shortName,
                        title = fstikOutcome.title,
                        formatName = "TGS",
                        reason = fstikOutcome.reason,
                    )
                }

                is FetchOutcome.Failure -> {
                    failureReasons += "Telegram Directory: ${fstikOutcome.reason}"
                }
            }
        }

        when (val webOutcome = discoverViaTelegramWeb(shortName)) {
            is FetchOutcome.Pack -> {
                return StickerDiscoveryResult.Found(
                    pack = webOutcome.pack,
                    fromTelegramServer = true,
                )
            }

            is FetchOutcome.UnsupportedTgs -> {
                return StickerDiscoveryResult.UnsupportedFormat(
                    query = shortName,
                    title = webOutcome.title,
                    formatName = "TGS",
                    reason = webOutcome.reason,
                )
            }

            is FetchOutcome.Failure -> {
                failureReasons += "Web: ${webOutcome.reason}"
            }
        }

        return StickerDiscoveryResult.NotFound(
            query = shortName,
            reason = failureReasons.joinToString("; ").ifBlank { "Sticker pack not found on Telegram" },
        )
    }

    /**
     * Strategy 3: Automatically discover the owning Telegram sticker pack for a received [StickerItem].
     * Extracts clues from `packRef.shortName`, `packRef.packUrl`, `body`, and `id`, queries Telegram,
     * and merges/preserves the received sticker's `mxcUrl` (and `localCachePath`) into the resulting pack.
     */
    suspend fun discoverPackForSticker(sticker: StickerItem): StickerDiscoveryResult {
        val clues = extractCluesFromSticker(sticker)
        if (clues.isEmpty()) {
            return StickerDiscoveryResult.NotFound(
                query = sticker.body.ifBlank { sticker.id },
                reason = "No Telegram sticker pack clue found in packRef, body, or id",
            )
        }

        var lastNotFound: StickerDiscoveryResult.NotFound? = null
        for (clue in clues) {
            when (val result = discoverPackByNameOrUrl(clue)) {
                is StickerDiscoveryResult.Found -> {
                    val mergedPack = mergeOriginalStickerMxc(result.pack, sticker)
                    return result.copy(pack = mergedPack)
                }

                is StickerDiscoveryResult.UnsupportedFormat -> {
                    return result
                }

                is StickerDiscoveryResult.NotFound -> {
                    lastNotFound = result
                }
            }
        }

        return lastNotFound ?: StickerDiscoveryResult.NotFound(
            query = clues.first(),
            reason = "Unable to discover Telegram sticker pack",
        )
    }

    // -------------------------------------------------------------------------
    // Strategy 1: Telegram Bot API
    // -------------------------------------------------------------------------

    private suspend fun discoverViaBotApi(
        shortName: String,
        token: String,
    ): FetchOutcome = withContext(Dispatchers.IO) {
        try {
            val apiBase = telegramApiBaseUrl.trimEnd('/')
            val encodedName = URLEncoder.encode(shortName, StandardCharsets.UTF_8.name())
            val url = "$apiBase/bot$token/getStickerSet?name=$encodedName"

            val body = executeGet(url).getOrElse {
                return@withContext FetchOutcome.Failure(it.message ?: "Request failed")
            }
            val response = json.decodeFromString(BotApiStickerSetResponse.serializer(), body)
            if (!response.ok || response.result == null) {
                return@withContext FetchOutcome.Failure(
                    response.description ?: "Telegram Bot API getStickerSet failed",
                )
            }

            val set = response.result
            val resolvedName = set.name.ifBlank { shortName }
            val resolvedTitle = set.title.ifBlank { resolvedName }
            val canonicalPackUrl = StickerPackRef.telegramUrl(resolvedName)

            if (set.stickers.isEmpty()) {
                return@withContext FetchOutcome.Failure("Sticker set contains no stickers")
            }

            val supportedTgStickers = set.stickers.filterNot { it.isAnimated }
            if (supportedTgStickers.isEmpty()) {
                return@withContext FetchOutcome.UnsupportedTgs(
                    title = resolvedTitle,
                    reason = "TGS animated sticker packs are not supported",
                )
            }

            val semaphore = Semaphore(BOT_FILE_CONCURRENCY)
            val resolvedStickers = coroutineScope {
                supportedTgStickers.mapIndexed { index, tgSticker ->
                    async {
                        semaphore.withPermit {
                            val filePath = resolveBotFilePath(apiBase, token, tgSticker.fileId)
                            val thumbPath = tgSticker.thumbnail?.fileId?.let {
                                resolveBotFilePath(apiBase, token, it)
                            }
                            val fileUrl = (filePath ?: thumbPath)?.let { buildBotFileUrl(apiBase, token, it) }
                            val thumbUrl = thumbPath?.let { buildBotFileUrl(apiBase, token, it) }
                            val mimeType = detectMimeType(
                                urlOrPath = filePath ?: fileUrl,
                                isAnimated = tgSticker.isAnimated,
                                isVideo = tgSticker.isVideo,
                            )
                            if (mimeType == MIME_TGS) return@withPermit null

                            val emoji = tgSticker.emoji?.takeIf { it.isNotBlank() } ?: "🙂"
                            val stickerId = tgSticker.fileUniqueId?.takeIf { it.isNotBlank() }
                                ?: tgSticker.fileId.takeIf { it.isNotBlank() }
                                ?: "${resolvedName}_${index + 1}"
                            StickerItem(
                                id = stickerId,
                                body = emoji,
                                emoji = emoji,
                                mxcUrl = null,
                                remoteUrl = fileUrl,
                                thumbnailUrl = thumbUrl,
                                width = tgSticker.width.takeIf { it > 0 } ?: 512,
                                height = tgSticker.height.takeIf { it > 0 } ?: 512,
                                mimeType = mimeType,
                                packRef = StickerPackRef(
                                    shortName = resolvedName,
                                    title = resolvedTitle,
                                    source = StickerPackRef.SOURCE_TELEGRAM,
                                    packUrl = canonicalPackUrl,
                                    stickerId = stickerId,
                                    emoji = emoji,
                                ),
                            )
                        }
                    }
                }.awaitAll().filterNotNull().filter { !it.remoteUrl.isNullOrBlank() }
            }

            if (resolvedStickers.isEmpty()) {
                return@withContext FetchOutcome.UnsupportedTgs(
                    title = resolvedTitle,
                    reason = "TGS animated sticker packs are not supported",
                )
            }

            val thumbnailFileUrl = set.thumbnail?.fileId
                ?.let { resolveBotFilePath(apiBase, token, it) }
                ?.let { buildBotFileUrl(apiBase, token, it) }
                ?: resolvedStickers.firstOrNull()?.let { it.thumbnailUrl ?: it.remoteUrl }

            FetchOutcome.Pack(
                StickerPack(
                    shortName = resolvedName,
                    title = resolvedTitle,
                    thumbnailUrl = thumbnailFileUrl,
                    source = StickerPackRef.SOURCE_TELEGRAM,
                    packUrl = canonicalPackUrl,
                    isSaved = false,
                    stickers = resolvedStickers,
                    updatedAt = System.currentTimeMillis(),
                ),
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            FetchOutcome.Failure(t.message ?: "Bot API error")
        }
    }

    // -------------------------------------------------------------------------
    // Strategy 2: Public Telegram Sticker Index API (api.fstik.app)
    // -------------------------------------------------------------------------

    private suspend fun discoverViaFstikApi(
        shortName: String,
        fstikBase: String,
    ): FetchOutcome = withContext(Dispatchers.IO) {
        try {
            val encodedName = URLEncoder.encode(shortName, StandardCharsets.UTF_8.name())
            val url = "$fstikBase/getStickerSetByName?name=$encodedName"

            val body = executeGet(url).getOrElse {
                return@withContext FetchOutcome.Failure(it.message ?: "Request failed")
            }
            val response = json.decodeFromString(FstikStickerSetResponse.serializer(), body)
            val set = response.result
            if (!response.ok || set == null) {
                return@withContext FetchOutcome.Failure("Sticker pack not found in Telegram directory")
            }

            val resolvedName = set.name.ifBlank { shortName }
            val resolvedTitle = set.title.ifBlank { resolvedName }
            val canonicalPackUrl = StickerPackRef.telegramUrl(resolvedName)

            val packType = set.type.lowercase()
            if (packType == "animated") {
                return@withContext FetchOutcome.UnsupportedTgs(
                    title = resolvedTitle,
                    reason = "TGS animated sticker packs are not supported",
                )
            }

            if (set.stickers.isEmpty()) {
                return@withContext FetchOutcome.Failure("Sticker pack returned 0 stickers")
            }

            val supportedStickers = set.stickers.mapIndexedNotNull { index, item ->
                val fmt = item.format.lowercase().ifBlank {
                    when (packType) {
                        "video" -> "video"
                        "animated" -> "animated"
                        else -> "static"
                    }
                }
                if (fmt == "animated" || fmt == "tgs") return@mapIndexedNotNull null
                val fileId = item.fileId.trim()
                if (fileId.isEmpty()) return@mapIndexedNotNull null

                val isVideo = fmt == "video"
                val ext = if (isVideo) "webm" else "webp"
                val mimeType = if (isVideo) "video/webm" else "image/webp"
                val remoteUrl = "$fstikBase/file/$fileId/sticker.$ext"
                val thumbUrl = item.thumb?.fileId?.trim()?.takeIf { it.isNotEmpty() }?.let { tid ->
                    "$fstikBase/file/$tid/sticker.webp"
                }
                val emoji = item.emoji?.takeIf { it.isNotBlank() } ?: "🙂"
                val stickerId = item.fileUniqueId?.takeIf { it.isNotBlank() }
                    ?: "${resolvedName}_${index + 1}"

                StickerItem(
                    id = stickerId,
                    body = emoji,
                    emoji = emoji,
                    mxcUrl = null,
                    remoteUrl = remoteUrl,
                    thumbnailUrl = thumbUrl,
                    width = item.width.takeIf { it > 0 } ?: 512,
                    height = item.height.takeIf { it > 0 } ?: 512,
                    mimeType = mimeType,
                    packRef = StickerPackRef(
                        shortName = resolvedName,
                        title = resolvedTitle,
                        source = StickerPackRef.SOURCE_TELEGRAM,
                        packUrl = canonicalPackUrl,
                        stickerId = stickerId,
                        emoji = emoji,
                    ),
                )
            }

            if (supportedStickers.isEmpty()) {
                val hasAnimated = set.stickers.any {
                    it.format.equals("animated", ignoreCase = true) ||
                        it.format.equals("tgs", ignoreCase = true)
                }
                return@withContext if (hasAnimated) {
                    FetchOutcome.UnsupportedTgs(
                        title = resolvedTitle,
                        reason = "TGS animated sticker packs are not supported",
                    )
                } else {
                    FetchOutcome.Failure("No supported image or WebM stickers found")
                }
            }

            val packThumb = supportedStickers.firstOrNull()?.let { it.thumbnailUrl ?: it.remoteUrl }
            FetchOutcome.Pack(
                StickerPack(
                    shortName = resolvedName,
                    title = resolvedTitle,
                    thumbnailUrl = packThumb,
                    source = StickerPackRef.SOURCE_TELEGRAM,
                    packUrl = canonicalPackUrl,
                    isSaved = false,
                    stickers = supportedStickers,
                    updatedAt = System.currentTimeMillis(),
                ),
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            FetchOutcome.Failure(t.message ?: "Telegram directory error")
        }
    }

    private fun resolveBotFilePath(
        apiBase: String,
        token: String,
        fileId: String,
    ): String? {
        if (fileId.isBlank()) return null
        val encodedId = URLEncoder.encode(fileId, StandardCharsets.UTF_8.name())
        val url = "$apiBase/bot$token/getFile?file_id=$encodedId"
        val body = executeGet(url).getOrNull() ?: return null
        val parsed = runCatching {
            json.decodeFromString(BotApiFileResponse.serializer(), body)
        }.getOrNull() ?: return null
        return if (parsed.ok) parsed.result?.filePath?.takeIf { it.isNotBlank() } else null
    }

    private fun buildBotFileUrl(apiBase: String, token: String, filePath: String): String {
        val cleanPath = filePath.trimStart('/')
        return "$apiBase/file/bot$token/$cleanPath"
    }

    // -------------------------------------------------------------------------
    // Strategy 3: Telegram Official Web Server HTML scraping
    // -------------------------------------------------------------------------

    private suspend fun discoverViaTelegramWeb(shortName: String): FetchOutcome =
        withContext(Dispatchers.IO) {
            try {
                val webBase = telegramWebBaseUrl.trimEnd('/')
                val encodedName = URLEncoder.encode(shortName, StandardCharsets.UTF_8.name())
                val url = "$webBase/addstickers/$encodedName"

                val html = executeGet(url).getOrElse {
                    return@withContext FetchOutcome.Failure(it.message ?: "Request failed")
                }
                parseTelegramWebHtmlOutcome(shortName = shortName, html = html, webBase = webBase)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                FetchOutcome.Failure(t.message ?: "Web parse error")
            }
        }

    internal fun parseTelegramWebHtml(
        shortName: String,
        html: String,
        webBase: String = telegramWebBaseUrl.trimEnd('/'),
    ): Result<StickerPack> {
        return when (val outcome = parseTelegramWebHtmlOutcome(shortName, html, webBase)) {
            is FetchOutcome.Pack -> Result.success(outcome.pack)
            is FetchOutcome.UnsupportedTgs -> Result.failure(IllegalStateException(outcome.reason))
            is FetchOutcome.Failure -> Result.failure(IllegalStateException(outcome.reason))
        }
    }

    private fun parseTelegramWebHtmlOutcome(
        shortName: String,
        html: String,
        webBase: String = telegramWebBaseUrl.trimEnd('/'),
    ): FetchOutcome {
        val ogTitle = extractMetaContent(html, "og:title")
        val ogDescription = extractMetaContent(html, "og:description")
        val ogImage = extractMetaContent(html, "og:image")?.let { resolveUrl(it, webBase) }

        val pageTitle = extractElementTextByClass(html, "tgme_page_title")
        val pageDescription = extractElementTextByClass(html, "tgme_page_description")
        val photoImage = extractPhotoImageUrl(html, webBase)

        val discoveredImages = extractStickerPreviewImages(html, webBase)

        val descriptionText = (pageDescription ?: ogDescription).orEmpty().lowercase()
        val explicitNotFound = NOT_FOUND_HINTS.any { descriptionText.contains(it) }
        if (explicitNotFound) {
            return FetchOutcome.Failure("Telegram sticker set '$shortName' does not exist")
        }

        val cleanedOgTitle = ogTitle?.let { cleanTelegramTitle(it) }
        val resolvedTitle = pageTitle?.takeIf { it.isNotBlank() }
            ?: cleanedOgTitle?.takeIf { it.isNotBlank() }

        // Collect all unique sticker media URLs with optional emoji/alt metadata
        val uniqueCandidates = linkedMapOf<String, String?>()
        var sawTgsMedia = false
        for (candidate in discoveredImages) {
            if (detectMimeType(candidate.url) == MIME_TGS) {
                sawTgsMedia = true
                continue
            }
            uniqueCandidates.putIfAbsent(candidate.url, candidate.emoji)
        }
        if (uniqueCandidates.isEmpty()) {
            photoImage?.takeIf { !isGenericTelegramAsset(it) && detectMimeType(it) != MIME_TGS }
                ?.let { uniqueCandidates.putIfAbsent(it, null) }
            ogImage?.takeIf { !isGenericTelegramAsset(it) && detectMimeType(it) != MIME_TGS }
                ?.let { uniqueCandidates.putIfAbsent(it, null) }
        }

        if (uniqueCandidates.isEmpty()) {
            if (sawTgsMedia || html.contains(".tgs", ignoreCase = true)) {
                return FetchOutcome.UnsupportedTgs(
                    title = resolvedTitle,
                    reason = "TGS animated sticker packs are not supported",
                )
            }
            return FetchOutcome.Failure(
                if (!resolvedTitle.isNullOrBlank()) {
                    "Telegram web page for '$resolvedTitle' does not expose sticker files; configure a Bot Token in Settings or try another pack"
                } else {
                    "Telegram page did not contain any sticker files for '$shortName'"
                },
            )
        }

        val finalTitle = resolvedTitle ?: shortName
        val canonicalPackUrl = StickerPackRef.telegramUrl(shortName)
        val thumbnailUrl = photoImage?.takeIf { !isGenericTelegramAsset(it) }
            ?: ogImage?.takeIf { !isGenericTelegramAsset(it) }
            ?: uniqueCandidates.keys.firstOrNull()

        val stickers = uniqueCandidates.entries.mapIndexed { index, (imageUrl, emojiHint) ->
            val emoji = emojiHint?.takeIf { it.isNotBlank() } ?: "🙂"
            val stickerId = "${shortName}_${index + 1}"
            StickerItem(
                id = stickerId,
                body = if (emojiHint != null) emoji else "$finalTitle #${index + 1}",
                emoji = emoji,
                mxcUrl = null,
                remoteUrl = imageUrl,
                width = 512,
                height = 512,
                mimeType = detectMimeType(imageUrl),
                packRef = StickerPackRef(
                    shortName = shortName,
                    title = finalTitle,
                    source = StickerPackRef.SOURCE_TELEGRAM,
                    packUrl = canonicalPackUrl,
                    stickerId = stickerId,
                    emoji = emoji,
                ),
            )
        }

        return FetchOutcome.Pack(
            StickerPack(
                shortName = shortName,
                title = finalTitle,
                thumbnailUrl = thumbnailUrl,
                source = StickerPackRef.SOURCE_TELEGRAM,
                packUrl = canonicalPackUrl,
                isSaved = false,
                stickers = stickers,
                updatedAt = System.currentTimeMillis(),
            ),
        )
    }

    // -------------------------------------------------------------------------
    // Strategy 3 helpers: Clue extraction & MXC merge
    // -------------------------------------------------------------------------

    internal fun extractCluesFromSticker(sticker: StickerItem): List<String> {
        val clues = linkedSetOf<String>()

        // 1. Explicit packRef.shortName
        extractShortName(sticker.packRef.shortName)?.let { clues.add(it) }

        // 2. Explicit packRef.packUrl
        sticker.packRef.packUrl?.let { extractShortName(it) }?.let { clues.add(it) }

        // 3. Clues embedded in body
        extractCluesFromText(sticker.body, allowStructuredId = false).forEach { clues.add(it) }

        // 4. Clues embedded in id or packRef.stickerId
        extractCluesFromText(sticker.id, allowStructuredId = true).forEach { clues.add(it) }
        sticker.packRef.stickerId?.let { id ->
            extractCluesFromText(id, allowStructuredId = true).forEach { clues.add(it) }
        }

        return clues.toList()
    }

    private fun extractCluesFromText(text: String, allowStructuredId: Boolean): List<String> {
        if (text.isBlank()) return emptyList()
        val found = linkedSetOf<String>()

        TELEGRAM_WEB_EMBEDDED_REGEX.findAll(text).forEach { match ->
            val candidate = match.groupValues[2]
            if (isValidShortName(candidate)) found.add(candidate)
        }

        TG_SCHEME_EMBEDDED_REGEX.findAll(text).forEach { match ->
            val candidate = match.groupValues[1]
            if (isValidShortName(candidate)) found.add(candidate)
        }

        EXPLICIT_PACK_TAG_REGEX.findAll(text).forEach { match ->
            val candidate = match.groupValues[1]
            if (isValidShortName(candidate)) found.add(candidate)
        }

        if (allowStructuredId) {
            STRUCTURED_ID_REGEX.findAll(text).forEach { match ->
                val candidate = match.groupValues[1]
                if (isValidShortName(candidate)) found.add(candidate)
            }
        }

        return found.toList()
    }

    private fun mergeOriginalStickerMxc(
        discoveredPack: StickerPack,
        original: StickerItem,
    ): StickerPack {
        val originalMxc = original.mxcUrl?.takeIf { it.isNotBlank() }
        val originalCache = original.localCachePath?.takeIf { it.isNotBlank() }
        if (originalMxc == null && originalCache == null) {
            return discoveredPack
        }

        val targetIds = setOfNotNull(
            original.id.takeIf { it.isNotBlank() },
            original.packRef.stickerId?.takeIf { it.isNotBlank() },
        )

        var matchedIndex = discoveredPack.stickers.indexOfFirst { item ->
            (item.id in targetIds) ||
                (item.packRef.stickerId != null && item.packRef.stickerId in targetIds) ||
                (!original.remoteUrl.isNullOrBlank() && item.remoteUrl == original.remoteUrl)
        }

        if (matchedIndex < 0 && original.emoji.isNotBlank()) {
            val emojiMatches = discoveredPack.stickers.withIndex().filter { (_, item) ->
                item.emoji == original.emoji
            }
            if (emojiMatches.size == 1) {
                matchedIndex = emojiMatches.first().index
            }
        }

        val updatedStickers = if (matchedIndex >= 0) {
            discoveredPack.stickers.mapIndexed { idx, item ->
                if (idx == matchedIndex) {
                    item.copy(
                        mxcUrl = originalMxc ?: item.mxcUrl,
                        localCachePath = originalCache ?: item.localCachePath,
                    )
                } else {
                    item
                }
            }
        } else {
            val normalizedOriginal = original.copy(
                packRef = original.packRef.copy(
                    shortName = discoveredPack.shortName,
                    title = discoveredPack.title,
                    source = discoveredPack.source,
                    packUrl = discoveredPack.packUrl,
                ),
            )
            listOf(normalizedOriginal) + discoveredPack.stickers
        }

        return discoveredPack.copy(stickers = updatedStickers)
    }

    // -------------------------------------------------------------------------
    // HTTP & HTML utilities
    // -------------------------------------------------------------------------

    private fun executeGet(url: String): Result<String> {
        val request = Request.Builder()
            .url(url)
            .get()
            .header("User-Agent", USER_AGENT)
            .header("Accept", "application/json, text/html;q=0.9, */*;q=0.8")
            .build()

        return try {
            okHttpClient.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    Result.failure(
                        IllegalStateException("HTTP ${response.code} for $url"),
                    )
                } else {
                    Result.success(body)
                }
            }
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    private fun extractMetaContent(html: String, propertyName: String): String? {
        val escaped = Regex.escape(propertyName)
        val patternA = Regex(
            """<meta\b[^>]*\b(?:property|name)\s*=\s*["']$escaped["'][^>]*\bcontent\s*=\s*["']([^"']*)["'][^>]*>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
        )
        val patternB = Regex(
            """<meta\b[^>]*\bcontent\s*=\s*["']([^"']*)["'][^>]*\b(?:property|name)\s*=\s*["']$escaped["'][^>]*>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
        )
        val raw = patternA.find(html)?.groupValues?.get(1)
            ?: patternB.find(html)?.groupValues?.get(1)
            ?: return null
        return unescapeHtml(raw).trim().takeIf { it.isNotBlank() }
    }

    private fun extractElementTextByClass(html: String, className: String): String? {
        val escaped = Regex.escape(className)
        val regex = Regex(
            """<([a-zA-Z0-9]+)\b[^>]*\bclass\s*=\s*["'][^"']*\b$escaped\b[^"']*["'][^>]*>(.*?)</\1>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
        )
        val rawInner = regex.find(html)?.groupValues?.get(2) ?: return null
        val stripped = rawInner.replace(HTML_TAG_REGEX, " ")
        return unescapeHtml(stripped).replace(WHITESPACE_REGEX, " ").trim().takeIf { it.isNotBlank() }
    }

    private fun extractPhotoImageUrl(html: String, webBase: String): String? {
        val imgTagRegex = Regex(
            """<img\b[^>]*\bclass\s*=\s*["'][^"']*\btgme_page_photo_image\b[^"']*["'][^>]*>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
        )
        imgTagRegex.find(html)?.let { match ->
            extractAttr(match.value, "src")?.let { return resolveUrl(unescapeHtml(it), webBase) }
        }

        val bgElementRegex = Regex(
            """<[a-zA-Z0-9]+\b[^>]*\bclass\s*=\s*["'][^"']*\btgme_page_photo_image\b[^"']*["'][^>]*>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
        )
        bgElementRegex.find(html)?.let { match ->
            BG_URL_REGEX.find(match.value)?.groupValues?.get(1)?.let {
                return resolveUrl(unescapeHtml(it), webBase)
            }
        }
        return null
    }

    private fun extractStickerPreviewImages(html: String, webBase: String): List<HtmlStickerImage> {
        val results = mutableListOf<HtmlStickerImage>()

        // 1. <img> tags (excluding generic Telegram site logos)
        IMG_TAG_REGEX.findAll(html).forEach { match ->
            val tag = match.value
            val src = extractAttr(tag, "data-webp")
                ?: extractAttr(tag, "data-src")
                ?: extractAttr(tag, "src")
                ?: return@forEach
            val resolved = resolveUrl(unescapeHtml(src), webBase) ?: return@forEach
            if (isGenericTelegramAsset(resolved)) return@forEach
            val emojiHint = extractAttr(tag, "data-emoji")?.let { unescapeHtml(it).trim() }
                ?: extractAttr(tag, "alt")?.let { extractEmojiFromAlt(unescapeHtml(it)) }
            results += HtmlStickerImage(url = resolved, emoji = emojiHint)
        }

        // 2. CSS background-image: url(...) on sticker containers / previews
        BG_STYLE_TAG_REGEX.findAll(html).forEach { match ->
            val tag = match.value
            val rawUrl = BG_URL_REGEX.find(tag)?.groupValues?.get(1) ?: return@forEach
            val resolved = resolveUrl(unescapeHtml(rawUrl), webBase) ?: return@forEach
            if (isGenericTelegramAsset(resolved)) return@forEach
            val emojiHint = extractAttr(tag, "data-emoji")?.let { unescapeHtml(it).trim() }
            results += HtmlStickerImage(url = resolved, emoji = emojiHint)
        }

        // 3. data-webp / data-sticker-url attributes on non-img tags
        DATA_WEBP_REGEX.findAll(html).forEach { match ->
            val rawUrl = match.groupValues[1]
            val resolved = resolveUrl(unescapeHtml(rawUrl), webBase) ?: return@forEach
            if (!isGenericTelegramAsset(resolved)) {
                results += HtmlStickerImage(url = resolved, emoji = null)
            }
        }

        // 4. <source src="..."> for webp/png/gif/jpg/webm sticker media
        SOURCE_TAG_REGEX.findAll(html).forEach { match ->
            val src = extractAttr(match.value, "src") ?: return@forEach
            val resolved = resolveUrl(unescapeHtml(src), webBase) ?: return@forEach
            if (!isGenericTelegramAsset(resolved) && looksLikeMediaUrl(resolved)) {
                results += HtmlStickerImage(url = resolved, emoji = null)
            }
        }

        return results
    }

    private fun extractAttr(tag: String, attrName: String): String? {
        val escaped = Regex.escape(attrName)
        val regex = Regex(
            """\b$escaped\s*=\s*(?:"([^"]*)"|'([^']*)')""",
            RegexOption.IGNORE_CASE,
        )
        val match = regex.find(tag) ?: return null
        return match.groupValues[1].ifEmpty { match.groupValues[2] }.takeIf { it.isNotBlank() }
    }

    private fun extractEmojiFromAlt(alt: String): String? {
        val trimmed = alt.trim()
        if (trimmed.isEmpty() || trimmed.length > 8) return null
        val firstCp = trimmed.codePointAt(0)
        return if (firstCp >= 0x2600) trimmed else null
    }

    private fun resolveUrl(rawUrl: String, webBase: String): String? {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty() || trimmed.startsWith("data:", ignoreCase = true)) return null
        if (trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
        ) {
            return trimmed
        }
        if (trimmed.startsWith("//")) {
            val scheme = webBase.substringBefore("://", "https")
            return "$scheme:$trimmed"
        }
        val baseHttpUrl = webBase.toHttpUrlOrNull() ?: return null
        return baseHttpUrl.resolve(trimmed)?.toString()
    }

    private fun isGenericTelegramAsset(url: String): Boolean {
        val lower = url.lowercase()
        return lower.contains("/img/t_logo") ||
            lower.contains("/img/tg_logo") ||
            lower.contains("telegram.org/img/website_icon") ||
            lower.contains("favicon") ||
            lower.contains("apple-touch-icon") ||
            lower.endsWith(".svg")
    }

    private fun looksLikeMediaUrl(url: String): Boolean {
        val path = url.substringBefore('?').substringBefore('#').lowercase()
        return path.endsWith(".webp") ||
            path.endsWith(".png") ||
            path.endsWith(".jpg") ||
            path.endsWith(".jpeg") ||
            path.endsWith(".gif") ||
            path.endsWith(".webm")
    }

    private fun cleanTelegramTitle(raw: String): String? {
        var title = raw.trim()
        val prefixes = listOf(
            "Telegram: Add Sticker Set ",
            "Add sticker set ",
            "Add stickers ",
            "Telegram: ",
        )
        for (prefix in prefixes) {
            if (title.startsWith(prefix, ignoreCase = true)) {
                title = title.substring(prefix.length).trim()
            }
        }
        val suffixes = listOf(
            " on Telegram",
            " — Telegram",
            " - Telegram",
        )
        for (suffix in suffixes) {
            if (title.endsWith(suffix, ignoreCase = true)) {
                title = title.substring(0, title.length - suffix.length).trim()
            }
        }
        val lower = title.lowercase()
        if (lower.isBlank() ||
            lower == "telegram" ||
            lower == "add sticker set" ||
            lower == "telegram: add sticker set" ||
            lower.startsWith("contact @")
        ) {
            return null
        }
        return title
    }

    private fun detectMimeType(
        urlOrPath: String?,
        isAnimated: Boolean = false,
        isVideo: Boolean = false,
    ): String {
        val clean = urlOrPath?.substringBefore('?')?.substringBefore('#')?.lowercase().orEmpty()
        return when {
            clean.endsWith(".webp") -> "image/webp"
            clean.endsWith(".png") -> "image/png"
            clean.endsWith(".gif") -> "image/gif"
            clean.endsWith(".jpg") || clean.endsWith(".jpeg") -> "image/jpeg"
            clean.endsWith(".webm") -> "video/webm"
            clean.endsWith(".tgs") -> "application/x-tgsticker"
            isVideo -> "video/webm"
            isAnimated -> "application/x-tgsticker"
            else -> "image/webp"
        }
    }

    private fun unescapeHtml(input: String): String {
        var result = input
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&apos;", "'")
            .replace("&nbsp;", " ")
        result = NUMERIC_HTML_ENTITY_REGEX.replace(result) { match ->
            val rawNum = match.groupValues[1]
            val codePoint = if (rawNum.startsWith("x", ignoreCase = true)) {
                rawNum.substring(1).toIntOrNull(16)
            } else {
                rawNum.toIntOrNull(10)
            }
            if (codePoint != null && Character.isValidCodePoint(codePoint)) {
                String(Character.toChars(codePoint))
            } else {
                match.value
            }
        }
        return result
    }

    private data class HtmlStickerImage(
        val url: String,
        val emoji: String?,
    )

    @Serializable
    private data class BotApiStickerSetResponse(
        val ok: Boolean = false,
        val description: String? = null,
        val result: BotApiStickerSet? = null,
    )

    @Serializable
    private data class BotApiStickerSet(
        val name: String = "",
        val title: String = "",
        val thumbnail: BotApiPhotoSize? = null,
        val stickers: List<BotApiSticker> = emptyList(),
    )

    @Serializable
    private data class BotApiSticker(
        @SerialName("file_id")
        val fileId: String = "",
        @SerialName("file_unique_id")
        val fileUniqueId: String? = null,
        val width: Int = 512,
        val height: Int = 512,
        @SerialName("is_animated")
        val isAnimated: Boolean = false,
        @SerialName("is_video")
        val isVideo: Boolean = false,
        val emoji: String? = null,
        @SerialName("set_name")
        val setName: String? = null,
        val thumbnail: BotApiPhotoSize? = null,
    )

    @Serializable
    private data class BotApiPhotoSize(
        @SerialName("file_id")
        val fileId: String = "",
        val width: Int = 0,
        val height: Int = 0,
    )

    @Serializable
    private data class BotApiFileResponse(
        val ok: Boolean = false,
        val description: String? = null,
        val result: BotApiFile? = null,
    )

    @Serializable
    private data class BotApiFile(
        @SerialName("file_id")
        val fileId: String = "",
        @SerialName("file_path")
        val filePath: String? = null,
    )

    @Serializable
    private data class FstikStickerSetResponse(
        val ok: Boolean = false,
        val result: FstikStickerSet? = null,
    )

    @Serializable
    private data class FstikStickerSet(
        val name: String = "",
        val title: String = "",
        val type: String = "image",
        val stickers: List<FstikSticker> = emptyList(),
    )

    @Serializable
    private data class FstikSticker(
        @SerialName("file_id")
        val fileId: String = "",
        @SerialName("file_unique_id")
        val fileUniqueId: String? = null,
        val emoji: String? = null,
        val width: Int = 512,
        val height: Int = 512,
        val format: String = "",
        val thumb: FstikThumb? = null,
    )

    @Serializable
    private data class FstikThumb(
        @SerialName("file_id")
        val fileId: String = "",
        val width: Int = 0,
        val height: Int = 0,
    )

    companion object {
        private const val DEFAULT_TELEGRAM_WEB_BASE_URL = "https://t.me"
        private const val DEFAULT_TELEGRAM_API_BASE_URL = "https://api.telegram.org"
        private const val DEFAULT_FSTIK_API_BASE_URL = "https://api.fstik.app"
        private const val MIME_TGS = "application/x-tgsticker"
        private const val BOT_FILE_CONCURRENCY = 8
        private const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"

        private val SHORT_NAME_REGEX = Regex("^[A-Za-z][A-Za-z0-9_]{0,63}$")

        private val TELEGRAM_WEB_URL_REGEX = Regex(
            """^(?:https?://)?(?:www\.)?(?:t\.me|telegram\.me|telegram\.dog)/(?:addstickers|addemoji)/([A-Za-z][A-Za-z0-9_]{0,63})(?:[/?#].*)?$""",
            RegexOption.IGNORE_CASE,
        )

        private val TG_SCHEME_URL_REGEX = Regex(
            """^tg://(?:addstickers|addemoji)\?(?:[^#]*&)?set=([A-Za-z][A-Za-z0-9_]{0,63})(?:[&#].*)?$""",
            RegexOption.IGNORE_CASE,
        )

        private val TELEGRAM_WEB_EMBEDDED_REGEX = Regex(
            """(?:https?://)?(?:www\.)?(t\.me|telegram\.me|telegram\.dog)/(?:addstickers|addemoji)/([A-Za-z][A-Za-z0-9_]{0,63})""",
            RegexOption.IGNORE_CASE,
        )

        private val TG_SCHEME_EMBEDDED_REGEX = Regex(
            """tg://(?:addstickers|addemoji)\?(?:[^\s&#]*&)?set=([A-Za-z][A-Za-z0-9_]{0,63})""",
            RegexOption.IGNORE_CASE,
        )

        private val EXPLICIT_PACK_TAG_REGEX = Regex(
            """(?:pack|set|sticker_set|stickers?)\s*[:=]\s*([A-Za-z][A-Za-z0-9_]{1,63})""",
            RegexOption.IGNORE_CASE,
        )

        private val STRUCTURED_ID_REGEX = Regex(
            """^(?:tg|telegram)[:/_-]([A-Za-z][A-Za-z0-9_]{1,63})[:/_-][A-Za-z0-9_-]+$""",
            RegexOption.IGNORE_CASE,
        )

        private val IMG_TAG_REGEX = Regex(
            """<img\b[^>]*>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
        )

        private val BG_STYLE_TAG_REGEX = Regex(
            """<[a-zA-Z0-9]+\b[^>]*background-image\s*:\s*url\([^)]+\)[^>]*>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
        )

        private val BG_URL_REGEX = Regex(
            """background-image\s*:\s*url\(\s*["']?([^"')]+)["']?\s*\)""",
            RegexOption.IGNORE_CASE,
        )

        private val DATA_WEBP_REGEX = Regex(
            """\bdata-(?:webp|sticker-url)\s*=\s*["']([^"']+)["']""",
            RegexOption.IGNORE_CASE,
        )

        private val SOURCE_TAG_REGEX = Regex(
            """<source\b[^>]*>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
        )

        private val HTML_TAG_REGEX = Regex("<[^>]+>")
        private val WHITESPACE_REGEX = Regex("\\s+")
        private val NUMERIC_HTML_ENTITY_REGEX = Regex("&#(x[0-9a-fA-F]+|[0-9]+);")

        private val NOT_FOUND_HINTS = listOf(
            "doesn't exist",
            "does not exist",
            "sticker set not found",
            "no sticker set",
            "invalid sticker set",
        )

        /**
         * Normalize and extract a Telegram sticker pack short name from:
         * - `https://t.me/addstickers/Animals`
         * - `http://telegram.me/addstickers/Animals`
         * - `https://telegram.dog/addstickers/Animals`
         * - `tg://addstickers?set=Animals`
         * - `t.me/addstickers/Animals`
         * - `Animals` (plain short name)
         */
        fun extractShortName(input: String?): String? {
            val trimmed = input?.trim().orEmpty()
            if (trimmed.isEmpty()) return null

            TELEGRAM_WEB_URL_REGEX.matchEntire(trimmed)?.let { match ->
                return match.groupValues[1].takeIf { isValidShortName(it) }
            }

            TG_SCHEME_URL_REGEX.matchEntire(trimmed)?.let { match ->
                return match.groupValues[1].takeIf { isValidShortName(it) }
            }

            // Pure short name
            if (isValidShortName(trimmed)) {
                return trimmed
            }

            return null
        }

        fun isValidShortName(candidate: String): Boolean {
            return SHORT_NAME_REGEX.matches(candidate)
        }
    }
}
