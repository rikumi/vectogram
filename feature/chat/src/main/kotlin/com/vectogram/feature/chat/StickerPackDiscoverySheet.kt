package com.vectogram.feature.chat

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.vectogram.core.design.VectogramIcons
import com.vectogram.core.design.VectogramTheme
import com.vectogram.core.model.StickerItem
import com.vectogram.core.model.StickerPack
import com.vectogram.core.model.StickerPackRef
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import com.vectogram.core.design.R as DesignR

/**
 * Lightweight local cache & first-frame extractor for WebM video stickers.
 * Keeps 4-column sticker grids smooth (using cached first frames) while single-sticker
 * previews and chat bubbles play the cached `.webm` file directly in a muted loop.
 */
internal object WebmStickerCache {
    private val downloadSemaphore = Semaphore(permits = 3)
    private val frameCache = LruCache<String, Bitmap>(64)

    fun peekFrame(key: String): Bitmap? = frameCache.get(key)

    fun existingLocalFile(context: Context, remoteUrl: String): File? {
        val file = targetCacheFile(context, remoteUrl)
        return if (file.isFile && file.length() > 0L) file else null
    }

    suspend fun ensureLocalWebmFile(context: Context, remoteUrl: String): String? =
        withContext(Dispatchers.IO) {
            val target = targetCacheFile(context, remoteUrl)
            if (target.isFile && target.length() > 0L) {
                return@withContext target.absolutePath
            }
            downloadSemaphore.withPermit {
                if (target.isFile && target.length() > 0L) {
                    return@withPermit target.absolutePath
                }
                runCatching {
                    target.parentFile?.mkdirs()
                    val conn = (URL(remoteUrl).openConnection() as HttpURLConnection).apply {
                        instanceFollowRedirects = true
                        connectTimeout = 10_000
                        readTimeout = 15_000
                        setRequestProperty(
                            "User-Agent",
                            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/126.0 Mobile Safari/537.36",
                        )
                    }
                    try {
                        if (conn.responseCode !in 200..299) return@runCatching null
                        val part = File(target.parentFile, "${target.name}.part")
                        conn.inputStream.use { input ->
                            part.outputStream().use { output ->
                                input.copyTo(output, bufferSize = 16 * 1024)
                            }
                        }
                        if (part.length() <= 0L) {
                            part.delete()
                            return@runCatching null
                        }
                        if (!part.renameTo(target)) {
                            part.copyTo(target, overwrite = true)
                            part.delete()
                        }
                        target.absolutePath
                    } finally {
                        conn.disconnect()
                    }
                }.getOrNull()
            }
        }

    suspend fun extractFirstFrame(filePath: String): Bitmap? = withContext(Dispatchers.IO) {
        frameCache.get(filePath)?.let { return@withContext it }
        // Prefer alpha-aware VP8/VP9 decode so transparent WebM stickers never get a black background
        val alphaBmp = runCatching {
            WebmAlphaDecoder.decodeFirstFrame(filePath, maxSidePx = 224)
        }.getOrNull()
        if (alphaBmp != null) {
            frameCache.put(filePath, alphaBmp)
            return@withContext alphaBmp
        }
        runCatching {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(filePath)
                retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    ?.also { bmp -> frameCache.put(filePath, bmp) }
            } finally {
                runCatching { retriever.release() }
            }
        }.getOrNull()
    }

    private fun targetCacheFile(context: Context, remoteUrl: String): File {
        val dir = File(context.applicationContext.cacheDir, "vectogram_webm_stickers")
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(remoteUrl.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
            .take(28)
        return File(dir, "$digest.webm")
    }
}

/**
 * Unified sticker media renderer supporting both static/animated images (WebP/PNG/GIF)
 * and Telegram WebM video stickers.
 *
 * - When [playVideo] is true (single preview sheet or chat bubble), WebM stickers auto-play muted in a loop.
 * - When [playVideo] is false (4-column grids), WebM stickers render their thumbnail or extracted first frame
 *   so scrolling stays smooth without allocating dozens of hardware video decoders.
 */
@Composable
fun StickerMediaContent(
    sticker: StickerItem,
    resolveMxcUrl: (String?) -> String?,
    playVideo: Boolean,
    modifier: Modifier = Modifier,
    cachedLocalPathOverride: String? = null,
    showVideoBadge: Boolean = !playVideo,
) {
    val context = LocalContext.current
    val imageLoader = rememberAnimatedImageLoader()

    if (!sticker.isVideoWebm) {
        val modelSource: Any? = cachedLocalPathOverride?.takeIf { File(it).isFile }?.let { File(it) }
            ?: sticker.localCachePath?.takeIf { File(it).isFile }?.let { File(it) }
            ?: sticker.remoteUrl?.takeIf { it.isNotBlank() }
            ?: resolveMxcUrl(sticker.mxcUrl)

        Box(modifier = modifier, contentAlignment = Alignment.Center) {
            if (modelSource != null) {
                val cacheKey = modelSource.toString()
                val req = remember(context, modelSource) {
                    ImageRequest.Builder(context)
                        .data(modelSource)
                        .memoryCacheKey(cacheKey)
                        .diskCacheKey(cacheKey)
                        .placeholderMemoryCacheKey(cacheKey)
                        .crossfade(false)
                        .build()
                }
                AsyncImage(
                    model = req,
                    imageLoader = imageLoader,
                    contentDescription = sticker.body,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Text(
                    text = sticker.emoji.ifBlank { "✨" },
                    fontSize = if (playVideo) 64.sp else 34.sp,
                )
            }
        }
        return
    }

    // WebM video sticker path
    val initialLocalPath = remember(cachedLocalPathOverride, sticker.localCachePath, sticker.remoteUrl) {
        cachedLocalPathOverride?.takeIf { File(it).isFile }
            ?: sticker.localCachePath?.takeIf { File(it).isFile }
            ?: sticker.remoteUrl?.takeIf { it.startsWith("http", ignoreCase = true) }?.let { url ->
                WebmStickerCache.existingLocalFile(context, url)?.absolutePath
            }
    }
    var resolvedLocalWebm by remember(sticker.id, initialLocalPath) { mutableStateOf(initialLocalPath) }
    var thumbLoadFailed by remember(sticker.id, sticker.thumbnailUrl) { mutableStateOf(false) }
    var firstFrameBitmap by remember(resolvedLocalWebm) {
        mutableStateOf(resolvedLocalWebm?.let { WebmStickerCache.peekFrame(it) })
    }
    var webmHasAlpha by remember(resolvedLocalWebm) {
        mutableStateOf(resolvedLocalWebm?.let { WebmEbmlParser.peekHasAlpha(it) })
    }
    var hasRenderedVideoFrame by remember(resolvedLocalWebm) { mutableStateOf(false) }

    val publicRemoteWebmUrl = sticker.remoteUrl?.takeIf {
        (it.startsWith("https://", ignoreCase = true) || it.startsWith("http://", ignoreCase = true)) &&
            !it.contains("/_matrix/")
    }

    LaunchedEffect(resolvedLocalWebm, publicRemoteWebmUrl, playVideo, thumbLoadFailed, sticker.thumbnailUrl) {
        var path = resolvedLocalWebm
        val needLocalFile = playVideo || sticker.thumbnailUrl.isNullOrBlank() || thumbLoadFailed
        if (path == null && needLocalFile && publicRemoteWebmUrl != null) {
            path = WebmStickerCache.ensureLocalWebmFile(context, publicRemoteWebmUrl)
            if (path != null) {
                resolvedLocalWebm = path
            }
        }
        if (path != null) {
            if (webmHasAlpha == null) {
                webmHasAlpha = withContext(Dispatchers.IO) {
                    WebmEbmlParser.hasAlphaChannel(File(path))
                }
            }
            if (firstFrameBitmap == null) {
                firstFrameBitmap = WebmStickerCache.extractFirstFrame(path)
            }
        }
    }

    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        // Static thumbnail or extracted first frame beneath video (or as grid preview)
        val thumbUrl = sticker.thumbnailUrl?.takeIf { it.isNotBlank() && !thumbLoadFailed }
        val showStaticLayer = !playVideo || !hasRenderedVideoFrame
        if (showStaticLayer) {
            when {
                firstFrameBitmap != null -> {
                    Image(
                        bitmap = firstFrameBitmap!!.asImageBitmap(),
                        contentDescription = sticker.body,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize(),
                    )
                }

                thumbUrl != null -> {
                    val thumbReq = remember(context, thumbUrl) {
                        ImageRequest.Builder(context)
                            .data(thumbUrl)
                            .memoryCacheKey(thumbUrl)
                            .diskCacheKey(thumbUrl)
                            .crossfade(false)
                            .build()
                    }
                    AsyncImage(
                        model = thumbReq,
                        imageLoader = imageLoader,
                        contentDescription = sticker.body,
                        contentScale = ContentScale.Fit,
                        onError = { thumbLoadFailed = true },
                        modifier = Modifier.fillMaxSize(),
                    )
                }

                else -> {
                    Text(
                        text = sticker.emoji.ifBlank { "✨" },
                        fontSize = if (playVideo) 64.sp else 32.sp,
                    )
                }
            }
        }

        if (playVideo && !resolvedLocalWebm.isNullOrBlank()) {
            when (webmHasAlpha) {
                true -> {
                    WebmAlphaAnimatedView(
                        filePath = resolvedLocalWebm!!,
                        maxSidePx = 320,
                        onFirstFrameRendered = {
                            if (!hasRenderedVideoFrame) hasRenderedVideoFrame = true
                        },
                        modifier = Modifier.fillMaxSize(),
                    )
                }

                false -> {
                    LoopingMutedVideoSurface(
                        filePath = resolvedLocalWebm!!,
                        onFirstFrameRendered = {
                            if (!hasRenderedVideoFrame) hasRenderedVideoFrame = true
                        },
                        modifier = Modifier.fillMaxSize(),
                    )
                }

                null -> Unit // Wait for <1ms EBML alpha header probe so we never flash an opaque black frame
            }
        }

        if (showVideoBadge) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(3.dp)
                    .size(16.dp)
                    .clip(CircleShape)
                    .background(Color(0x88000000)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = VectogramIcons.Play,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(10.dp),
                )
            }
        }
    }
}

/**
 * Single sticker preview sheet shown when tapping a sticker in the chat timeline:
 * - Top: Large preview (supports image & WebM video stickers)
 * - Bottom: Save Sticker button + optional View Sticker Pack button
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SingleStickerPreviewSheet(
    sticker: StickerItem?,
    isSavedFavorite: Boolean,
    cachedLocalPath: String?,
    resolveMxcUrl: (String?) -> String?,
    onDismiss: () -> Unit,
    onToggleSaveSticker: (StickerItem) -> Unit,
    onViewStickerPack: (StickerItem) -> Unit,
) {
    if (sticker == null) return
    val colors = VectogramTheme.colors
    val hasPackClue = sticker.packRef.shortName.isNotBlank() || !sticker.packRef.packUrl.isNullOrBlank()

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = colors.surface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 26.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // Top: Large Sticker Preview
            Box(
                modifier = Modifier
                    .size(188.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .background(colors.surfaceElevated.copy(alpha = 0.55f))
                    .padding(12.dp),
                contentAlignment = Alignment.Center,
            ) {
                StickerMediaContent(
                    sticker = sticker,
                    resolveMxcUrl = resolveMxcUrl,
                    playVideo = true,
                    cachedLocalPathOverride = cachedLocalPath,
                    showVideoBadge = false,
                    modifier = Modifier.fillMaxSize(),
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            val titleLine = buildString {
                if (sticker.emoji.isNotBlank()) append(sticker.emoji).append(' ')
                val packTitle = sticker.packRef.title?.takeIf { it.isNotBlank() }
                    ?: sticker.packRef.shortName.takeIf { it.isNotBlank() }
                if (packTitle != null) {
                    append(packTitle)
                } else {
                    append(sticker.body)
                }
            }.trim()

            if (titleLine.isNotBlank()) {
                Text(
                    text = titleLine,
                    color = colors.textPrimary,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Spacer(modifier = Modifier.height(18.dp))

            // Primary bottom button: Save Sticker (or Remove from saved)
            Button(
                onClick = { onToggleSaveSticker(sticker) },
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (isSavedFavorite) colors.surfaceElevated else colors.primaryAccent,
                    contentColor = if (isSavedFavorite) colors.textPrimary else colors.onAccent,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(46.dp),
            ) {
                Icon(
                    imageVector = if (isSavedFavorite) VectogramIcons.FavoritesFilled else VectogramIcons.Favorites,
                    contentDescription = null,
                    tint = if (isSavedFavorite) Color(0xFFFFC107) else colors.onAccent,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = if (isSavedFavorite) {
                        stringResource(DesignR.string.stickers_saved_action)
                    } else {
                        stringResource(DesignR.string.stickers_save_action)
                    },
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }

            if (hasPackClue) {
                Spacer(modifier = Modifier.height(10.dp))
                OutlinedButton(
                    onClick = { onViewStickerPack(sticker) },
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(44.dp),
                ) {
                    Icon(
                        imageVector = VectogramIcons.StickerFold,
                        contentDescription = null,
                        tint = colors.primaryAccent,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = stringResource(DesignR.string.action_view_sticker_pack),
                        color = colors.primaryAccent,
                        fontSize = 14.5.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StickerPackDiscoverySheet(
    state: StickerDiscoveryUiState,
    favoriteStickers: List<StickerItem>,
    resolveMxcUrl: (String?) -> String?,
    onDismiss: () -> Unit,
    onSavePack: (StickerPack) -> Unit,
    onRemovePack: (String) -> Unit,
    onToggleFavoriteSticker: (StickerItem) -> Unit,
    onSendSticker: (StickerItem) -> Unit,
    onRetryDiscoverByName: (String) -> Unit,
) {
    if (state is StickerDiscoveryUiState.Hidden) return
    val colors = VectogramTheme.colors

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = colors.surface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp)
                .padding(bottom = 24.dp),
        ) {
            when (state) {
                is StickerDiscoveryUiState.Hidden -> Unit

                is StickerDiscoveryUiState.Loading -> {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 32.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        CircularProgressIndicator(
                            color = colors.primaryAccent,
                            strokeWidth = 3.dp,
                            modifier = Modifier.size(36.dp),
                        )
                        Spacer(modifier = Modifier.height(14.dp))
                        Text(
                            text = stringResource(DesignR.string.stickers_discovering),
                            color = colors.textPrimary,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Medium,
                            textAlign = TextAlign.Center,
                        )
                        if (state.query.isNotBlank()) {
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = state.query,
                                color = colors.textSecondary,
                                fontSize = 13.sp,
                            )
                        }
                    }
                }

                is StickerDiscoveryUiState.Loaded -> {
                    LoadedStickerPackContent(
                        pack = state.pack,
                        fromTelegramServer = state.fromTelegramServer,
                        isSaved = state.isSaved,
                        favoriteStickers = favoriteStickers,
                        resolveMxcUrl = resolveMxcUrl,
                        onSavePack = { onSavePack(state.pack) },
                        onRemovePack = { onRemovePack(state.pack.shortName) },
                        onToggleFavoriteSticker = onToggleFavoriteSticker,
                        onSendSticker = { sticker ->
                            onSendSticker(sticker)
                            onDismiss()
                        },
                    )
                }

                is StickerDiscoveryUiState.UnsupportedFormat -> {
                    UnsupportedStickerPackContent(
                        query = state.query,
                        title = state.title,
                        onRetryDiscover = onRetryDiscoverByName,
                    )
                }

                is StickerDiscoveryUiState.NotFound -> {
                    NotFoundStickerPackContent(
                        initialQuery = state.query,
                        reason = state.reason,
                        onRetryDiscover = onRetryDiscoverByName,
                    )
                }
            }
        }
    }
}

@Composable
private fun LoadedStickerPackContent(
    pack: StickerPack,
    fromTelegramServer: Boolean,
    isSaved: Boolean,
    favoriteStickers: List<StickerItem>,
    resolveMxcUrl: (String?) -> String?,
    onSavePack: () -> Unit,
    onRemovePack: () -> Unit,
    onToggleFavoriteSticker: (StickerItem) -> Unit,
    onSendSticker: (StickerItem) -> Unit,
) {
    val colors = VectogramTheme.colors
    val favoriteKeys = remember(favoriteStickers) {
        favoriteStickers.flatMapTo(mutableSetOf()) { fav ->
            listOfNotNull(fav.id, fav.remoteUrl, fav.mxcUrl)
        }
    }
    var selectedSticker by remember(pack.shortName) { mutableStateOf<StickerItem?>(null) }

    val previewing = selectedSticker
    if (previewing != null) {
        val isFav = previewing.id in favoriteKeys ||
            (previewing.remoteUrl != null && previewing.remoteUrl in favoriteKeys) ||
            (previewing.mxcUrl != null && previewing.mxcUrl in favoriteKeys)

        // Sub-view: Tapping a sticker inside the pack shows preview on top and Send button below
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(
                    onClick = { selectedSticker = null },
                    modifier = Modifier.size(36.dp),
                ) {
                    Icon(
                        imageVector = VectogramIcons.Back,
                        contentDescription = stringResource(DesignR.string.stickers_back_to_pack),
                        tint = colors.textPrimary,
                        modifier = Modifier.size(20.dp),
                    )
                }
                Spacer(modifier = Modifier.width(6.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = pack.title.ifBlank { pack.shortName },
                        color = colors.textPrimary,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = previewing.emoji.ifBlank { pack.shortName },
                        color = colors.textSecondary,
                        fontSize = 12.5.sp,
                    )
                }
                IconButton(
                    onClick = { onToggleFavoriteSticker(previewing) },
                    modifier = Modifier.size(36.dp),
                ) {
                    Icon(
                        imageVector = if (isFav) VectogramIcons.FavoritesFilled else VectogramIcons.Favorites,
                        contentDescription = stringResource(DesignR.string.stickers_save_action),
                        tint = if (isFav) Color(0xFFFFC107) else colors.textSecondary,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            // Top: Large Sticker Preview (image or looping WebM)
            Box(
                modifier = Modifier
                    .size(192.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .background(colors.surfaceElevated.copy(alpha = 0.55f))
                    .padding(12.dp),
                contentAlignment = Alignment.Center,
            ) {
                StickerMediaContent(
                    sticker = previewing,
                    resolveMxcUrl = resolveMxcUrl,
                    playVideo = true,
                    showVideoBadge = false,
                    modifier = Modifier.fillMaxSize(),
                )
            }

            Spacer(modifier = Modifier.height(20.dp))

            // Bottom: Send Sticker primary button
            Button(
                onClick = { onSendSticker(previewing) },
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.primaryAccent,
                    contentColor = colors.onAccent,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(46.dp),
            ) {
                Icon(
                    imageVector = VectogramIcons.Send,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = stringResource(DesignR.string.stickers_send_action),
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
        return
    }

    // Header: Pack title + Source badge
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(42.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(colors.primaryAccent.copy(alpha = 0.14f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = VectogramIcons.StickerFold,
                contentDescription = null,
                tint = colors.primaryAccent,
                modifier = Modifier.size(22.dp),
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = pack.title.ifBlank { pack.shortName },
                color = colors.textPrimary,
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val sourceLabel = if (fromTelegramServer || pack.source == StickerPackRef.SOURCE_TELEGRAM) {
                stringResource(DesignR.string.stickers_pack_from_telegram, pack.shortName)
            } else {
                pack.shortName
            }
            Text(
                text = sourceLabel,
                color = colors.textSecondary,
                fontSize = 12.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }

    Spacer(modifier = Modifier.height(14.dp))

    // 4-column grid listing every sticker in the pack
    LazyVerticalGrid(
        columns = GridCells.Fixed(4),
        contentPadding = PaddingValues(vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 120.dp, max = 340.dp),
    ) {
        items(
            items = pack.stickers,
            key = { "${it.packRef.shortName}_${it.id}" },
        ) { sticker ->
            Box(
                modifier = Modifier
                    .aspectRatio(1f)
                    .clip(RoundedCornerShape(12.dp))
                    .background(colors.surfaceElevated)
                    .clickable { selectedSticker = sticker }
                    .padding(6.dp),
                contentAlignment = Alignment.Center,
            ) {
                StickerMediaContent(
                    sticker = sticker,
                    resolveMxcUrl = resolveMxcUrl,
                    playVideo = false,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }

    Spacer(modifier = Modifier.height(16.dp))

    // Bottom Add / Remove Sticker Pack button
    if (isSaved) {
        OutlinedButton(
            onClick = onRemovePack,
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .height(46.dp),
        ) {
            Icon(
                imageVector = VectogramIcons.Delete,
                contentDescription = null,
                tint = colors.danger,
                modifier = Modifier.size(18.dp),
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = stringResource(DesignR.string.stickers_remove_pack),
                color = colors.danger,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
    } else {
        Button(
            onClick = onSavePack,
            shape = RoundedCornerShape(12.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = colors.primaryAccent,
                contentColor = colors.onAccent,
            ),
            modifier = Modifier
                .fillMaxWidth()
                .height(46.dp),
        ) {
            Icon(
                imageVector = VectogramIcons.Add,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = stringResource(DesignR.string.stickers_add_pack, pack.stickers.size),
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

@Composable
private fun UnsupportedStickerPackContent(
    query: String,
    title: String?,
    onRetryDiscover: (String) -> Unit,
) {
    val colors = VectogramTheme.colors
    var manualInput by remember(query) { mutableStateOf("") }

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .size(52.dp)
                .clip(CircleShape)
                .background(colors.danger.copy(alpha = 0.14f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = VectogramIcons.Info,
                contentDescription = null,
                tint = colors.danger,
                modifier = Modifier.size(26.dp),
            )
        }

        Spacer(modifier = Modifier.height(12.dp))

        Text(
            text = stringResource(DesignR.string.stickers_unsupported_tgs_title),
            color = colors.textPrimary,
            fontSize = 17.sp,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
        )

        val displayTitle = title?.takeIf { it.isNotBlank() } ?: query
        if (displayTitle.isNotBlank()) {
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = displayTitle,
                color = colors.textSecondary,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.Medium,
                textAlign = TextAlign.Center,
            )
        }

        Spacer(modifier = Modifier.height(8.dp))

        Text(
            text = stringResource(DesignR.string.stickers_unsupported_tgs_desc),
            color = colors.textSecondary,
            fontSize = 13.5.sp,
            lineHeight = 19.sp,
            textAlign = TextAlign.Center,
        )

        Spacer(modifier = Modifier.height(16.dp))

        OutlinedTextField(
            value = manualInput,
            onValueChange = { manualInput = it },
            singleLine = true,
            placeholder = {
                Text(
                    text = stringResource(DesignR.string.stickers_import_hint),
                    color = colors.textHint,
                    fontSize = 14.sp,
                )
            },
            modifier = Modifier.fillMaxWidth(),
        )

        Spacer(modifier = Modifier.height(12.dp))

        Button(
            onClick = { onRetryDiscover(manualInput.trim()) },
            enabled = manualInput.isNotBlank(),
            shape = RoundedCornerShape(12.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = colors.primaryAccent,
                contentColor = colors.onAccent,
            ),
            modifier = Modifier
                .fillMaxWidth()
                .height(46.dp),
        ) {
            Icon(
                imageVector = VectogramIcons.Search,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = stringResource(DesignR.string.stickers_import_action),
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

@Composable
private fun NotFoundStickerPackContent(
    initialQuery: String,
    reason: String,
    onRetryDiscover: (String) -> Unit,
) {
    val colors = VectogramTheme.colors
    var manualInput by remember(initialQuery) { mutableStateOf(initialQuery) }

    Column(
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(
            text = stringResource(DesignR.string.stickers_not_found, initialQuery),
            color = colors.textPrimary,
            fontSize = 16.sp,
            fontWeight = FontWeight.SemiBold,
        )
        if (reason.isNotBlank()) {
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = reason,
                color = colors.textSecondary,
                fontSize = 13.sp,
            )
        }

        Spacer(modifier = Modifier.height(14.dp))

        OutlinedTextField(
            value = manualInput,
            onValueChange = { manualInput = it },
            singleLine = true,
            placeholder = {
                Text(
                    text = stringResource(DesignR.string.stickers_import_hint),
                    color = colors.textHint,
                    fontSize = 14.sp,
                )
            },
            modifier = Modifier.fillMaxWidth(),
        )

        Spacer(modifier = Modifier.height(14.dp))

        Button(
            onClick = { onRetryDiscover(manualInput.trim()) },
            enabled = manualInput.isNotBlank(),
            shape = RoundedCornerShape(12.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = colors.primaryAccent,
                contentColor = colors.onAccent,
            ),
            modifier = Modifier
                .fillMaxWidth()
                .height(46.dp),
        ) {
            Icon(
                imageVector = VectogramIcons.Search,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = stringResource(DesignR.string.stickers_import_action),
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}
