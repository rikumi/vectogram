package com.vectogram.feature.chat

import android.graphics.Bitmap
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Parsed frame packet extracted from a WebM (Matroska) container.
 * [alphaData] holds the VP8/VP9-encoded alpha plane from `BlockAdditions/BlockMore/BlockAdditional`
 * when `AlphaMode == 1`.
 */
data class WebmFramePacket(
    val timestampMs: Long,
    val durationMs: Long,
    val isKeyFrame: Boolean,
    val colorData: ByteArray,
    val alphaData: ByteArray?,
)

/**
 * Parsed WebM video track metadata and frame packets.
 */
data class ParsedWebmVideo(
    val mimeType: String,
    val width: Int,
    val height: Int,
    val hasAlpha: Boolean,
    val isLimitedColorRange: Boolean,
    val defaultFrameDurationMs: Long,
    val frames: List<WebmFramePacket>,
)

/**
 * Pure Kotlin EBML / Matroska parser tailored for WebM VP8/VP9 stickers with `AlphaMode=1`
 * (`BlockAdditions` / `BlockAdditional` alpha channel).
 */
object WebmEbmlParser {
    private const val ID_EBML = 0x1A45DFA3L
    private const val ID_SEGMENT = 0x18538067L
    private const val ID_INFO = 0x1549A966L
    private const val ID_TIMECODE_SCALE = 0x2AD7B1L
    private const val ID_TRACKS = 0x1654AE6BL
    private const val ID_TRACK_ENTRY = 0xAEL
    private const val ID_TRACK_NUMBER = 0xD7L
    private const val ID_TRACK_TYPE = 0x83L
    private const val ID_DEFAULT_DURATION = 0x23E383L
    private const val ID_CODEC_ID = 0x86L
    private const val ID_VIDEO = 0xE0L
    private const val ID_PIXEL_WIDTH = 0xB0L
    private const val ID_PIXEL_HEIGHT = 0xBAL
    private const val ID_ALPHA_MODE = 0x53C0L
    private const val ID_COLOUR = 0x55B0L
    private const val ID_COLOUR_RANGE = 0x55B9L
    private const val ID_CLUSTER = 0x1F43B675L
    private const val ID_TIMECODE = 0xE7L
    private const val ID_SIMPLE_BLOCK = 0xA3L
    private const val ID_BLOCK_GROUP = 0xA0L
    private const val ID_BLOCK = 0xA1L
    private const val ID_BLOCK_DURATION = 0x9BL
    private const val ID_BLOCK_ADDITIONS = 0x75A1L
    private const val ID_BLOCK_MORE = 0xA6L
    private const val ID_BLOCK_ADD_ID = 0xEEL
    private const val ID_BLOCK_ADDITIONAL = 0xA5L

    private const val TRACK_TYPE_VIDEO = 1L
    private val alphaProbeCache = ConcurrentHashMap<String, Boolean>()

    fun peekHasAlpha(filePath: String?): Boolean? {
        if (filePath.isNullOrBlank()) return null
        return alphaProbeCache[filePath]
    }

    fun hasAlphaChannel(file: File): Boolean {
        val key = file.absolutePath
        alphaProbeCache[key]?.let { return it }
        if (!file.isFile || file.length() < 16L) return false
        val detected = runCatching {
            val bytes = file.readBytes()
            val parsed = parse(bytes)
            parsed != null && parsed.hasAlpha
        }.getOrDefault(false)
        alphaProbeCache[key] = detected
        return detected
    }

    fun parse(data: ByteArray): ParsedWebmVideo? {
        if (data.size < 12) return null

        var timecodeScaleNs = 1_000_000L // default 1ms
        var videoTrackNumber = -1L
        var codecId = ""
        var width = 0
        var height = 0
        var alphaMode = 0L
        var colorRange = 0L
        var defaultDurationNs = 33_333_333L
        val frames = mutableListOf<WebmFramePacket>()

        fun parseSegment(segStart: Int, segEnd: Int) {
            var pos = segStart
            while (pos < segEnd) {
                val idRes = readElementId(data, pos, segEnd) ?: break
                val sizeRes = readVintSize(data, idRes.nextPos, segEnd) ?: break
                val elemStart = sizeRes.nextPos
                val elemEnd = if (sizeRes.value < 0L) segEnd else min(segEnd, elemStart + sizeRes.value.toInt())

                when (idRes.value) {
                    ID_INFO -> {
                        var p = elemStart
                        while (p < elemEnd) {
                            val subId = readElementId(data, p, elemEnd) ?: break
                            val subSz = readVintSize(data, subId.nextPos, elemEnd) ?: break
                            val sStart = subSz.nextPos
                            val sEnd = if (subSz.value < 0L) elemEnd else min(elemEnd, sStart + subSz.value.toInt())
                            if (subId.value == ID_TIMECODE_SCALE) {
                                timecodeScaleNs = readUInt(data, sStart, sEnd).coerceAtLeast(1L)
                            }
                            p = sEnd
                        }
                    }

                    ID_TRACKS -> {
                        var p = elemStart
                        while (p < elemEnd) {
                            val subId = readElementId(data, p, elemEnd) ?: break
                            val subSz = readVintSize(data, subId.nextPos, elemEnd) ?: break
                            val sStart = subSz.nextPos
                            val sEnd = if (subSz.value < 0L) elemEnd else min(elemEnd, sStart + subSz.value.toInt())
                            if (subId.value == ID_TRACK_ENTRY) {
                                var tNum = -1L
                                var tType = -1L
                                var tCodec = ""
                                var tDefDur = defaultDurationNs
                                var tWidth = 0
                                var tHeight = 0
                                var tAlpha = 0L
                                var tRange = 0L

                                var tp = sStart
                                while (tp < sEnd) {
                                    val tId = readElementId(data, tp, sEnd) ?: break
                                    val tSz = readVintSize(data, tId.nextPos, sEnd) ?: break
                                    val ts = tSz.nextPos
                                    val te = if (tSz.value < 0L) sEnd else min(sEnd, ts + tSz.value.toInt())
                                    when (tId.value) {
                                        ID_TRACK_NUMBER -> tNum = readUInt(data, ts, te)
                                        ID_TRACK_TYPE -> tType = readUInt(data, ts, te)
                                        ID_DEFAULT_DURATION -> tDefDur = readUInt(data, ts, te)
                                        ID_CODEC_ID -> tCodec = String(data, ts, te - ts, Charsets.US_ASCII)
                                        ID_VIDEO -> {
                                            var vp = ts
                                            while (vp < te) {
                                                val vId = readElementId(data, vp, te) ?: break
                                                val vSz = readVintSize(data, vId.nextPos, te) ?: break
                                                val vs = vSz.nextPos
                                                val ve = if (vSz.value < 0L) te else min(te, vs + vSz.value.toInt())
                                                when (vId.value) {
                                                    ID_PIXEL_WIDTH -> tWidth = readUInt(data, vs, ve).toInt()
                                                    ID_PIXEL_HEIGHT -> tHeight = readUInt(data, vs, ve).toInt()
                                                    ID_ALPHA_MODE -> tAlpha = readUInt(data, vs, ve)
                                                    ID_COLOUR -> {
                                                        var cp = vs
                                                        while (cp < ve) {
                                                            val cId = readElementId(data, cp, ve) ?: break
                                                            val cSz = readVintSize(data, cId.nextPos, ve) ?: break
                                                            val cs = cSz.nextPos
                                                            val ce = if (cSz.value < 0L) ve else min(ve, cs + cSz.value.toInt())
                                                            if (cId.value == ID_COLOUR_RANGE) {
                                                                tRange = readUInt(data, cs, ce)
                                                            }
                                                            cp = ce
                                                        }
                                                    }
                                                }
                                                vp = ve
                                            }
                                        }
                                    }
                                    tp = te
                                }

                                if (tType == TRACK_TYPE_VIDEO || (videoTrackNumber < 0L && tCodec.startsWith("V_VP"))) {
                                    videoTrackNumber = tNum
                                    codecId = tCodec
                                    width = tWidth
                                    height = tHeight
                                    alphaMode = tAlpha
                                    colorRange = tRange
                                    if (tDefDur > 0L) defaultDurationNs = tDefDur
                                }
                            }
                            p = sEnd
                        }
                    }

                    ID_CLUSTER -> {
                        var clusterTimecode = 0L
                        var p = elemStart
                        while (p < elemEnd) {
                            val subId = readElementId(data, p, elemEnd) ?: break
                            val subSz = readVintSize(data, subId.nextPos, elemEnd) ?: break
                            val sStart = subSz.nextPos
                            val sEnd = if (subSz.value < 0L) elemEnd else min(elemEnd, sStart + subSz.value.toInt())

                            when (subId.value) {
                                ID_TIMECODE -> {
                                    clusterTimecode = readUInt(data, sStart, sEnd)
                                }

                                ID_SIMPLE_BLOCK -> {
                                    parseBlockPayload(
                                        data = data,
                                        start = sStart,
                                        end = sEnd,
                                        expectedTrackNumber = videoTrackNumber,
                                        clusterTimecode = clusterTimecode,
                                        timecodeScaleNs = timecodeScaleNs,
                                        durationTicks = -1L,
                                        defaultDurationMs = (defaultDurationNs / 1_000_000L).coerceIn(16L, 250L),
                                        alphaData = null,
                                    )?.let { frames.add(it) }
                                }

                                ID_BLOCK_GROUP -> {
                                    var blockStart = -1
                                    var blockEnd = -1
                                    var blockDurationTicks = -1L
                                    var alphaBytes: ByteArray? = null

                                    var gp = sStart
                                    while (gp < sEnd) {
                                        val gId = readElementId(data, gp, sEnd) ?: break
                                        val gSz = readVintSize(data, gId.nextPos, sEnd) ?: break
                                        val gs = gSz.nextPos
                                        val ge = if (gSz.value < 0L) sEnd else min(sEnd, gs + gSz.value.toInt())
                                        when (gId.value) {
                                            ID_BLOCK -> {
                                                blockStart = gs
                                                blockEnd = ge
                                            }
                                            ID_BLOCK_DURATION -> {
                                                blockDurationTicks = readUInt(data, gs, ge)
                                            }
                                            ID_BLOCK_ADDITIONS -> {
                                                var ap = gs
                                                while (ap < ge) {
                                                    val aId = readElementId(data, ap, ge) ?: break
                                                    val aSz = readVintSize(data, aId.nextPos, ge) ?: break
                                                    val asStart = aSz.nextPos
                                                    val asEnd = if (aSz.value < 0L) ge else min(ge, asStart + aSz.value.toInt())
                                                    if (aId.value == ID_BLOCK_MORE) {
                                                        var addId = 1L
                                                        var candidateBytes: ByteArray? = null
                                                        var mp = asStart
                                                        while (mp < asEnd) {
                                                            val mId = readElementId(data, mp, asEnd) ?: break
                                                            val mSz = readVintSize(data, mId.nextPos, asEnd) ?: break
                                                            val ms = mSz.nextPos
                                                            val me = if (mSz.value < 0L) asEnd else min(asEnd, ms + mSz.value.toInt())
                                                            when (mId.value) {
                                                                ID_BLOCK_ADD_ID -> addId = readUInt(data, ms, me)
                                                                ID_BLOCK_ADDITIONAL -> {
                                                                    if (me > ms) {
                                                                        candidateBytes = data.copyOfRange(ms, me)
                                                                    }
                                                                }
                                                            }
                                                            mp = me
                                                        }
                                                        if (addId == 1L && candidateBytes != null) {
                                                            alphaBytes = candidateBytes
                                                        }
                                                    }
                                                    ap = asEnd
                                                }
                                            }
                                        }
                                        gp = ge
                                    }

                                    if (blockStart in 0 until blockEnd) {
                                        parseBlockPayload(
                                            data = data,
                                            start = blockStart,
                                            end = blockEnd,
                                            expectedTrackNumber = videoTrackNumber,
                                            clusterTimecode = clusterTimecode,
                                            timecodeScaleNs = timecodeScaleNs,
                                            durationTicks = blockDurationTicks,
                                            defaultDurationMs = (defaultDurationNs / 1_000_000L).coerceIn(16L, 250L),
                                            alphaData = alphaBytes,
                                        )?.let { frames.add(it) }
                                    }
                                }
                            }
                            p = sEnd
                        }
                    }
                }
                pos = elemEnd
            }
        }

        var pos = 0
        while (pos < data.size) {
            val idRes = readElementId(data, pos, data.size) ?: break
            val sizeRes = readVintSize(data, idRes.nextPos, data.size) ?: break
            val elemStart = sizeRes.nextPos
            val elemEnd = if (sizeRes.value < 0L) data.size else min(data.size, elemStart + sizeRes.value.toInt())
            if (idRes.value == ID_SEGMENT) {
                parseSegment(elemStart, elemEnd)
                break
            } else if (idRes.value != ID_EBML && pos == 0) {
                return null
            }
            pos = elemEnd
        }

        val mimeType = when (codecId) {
            "V_VP9" -> MediaFormat.MIMETYPE_VIDEO_VP9
            "V_VP8" -> MediaFormat.MIMETYPE_VIDEO_VP8
            else -> return null
        }

        if (frames.isEmpty()) return null
        val defaultFrameMs = (defaultDurationNs / 1_000_000L).coerceIn(16L, 250L)

        // Fill accurate per-frame durations from adjacent timestamps when BlockDuration was absent
        val normalizedFrames = frames.mapIndexed { idx, frame ->
            val nextTs = frames.getOrNull(idx + 1)?.timestampMs
            val computedDur = if (frame.durationMs > 0L) {
                frame.durationMs
            } else if (nextTs != null && nextTs > frame.timestampMs) {
                (nextTs - frame.timestampMs).coerceIn(16L, 300L)
            } else {
                defaultFrameMs
            }
            frame.copy(durationMs = computedDur)
        }

        val hasAlpha = alphaMode == 1L || normalizedFrames.any { it.alphaData != null }

        return ParsedWebmVideo(
            mimeType = mimeType,
            width = width.takeIf { it > 0 } ?: 512,
            height = height.takeIf { it > 0 } ?: 512,
            hasAlpha = hasAlpha,
            isLimitedColorRange = colorRange == 1L,
            defaultFrameDurationMs = defaultFrameMs,
            frames = normalizedFrames,
        )
    }

    private fun parseBlockPayload(
        data: ByteArray,
        start: Int,
        end: Int,
        expectedTrackNumber: Long,
        clusterTimecode: Long,
        timecodeScaleNs: Long,
        durationTicks: Long,
        defaultDurationMs: Long,
        alphaData: ByteArray?,
    ): WebmFramePacket? {
        if (end - start < 4) return null
        val trackVint = readVintSize(data, start, end) ?: return null
        val trackNum = trackVint.value
        if (expectedTrackNumber > 0L && trackNum != expectedTrackNumber) return null

        val headerPos = trackVint.nextPos
        if (headerPos + 3 > end) return null
        val relTime = ((data[headerPos].toInt() shl 8) or (data[headerPos + 1].toInt() and 0xFF)).toShort().toLong()
        val flags = data[headerPos + 2].toInt() and 0xFF
        val lacing = (flags shr 1) and 0x03
        if (lacing != 0) return null // WebM video frames are unlaced
        val payloadStart = headerPos + 3
        if (payloadStart >= end) return null
        val colorBytes = data.copyOfRange(payloadStart, end)

        val absTicks = (clusterTimecode + relTime).coerceAtLeast(0L)
        val isKeyFrame = (flags and 0x80) != 0 || (alphaData != null && absTicks == 0L)
        val tsMs = (absTicks * timecodeScaleNs) / 1_000_000L
        val durMs = if (durationTicks > 0L) {
            ((durationTicks * timecodeScaleNs) / 1_000_000L).coerceIn(16L, 500L)
        } else {
            -1L
        }

        return WebmFramePacket(
            timestampMs = tsMs,
            durationMs = durMs,
            isKeyFrame = isKeyFrame,
            colorData = colorBytes,
            alphaData = alphaData,
        )
    }

    private data class VintResult(val value: Long, val nextPos: Int)

    private fun readElementId(data: ByteArray, pos: Int, limit: Int): VintResult? {
        if (pos >= limit) return null
        val first = data[pos].toInt() and 0xFF
        if (first == 0) return null
        var mask = 0x80
        var length = 1
        while (length <= 4 && (first and mask) == 0) {
            mask = mask shr 1
            length += 1
        }
        if (length > 4 || pos + length > limit) return null
        var value = 0L
        for (i in 0 until length) {
            value = (value shl 8) or (data[pos + i].toInt() and 0xFF).toLong()
        }
        return VintResult(value, pos + length)
    }

    private fun readVintSize(data: ByteArray, pos: Int, limit: Int): VintResult? {
        if (pos >= limit) return null
        val first = data[pos].toInt() and 0xFF
        if (first == 0) return null
        var mask = 0x80
        var length = 1
        while (length <= 8 && (first and mask) == 0) {
            mask = mask shr 1
            length += 1
        }
        if (length > 8 || pos + length > limit) return null
        var value = (first and (mask - 1)).toLong()
        for (i in 1 until length) {
            value = (value shl 8) or (data[pos + i].toInt() and 0xFF).toLong()
        }
        val allOnes = (1L shl (7 * length)) - 1L
        if (value == allOnes) {
            value = -1L
        }
        return VintResult(value, pos + length)
    }

    private fun readUInt(data: ByteArray, start: Int, end: Int): Long {
        var result = 0L
        for (i in start until end) {
            result = (result shl 8) or (data[i].toInt() and 0xFF).toLong()
        }
        return result
    }
}

/**
 * Decodes WebM VP8/VP9 stickers containing a Matroska `BlockAdditional` alpha channel using
 * dual Android [MediaCodec] instances (preferring software decoders for predictable YUV420 output
 * and zero hardware instance-count contention), compositing YUV + Alpha Y into true `ARGB_8888`.
 */
internal object WebmAlphaDecoder {

    /**
     * Decodes only the first transparent frame of a WebM sticker into an `ARGB_8888` [Bitmap].
     * Returns null if the file has no alpha channel or cannot be decoded.
     */
    suspend fun decodeFirstFrame(
        filePath: String,
        maxSidePx: Int = 256,
    ): Bitmap? = withContext(Dispatchers.Default) {
        val file = File(filePath)
        if (!file.isFile || file.length() < 16L) return@withContext null
        val parsed = WebmEbmlParser.parse(file.readBytes()) ?: return@withContext null
        if (!parsed.hasAlpha || parsed.frames.isEmpty()) return@withContext null

        val session = DualCodecSession.open(parsed, maxSidePx) ?: return@withContext null
        try {
            val outBitmap = Bitmap.createBitmap(session.outWidth, session.outHeight, Bitmap.Config.ARGB_8888)
            val pixelBuffer = IntArray(session.outWidth * session.outHeight)
            for (i in 0 until min(parsed.frames.size, 8)) {
                val frame = parsed.frames[i]
                if (session.decodeFrameInto(frame, pixelBuffer, outBitmap)) {
                    return@withContext outBitmap
                }
            }
            // Flush once if decoder buffered initial frame
            if (session.flushOneFrameInto(pixelBuffer, outBitmap)) {
                return@withContext outBitmap
            }
            outBitmap.recycle()
            null
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            null
        } finally {
            session.close()
        }
    }

    /**
     * Streams decoded transparent `ARGB_8888` frames in a continuous loop using a double-buffered
     * bitmap pair (constant < 1 MB memory footprint) until the calling coroutine is cancelled.
     */
    suspend fun playLooped(
        filePath: String,
        maxSidePx: Int = 320,
        onFrameReady: (bitmap: Bitmap) -> Unit,
    ) = withContext(Dispatchers.Default) {
        val file = File(filePath)
        if (!file.isFile || file.length() < 16L) return@withContext
        val parsed = WebmEbmlParser.parse(file.readBytes()) ?: return@withContext
        if (!parsed.hasAlpha || parsed.frames.isEmpty()) return@withContext

        val session = DualCodecSession.open(parsed, maxSidePx) ?: return@withContext
        val buffers = arrayOf(
            Bitmap.createBitmap(session.outWidth, session.outHeight, Bitmap.Config.ARGB_8888),
            Bitmap.createBitmap(session.outWidth, session.outHeight, Bitmap.Config.ARGB_8888),
        )
        val pixelScratch = IntArray(session.outWidth * session.outHeight)
        var bufferIdx = 0

        try {
            while (currentCoroutineContext().isActive) {
                var producedAny = false
                for (i in parsed.frames.indices) {
                    if (!currentCoroutineContext().isActive) break
                    val frameStartNs = System.nanoTime()
                    val frame = parsed.frames[i]
                    val targetBitmap = buffers[bufferIdx]
                    val decoded = session.decodeFrameInto(frame, pixelScratch, targetBitmap)
                    if (decoded) {
                        producedAny = true
                        onFrameReady(targetBitmap)
                        bufferIdx = 1 - bufferIdx
                        val elapsedMs = (System.nanoTime() - frameStartNs) / 1_000_000L
                        val waitMs = (frame.durationMs - elapsedMs).coerceAtLeast(1L)
                        delay(waitMs)
                    }
                }
                if (!producedAny) {
                    val targetBitmap = buffers[bufferIdx]
                    if (session.flushOneFrameInto(pixelScratch, targetBitmap)) {
                        onFrameReady(targetBitmap)
                        delay(parsed.defaultFrameDurationMs)
                    } else {
                        break
                    }
                }
                session.resetForLoop()
            }
        } finally {
            session.close()
        }
    }

    private class DualCodecSession private constructor(
        private val colorCodec: MediaCodec,
        private val alphaCodec: MediaCodec,
        private val trackWidth: Int,
        private val trackHeight: Int,
        val outWidth: Int,
        val outHeight: Int,
        private val isLimitedColorRange: Boolean,
    ) {
        private var alphaStudioRangeDetected: Boolean? = null
        private val colorInfo = MediaCodec.BufferInfo()
        private val alphaInfo = MediaCodec.BufferInfo()

        fun resetForLoop() {
            runCatching { colorCodec.flush() }
            runCatching { alphaCodec.flush() }
        }

        fun decodeFrameInto(
            frame: WebmFramePacket,
            pixelScratch: IntArray,
            outBitmap: Bitmap,
        ): Boolean {
            val ptsUs = frame.timestampMs * 1000L
            queueInput(colorCodec, frame.colorData, ptsUs, frame.isKeyFrame)
            val alphaBytes = frame.alphaData
            if (alphaBytes != null) {
                queueInput(alphaCodec, alphaBytes, ptsUs, frame.isKeyFrame)
            }

            val colorOutIdx = dequeueOutputIndex(colorCodec, colorInfo)
            if (colorOutIdx < 0) {
                if (alphaBytes != null) {
                    val strayAlphaIdx = dequeueOutputIndex(alphaCodec, alphaInfo, timeoutUs = 2_000L)
                    if (strayAlphaIdx >= 0) alphaCodec.releaseOutputBuffer(strayAlphaIdx, false)
                }
                return false
            }

            val alphaOutIdx = if (alphaBytes != null) {
                dequeueOutputIndex(alphaCodec, alphaInfo, timeoutUs = 15_000L)
            } else {
                -1
            }

            return try {
                val colorImage = colorCodec.getOutputImage(colorOutIdx) ?: return false
                val alphaImage = if (alphaOutIdx >= 0) alphaCodec.getOutputImage(alphaOutIdx) else null
                try {
                    compositeYuvAndAlpha(
                        colorImage = colorImage,
                        alphaImage = alphaImage,
                        pixelScratch = pixelScratch,
                    )
                    outBitmap.setPixels(pixelScratch, 0, outWidth, 0, 0, outWidth, outHeight)
                    true
                } finally {
                    runCatching { colorImage.close() }
                    runCatching { alphaImage?.close() }
                }
            } finally {
                colorCodec.releaseOutputBuffer(colorOutIdx, false)
                if (alphaOutIdx >= 0) {
                    alphaCodec.releaseOutputBuffer(alphaOutIdx, false)
                }
            }
        }

        fun flushOneFrameInto(
            pixelScratch: IntArray,
            outBitmap: Bitmap,
        ): Boolean {
            queueEos(colorCodec)
            queueEos(alphaCodec)
            val colorOutIdx = dequeueOutputIndex(colorCodec, colorInfo, timeoutUs = 30_000L)
            if (colorOutIdx < 0) return false
            val alphaOutIdx = dequeueOutputIndex(alphaCodec, alphaInfo, timeoutUs = 30_000L)
            return try {
                val colorImage = colorCodec.getOutputImage(colorOutIdx) ?: return false
                val alphaImage = if (alphaOutIdx >= 0) alphaCodec.getOutputImage(alphaOutIdx) else null
                try {
                    compositeYuvAndAlpha(colorImage, alphaImage, pixelScratch)
                    outBitmap.setPixels(pixelScratch, 0, outWidth, 0, 0, outWidth, outHeight)
                    true
                } finally {
                    runCatching { colorImage.close() }
                    runCatching { alphaImage?.close() }
                }
            } finally {
                colorCodec.releaseOutputBuffer(colorOutIdx, false)
                if (alphaOutIdx >= 0) alphaCodec.releaseOutputBuffer(alphaOutIdx, false)
            }
        }

        private fun compositeYuvAndAlpha(
            colorImage: Image,
            alphaImage: Image?,
            pixelScratch: IntArray,
        ) {
            val crop = colorImage.cropRect
            val srcLeft = crop.left.coerceAtLeast(0)
            val srcTop = crop.top.coerceAtLeast(0)
            val srcW = min(crop.width().takeIf { it > 0 } ?: colorImage.width, trackWidth).coerceAtLeast(1)
            val srcH = min(crop.height().takeIf { it > 0 } ?: colorImage.height, trackHeight).coerceAtLeast(1)

            val yPlane = colorImage.planes[0]
            val uPlane = colorImage.planes[1]
            val vPlane = colorImage.planes[2]

            val yBuf = yPlane.buffer
            val uBuf = uPlane.buffer
            val vBuf = vPlane.buffer
            val yRowStride = yPlane.rowStride
            val yPixelStride = yPlane.pixelStride
            val uRowStride = uPlane.rowStride
            val uPixelStride = uPlane.pixelStride
            val vRowStride = vPlane.rowStride
            val vPixelStride = vPlane.pixelStride

            val aPlane = alphaImage?.planes?.getOrNull(0)
            val aBuf = aPlane?.buffer
            val aRowStride = aPlane?.rowStride ?: 0
            val aPixelStride = aPlane?.pixelStride ?: 1
            val aCrop = alphaImage?.cropRect
            val aLeft = aCrop?.left?.coerceAtLeast(0) ?: 0
            val aTop = aCrop?.top?.coerceAtLeast(0) ?: 0

            // Detect whether alpha plane uses limited/studio range (16..235) vs full range (0..255)
            val normalizeStudioAlpha = if (aBuf != null) {
                alphaStudioRangeDetected ?: run {
                    var minA = 255
                    var maxA = 0
                    val stepY = max(1, srcH / 24)
                    val stepX = max(1, srcW / 24)
                    var sy = 0
                    while (sy < srcH) {
                        val rowOff = (aTop + sy) * aRowStride
                        var sx = 0
                        while (sx < srcW) {
                            val idx = rowOff + (aLeft + sx) * aPixelStride
                            if (idx in 0 until aBuf.limit()) {
                                val v = aBuf.get(idx).toInt() and 0xFF
                                if (v < minA) minA = v
                                if (v > maxA) maxA = v
                            }
                            sx += stepX
                        }
                        sy += stepY
                    }
                    val looksLimited = isLimitedColorRange || (minA in 14..20 && maxA in 230..240)
                    alphaStudioRangeDetected = looksLimited
                    looksLimited
                }
            } else {
                false
            }

            var dstIdx = 0
            for (dy in 0 until outHeight) {
                val sy = (dy * srcH) / outHeight
                val yRowOff = (srcTop + sy) * yRowStride
                val uvRow = (srcTop + sy) shr 1
                val uRowOff = uvRow * uRowStride
                val vRowOff = uvRow * vRowStride
                val aRowOff = (aTop + sy) * aRowStride

                for (dx in 0 until outWidth) {
                    val sx = (dx * srcW) / outWidth

                    var alpha = 255
                    if (aBuf != null) {
                        val aIdx = aRowOff + (aLeft + sx) * aPixelStride
                        if (aIdx in 0 until aBuf.limit()) {
                            val rawA = aBuf.get(aIdx).toInt() and 0xFF
                            alpha = if (normalizeStudioAlpha) {
                                (((rawA - 16) * 255) / 219).coerceIn(0, 255)
                            } else {
                                rawA
                            }
                        }
                    }

                    // Zero RGB completely when fully transparent to eliminate dark halo artifacts
                    if (alpha <= 2) {
                        pixelScratch[dstIdx++] = 0
                        continue
                    }

                    val yIdx = yRowOff + (srcLeft + sx) * yPixelStride
                    val uvCol = (srcLeft + sx) shr 1
                    val uIdx = uRowOff + uvCol * uPixelStride
                    val vIdx = vRowOff + uvCol * vPixelStride

                    val yRaw = if (yIdx in 0 until yBuf.limit()) yBuf.get(yIdx).toInt() and 0xFF else 16
                    val uRaw = if (uIdx in 0 until uBuf.limit()) uBuf.get(uIdx).toInt() and 0xFF else 128
                    val vRaw = if (vIdx in 0 until vBuf.limit()) vBuf.get(vIdx).toInt() and 0xFF else 128

                    val c = (yRaw - 16).coerceAtLeast(0)
                    val d = uRaw - 128
                    val e = vRaw - 128

                    val r = ((298 * c + 409 * e + 128) shr 8).coerceIn(0, 255)
                    val g = ((298 * c - 100 * d - 208 * e + 128) shr 8).coerceIn(0, 255)
                    val b = ((298 * c + 516 * d + 128) shr 8).coerceIn(0, 255)

                    pixelScratch[dstIdx++] = (alpha shl 24) or (r shl 16) or (g shl 8) or b
                }
            }
        }

        private fun queueInput(
            codec: MediaCodec,
            bytes: ByteArray,
            ptsUs: Long,
            isKeyFrame: Boolean,
        ) {
            val inIdx = codec.dequeueInputBuffer(10_000L)
            if (inIdx < 0) return
            val inBuf = codec.getInputBuffer(inIdx) ?: return
            inBuf.clear()
            if (bytes.size <= inBuf.capacity()) {
                inBuf.put(bytes)
                val flags = if (isKeyFrame) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                codec.queueInputBuffer(inIdx, 0, bytes.size, ptsUs, flags)
            } else {
                codec.queueInputBuffer(inIdx, 0, 0, ptsUs, 0)
            }
        }

        private fun queueEos(codec: MediaCodec) {
            val inIdx = codec.dequeueInputBuffer(10_000L)
            if (inIdx >= 0) {
                codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            }
        }

        private fun dequeueOutputIndex(
            codec: MediaCodec,
            info: MediaCodec.BufferInfo,
            timeoutUs: Long = 10_000L,
        ): Int {
            repeat(4) {
                val idx = codec.dequeueOutputBuffer(info, timeoutUs)
                when {
                    idx >= 0 -> return idx
                    idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> Unit
                    else -> return -1
                }
            }
            return -1
        }

        fun close() {
            runCatching { colorCodec.stop() }
            runCatching { colorCodec.release() }
            runCatching { alphaCodec.stop() }
            runCatching { alphaCodec.release() }
        }

        companion object {
            fun open(parsed: ParsedWebmVideo, maxSidePx: Int): DualCodecSession? {
                val scale = min(1f, maxSidePx.toFloat() / max(parsed.width, parsed.height).coerceAtLeast(1).toFloat())
                val outW = (parsed.width * scale).roundToInt().coerceAtLeast(16)
                val outH = (parsed.height * scale).roundToInt().coerceAtLeast(16)

                var colorCodec: MediaCodec? = null
                var alphaCodec: MediaCodec? = null
                return try {
                    colorCodec = createAndStartDecoder(parsed.mimeType, parsed.width, parsed.height)
                    alphaCodec = createAndStartDecoder(parsed.mimeType, parsed.width, parsed.height)
                    DualCodecSession(
                        colorCodec = colorCodec,
                        alphaCodec = alphaCodec,
                        trackWidth = parsed.width,
                        trackHeight = parsed.height,
                        outWidth = outW,
                        outHeight = outH,
                        isLimitedColorRange = parsed.isLimitedColorRange,
                    )
                } catch (_: Throwable) {
                    runCatching { colorCodec?.stop() }
                    runCatching { colorCodec?.release() }
                    runCatching { alphaCodec?.stop() }
                    runCatching { alphaCodec?.release() }
                    null
                }
            }

            private fun createAndStartDecoder(mimeType: String, width: Int, height: Int): MediaCodec {
                val preferredName = findPreferredSoftwareDecoderName(mimeType)
                val codec = if (preferredName != null) {
                    runCatching { MediaCodec.createByCodecName(preferredName) }
                        .getOrElse { MediaCodec.createDecoderByType(mimeType) }
                } else {
                    MediaCodec.createDecoderByType(mimeType)
                }
                val format = MediaFormat.createVideoFormat(mimeType, width, height).apply {
                    setInteger(
                        MediaFormat.KEY_COLOR_FORMAT,
                        android.media.MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible,
                    )
                }
                codec.configure(format, null, null, 0)
                codec.start()
                return codec
            }

            private fun findPreferredSoftwareDecoderName(mimeType: String): String? {
                return runCatching {
                    val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
                    list.codecInfos.firstOrNull { info ->
                        if (info.isEncoder) return@firstOrNull false
                        val supportsMime = info.supportedTypes.any { it.equals(mimeType, ignoreCase = true) }
                        if (!supportsMime) return@firstOrNull false
                        val isSw = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                            info.isSoftwareOnly
                        } else {
                            val name = info.name.lowercase()
                            name.startsWith("omx.google.") || name.startsWith("c2.android.")
                        }
                        isSw
                    }?.name
                }.getOrNull()
            }
        }
    }
}

/**
 * Transparent looping animation surface for WebM VP8/VP9 stickers with Matroska alpha channel.
 * Draws decoded `ARGB_8888` frames directly on Compose [Canvas] with full alpha transparency
 * (zero black box background).
 */
@Composable
internal fun WebmAlphaAnimatedView(
    filePath: String,
    maxSidePx: Int = 320,
    onFirstFrameRendered: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    var currentImageBitmap by remember(filePath) {
        mutableStateOf(WebmStickerCache.peekFrame(filePath)?.asImageBitmap())
    }
    var frameVersion by remember(filePath) { mutableIntStateOf(0) }
    var reportedFirstFrame by remember(filePath) { mutableStateOf(false) }

    LaunchedEffect(filePath, maxSidePx) {
        WebmAlphaDecoder.playLooped(
            filePath = filePath,
            maxSidePx = maxSidePx,
            onFrameReady = { bmp ->
                currentImageBitmap = bmp.asImageBitmap()
                frameVersion += 1
                if (!reportedFirstFrame) {
                    reportedFirstFrame = true
                    onFirstFrameRendered()
                }
            },
        )
    }

    val imageBmp = currentImageBitmap
    if (imageBmp != null) {
        // Read frameVersion inside Canvas draw scope so double-buffered pixel updates redraw every frame
        Canvas(modifier = modifier) {
            @Suppress("UNUSED_EXPRESSION")
            frameVersion
            val bw = imageBmp.width.toFloat().coerceAtLeast(1f)
            val bh = imageBmp.height.toFloat().coerceAtLeast(1f)
            val scale = min(size.width / bw, size.height / bh)
            val drawW = (bw * scale).roundToInt().coerceAtLeast(1)
            val drawH = (bh * scale).roundToInt().coerceAtLeast(1)
            val offsetX = ((size.width - drawW) / 2f).roundToInt()
            val offsetY = ((size.height - drawH) / 2f).roundToInt()
            drawImage(
                image = imageBmp,
                dstOffset = IntOffset(offsetX, offsetY),
                dstSize = IntSize(drawW, drawH),
            )
        }
    } else {
        Box(modifier = modifier)
    }
}
