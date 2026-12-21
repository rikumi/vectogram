package com.vectogram.core.stickers

import com.vectogram.core.model.StickerDiscoveryResult
import com.vectogram.core.model.StickerItem
import com.vectogram.core.model.StickerPackRef
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class TelegramStickerDiscoveryServiceTest {

    private lateinit var webServer: MockWebServer
    private lateinit var apiServer: MockWebServer
    private lateinit var okHttpClient: OkHttpClient

    @Before
    fun setUp() {
        webServer = MockWebServer()
        apiServer = MockWebServer()
        webServer.start()
        apiServer.start()
        okHttpClient = OkHttpClient.Builder().build()
    }

    @After
    fun tearDown() {
        webServer.shutdown()
        apiServer.shutdown()
    }

    @Test
    fun `extractShortName normalizes all supported Telegram link formats and plain short names`() {
        assertEquals("Animals", TelegramStickerDiscoveryService.extractShortName("https://t.me/addstickers/Animals"))
        assertEquals("Animals", TelegramStickerDiscoveryService.extractShortName("http://telegram.me/addstickers/Animals"))
        assertEquals("Animals", TelegramStickerDiscoveryService.extractShortName("https://telegram.dog/addstickers/Animals?ref=1"))
        assertEquals("Animals", TelegramStickerDiscoveryService.extractShortName("tg://addstickers?set=Animals"))
        assertEquals("Animals", TelegramStickerDiscoveryService.extractShortName("tg://addstickers?foo=bar&set=Animals&baz=1"))
        assertEquals("Animals", TelegramStickerDiscoveryService.extractShortName("t.me/addstickers/Animals/"))
        assertEquals("Cute_Cats_2026", TelegramStickerDiscoveryService.extractShortName("Cute_Cats_2026"))

        // Invalid inputs
        assertNull(TelegramStickerDiscoveryService.extractShortName(""))
        assertNull(TelegramStickerDiscoveryService.extractShortName("   "))
        assertNull(TelegramStickerDiscoveryService.extractShortName("https://example.com/addstickers/Animals"))
        assertNull(TelegramStickerDiscoveryService.extractShortName("hello world"))
        assertNull(TelegramStickerDiscoveryService.extractShortName("🙂"))
    }

    @Test
    fun `strategy 2 discovers pack from Telegram web HTML including og tags tgme classes and preview images`() = runTest {
        val html = """
            <!DOCTYPE html>
            <html>
            <head>
                <meta property="og:title" content="Add sticker set Cute &amp; Fluffy Animals on Telegram">
                <meta property="og:description" content="Cute animal stickers">
                <meta property="og:image" content="https://cdn4.telesco.pe/file/cover_og.webp">
            </head>
            <body>
                <img class="tgme_logo" src="https://telegram.org/img/t_logo.png" />
                <div class="tgme_page_photo">
                    <img class="tgme_page_photo_image" src="/media/cover_photo.webp" alt="🐱" />
                </div>
                <div class="tgme_page_title"><span dir="auto">Cute &amp; Fluffy Animals</span></div>
                <div class="tgme_page_description">You can add this sticker set to Telegram.</div>
                <div class="stickers_list">
                    <img class="sticker_thumb" src="https://cdn4.telesco.pe/file/cat_1.webp" data-emoji="🐱" />
                    <div class="sticker_bg" style="background-image:url('https://cdn4.telesco.pe/file/dog_2.webp')" data-emoji="🐶"></div>
                    <img class="sticker_thumb" data-webp="/media/panda_3.webp" alt="🐼" />
                </div>
            </body>
            </html>
        """.trimIndent()

        webServer.enqueue(MockResponse().setResponseCode(200).setBody(html))

        val service = TelegramStickerDiscoveryService(
            okHttpClient = okHttpClient,
            botTokenProvider = { "" },
            telegramWebBaseUrl = webServer.url("").toString().trimEnd('/'),
            telegramApiBaseUrl = apiServer.url("").toString().trimEnd('/'),
        )

        val result = service.discoverPackByNameOrUrl("https://t.me/addstickers/Animals")
        assertTrue(result is StickerDiscoveryResult.Found)
        val found = result as StickerDiscoveryResult.Found
        assertTrue(found.fromTelegramServer)

        val pack = found.pack
        assertEquals("Animals", pack.shortName)
        assertEquals("Cute & Fluffy Animals", pack.title)
        assertEquals("https://t.me/addstickers/Animals", pack.packUrl)
        assertEquals(StickerPackRef.SOURCE_TELEGRAM, pack.source)
        assertTrue(pack.thumbnailUrl!!.endsWith("/media/cover_photo.webp"))

        // Should have extracted cover + 3 sticker images, excluding t_logo.png
        assertEquals(4, pack.stickers.size)
        assertTrue(pack.stickers.none { it.remoteUrl?.contains("t_logo.png") == true })
        assertTrue(pack.stickers.any { it.remoteUrl == "https://cdn4.telesco.pe/file/cat_1.webp" && it.emoji == "🐱" })
        assertTrue(pack.stickers.any { it.remoteUrl == "https://cdn4.telesco.pe/file/dog_2.webp" && it.emoji == "🐶" })
        assertTrue(pack.stickers.any { it.remoteUrl?.endsWith("/media/panda_3.webp") == true && it.emoji == "🐼" })

        val recorded = webServer.takeRequest()
        assertEquals("/addstickers/Animals", recorded.path)
    }

    @Test
    fun `strategy 2 returns NotFound when Telegram web page indicates missing sticker set or 404`() = runTest {
        val missingHtml = """
            <html>
            <head>
                <meta property="og:title" content="Telegram: Add Sticker Set">
                <meta property="og:description" content="Sorry, this sticker set doesn't exist.">
            </head>
            <body>
                <div class="tgme_page_description">Sorry, this sticker set doesn't exist.</div>
            </body>
            </html>
        """.trimIndent()

        webServer.enqueue(MockResponse().setResponseCode(200).setBody(missingHtml))

        val service = TelegramStickerDiscoveryService(
            okHttpClient = okHttpClient,
            botTokenProvider = { "" },
            telegramWebBaseUrl = webServer.url("").toString().trimEnd('/'),
            telegramApiBaseUrl = apiServer.url("").toString().trimEnd('/'),
        )

        val result = service.discoverPackByNameOrUrl("NonExistentPack")
        assertTrue(result is StickerDiscoveryResult.NotFound)
        val notFound = result as StickerDiscoveryResult.NotFound
        assertEquals("NonExistentPack", notFound.query)
        assertTrue(notFound.reason.isNotBlank())
    }

    @Test
    fun `strategy 1 uses Bot API getStickerSet and getFile when bot token is configured`() = runTest {
        val token = "123456:ABCDEF_TEST_TOKEN"
        apiServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path == "/bot$token/getStickerSet?name=Animals" -> MockResponse()
                        .setResponseCode(200)
                        .setBody(
                            """
                            {
                              "ok": true,
                              "result": {
                                "name": "Animals",
                                "title": "Telegram Official Animals",
                                "thumbnail": { "file_id": "thumb_file_id", "width": 128, "height": 128 },
                                "stickers": [
                                  {
                                    "file_id": "file_id_1",
                                    "file_unique_id": "uid_cat",
                                    "width": 512,
                                    "height": 512,
                                    "is_animated": false,
                                    "is_video": false,
                                    "emoji": "🐱",
                                    "set_name": "Animals"
                                  },
                                  {
                                    "file_id": "file_id_2",
                                    "file_unique_id": "uid_dog",
                                    "width": 512,
                                    "height": 480,
                                    "is_animated": false,
                                    "is_video": false,
                                    "emoji": "🐶",
                                    "set_name": "Animals"
                                  }
                                ]
                              }
                            }
                            """.trimIndent(),
                        )

                    path == "/bot$token/getFile?file_id=file_id_1" -> MockResponse()
                        .setResponseCode(200)
                        .setBody("""{"ok":true,"result":{"file_id":"file_id_1","file_path":"stickers/cat.webp"}}""")

                    path == "/bot$token/getFile?file_id=file_id_2" -> MockResponse()
                        .setResponseCode(200)
                        .setBody("""{"ok":true,"result":{"file_id":"file_id_2","file_path":"stickers/dog.png"}}""")

                    path == "/bot$token/getFile?file_id=thumb_file_id" -> MockResponse()
                        .setResponseCode(200)
                        .setBody("""{"ok":true,"result":{"file_id":"thumb_file_id","file_path":"thumbnails/pack.webp"}}""")

                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val apiBase = apiServer.url("").toString().trimEnd('/')
        val service = TelegramStickerDiscoveryService(
            okHttpClient = okHttpClient,
            botTokenProvider = { token },
            telegramWebBaseUrl = webServer.url("").toString().trimEnd('/'),
            telegramApiBaseUrl = apiBase,
        )

        val result = service.discoverPackByNameOrUrl("tg://addstickers?set=Animals")
        assertTrue(result is StickerDiscoveryResult.Found)
        val pack = (result as StickerDiscoveryResult.Found).pack

        assertEquals("Animals", pack.shortName)
        assertEquals("Telegram Official Animals", pack.title)
        assertEquals("https://t.me/addstickers/Animals", pack.packUrl)
        assertEquals("$apiBase/file/bot$token/thumbnails/pack.webp", pack.thumbnailUrl)
        assertEquals(2, pack.stickers.size)

        val first = pack.stickers[0]
        assertEquals("uid_cat", first.id)
        assertEquals("🐱", first.emoji)
        assertEquals("image/webp", first.mimeType)
        assertEquals("$apiBase/file/bot$token/stickers/cat.webp", first.remoteUrl)
        assertEquals("Animals", first.packRef.shortName)

        val second = pack.stickers[1]
        assertEquals("uid_dog", second.id)
        assertEquals("🐶", second.emoji)
        assertEquals(480, second.height)
        assertEquals("image/png", second.mimeType)
        assertEquals("$apiBase/file/bot$token/stickers/dog.png", second.remoteUrl)
    }

    @Test
    fun `strategy 3 discovers pack from received StickerItem clues and preserves original mxcUrl`() = runTest {
        val html = """
            <html>
            <head>
                <meta property="og:title" content="Cute Foxes">
                <meta property="og:image" content="https://cdn4.telesco.pe/file/fox_cover.webp">
            </head>
            <body>
                <div class="tgme_page_title">Cute Foxes</div>
                <img src="https://cdn4.telesco.pe/file/fox_1.webp" data-emoji="🦊" />
                <img src="https://cdn4.telesco.pe/file/fox_2.webp" data-emoji="🐾" />
            </body>
            </html>
        """.trimIndent()

        webServer.enqueue(MockResponse().setResponseCode(200).setBody(html))

        val service = TelegramStickerDiscoveryService(
            okHttpClient = okHttpClient,
            botTokenProvider = { "" },
            telegramWebBaseUrl = webServer.url("").toString().trimEnd('/'),
            telegramApiBaseUrl = apiServer.url("").toString().trimEnd('/'),
        )

        // Received sticker has clue only in body ("pack:CuteFoxes") and carries an existing Matrix mxcUrl
        val receivedSticker = StickerItem(
            id = "event_sticker_01",
            body = "🦊 pack:CuteFoxes",
            emoji = "🦊",
            mxcUrl = "mxc://matrix.org/originalFoxMxc",
            remoteUrl = null,
            packRef = StickerPackRef(shortName = "", source = StickerPackRef.SOURCE_CUSTOM),
        )

        val result = service.discoverPackForSticker(receivedSticker)
        assertTrue(result is StickerDiscoveryResult.Found)
        val pack = (result as StickerDiscoveryResult.Found).pack

        assertEquals("CuteFoxes", pack.shortName)
        assertEquals("Cute Foxes", pack.title)
        assertEquals("https://t.me/addstickers/CuteFoxes", pack.packUrl)

        // Original mxcUrl must be preserved on the matching fox sticker
        val foxSticker = pack.stickers.firstOrNull { it.emoji == "🦊" }
        assertNotNull(foxSticker)
        assertEquals("mxc://matrix.org/originalFoxMxc", foxSticker?.mxcUrl)
    }

    @Test
    fun `strategy 3 returns clear NotFound when received StickerItem has no valid clues`() = runTest {
        val service = TelegramStickerDiscoveryService(
            okHttpClient = okHttpClient,
            botTokenProvider = { "" },
            telegramWebBaseUrl = webServer.url("").toString().trimEnd('/'),
            telegramApiBaseUrl = apiServer.url("").toString().trimEnd('/'),
        )

        val cluelessSticker = StickerItem(
            id = "random-uuid-1234",
            body = "🙂",
            emoji = "🙂",
            mxcUrl = "mxc://matrix.org/unknown123",
            packRef = StickerPackRef(shortName = "", packUrl = null),
        )

        val result = service.discoverPackForSticker(cluelessSticker)
        assertTrue(result is StickerDiscoveryResult.NotFound)
        val notFound = result as StickerDiscoveryResult.NotFound
        assertTrue(notFound.reason.contains("clue", ignoreCase = true))
    }

    @Test
    fun `fstik directory discovers static image and webm video stickers and rejects TGS animated packs`() = runTest {
        val fstikServer = MockWebServer()
        fstikServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when {
                    request.path == "/getStickerSetByName?name=Animals" -> MockResponse().setBody(
                        """
                        {
                          "ok": true,
                          "result": {
                            "name": "Animals",
                            "title": "Just zoo it!",
                            "type": "image",
                            "stickers": [
                              {
                                "file_id": "FID_DOG",
                                "file_unique_id": "UID_DOG",
                                "emoji": "🐶",
                                "width": 467,
                                "height": 512,
                                "format": "static",
                                "thumb": {"file_id": "TID_DOG", "width": 117, "height": 128}
                              }
                            ]
                          }
                        }
                        """.trimIndent(),
                    )

                    request.path == "/getStickerSetByName?name=VideoCats" -> MockResponse().setBody(
                        """
                        {
                          "ok": true,
                          "result": {
                            "name": "VideoCats",
                            "title": "Video Cats",
                            "type": "video",
                            "stickers": [
                              {
                                "file_id": "FID_VCAT",
                                "file_unique_id": "UID_VCAT",
                                "emoji": "🐱",
                                "width": 512,
                                "height": 384,
                                "format": "video",
                                "thumb": {"file_id": "TID_VCAT", "width": 320, "height": 240}
                              }
                            ]
                          }
                        }
                        """.trimIndent(),
                    )

                    request.path == "/getStickerSetByName?name=HotCherry" -> MockResponse().setBody(
                        """
                        {
                          "ok": true,
                          "result": {
                            "name": "HotCherry",
                            "title": "Hot Cherry",
                            "type": "animated",
                            "stickers": [
                              {
                                "file_id": "FID_TGS",
                                "file_unique_id": "UID_TGS",
                                "emoji": "🍒",
                                "width": 512,
                                "height": 512,
                                "format": "animated"
                              }
                            ]
                          }
                        }
                        """.trimIndent(),
                    )

                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        fstikServer.start()
        try {
            val fstikBase = fstikServer.url("").toString().trimEnd('/')
            val service = TelegramStickerDiscoveryService(
                okHttpClient = okHttpClient,
                botTokenProvider = { "" },
                telegramWebBaseUrl = webServer.url("").toString().trimEnd('/'),
                telegramApiBaseUrl = apiServer.url("").toString().trimEnd('/'),
                fstikApiBaseUrl = fstikBase,
            )

            // 1. Static image pack
            val staticRes = service.discoverPackByNameOrUrl("https://t.me/addstickers/Animals")
            assertTrue(staticRes is StickerDiscoveryResult.Found)
            val staticPack = (staticRes as StickerDiscoveryResult.Found).pack
            assertEquals("Just zoo it!", staticPack.title)
            assertEquals(1, staticPack.stickers.size)
            assertEquals("image/webp", staticPack.stickers[0].mimeType)
            assertEquals("$fstikBase/file/FID_DOG/sticker.webp", staticPack.stickers[0].remoteUrl)

            // 2. WebM video pack
            val videoRes = service.discoverPackByNameOrUrl("VideoCats")
            assertTrue(videoRes is StickerDiscoveryResult.Found)
            val videoPack = (videoRes as StickerDiscoveryResult.Found).pack
            assertEquals("Video Cats", videoPack.title)
            assertEquals(1, videoPack.stickers.size)
            assertEquals("video/webm", videoPack.stickers[0].mimeType)
            assertTrue(videoPack.stickers[0].isVideoWebm)
            assertEquals("$fstikBase/file/FID_VCAT/sticker.webm", videoPack.stickers[0].remoteUrl)
            assertEquals("$fstikBase/file/TID_VCAT/sticker.webp", videoPack.stickers[0].thumbnailUrl)

            // 3. TGS animated pack -> UnsupportedFormat
            val tgsRes = service.discoverPackByNameOrUrl("HotCherry")
            assertTrue(tgsRes is StickerDiscoveryResult.UnsupportedFormat)
            val unsupported = tgsRes as StickerDiscoveryResult.UnsupportedFormat
            assertEquals("Hot Cherry", unsupported.title)
            assertEquals("TGS", unsupported.formatName)
        } finally {
            fstikServer.shutdown()
        }
    }

    @Test
    fun `web fallback never returns an empty sticker pack when t me page only contains title and generic logo`() = runTest {
        val emptyHtml = """
            <!DOCTYPE html>
            <html>
            <head>
                <meta property="og:title" content="Add sticker set Just zoo it! on Telegram">
                <meta property="og:image" content="https://telegram.org/img/t_logo_2x.png">
            </head>
            <body>
                <div class="tgme_page_description">A Telegram user has created the Just zoo it! sticker set.</div>
            </body>
            </html>
        """.trimIndent()
        webServer.enqueue(MockResponse().setBody(emptyHtml))

        val service = TelegramStickerDiscoveryService(
            okHttpClient = okHttpClient,
            botTokenProvider = { "" },
            telegramWebBaseUrl = webServer.url("").toString().trimEnd('/'),
            telegramApiBaseUrl = apiServer.url("").toString().trimEnd('/'),
            fstikApiBaseUrl = null,
        )

        val result = service.discoverPackByNameOrUrl("Animals")
        assertTrue(result is StickerDiscoveryResult.NotFound)
    }
}
