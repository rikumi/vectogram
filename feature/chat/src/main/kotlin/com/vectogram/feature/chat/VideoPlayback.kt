package com.vectogram.feature.chat

import android.graphics.SurfaceTexture
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.view.Surface
import android.view.TextureView
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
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
import java.util.concurrent.ConcurrentHashMap
import com.vectogram.core.design.R as DesignR

/**
 * Inspected media track metadata for a locally cached video file.
 */
data class VideoMediaInfo(
    val hasAudio: Boolean,
    val width: Int,
    val height: Int,
    val durationMs: Long,
)

/**
 * Pure sizing function for silent short videos rendered as GIF-like stickers:
 * fixes the larger dimension (width or height) to [fixedMaxSideDp] while preserving aspect ratio.
 */
fun computeStickerFixedMaxSideSize(
    width: Int?,
    height: Int?,
    fixedMaxSideDp: Float = 176f,
    minOtherSideDp: Float = 64f,
): Pair<Float, Float> {
    val w = width?.takeIf { it > 0 } ?: 512
    val h = height?.takeIf { it > 0 } ?: 512
    return if (w >= h) {
        val scaledH = (fixedMaxSideDp * h.toFloat() / w.toFloat()).coerceIn(minOtherSideDp, fixedMaxSideDp)
        fixedMaxSideDp to scaledH
    } else {
        val scaledW = (fixedMaxSideDp * w.toFloat() / h.toFloat()).coerceIn(minOtherSideDp, fixedMaxSideDp)
        scaledW to fixedMaxSideDp
    }
}

/**
 * Inspects locally cached video files via Android [MediaExtractor] to detect whether
 * an audio track is present, along with rotation-adjusted dimensions and duration.
 */
object VideoTrackInspector {
    private val cache = ConcurrentHashMap<String, VideoMediaInfo>()

    fun peekCached(filePath: String?): VideoMediaInfo? {
        if (filePath.isNullOrBlank()) return null
        return cache[filePath]
    }

    suspend fun inspect(filePath: String): VideoMediaInfo? {
        cache[filePath]?.let { return it }
        return withContext(Dispatchers.IO) {
            val file = File(filePath)
            if (!file.exists() || file.length() <= 0L) return@withContext null

            var hasAudio = false
            var width = 0
            var height = 0
            var durationMs = 0L
            var rotation = 0

            val extractor = MediaExtractor()
            try {
                extractor.setDataSource(filePath)
                for (i in 0 until extractor.trackCount) {
                    val format = extractor.getTrackFormat(i)
                    val mime = format.getString(MediaFormat.KEY_MIME).orEmpty().lowercase()
                    if (mime.startsWith("audio/")) {
                        hasAudio = true
                    } else if (mime.startsWith("video/")) {
                        if (format.containsKey(MediaFormat.KEY_WIDTH)) {
                            width = format.getInteger(MediaFormat.KEY_WIDTH)
                        }
                        if (format.containsKey(MediaFormat.KEY_HEIGHT)) {
                            height = format.getInteger(MediaFormat.KEY_HEIGHT)
                        }
                        if (format.containsKey(MediaFormat.KEY_DURATION)) {
                            durationMs = format.getLong(MediaFormat.KEY_DURATION) / 1000L
                        }
                        if (format.containsKey(MediaFormat.KEY_ROTATION)) {
                            rotation = format.getInteger(MediaFormat.KEY_ROTATION)
                        }
                    }
                }
            } catch (_: Throwable) {
                // Fall back to MediaMetadataRetriever below if MediaExtractor failed
            } finally {
                runCatching { extractor.release() }
            }

            if (width <= 0 || height <= 0) {
                val retriever = MediaMetadataRetriever()
                try {
                    retriever.setDataSource(filePath)
                    width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: width
                    height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: height
                    rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: rotation
                    durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: durationMs
                    if (!hasAudio) {
                        val hasAudioMeta = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO)
                        hasAudio = hasAudioMeta.equals("yes", ignoreCase = true)
                    }
                } catch (_: Throwable) {
                    // Ignore metadata fallback errors
                } finally {
                    runCatching { retriever.release() }
                }
            }

            val finalW = if (rotation == 90 || rotation == 270) height else width
            val finalH = if (rotation == 90 || rotation == 270) width else height
            val info = VideoMediaInfo(
                hasAudio = hasAudio,
                width = finalW,
                height = finalH,
                durationMs = durationMs,
            )
            cache[filePath] = info
            info
        }
    }
}

/**
 * Returns true if this [MessageKind.Video] is a candidate for automatic background download
 * so we can inspect whether it is a silent short video (GIF-like sticker).
 */
internal fun MessageKind.Video.isShortVideoCandidate(): Boolean {
    val maxBytes = 15L * 1024L * 1024L
    val withinSize = sizeBytes == null || sizeBytes!! <= maxBytes
    val withinDuration = durationMs == null || durationMs!! <= 60_000L
    val looksLikeStickerOrGif = mimeType.equals("video/webm", ignoreCase = true) ||
        body.endsWith(".webm", ignoreCase = true) ||
        body.endsWith(".gif", ignoreCase = true)
    return withinSize && (withinDuration || looksLikeStickerOrGif)
}

/**
 * Transparent sticker-style bubble for silent short videos (auto-playing looped muted GIF style),
 * with the larger of width/height strictly fixed.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SilentAutoPlayVideoBubble(
    video: MessageKind.Video,
    localFilePath: String?,
    inspectedInfo: VideoMediaInfo?,
    thumbnailUrl: String?,
    downloadProgress: DownloadProgress,
    timeLabel: String,
    isMine: Boolean,
    isEdited: Boolean,
    status: DeliveryStatus,
    onTapOpenPlayer: () -> Unit,
    onLongPress: () -> Unit,
    modifier: Modifier = Modifier,
    deferPlayback: Boolean = false,
) {
    val colors = VectogramTheme.colors
    val context = LocalContext.current
    val imageLoader = rememberAnimatedImageLoader()

    // Once a visible silent video has mounted its player, keep it mounted across subsequent scrolls
    // so already-rendered video stickers never flash or tear down until scrolled off-screen.
    var hasMountedVideo by remember(localFilePath) { mutableStateOf(false) }
    var hasRenderedFirstFrame by remember(localFilePath) { mutableStateOf(false) }
    val fastScrollingNow = deferPlayback || LocalChatFastScrollingState.current.value
    if (!localFilePath.isNullOrBlank() && !fastScrollingNow && !hasMountedVideo) {
        hasMountedVideo = true
    }
    val shouldMountVideoSurface = !localFilePath.isNullOrBlank() && (hasMountedVideo || !fastScrollingNow)

    val rawW = inspectedInfo?.width?.takeIf { it > 0 } ?: video.width
    val rawH = inspectedInfo?.height?.takeIf { it > 0 } ?: video.height
    val (widthDp, heightDp) = remember(rawW, rawH) {
        computeStickerFixedMaxSideSize(width = rawW, height = rawH, fixedMaxSideDp = 176f)
    }

    val isWebmCandidate = video.mimeType.equals("video/webm", ignoreCase = true) ||
        localFilePath?.endsWith(".webm", ignoreCase = true) == true ||
        video.body.endsWith(".webm", ignoreCase = true)
    var webmHasAlpha by remember(localFilePath, isWebmCandidate) {
        mutableStateOf(
            if (!isWebmCandidate) {
                false
            } else {
                WebmEbmlParser.peekHasAlpha(localFilePath)
            },
        )
    }
    LaunchedEffect(localFilePath, isWebmCandidate) {
        if (isWebmCandidate && !localFilePath.isNullOrBlank() && webmHasAlpha == null) {
            webmHasAlpha = withContext(Dispatchers.IO) {
                WebmEbmlParser.hasAlphaChannel(File(localFilePath))
            }
        }
    }

    Box(
        modifier = modifier
            .size(width = widthDp.dp, height = heightDp.dp)
            .clip(RoundedCornerShape(3.dp))
            .combinedClickable(
                onClick = onTapOpenPlayer,
                onLongClick = onLongPress,
            ),
    ) {
        // Keep thumbnail beneath TextureView until the first decoded video frame arrives
        if ((!shouldMountVideoSurface || !hasRenderedFirstFrame) && !thumbnailUrl.isNullOrBlank()) {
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
                imageLoader = imageLoader,
                contentDescription = video.body,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }

        if (shouldMountVideoSurface) {
            when (webmHasAlpha) {
                true -> {
                    WebmAlphaAnimatedView(
                        filePath = requireNotNull(localFilePath),
                        maxSidePx = 320,
                        onFirstFrameRendered = {
                            if (!hasRenderedFirstFrame) hasRenderedFirstFrame = true
                        },
                        modifier = Modifier.fillMaxSize(),
                    )
                }

                false -> {
                    LoopingMutedVideoSurface(
                        filePath = requireNotNull(localFilePath),
                        onFirstFrameRendered = {
                            if (!hasRenderedFirstFrame) hasRenderedFirstFrame = true
                        },
                        modifier = Modifier.fillMaxSize(),
                    )
                }

                null -> Unit
            }
        } else if (localFilePath.isNullOrBlank() && downloadProgress is DownloadProgress.Downloading) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.45f)),
                    contentAlignment = Alignment.Center,
                ) {
                    if (downloadProgress.progress > 0f) {
                        CircularProgressIndicator(
                            progress = { downloadProgress.progress.coerceIn(0f, 1f) },
                            color = Color.White,
                            strokeWidth = 2.5.dp,
                            modifier = Modifier.size(26.dp),
                        )
                    } else {
                        CircularProgressIndicator(
                            color = Color.White,
                            strokeWidth = 2.5.dp,
                            modifier = Modifier.size(26.dp),
                        )
                    }
                }
            }
        }

        // Translucent timestamp pill at bottom-right (matching Telegram sticker/GIF style)
        MediaOverlayTimePill(
            timeLabel = timeLabel,
            isMine = isMine,
            isEdited = isEdited,
            status = status,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(end = 3.dp, bottom = 2.dp),
        )
    }
}

/**
 * Lightweight native TextureView + MediaPlayer surface that auto-plays muted video in a seamless loop
 * and cleanly releases hardware codecs when scrolled off-screen.
 */
@Composable
internal fun LoopingMutedVideoSurface(
    filePath: String,
    onFirstFrameRendered: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    var activePlayer by remember(filePath) { mutableStateOf<MediaPlayer?>(null) }

    DisposableEffect(filePath) {
        onDispose {
            runCatching {
                activePlayer?.stop()
                activePlayer?.release()
            }
            activePlayer = null
        }
    }

    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            TextureView(ctx).apply {
                isOpaque = false
                surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                    private var surface: Surface? = null

                    override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                        val s = Surface(st)
                        surface = s
                        runCatching {
                            val mp = MediaPlayer().apply {
                                setDataSource(filePath)
                                setSurface(s)
                                isLooping = true
                                setVolume(0f, 0f)
                                setOnPreparedListener { player ->
                                    runCatching { player.start() }
                                }
                                setOnErrorListener { player, _, _ ->
                                    runCatching { player.release() }
                                    true
                                }
                                prepareAsync()
                            }
                            activePlayer = mp
                        }
                    }

                    override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) = Unit

                    override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                        runCatching {
                            activePlayer?.stop()
                            activePlayer?.release()
                        }
                        activePlayer = null
                        runCatching { surface?.release() }
                        surface = null
                        return true
                    }

                    override fun onSurfaceTextureUpdated(st: SurfaceTexture) {
                        onFirstFrameRendered()
                    }
                }
            }
        },
    )
}

/**
 * State for the full-screen in-app video player dialog.
 */
data class InAppVideoPlayerState(
    val filePath: String,
    val title: String,
    val mimeType: String,
    val isSilentGif: Boolean = false,
    val aspectRatio: Float = 16f / 9f,
)

/**
 * Full-screen in-app video player dialog (supports sound, play/pause, scrubbing, mute toggle,
 * and privacy-safe SAF export) — eliminates external FileProvider/ActivityNotFound playback errors.
 */
@Composable
fun InAppVideoPlayerDialog(
    state: InAppVideoPlayerState,
    onDismiss: () -> Unit,
    onSaveViaSaf: () -> Unit,
) {
    var mediaPlayer by remember(state.filePath) { mutableStateOf<MediaPlayer?>(null) }
    var isPrepared by remember(state.filePath) { mutableStateOf(false) }
    var isPlaying by remember(state.filePath) { mutableStateOf(false) }
    var isMuted by remember(state.filePath) { mutableStateOf(state.isSilentGif) }
    var durationMs by remember(state.filePath) { mutableLongStateOf(0L) }
    var positionMs by remember(state.filePath) { mutableLongStateOf(0L) }
    var videoAspectRatio by remember(state.filePath) { mutableFloatStateOf(state.aspectRatio.coerceIn(0.4f, 2.4f)) }
    var errorMessage by remember(state.filePath) { mutableStateOf<String?>(null) }
    var showControls by remember { mutableStateOf(true) }

    DisposableEffect(state.filePath) {
        onDispose {
            runCatching {
                mediaPlayer?.stop()
                mediaPlayer?.release()
            }
            mediaPlayer = null
        }
    }

    LaunchedEffect(mediaPlayer, isPlaying, isPrepared) {
        while (isPrepared && isPlaying) {
            positionMs = runCatching { mediaPlayer?.currentPosition?.toLong() ?: 0L }.getOrDefault(0L)
            delay(150L)
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
                .clickable { showControls = !showControls },
        ) {
            if (errorMessage != null) {
                Column(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = errorMessage.orEmpty(),
                        color = Color.White,
                        fontSize = 14.sp,
                    )
                }
            } else {
                AndroidView(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .fillMaxWidth()
                        .aspectRatio(videoAspectRatio),
                    factory = { ctx ->
                        TextureView(ctx).apply {
                            surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                                private var surface: Surface? = null

                                override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                                    val s = Surface(st)
                                    surface = s
                                    runCatching {
                                        val mp = MediaPlayer().apply {
                                            setDataSource(state.filePath)
                                            setSurface(s)
                                            isLooping = state.isSilentGif
                                            val vol = if (isMuted) 0f else 1f
                                            setVolume(vol, vol)
                                            setOnVideoSizeChangedListener { _, vw, vh ->
                                                if (vw > 0 && vh > 0) {
                                                    videoAspectRatio = (vw.toFloat() / vh.toFloat()).coerceIn(0.4f, 2.4f)
                                                }
                                            }
                                            setOnPreparedListener { player ->
                                                durationMs = player.duration.toLong().coerceAtLeast(0L)
                                                isPrepared = true
                                                player.start()
                                                isPlaying = true
                                            }
                                            setOnCompletionListener {
                                                if (!state.isSilentGif) {
                                                    isPlaying = false
                                                    positionMs = durationMs
                                                }
                                            }
                                            setOnErrorListener { _, what, extra ->
                                                errorMessage = "Video playback error ($what/$extra)"
                                                true
                                            }
                                            prepareAsync()
                                        }
                                        mediaPlayer = mp
                                    }.onFailure { err ->
                                        errorMessage = err.message ?: "Unable to play video"
                                    }
                                }

                                override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) = Unit

                                override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                                    runCatching {
                                        mediaPlayer?.stop()
                                        mediaPlayer?.release()
                                    }
                                    mediaPlayer = null
                                    runCatching { surface?.release() }
                                    surface = null
                                    return true
                                }

                                override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
                            }
                        }
                    },
                )
            }

            if (!isPrepared && errorMessage == null) {
                CircularProgressIndicator(
                    color = Color.White,
                    modifier = Modifier.align(Alignment.Center),
                )
            }

            if (showControls) {
                // Top bar: close & SAF save
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.TopCenter)
                        .background(Color.Black.copy(alpha = 0.45f))
                        .statusBarsPadding()
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = onDismiss) {
                        Icon(
                            imageVector = VectogramIcons.Close,
                            contentDescription = stringResource(DesignR.string.common_close),
                            tint = Color.White,
                        )
                    }
                    Text(
                        text = state.title,
                        color = Color.White,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        modifier = Modifier.weight(1f),
                    )
                    if (!state.isSilentGif) {
                        IconButton(
                            onClick = {
                                isMuted = !isMuted
                                val vol = if (isMuted) 0f else 1f
                                runCatching { mediaPlayer?.setVolume(vol, vol) }
                            },
                        ) {
                            Icon(
                                imageVector = if (isMuted) VectogramIcons.VolumeOff else VectogramIcons.VolumeUp,
                                contentDescription = null,
                                tint = Color.White,
                            )
                        }
                    }
                    IconButton(onClick = onSaveViaSaf) {
                        Icon(
                            imageVector = VectogramIcons.Download,
                            contentDescription = stringResource(DesignR.string.action_save_as),
                            tint = Color.White,
                        )
                    }
                }

                // Bottom playback bar
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.BottomCenter)
                        .background(Color.Black.copy(alpha = 0.55f))
                        .navigationBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        IconButton(
                            onClick = {
                                val mp = mediaPlayer ?: return@IconButton
                                if (!isPrepared) return@IconButton
                                if (isPlaying) {
                                    runCatching { mp.pause() }
                                    isPlaying = false
                                } else {
                                    if (durationMs > 0L && positionMs >= durationMs - 200L) {
                                        runCatching { mp.seekTo(0) }
                                        positionMs = 0L
                                    }
                                    runCatching { mp.start() }
                                    isPlaying = true
                                }
                            },
                            modifier = Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .background(Color.White.copy(alpha = 0.18f)),
                        ) {
                            Icon(
                                imageVector = if (isPlaying) VectogramIcons.Pause else VectogramIcons.Play,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(22.dp),
                            )
                        }

                        Text(
                            text = formatDuration(positionMs),
                            color = Color.White,
                            fontSize = 12.sp,
                        )

                        val safeDuration = durationMs.coerceAtLeast(1L)
                        Slider(
                            value = (positionMs.toFloat() / safeDuration.toFloat()).coerceIn(0f, 1f),
                            onValueChange = { fraction ->
                                val target = (fraction * safeDuration).toLong()
                                positionMs = target
                                runCatching { mediaPlayer?.seekTo(target.toInt()) }
                            },
                            colors = SliderDefaults.colors(
                                thumbColor = Color.White,
                                activeTrackColor = VectogramTheme.colors.primaryAccent,
                                inactiveTrackColor = Color.White.copy(alpha = 0.3f),
                            ),
                            modifier = Modifier.weight(1f),
                        )

                        Spacer(modifier = Modifier.width(2.dp))
                        Text(
                            text = formatDuration(durationMs),
                            color = Color.White.copy(alpha = 0.8f),
                            fontSize = 12.sp,
                        )
                    }
                }
            }
        }
    }
}
