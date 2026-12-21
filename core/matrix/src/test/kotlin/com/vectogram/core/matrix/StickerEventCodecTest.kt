package com.vectogram.core.matrix

import com.vectogram.core.model.StickerItem
import com.vectogram.core.model.StickerPackRef
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StickerEventCodecTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun encodeStickerEventJson_writesNamespacedPackInfoAndStandardStickerFieldsOnly() {
        val sticker = StickerItem(
            id = "stk_42",
            body = "Happy Cat",
            emoji = "😺",
            mxcUrl = "mxc://matrix.org/abc123sticker",
            width = 512,
            height = 480,
            mimeType = "image/webp",
            packRef = StickerPackRef(
                shortName = "cute_cats_pack",
                title = "Cute Cats",
                source = StickerPackRef.SOURCE_TELEGRAM,
                packUrl = "https://t.me/addstickers/cute_cats_pack",
                stickerId = "tg_file_unique_42",
                emoji = "😺",
            ),
        )

        val encoded = StickerEventCodec.encodeStickerEventJson(
            sticker = sticker,
            replyToEventId = "\$parentEvent123",
        )
        val obj = json.parseToJsonElement(encoded).jsonObject

        assertEquals("Happy Cat", obj["body"]?.jsonPrimitive?.content)
        assertEquals("mxc://matrix.org/abc123sticker", obj["url"]?.jsonPrimitive?.content)

        val info = obj["info"]!!.jsonObject
        assertEquals("512", info["w"]?.jsonPrimitive?.content)
        assertEquals("480", info["h"]?.jsonPrimitive?.content)
        assertEquals("image/webp", info["mimetype"]?.jsonPrimitive?.content)

        // Verify pack metadata is emitted under the properly namespaced extension key
        val packObj = obj[StickerEventCodec.KEY_VECTOGRAM_PACK_INFO]?.jsonObject
        assertNotNull("Expected dev.rikumi.vectogram.sticker_pack_info to be present", packObj)
        assertEquals("cute_cats_pack", packObj!!["short_name"]?.jsonPrimitive?.content)
        assertEquals("Cute Cats", packObj["title"]?.jsonPrimitive?.content)
        assertEquals(StickerPackRef.SOURCE_TELEGRAM, packObj["source"]?.jsonPrimitive?.content)
        assertEquals("https://t.me/addstickers/cute_cats_pack", packObj["pack_url"]?.jsonPrimitive?.content)
        assertEquals("😺", packObj["emoji"]?.jsonPrimitive?.content)
        assertEquals("tg_file_unique_42", packObj["sticker_id"]?.jsonPrimitive?.content)

        // Ensure non-standard bare top-level fields are no longer emitted
        assertNull(obj[StickerEventCodec.KEY_LEGACY_PACK])
        assertNull(obj[StickerEventCodec.KEY_LEGACY_VECTOGRAM_PACK])
        assertNull(obj[StickerEventCodec.KEY_MAUTRIX_TELEGRAM])
        assertNull(obj["emoji"])

        // Verify reply relation
        val replyId = obj["m.relates_to"]!!.jsonObject["m.in_reply_to"]!!.jsonObject["event_id"]!!.jsonPrimitive.content
        assertEquals("\$parentEvent123", replyId)
    }

    @Test
    fun decodeStickerMetadata_roundTripsEncodedStickerEvent() {
        val sticker = StickerItem(
            id = "stk_99",
            body = "Waving",
            emoji = "👋",
            mxcUrl = "mxc://example.org/wave99",
            packRef = StickerPackRef(
                shortName = "ark_greetings",
                title = "Ark Greetings",
                source = StickerPackRef.SOURCE_TELEGRAM,
                packUrl = "https://t.me/addstickers/ark_greetings",
                stickerId = "wave_99",
                emoji = "👋",
            ),
        )

        val contentJson = StickerEventCodec.encodeStickerEventJson(sticker, replyToEventId = "\$ev1")
        val fullEventJson = """{"type":"m.sticker","event_id":"${'$'}stk1","content":$contentJson}"""

        val decoded = StickerEventCodec.decodeStickerMetadata(fullEventJson, fallbackBody = "Waving")
        val packRef = decoded.packRef
        assertNotNull(packRef)
        packRef!!
        assertEquals("ark_greetings", packRef.shortName)
        assertEquals("Ark Greetings", packRef.title)
        assertEquals(StickerPackRef.SOURCE_TELEGRAM, packRef.source)
        assertEquals("https://t.me/addstickers/ark_greetings", packRef.packUrl)
        assertEquals("wave_99", packRef.stickerId)
        assertEquals("👋", decoded.emoji)
        assertEquals("\$ev1", decoded.replyToEventId)
    }

    @Test
    fun decodeStickerMetadata_supportsMautrixTelegramBridgePayload() {
        val rawEvent = """
            {
              "type": "m.sticker",
              "content": {
                "body": "🔥",
                "url": "mxc://bridge.example/fire1",
                "fi.mau.telegram": {
                  "sticker_set": "HotMemesSet",
                  "title": "Hot Memes",
                  "id": "tg_9911"
                }
              }
            }
        """.trimIndent()

        val decoded = StickerEventCodec.decodeStickerMetadata(rawEvent)
        val packRef = decoded.packRef
        assertNotNull(packRef)
        packRef!!
        assertEquals("HotMemesSet", packRef.shortName)
        assertEquals("Hot Memes", packRef.title)
        assertEquals(StickerPackRef.SOURCE_TELEGRAM, packRef.source)
        assertEquals("https://t.me/addstickers/HotMemesSet", packRef.packUrl)
        assertEquals("tg_9911", packRef.stickerId)
        assertEquals("🔥", decoded.emoji)
    }

    @Test
    fun decodeStickerMetadata_handlesMalformedOrMissingJsonGracefully() {
        val malformed = StickerEventCodec.decodeStickerMetadata("{not valid json", fallbackBody = "😎")
        assertNull(malformed.packRef)
        assertEquals("😎", malformed.emoji)
    }

    @Test
    fun parseRoomImagePackStateEvent_parsesMsc2545StickersAndFiltersEmotesOnly() {
        val stateJson = """
            {
              "pack": {
                "display_name": "Room Cats",
                "avatar_url": "mxc://matrix.org/cat_avatar",
                "usage": ["sticker"]
              },
              "images": {
                "cat_smile": {
                  "url": "mxc://matrix.org/cat_smile_webp",
                  "body": "😺",
                  "info": { "w": 512, "h": 512, "mimetype": "image/webp" }
                },
                "emote_only": {
                  "url": "mxc://matrix.org/tiny_emote",
                  "body": "tiny",
                  "usage": ["emoticon"]
                }
              }
            }
        """.trimIndent()

        val pack = StickerEventCodec.parseRoomImagePackStateEvent(
            stateKey = "room_cats",
            contentJson = stateJson,
            homeserverUrl = "https://matrix.org",
        )

        assertNotNull(pack)
        assertEquals("room_cats", pack!!.shortName)
        assertEquals("Room Cats", pack.title)
        assertEquals(StickerPackRef.SOURCE_MATRIX_MSC2545, pack.source)
        assertEquals(1, pack.stickers.size)
        val sticker = pack.stickers.first()
        assertEquals("mxc://matrix.org/cat_smile_webp", sticker.mxcUrl)
        assertEquals("😺", sticker.emoji)
        assertTrue(sticker.remoteUrl!!.contains("/_matrix/client/v1/media/thumbnail/matrix.org/cat_smile_webp"))
    }
}
