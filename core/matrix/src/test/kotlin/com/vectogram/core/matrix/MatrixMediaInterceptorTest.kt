package com.vectogram.core.matrix

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class MatrixMediaInterceptorTest {

    private lateinit var server: MockWebServer

    private val samplePngBytes = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x01, 0x02,
    )

    private val sampleJpegBytes = byteArrayOf(
        0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0x00, 0x10,
    )

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun retries429WithRetryAfterAndAttachesBearerAuth() {
        val sleeps = mutableListOf<Long>()
        server.enqueue(
            MockResponse()
                .setResponseCode(429)
                .addHeader("Retry-After", "1")
                .setBody("""{"errcode":"M_LIMIT_EXCEEDED"}"""),
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "image/jpeg")
                .setBody(Buffer().write(sampleJpegBytes)),
        )

        val client = OkHttpClient.Builder()
            .addInterceptor(
                MatrixMediaInterceptor(
                    accessTokenProvider = { "tok_abc" },
                    sleepFn = { sleeps.add(it) },
                ),
            )
            .build()

        val url = server.url("/_matrix/client/v1/media/thumbnail/matrix.org/media123?width=128&height=128&method=scale")
        client.newCall(Request.Builder().url(url).build()).execute().use { response ->
            assertEquals(200, response.code)
            assertArrayEquals(sampleJpegBytes, response.body?.bytes())
        }

        assertEquals(listOf(1000L), sleeps)
        val firstReq = server.takeRequest()
        val secondReq = server.takeRequest()
        assertEquals("Bearer tok_abc", firstReq.getHeader("Authorization"))
        assertEquals("Bearer tok_abc", secondReq.getHeader("Authorization"))
        assertEquals(firstReq.path, secondReq.path)
    }

    @Test
    fun fallsBackFromThumbnail404ToAuthenticatedDownload() {
        server.enqueue(MockResponse().setResponseCode(404).setBody("""{"errcode":"M_NOT_FOUND"}"""))
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "image/png")
                .setBody(Buffer().write(samplePngBytes)),
        )

        val client = OkHttpClient.Builder()
            .addInterceptor(
                MatrixMediaInterceptor(
                    accessTokenProvider = { "tok_xyz" },
                    sleepFn = {},
                ),
            )
            .build()

        val url = server.url("/_matrix/client/v1/media/thumbnail/example.org/avatar_1?width=128&height=128&method=scale")
        client.newCall(Request.Builder().url(url).build()).execute().use { response ->
            assertEquals(200, response.code)
            assertArrayEquals(samplePngBytes, response.body?.bytes())
        }

        val req1 = server.takeRequest()
        val req2 = server.takeRequest()
        assertTrue(req1.path!!.startsWith("/_matrix/client/v1/media/thumbnail/example.org/avatar_1"))
        assertEquals("/_matrix/client/v1/media/download/example.org/avatar_1", req2.path)
        assertEquals("Bearer tok_xyz", req2.getHeader("Authorization"))
    }

    @Test
    fun fallsBackToLegacyV3EndpointWhenAuthenticatedEndpointsFail() {
        // auth thumbnail -> 404, auth download -> 404, v3 thumbnail -> 200
        server.enqueue(MockResponse().setResponseCode(404))
        server.enqueue(MockResponse().setResponseCode(404))
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "image/jpeg")
                .setBody(Buffer().write(sampleJpegBytes)),
        )

        val client = OkHttpClient.Builder()
            .addInterceptor(
                MatrixMediaInterceptor(
                    accessTokenProvider = { "tok_v3" },
                    sleepFn = {},
                ),
            )
            .build()

        val url = server.url("/_matrix/client/v1/media/thumbnail/old.server/m99?width=128&height=128&method=scale")
        client.newCall(Request.Builder().url(url).build()).execute().use { response ->
            assertEquals(200, response.code)
            assertArrayEquals(sampleJpegBytes, response.body?.bytes())
        }

        server.takeRequest()
        server.takeRequest()
        val req3 = server.takeRequest()
        assertEquals("/_matrix/media/v3/thumbnail/old.server/m99?width=128&height=128&method=scale", req3.path)
    }

    @Test
    fun usesSdkFallbackWhenAllHttpEndpointsFailOrReturnJson() {
        // auth thumb 200 JSON error, auth download 502, v3 thumb 404, v3 download 404
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "application/json")
                .setBody("""{"errcode":"M_UNKNOWN"}"""),
        )
        server.enqueue(MockResponse().setResponseCode(502))
        server.enqueue(MockResponse().setResponseCode(404))
        server.enqueue(MockResponse().setResponseCode(404))

        var capturedMxc: String? = null
        var capturedWidth: Int? = null
        var capturedHeight: Int? = null

        val client = OkHttpClient.Builder()
            .addInterceptor(
                MatrixMediaInterceptor(
                    accessTokenProvider = { "tok_sdk" },
                    sdkFallback = { mxc, w, h ->
                        capturedMxc = mxc
                        capturedWidth = w
                        capturedHeight = h
                        samplePngBytes
                    },
                    sleepFn = {},
                ),
            )
            .build()

        val url = server.url("/_matrix/client/v1/media/thumbnail/remote.example/fed42?width=128&height=128&method=scale")
        client.newCall(Request.Builder().url(url).build()).execute().use { response ->
            assertEquals(200, response.code)
            assertEquals("image/png", response.header("Content-Type"))
            assertArrayEquals(samplePngBytes, response.body?.bytes())
        }

        assertEquals("mxc://remote.example/fed42", capturedMxc)
        assertEquals(128, capturedWidth)
        assertEquals(128, capturedHeight)
    }

    @Test
    fun passesThroughNonMatrixUrlsWithoutBearerToken() {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "image/png")
                .setBody(Buffer().write(samplePngBytes)),
        )

        val client = OkHttpClient.Builder()
            .addInterceptor(
                MatrixMediaInterceptor(
                    accessTokenProvider = { "secret_token" },
                    sleepFn = {},
                ),
            )
            .build()

        val url = server.url("/stickers/pack1/01.png")
        client.newCall(Request.Builder().url(url).build()).execute().use { response ->
            assertEquals(200, response.code)
        }

        val req = server.takeRequest()
        assertNull(req.getHeader("Authorization"))
    }
}
