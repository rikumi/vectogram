package com.vectogram.feature.chat

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

class WebmEbmlParserTest {

    @Test
    fun parsesVp9WebmWithAlphaModeAndBlockAdditionalFrames() {
        val colorFrame0 = byteArrayOf(0x82.toByte(), 0x49, 0x83.toByte(), 0x42, 0x01)
        val alphaFrame0 = byteArrayOf(0x82.toByte(), 0x49, 0x83.toByte(), 0x42, 0xAA.toByte())
        val colorFrame1 = byteArrayOf(0x86.toByte(), 0x11, 0x22, 0x33)
        val alphaFrame1 = byteArrayOf(0x86.toByte(), 0x77, 0x88.toByte(), 0x99.toByte())

        val webmBytes = buildSyntheticWebm(
            codecId = "V_VP9",
            width = 512,
            height = 384,
            alphaMode = 1,
            blockGroups = listOf(
                Triple(0, colorFrame0, alphaFrame0),
                Triple(33, colorFrame1, alphaFrame1),
            ),
        )

        val parsed = WebmEbmlParser.parse(webmBytes)
        assertNotNull(parsed)
        parsed!!
        assertEquals("video/x-vnd.on2.vp9", parsed.mimeType)
        assertEquals(512, parsed.width)
        assertEquals(384, parsed.height)
        assertTrue(parsed.hasAlpha)
        assertEquals(2, parsed.frames.size)

        assertEquals(0L, parsed.frames[0].timestampMs)
        assertEquals(33L, parsed.frames[0].durationMs)
        assertArrayEquals(colorFrame0, parsed.frames[0].colorData)
        assertArrayEquals(alphaFrame0, parsed.frames[0].alphaData)

        assertEquals(33L, parsed.frames[1].timestampMs)
        assertArrayEquals(colorFrame1, parsed.frames[1].colorData)
        assertArrayEquals(alphaFrame1, parsed.frames[1].alphaData)
    }

    @Test
    fun parsesOpaqueSimpleBlockWebmWithoutAlpha() {
        val frame0 = byteArrayOf(0x82.toByte(), 0x01, 0x02, 0x03)
        val webmBytes = buildSyntheticWebm(
            codecId = "V_VP8",
            width = 320,
            height = 240,
            alphaMode = null,
            simpleBlocks = listOf(0 to frame0),
        )

        val parsed = WebmEbmlParser.parse(webmBytes)
        assertNotNull(parsed)
        parsed!!
        assertEquals("video/x-vnd.on2.vp8", parsed.mimeType)
        assertEquals(320, parsed.width)
        assertEquals(240, parsed.height)
        assertFalse(parsed.hasAlpha)
        assertEquals(1, parsed.frames.size)
        assertArrayEquals(frame0, parsed.frames[0].colorData)
        assertNull(parsed.frames[0].alphaData)
    }

    @Test
    fun returnsNullOnMalformedOrEmptyData() {
        assertNull(WebmEbmlParser.parse(ByteArray(0)))
        assertNull(WebmEbmlParser.parse("not a webm file".toByteArray()))
    }

    // --- Minimal EBML writer helpers for synthetic test fixtures ---

    private fun buildSyntheticWebm(
        codecId: String,
        width: Int,
        height: Int,
        alphaMode: Int? = null,
        blockGroups: List<Triple<Int, ByteArray, ByteArray?>> = emptyList(),
        simpleBlocks: List<Pair<Int, ByteArray>> = emptyList(),
    ): ByteArray {
        val ebml = elem(0x1A45DFA3L, elem(0x4282L, "webm".toByteArray()))
        val info = elem(0x1549A966L, elem(0x2AD7B1L, uintBytes(1_000_000L)))

        val videoChildren = ByteArrayOutputStream().apply {
            write(elem(0xB0L, uintBytes(width.toLong())))
            write(elem(0xBAL, uintBytes(height.toLong())))
            if (alphaMode != null) {
                write(elem(0x53C0L, uintBytes(alphaMode.toLong())))
            }
        }.toByteArray()

        val trackEntry = elem(
            0xAEL,
            concat(
                elem(0xD7L, uintBytes(1L)),
                elem(0x83L, uintBytes(1L)),
                elem(0x86L, codecId.toByteArray(Charsets.US_ASCII)),
                elem(0xE0L, videoChildren),
            ),
        )
        val tracks = elem(0x1654AE6BL, trackEntry)

        val clusterBody = ByteArrayOutputStream().apply {
            write(elem(0xE7L, uintBytes(0L)))
            for ((relTs, color, alpha) in blockGroups) {
                val blockBytes = buildBlockHeaderAndData(trackNum = 1, relTime = relTs, flags = 0x00, payload = color)
                val groupChildren = ByteArrayOutputStream().apply {
                    write(elem(0xA1L, blockBytes))
                    if (alpha != null) {
                        val blockMore = elem(
                            0xA6L,
                            concat(
                                elem(0xEEL, uintBytes(1L)),
                                elem(0xA5L, alpha),
                            ),
                        )
                        write(elem(0x75A1L, blockMore))
                    }
                }.toByteArray()
                write(elem(0xA0L, groupChildren))
            }
            for ((relTs, payload) in simpleBlocks) {
                val sb = buildBlockHeaderAndData(trackNum = 1, relTime = relTs, flags = 0x80, payload = payload)
                write(elem(0xA3L, sb))
            }
        }.toByteArray()
        val cluster = elem(0x1F43B675L, clusterBody)

        val segment = elem(0x18538067L, concat(info, tracks, cluster))
        return concat(ebml, segment)
    }

    private fun buildBlockHeaderAndData(
        trackNum: Int,
        relTime: Int,
        flags: Int,
        payload: ByteArray,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(0x80 or trackNum) // 1-byte VINT track number
        out.write((relTime shr 8) and 0xFF)
        out.write(relTime and 0xFF)
        out.write(flags and 0xFF)
        out.write(payload)
        return out.toByteArray()
    }

    private fun elem(id: Long, payload: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(idBytes(id))
        out.write(vintSizeBytes(payload.size))
        out.write(payload)
        return out.toByteArray()
    }

    private fun idBytes(id: Long): ByteArray {
        val bytes = mutableListOf<Byte>()
        var v = id
        while (v > 0L) {
            bytes.add(0, (v and 0xFF).toByte())
            v = v shr 8
        }
        return bytes.toByteArray()
    }

    private fun vintSizeBytes(size: Int): ByteArray {
        return when {
            size < 0x7F -> byteArrayOf((0x80 or size).toByte())
            size < 0x3FFF -> byteArrayOf(
                (0x40 or (size shr 8)).toByte(),
                (size and 0xFF).toByte(),
            )
            else -> byteArrayOf(
                (0x20 or (size shr 16)).toByte(),
                ((size shr 8) and 0xFF).toByte(),
                (size and 0xFF).toByte(),
            )
        }
    }

    private fun uintBytes(value: Long): ByteArray {
        if (value == 0L) return byteArrayOf(0)
        val bytes = mutableListOf<Byte>()
        var v = value
        while (v > 0L) {
            bytes.add(0, (v and 0xFF).toByte())
            v = v shr 8
        }
        return bytes.toByteArray()
    }

    private fun concat(vararg chunks: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        chunks.forEach { out.write(it) }
        return out.toByteArray()
    }
}
