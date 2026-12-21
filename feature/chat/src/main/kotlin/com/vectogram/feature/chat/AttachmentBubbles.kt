package com.vectogram.feature.chat

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import coil.ImageLoader
import coil.compose.AsyncImage
import coil.decode.GifDecoder
import coil.decode.ImageDecoderDecoder
import coil.request.ImageRequest
import com.vectogram.core.design.VectogramIcons
import com.vectogram.core.design.VectogramTheme
import com.vectogram.core.model.DeliveryStatus
import com.vectogram.core.model.DownloadProgress
import com.vectogram.core.model.MessageKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.abs
import com.vectogram.core.design.R as DesignR

/**
 * Shared Coil [ImageLoader] supporting animated GIF and animated WebP stickers/images.
 */
@Composable
fun rememberAnimatedImageLoader(): ImageLoader {
    val context = LocalContext.current
    return remember(context) {
        coil.Coil.imageLoader(context)
    }
}

/**
 * Concentric corner radius for image/video media inset 4dp inside a message bubble.
 */
fun computeInnerMediaCornerRadiusDp(bubbleCornerRadiusDp: Int): Int {
    return (bubbleCornerRadiusDp.coerceIn(2, 24) - 4).coerceAtLeast(2)
}

/**
 * Corner radius for an inline reply quote block scaled proportionally from the bubble radius.
 */
fun computeReplyQuoteCornerRadiusDp(bubbleCornerRadiusDp: Int): Float {
    return (bubbleCornerRadiusDp.coerceIn(2, 24) * 0.42f).coerceIn(2f, 10f)
}

/**
 * Corner radius for a standalone reply card placed above a sticker or silent video.
 */
fun computeStandaloneReplyCardCornerRadiusDp(bubbleCornerRadiusDp: Int): Float {
    return (bubbleCornerRadiusDp.coerceIn(2, 24) * 0.65f).coerceIn(3f, 14f)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ImageAttachmentBubbleContent(
    image: MessageKind.Image,
    resolvedUrl: String?,
    autoDownload: Boolean,
    timeLabel: String,
    isMine: Boolean,
    isEdited: Boolean,
    status: DeliveryStatus,
    onOpenLightbox: () -> Unit,
    onLongClick: () -> Unit = {},
    bubbleCornerRadiusDp: Int = 16,
    modifier: Modifier = Modifier,
) {
    val colors = VectogramTheme.colors
    val context = LocalContext.current
    val imageLoader = rememberAnimatedImageLoader()
    var manualLoadRequested by remember(image.mxcUrl) { mutableStateOf(autoDownload || image.localPath != null) }

    val ratio = remember(image.width, image.height) {
        val w = image.width ?: 0
        val h = image.height ?: 0
        if (w > 0 && h > 0) (w.toFloat() / h.toFloat()).coerceIn(0.6f, 1.85f) else 1.33f
    }
    val modelSource = image.localPath?.let { File(it) } ?: resolvedUrl ?: image.thumbnailUrl

    val showCaption = image.body.isNotBlank() &&
        !image.body.endsWith(".jpg", ignoreCase = true) &&
        !image.body.endsWith(".jpeg", ignoreCase = true) &&
        !image.body.endsWith(".png", ignoreCase = true) &&
        !image.body.endsWith(".webp", ignoreCase = true) &&
        !image.body.endsWith(".gif", ignoreCase = true) &&
        !image.body.equals("image", ignoreCase = true)

    val mediaCornerDp = computeInnerMediaCornerRadiusDp(bubbleCornerRadiusDp).dp
    Column(modifier = modifier.widthIn(min = 160.dp, max = 264.dp)) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(ratio)
                .clip(RoundedCornerShape(mediaCornerDp))
                .background(colors.surfaceElevated)
                .combinedClickable(
                    onClick = {
                        if (!manualLoadRequested) {
                            manualLoadRequested = true
                        } else {
                            onOpenLightbox()
                        }
                    },
                    onLongClick = onLongClick,
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (manualLoadRequested && modelSource != null) {
                val imageRequest = remember(context, modelSource) {
                    val cacheKey = modelSource.toString()
                    ImageRequest.Builder(context)
                        .data(modelSource)
                        .memoryCacheKey(cacheKey)
                        .diskCacheKey(cacheKey)
                        .placeholderMemoryCacheKey(cacheKey)
                        .crossfade(false)
                        .build()
                }
                AsyncImage(
                    model = imageRequest,
                    imageLoader = imageLoader,
                    contentDescription = image.body.ifBlank { stringResource(DesignR.string.attach_photo_label) },
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .background(colors.primaryAccent.copy(alpha = 0.16f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = VectogramIcons.Download,
                            contentDescription = stringResource(DesignR.string.action_download),
                            tint = colors.primaryAccent,
                            modifier = Modifier.size(24.dp),
                        )
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = formatFileSize(image.sizeBytes).ifBlank { stringResource(DesignR.string.attach_photo_label) },
                        color = colors.textSecondary,
                        fontSize = 12.sp,
                    )
                }
            }

            if (!showCaption) {
                MediaOverlayTimePill(
                    timeLabel = timeLabel,
                    isMine = isMine,
                    isEdited = isEdited,
                    status = status,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(end = 5.dp, bottom = 3.dp),
                )
            }
        }

        if (showCaption) {
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = image.body,
                color = if (isMine) colors.outgoingBubbleText else colors.incomingBubbleText,
                fontSize = 15.sp,
                lineHeight = 20.sp,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
            MessageMetaRow(
                timeLabel = timeLabel,
                isMine = isMine,
                isEdited = isEdited,
                status = status,
                modifier = Modifier
                    .align(Alignment.End)
                    .padding(top = 2.dp, end = 4.dp),
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun VideoAttachmentBubbleContent(
    video: MessageKind.Video,
    thumbnailUrl: String?,
    downloadProgress: DownloadProgress,
    timeLabel: String,
    isMine: Boolean,
    isEdited: Boolean,
    status: DeliveryStatus,
    onPlayOrDownload: () -> Unit,
    onSaveViaSaf: () -> Unit,
    onLongClick: () -> Unit = {},
    bubbleCornerRadiusDp: Int = 16,
    modifier: Modifier = Modifier,
) {
    val colors = VectogramTheme.colors
    val ratio = remember(video.width, video.height) {
        val w = video.width ?: 0
        val h = video.height ?: 0
        if (w > 0 && h > 0) (w.toFloat() / h.toFloat()).coerceIn(0.65f, 1.8f) else 1.4f
    }

    val isDownloaded = video.localPath != null || downloadProgress is DownloadProgress.Downloaded

    val mediaCornerDp = computeInnerMediaCornerRadiusDp(bubbleCornerRadiusDp).dp
    Column(modifier = modifier.widthIn(min = 180.dp, max = 264.dp)) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(ratio)
                .clip(RoundedCornerShape(mediaCornerDp))
                .background(
                    Brush.verticalGradient(
                        listOf(Color(0xFF1F2A36), Color(0xFF101720)),
                    ),
                )
                .combinedClickable(
                    onClick = onPlayOrDownload,
                    onLongClick = onLongClick,
                ),
        ) {
            if (!thumbnailUrl.isNullOrBlank()) {
                val context = LocalContext.current
                val thumbRequest = remember(context, thumbnailUrl) {
                    ImageRequest.Builder(context)
                        .data(thumbnailUrl)
                        .memoryCacheKey(thumbnailUrl)
                        .diskCacheKey(thumbnailUrl)
                        .placeholderMemoryCacheKey(thumbnailUrl)
                        .crossfade(false)
                        .build()
                }
                AsyncImage(
                    model = thumbRequest,
                    contentDescription = video.body.ifBlank { stringResource(DesignR.string.attach_video_label) },
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }

            // Top-left duration & size badge
            val durationText = buildString {
                if (video.durationMs != null && video.durationMs!! > 0L) {
                    append(formatDuration(video.durationMs))
                } else {
                    append(stringResource(DesignR.string.attach_video_label))
                }
                val sizeStr = formatFileSize(video.sizeBytes)
                if (sizeStr.isNotEmpty()) {
                    append(" · ")
                    append(sizeStr)
                }
            }
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(6.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color(0x8A000000))
                    .padding(horizontal = 7.dp, vertical = 2.dp),
            ) {
                Text(
                    text = durationText,
                    color = Color.White,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                )
            }

            // Top-right SAF save-as quick button
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(6.dp)
                    .size(28.dp)
                    .clip(CircleShape)
                    .background(Color(0x8A000000))
                    .clickable(onClick = onSaveViaSaf),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = VectogramIcons.Download,
                    contentDescription = stringResource(DesignR.string.action_save_as),
                    tint = Color.White,
                    modifier = Modifier.size(16.dp),
                )
            }

            // Center Play / Downloading ring
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(52.dp)
                    .clip(CircleShape)
                    .background(Color(0x99000000)),
                contentAlignment = Alignment.Center,
            ) {
                when (downloadProgress) {
                    is DownloadProgress.Downloading -> {
                        CircularProgressIndicator(
                            progress = { downloadProgress.progress.coerceIn(0.05f, 1f) },
                            color = Color.White,
                            strokeWidth = 2.8.dp,
                            modifier = Modifier.size(38.dp),
                        )
                        Text(
                            text = "${(downloadProgress.progress * 100).toInt()}%",
                            color = Color.White,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    else -> {
                        Icon(
                            imageVector = if (isDownloaded) VectogramIcons.Play else VectogramIcons.Play,
                            contentDescription = stringResource(DesignR.string.action_open),
                            tint = Color.White,
                            modifier = Modifier.size(26.dp),
                        )
                    }
                }
            }

            MediaOverlayTimePill(
                timeLabel = timeLabel,
                isMine = isMine,
                isEdited = isEdited,
                status = status,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 5.dp, bottom = 3.dp),
            )
        }
    }
}

@Composable
fun AudioAttachmentBubbleContent(
    audio: MessageKind.Audio,
    downloadProgress: DownloadProgress,
    timeLabel: String,
    isMine: Boolean,
    isEdited: Boolean,
    status: DeliveryStatus,
    onRequestDownload: (onReady: (String) -> Unit) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = VectogramTheme.colors
    val accent = if (isMine) colors.outgoingReplyBar else colors.primaryAccent
    val secondaryText = if (isMine) colors.outgoingBubbleTime else colors.incomingBubbleTime

    val localFilePath = audio.localPath
        ?: (downloadProgress as? DownloadProgress.Downloaded)?.localFilePath

    var isPlaying by remember(audio.mxcUrl) { mutableStateOf(false) }
    var playbackFraction by remember(audio.mxcUrl) { mutableFloatStateOf(0f) }
    var mediaPlayer by remember(audio.mxcUrl) { mutableStateOf<MediaPlayer?>(null) }

    DisposableEffect(audio.mxcUrl) {
        onDispose {
            runCatching { mediaPlayer?.stop() }
            runCatching { mediaPlayer?.release() }
            mediaPlayer = null
        }
    }

    LaunchedEffect(isPlaying, mediaPlayer) {
        while (isPlaying) {
            val mp = mediaPlayer
            if (mp != null) {
                val dur = runCatching { mp.duration }.getOrDefault(0)
                val pos = runCatching { mp.currentPosition }.getOrDefault(0)
                if (dur > 0) {
                    playbackFraction = (pos.toFloat() / dur.toFloat()).coerceIn(0f, 1f)
                }
            }
            delay(100L)
        }
    }

    fun startPlayback(path: String) {
        val file = File(path)
        if (!file.exists()) return
        runCatching {
            val mp = mediaPlayer ?: MediaPlayer().apply {
                setDataSource(file.absolutePath)
                prepare()
                setOnCompletionListener {
                    isPlaying = false
                    playbackFraction = 0f
                }
            }
            mediaPlayer = mp
            mp.start()
            isPlaying = true
        }
    }

    val bars = remember(audio.waveform, audio.mxcUrl) {
        normalizeWaveformTo24Bars(audio.waveform, audio.mxcUrl)
    }

    Column(modifier = modifier.widthIn(min = 216.dp, max = 272.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(accent)
                    .clickable {
                        if (isPlaying) {
                            runCatching { mediaPlayer?.pause() }
                            isPlaying = false
                        } else if (localFilePath != null) {
                            startPlayback(localFilePath)
                        } else {
                            onRequestDownload { path -> startPlayback(path) }
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                when (downloadProgress) {
                    is DownloadProgress.Downloading -> {
                        CircularProgressIndicator(
                            progress = { downloadProgress.progress.coerceIn(0.05f, 1f) },
                            color = Color.White,
                            strokeWidth = 2.5.dp,
                            modifier = Modifier.size(28.dp),
                        )
                    }
                    else -> {
                        Icon(
                            imageVector = if (isPlaying) VectogramIcons.Pause else VectogramIcons.Play,
                            contentDescription = if (audio.isVoice) {
                                stringResource(DesignR.string.attach_voice_label)
                            } else {
                                stringResource(DesignR.string.attach_audio_label)
                            },
                            tint = Color.White,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.width(10.dp))

            Column(modifier = Modifier.weight(1f)) {
                // 24 Telegram waveform bars
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(26.dp),
                    horizontalArrangement = Arrangement.spacedBy(2.5.dp),
                    verticalAlignment = Alignment.Bottom,
                ) {
                    bars.forEachIndexed { idx, amplitude ->
                        val active = (idx.toFloat() / bars.size.toFloat()) <= playbackFraction && playbackFraction > 0f
                        val barColor = if (active) accent else accent.copy(alpha = 0.36f)
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height((4f + amplitude * 20f).dp)
                                .clip(RoundedCornerShape(2.dp))
                                .background(barColor),
                        )
                    }
                }

                Spacer(modifier = Modifier.height(4.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val subtitle = buildString {
                        append(formatDuration(audio.durationMs))
                        if (!audio.isVoice && audio.body.isNotBlank()) {
                            append(" · ")
                            append(audio.body)
                        } else {
                            val size = formatFileSize(audio.sizeBytes)
                            if (size.isNotEmpty()) {
                                append(" · ")
                                append(size)
                            }
                        }
                    }
                    Text(
                        text = subtitle,
                        color = secondaryText,
                        fontSize = 11.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    MessageMetaRow(
                        timeLabel = timeLabel,
                        isMine = isMine,
                        isEdited = isEdited,
                        status = status,
                    )
                }
            }
        }
    }
}

internal fun normalizeWaveformTo24Bars(raw: List<Int>, seed: String): List<Float> {
    if (raw.isNotEmpty()) {
        val maxVal = (raw.maxOrNull() ?: 1).coerceAtLeast(1).toFloat()
        return List(24) { idx ->
            val mappedIdx = ((idx.toFloat() / 24f) * raw.size).toInt().coerceIn(0, raw.lastIndex)
            (raw[mappedIdx].coerceAtLeast(0) / maxVal).coerceIn(0.12f, 1f)
        }
    }
    var state = abs(seed.hashCode()).coerceAtLeast(17)
    return List(24) { idx ->
        state = (state * 1103515245 + 12345 + idx * 31) and 0x7FFFFFFF
        val normalized = (state % 100) / 100f
        (0.18f + normalized * 0.78f).coerceIn(0.18f, 1f)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun FileAttachmentBubbleContent(
    file: MessageKind.File,
    downloadProgress: DownloadProgress,
    timeLabel: String,
    isMine: Boolean,
    isEdited: Boolean,
    status: DeliveryStatus,
    onPrimaryClick: () -> Unit,
    onSaveViaSaf: () -> Unit,
    onLongClick: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val colors = VectogramTheme.colors
    val primaryColor = if (isMine) colors.outgoingReplyBar else colors.primaryAccent
    val textColor = if (isMine) colors.outgoingBubbleText else colors.incomingBubbleText
    val secondaryColor = if (isMine) colors.outgoingBubbleTime else colors.incomingBubbleTime
    val isDownloaded = file.localPath != null || downloadProgress is DownloadProgress.Downloaded

    Column(modifier = modifier.widthIn(min = 216.dp, max = 276.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .combinedClickable(
                    onClick = onPrimaryClick,
                    onLongClick = onLongClick,
                ),
        ) {
            Box(
                modifier = Modifier
                    .size(46.dp)
                    .clip(CircleShape)
                    .background(primaryColor),
                contentAlignment = Alignment.Center,
            ) {
                when (downloadProgress) {
                    is DownloadProgress.Downloading -> {
                        CircularProgressIndicator(
                            progress = { downloadProgress.progress.coerceIn(0.05f, 1f) },
                            color = Color.White,
                            strokeWidth = 2.6.dp,
                            modifier = Modifier.size(30.dp),
                        )
                    }
                    else -> {
                        Icon(
                            imageVector = if (isDownloaded) VectogramIcons.File else VectogramIcons.Download,
                            contentDescription = if (isDownloaded) {
                                stringResource(DesignR.string.action_open)
                            } else {
                                stringResource(DesignR.string.action_download)
                            },
                            tint = Color.White,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.width(10.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = file.fileName.ifBlank { stringResource(DesignR.string.attach_file_label) },
                    color = textColor,
                    fontSize = 14.5.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(modifier = Modifier.height(2.dp))
                val sizeLabel = formatFileSize(file.sizeBytes)
                val ext = file.fileName.substringAfterLast('.', "").uppercase()
                    .ifBlank { file.mimeType?.substringAfterLast('/')?.uppercase().orEmpty() }
                val info = listOf(sizeLabel, ext).filter { it.isNotBlank() }.joinToString(" · ")
                Text(
                    text = info.ifBlank { stringResource(DesignR.string.attach_file_label) },
                    color = secondaryColor,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        Spacer(modifier = Modifier.height(6.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(onClick = onSaveViaSaf)
                    .padding(horizontal = 4.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = VectogramIcons.Download,
                    contentDescription = null,
                    tint = colors.linkColor,
                    modifier = Modifier.size(13.dp),
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = stringResource(DesignR.string.action_save_as),
                    color = colors.linkColor,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Medium,
                )
            }

            MessageMetaRow(
                timeLabel = timeLabel,
                isMine = isMine,
                isEdited = isEdited,
                status = status,
            )
        }
    }
}

@Composable
fun StickerBubbleContent(
    sticker: MessageKind.Sticker,
    resolvedUrl: String?,
    timeLabel: String,
    isMine: Boolean,
    isEdited: Boolean,
    status: DeliveryStatus,
    onTapSticker: () -> Unit,
    onLongPressSticker: () -> Unit,
    modifier: Modifier = Modifier,
    cachedLocalPath: String? = null,
    onAutoCacheWebmSticker: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val imageLoader = rememberAnimatedImageLoader()
    val isWebmSticker = sticker.mimeType.equals("video/webm", ignoreCase = true) ||
        resolvedUrl?.substringBefore('?')?.endsWith(".webm", ignoreCase = true) == true ||
        sticker.body.endsWith(".webm", ignoreCase = true)

    LaunchedEffect(isWebmSticker, sticker.mxcUrl, cachedLocalPath) {
        if (isWebmSticker && cachedLocalPath.isNullOrBlank() && sticker.mxcUrl.startsWith("mxc://")) {
            onAutoCacheWebmSticker?.invoke()
        }
    }

    Box(
        modifier = modifier
            .size(168.dp)
            .pointerInput(sticker.mxcUrl) {
                detectTapGestures(
                    onTap = { onTapSticker() },
                    onLongPress = { onLongPressSticker() },
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        if (isWebmSticker) {
            val stickerItem = remember(sticker, resolvedUrl) {
                sticker.toStickerItem().copy(
                    remoteUrl = resolvedUrl,
                    mimeType = "video/webm",
                )
            }
            StickerMediaContent(
                sticker = stickerItem,
                resolveMxcUrl = { resolvedUrl },
                playVideo = true,
                cachedLocalPathOverride = cachedLocalPath,
                showVideoBadge = false,
                modifier = Modifier.fillMaxSize(),
            )
        } else if (!resolvedUrl.isNullOrBlank()) {
            val stickerRequest = remember(context, resolvedUrl) {
                ImageRequest.Builder(context)
                    .data(resolvedUrl)
                    .memoryCacheKey(resolvedUrl)
                    .diskCacheKey(resolvedUrl)
                    .placeholderMemoryCacheKey(resolvedUrl)
                    .crossfade(false)
                    .build()
            }
            AsyncImage(
                model = stickerRequest,
                imageLoader = imageLoader,
                contentDescription = sticker.body.ifBlank { stringResource(DesignR.string.attach_sticker_label) },
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Text(
                text = sticker.emoji ?: "✨",
                fontSize = 72.sp,
            )
        }

        MediaOverlayTimePill(
            timeLabel = timeLabel,
            isMine = isMine,
            isEdited = isEdited,
            status = status,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(end = 2.dp, bottom = 0.dp),
        )
    }
}

@Composable
fun MediaOverlayTimePill(
    timeLabel: String,
    isMine: Boolean,
    isEdited: Boolean,
    status: DeliveryStatus,
    modifier: Modifier = Modifier,
) {
    val compactTextStyle = TextStyle(
        fontSize = 9.5.sp,
        lineHeight = 11.sp,
        fontFeatureSettings = "tnum",
        platformStyle = PlatformTextStyle(includeFontPadding = false),
        lineHeightStyle = LineHeightStyle(
            alignment = LineHeightStyle.Alignment.Center,
            trim = LineHeightStyle.Trim.Both,
            mode = LineHeightStyle.Mode.Fixed,
        ),
    )
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(Color(0x80000000))
            .padding(horizontal = 5.dp, vertical = 1.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.5.dp),
    ) {
        if (isEdited) {
            Text(
                text = stringResource(DesignR.string.chat_edited),
                color = Color.White.copy(alpha = 0.88f),
                style = compactTextStyle.copy(fontSize = 9.sp),
            )
        }
        Text(
            text = timeLabel,
            color = Color.White,
            style = compactTextStyle,
        )
        if (isMine) {
            DeliveryStatusIcon(
                status = status,
                tint = Color.White,
                dangerTint = Color(0xFFFF8A80),
                compact = true,
            )
        }
    }
}

@Composable
fun MessageMetaRow(
    timeLabel: String,
    isMine: Boolean,
    isEdited: Boolean,
    status: DeliveryStatus,
    modifier: Modifier = Modifier,
) {
    val colors = VectogramTheme.colors
    val timeColor = if (isMine) colors.outgoingBubbleTime else colors.incomingBubbleTime
    val compactMetaStyle = TextStyle(
        fontSize = 10.sp,
        lineHeight = 11.5.sp,
        fontFeatureSettings = "tnum",
        platformStyle = PlatformTextStyle(includeFontPadding = false),
        lineHeightStyle = LineHeightStyle(
            alignment = LineHeightStyle.Alignment.Center,
            trim = LineHeightStyle.Trim.Both,
            mode = LineHeightStyle.Mode.Fixed,
        ),
    )
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.5.dp),
    ) {
        if (isEdited) {
            Text(
                text = stringResource(DesignR.string.chat_edited),
                color = timeColor,
                style = compactMetaStyle.copy(fontSize = 9.5.sp),
            )
        }
        Text(
            text = timeLabel,
            color = timeColor,
            style = compactMetaStyle,
        )
        if (isMine) {
            DeliveryStatusIcon(
                status = status,
                tint = colors.outgoingCheckTint,
                dangerTint = colors.danger,
                compact = true,
            )
        }
    }
}

@Composable
fun DeliveryStatusIcon(
    status: DeliveryStatus,
    tint: Color,
    dangerTint: Color,
    compact: Boolean = false,
) {
    // Fixed outer box guarantees identical layout width across SENDING -> SENT -> DELIVERED -> READ
    // so outgoing message bubbles never shift width or re-wrap lines when status updates.
    val boxW = if (compact) 14.dp else 16.dp
    val boxH = if (compact) 13.dp else 15.dp
    val clockSize = if (compact) 11.dp else 13.dp
    val singleSize = if (compact) 12.dp else 14.dp
    val doubleSize = if (compact) 13.dp else 15.dp

    Box(
        modifier = Modifier.size(width = boxW, height = boxH),
        contentAlignment = Alignment.Center,
    ) {
        when (status) {
            DeliveryStatus.SENDING -> {
                Icon(
                    imageVector = VectogramIcons.Recent,
                    contentDescription = null,
                    tint = tint.copy(alpha = 0.7f),
                    modifier = Modifier.size(clockSize),
                )
            }
            DeliveryStatus.SENT -> {
                Icon(
                    imageVector = VectogramIcons.Check,
                    contentDescription = null,
                    tint = tint,
                    modifier = Modifier.size(singleSize),
                )
            }
            DeliveryStatus.DELIVERED,
            DeliveryStatus.READ,
            -> {
                Icon(
                    imageVector = VectogramIcons.DoubleCheck,
                    contentDescription = null,
                    tint = tint,
                    modifier = Modifier.size(doubleSize),
                )
            }
            DeliveryStatus.FAILED -> {
                Icon(
                    imageVector = VectogramIcons.Info,
                    contentDescription = null,
                    tint = dangerTint,
                    modifier = Modifier.size(singleSize),
                )
            }
        }
    }
}

@Composable
fun ImageLightboxDialog(
    state: ImageLightboxState,
    downloadProgress: DownloadProgress?,
    onDismiss: () -> Unit,
    onSaveViaSaf: () -> Unit,
) {
    val context = LocalContext.current
    val imageLoader = rememberAnimatedImageLoader()
    var scale by remember(state.mxcUrl) { mutableFloatStateOf(1f) }
    var offset by remember(state.mxcUrl) { mutableStateOf(Offset.Zero) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black),
        ) {
            val modelSource = state.localPath?.let { File(it) } ?: state.displayUrl
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(state.mxcUrl) {
                        detectTransformGestures { _, pan, zoom, _ ->
                            val nextScale = (scale * zoom).coerceIn(1f, 4f)
                            scale = nextScale
                            offset = if (nextScale > 1f) {
                                Offset(
                                    x = (offset.x + pan.x).coerceIn(-600f, 600f),
                                    y = (offset.y + pan.y).coerceIn(-600f, 600f),
                                )
                            } else {
                                Offset.Zero
                            }
                        }
                    }
                    .pointerInput(state.mxcUrl) {
                        detectTapGestures(
                            onDoubleTap = {
                                if (scale > 1.2f) {
                                    scale = 1f
                                    offset = Offset.Zero
                                } else {
                                    scale = 2.5f
                                }
                            },
                        )
                    },
                contentAlignment = Alignment.Center,
            ) {
                if (modelSource != null) {
                    AsyncImage(
                        model = ImageRequest.Builder(context)
                            .data(modelSource)
                            .build(),
                        imageLoader = imageLoader,
                        contentDescription = state.fileName,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer(
                                scaleX = scale,
                                scaleY = scale,
                                translationX = offset.x,
                                translationY = offset.y,
                            ),
                    )
                }
            }

            // Top translucent overlay bar with Close + Save via SAF
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0x88000000))
                    .statusBarsPadding()
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onDismiss) {
                    Icon(
                        imageVector = VectogramIcons.Back,
                        contentDescription = stringResource(DesignR.string.common_back),
                        tint = Color.White,
                    )
                }
                Text(
                    text = state.fileName,
                    color = Color.White,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (downloadProgress is DownloadProgress.Downloading) {
                    CircularProgressIndicator(
                        progress = { downloadProgress.progress.coerceIn(0.05f, 1f) },
                        color = Color.White,
                        strokeWidth = 2.dp,
                        modifier = Modifier
                            .padding(end = 12.dp)
                            .size(22.dp),
                    )
                } else {
                    IconButton(onClick = onSaveViaSaf) {
                        Icon(
                            imageVector = VectogramIcons.Download,
                            contentDescription = stringResource(DesignR.string.action_save_as),
                            tint = Color.White,
                        )
                    }
                }
            }

            if (!state.caption.isNullOrBlank() && state.caption != state.fileName) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .background(Color(0x88000000))
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                ) {
                    Text(
                        text = state.caption,
                        color = Color.White,
                        fontSize = 14.sp,
                    )
                }
            }
        }
    }
}

/**
 * Opens a downloaded/cached file securely via Android [FileProvider] with zero storage permissions.
 */
fun openCachedFileViaFileProvider(
    context: Context,
    localFilePath: String,
    mimeType: String?,
): Result<Unit> = runCatching {
    val file = File(localFilePath)
    val uri = FileProvider.getUriForFile(
        context,
        "${context.packageName}.fileprovider",
        file,
    )
    val intent = Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(uri, mimeType ?: "*/*")
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    try {
        context.startActivity(intent)
    } catch (_: ActivityNotFoundException) {
        val fallback = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "*/*")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(fallback)
    }
}

/**
 * Copies a downloaded/cached file to a user-chosen Android SAF destination [Uri].
 */
suspend fun copyCachedFileToSafUri(
    context: Context,
    localFilePath: String,
    destinationUri: Uri,
): Result<Unit> = withContext(Dispatchers.IO) {
    runCatching {
        val sourceFile = File(localFilePath)
        sourceFile.inputStream().use { input ->
            context.contentResolver.openOutputStream(destinationUri)?.use { output ->
                input.copyTo(output)
            } ?: error("Unable to open SAF output stream")
        }
        Unit
    }
}
