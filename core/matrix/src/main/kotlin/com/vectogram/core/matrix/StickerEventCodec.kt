package com.vectogram.core.matrix

import com.vectogram.core.model.StickerItem
import com.vectogram.core.model.StickerPack
import com.vectogram.core.model.StickerPackRef
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

data class DecodedStickerMetadata(
    val packRef: StickerPackRef? = null,
    val emoji: String? = null,
    val replyToEventId: String? = null,
)

/**
 * Codec for encoding and decoding Matrix `m.sticker` events.
 *
 * Outgoing `m.sticker` payloads strictly emit standard Matrix top-level fields (`body`, `url`,
 * `info`, and optional `m.relates_to`) together with the properly namespaced custom extension
 * field `dev.rikumi.vectogram.sticker_pack_info`.
 *
 * Incoming decoding reads `dev.rikumi.vectogram.sticker_pack_info` first while staying backward
 * compatible with legacy/third-party `com.vectogram.sticker_pack`, `pack`, and `fi.mau.telegram`.
 */
object StickerEventCodec {

    const val EVENT_TYPE_STICKER = "m.sticker"
    const val KEY_VECTOGRAM_PACK_INFO = "dev.rikumi.vectogram.sticker_pack_info"
    const val KEY_LEGACY_PACK = "pack"
    const val KEY_MAUTRIX_TELEGRAM = "fi.mau.telegram"
    const val KEY_LEGACY_VECTOGRAM_PACK = "com.vectogram.sticker_pack"

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    /**
     * Builds the JSON content object for a standard Matrix `m.sticker` event, embedding pack
     * metadata exclusively under the namespaced `dev.rikumi.vectogram.sticker_pack_info` key.
     */
    fun encodeStickerEventJson(
        sticker: StickerItem,
        replyToEventId: String? = null,
    ): String {
        val mxcUrl = sticker.mxcUrl?.takeIf { it.isNotBlank() }
            ?: throw IllegalArgumentException("Sticker mxcUrl must not be blank")

        val packRef = sticker.packRef
        val shortName = packRef.shortName.trim()
        val title = packRef.title?.takeIf { it.isNotBlank() } ?: shortName
        val source = packRef.source.ifBlank { StickerPackRef.SOURCE_TELEGRAM }
        val packUrl = packRef.packUrl?.takeIf { it.isNotBlank() }
            ?: if (source == StickerPackRef.SOURCE_TELEGRAM && shortName.isNotEmpty()) {
                StickerPackRef.telegramUrl(shortName)
            } else {
                null
            }
        val emoji = packRef.emoji?.takeIf { it.isNotBlank() }
            ?: sticker.emoji.takeIf { it.isNotBlank() }
        val stickerId = packRef.stickerId?.takeIf { it.isNotBlank() }
            ?: sticker.id.takeIf { it.isNotBlank() }

        val body = sticker.body.ifBlank { emoji ?: "Sticker" }

        val packInfoObj: JsonObject = buildJsonObject {
            if (shortName.isNotEmpty()) {
                put("short_name", shortName)
            }
            if (title.isNotEmpty()) {
                put("title", title)
            }
            put("source", source)
            if (!packUrl.isNullOrBlank()) {
                put("pack_url", packUrl)
            }
            if (!emoji.isNullOrBlank()) {
                put("emoji", emoji)
            }
            if (!stickerId.isNullOrBlank()) {
                put("sticker_id", stickerId)
            }
        }

        val contentObj = buildJsonObject {
            put("body", body)
            put("url", mxcUrl)
            putJsonObject("info") {
                put("w", sticker.width.coerceAtLeast(1))
                put("h", sticker.height.coerceAtLeast(1))
                put("mimetype", sticker.mimeType.ifBlank { "image/webp" })
            }
            put(KEY_VECTOGRAM_PACK_INFO, packInfoObj)

            if (!replyToEventId.isNullOrBlank()) {
                putJsonObject("m.relates_to") {
                    putJsonObject("m.in_reply_to") {
                        put("event_id", replyToEventId)
                    }
                }
            }
        }

        return json.encodeToString(JsonObject.serializer(), contentObj)
    }

    /**
     * Extracts [StickerPackRef], emoji, and optional reply target from a raw Matrix event JSON
     * (either full event wrapper with `"content"` or direct content JSON).
     */
    fun decodeStickerMetadata(
        rawEventJson: String?,
        fallbackBody: String? = null,
    ): DecodedStickerMetadata {
        if (rawEventJson.isNullOrBlank()) {
            return DecodedStickerMetadata(emoji = extractEmojiFromBody(fallbackBody))
        }

        val root = runCatching {
            json.parseToJsonElement(rawEventJson).jsonObject
        }.getOrNull() ?: return DecodedStickerMetadata(emoji = extractEmojiFromBody(fallbackBody))

        val content = root["content"]?.asJsonObjectOrNull() ?: root

        val vectogramInfoObj = content[KEY_VECTOGRAM_PACK_INFO]?.asJsonObjectOrNull()
        val legacyVectogramObj = content[KEY_LEGACY_VECTOGRAM_PACK]?.asJsonObjectOrNull()
        val packObj = content[KEY_LEGACY_PACK]?.asJsonObjectOrNull()
        val telegramObj = content[KEY_MAUTRIX_TELEGRAM]?.asJsonObjectOrNull()

        val sources = listOfNotNull(vectogramInfoObj, legacyVectogramObj, packObj, telegramObj)

        val shortName = firstString(sources, "short_name", "sticker_set", "pack_name", "name", "id")
            ?: content["pack_short_name"]?.asStringOrNull()
            ?: extractTelegramShortNameFromUrl(firstString(sources, "pack_url", "url"))

        val title = firstString(sources, "title", "display_name", "pack_title")
            ?: shortName

        val rawPackUrl = firstString(sources, "pack_url", "url")

        val source = firstString(sources, "source") ?: when {
            telegramObj != null -> StickerPackRef.SOURCE_TELEGRAM
            rawPackUrl?.contains("t.me/", ignoreCase = true) == true -> StickerPackRef.SOURCE_TELEGRAM
            packObj != null -> StickerPackRef.SOURCE_MATRIX_MSC2545
            else -> StickerPackRef.SOURCE_CUSTOM
        }

        val packUrl = rawPackUrl ?: if (source == StickerPackRef.SOURCE_TELEGRAM && !shortName.isNullOrBlank()) {
            StickerPackRef.telegramUrl(shortName)
        } else {
            null
        }

        val stickerId = firstString(sources, "sticker_id", "id", "shortcode")
        val emoji = firstString(sources, "emoji")
            ?: content["emoji"]?.asStringOrNull()
            ?: extractEmojiFromBody(content["body"]?.asStringOrNull() ?: fallbackBody)

        val replyToEventId = content["m.relates_to"]
            ?.asJsonObjectOrNull()
            ?.get("m.in_reply_to")
            ?.asJsonObjectOrNull()
            ?.get("event_id")
            ?.asStringOrNull()

        val packRef = if (!shortName.isNullOrBlank()) {
            StickerPackRef(
                shortName = shortName,
                title = title,
                source = source,
                packUrl = packUrl,
                stickerId = stickerId,
                emoji = emoji,
            )
        } else {
            null
        }

        return DecodedStickerMetadata(
            packRef = packRef,
            emoji = emoji,
            replyToEventId = replyToEventId,
        )
    }

    /**
     * Parses a room state event of type `m.room.image_pack` (MSC2545) or `im.ponies.room_emotes`
     * into a [StickerPack].
     */
    fun parseRoomImagePackStateEvent(
        stateKey: String,
        contentJson: String,
        homeserverUrl: String?,
    ): StickerPack? {
        val content = runCatching {
            json.parseToJsonElement(contentJson).jsonObject
        }.getOrNull() ?: return null

        val packMeta = content["pack"]?.asJsonObjectOrNull()
        val imagesObj = content["images"]?.asJsonObjectOrNull() ?: return null
        if (imagesObj.isEmpty()) return null

        val displayName = packMeta?.get("display_name")?.asStringOrNull()
            ?.takeIf { it.isNotBlank() }
            ?: stateKey.takeIf { it.isNotBlank() }
            ?: "Room Stickers"

        val shortName = stateKey.trim().ifBlank {
            displayName.lowercase()
                .replace(Regex("[^a-z0-9_]+"), "_")
                .trim('_')
                .ifBlank { "room_pack" }
        }

        val avatarMxc = packMeta?.get("avatar_url")?.asStringOrNull()
        val packUsage = packMeta?.get("usage")?.asStringList().orEmpty()

        val stickers = mutableListOf<StickerItem>()
        for ((shortcode, value) in imagesObj) {
            val imgObj = value.asJsonObjectOrNull() ?: continue
            val mxcUrl = imgObj["url"]?.asStringOrNull()?.takeIf { it.isNotBlank() } ?: continue
            val usage = imgObj["usage"]?.asStringList().orEmpty().ifEmpty { packUsage }
            // Keep items usable as stickers (or unspecified usage which defaults to both)
            if (usage.isNotEmpty() && !usage.contains("sticker")) continue

            val body = imgObj["body"]?.asStringOrNull()?.takeIf { it.isNotBlank() } ?: shortcode
            val infoObj = imgObj["info"]?.asJsonObjectOrNull()
            val width = infoObj?.get("w")?.asIntOrNull() ?: 512
            val height = infoObj?.get("h")?.asIntOrNull() ?: 512
            val mimeType = infoObj?.get("mimetype")?.asStringOrNull() ?: "image/webp"
            val emoji = extractEmojiFromBody(body) ?: "🙂"

            stickers.add(
                StickerItem(
                    id = "${shortName}_$shortcode",
                    body = body,
                    emoji = emoji,
                    mxcUrl = mxcUrl,
                    remoteUrl = MatrixFormatUtils.resolveMxcUrl(homeserverUrl, mxcUrl, 256, 256),
                    width = width,
                    height = height,
                    mimeType = mimeType,
                    packRef = StickerPackRef(
                        shortName = shortName,
                        title = displayName,
                        source = StickerPackRef.SOURCE_MATRIX_MSC2545,
                        stickerId = shortcode,
                        emoji = emoji,
                    ),
                ),
            )
        }

        if (stickers.isEmpty()) return null

        val thumbnailMxc = avatarMxc ?: stickers.firstOrNull()?.mxcUrl
        return StickerPack(
            shortName = shortName,
            title = displayName,
            thumbnailUrl = MatrixFormatUtils.resolveMxcUrl(homeserverUrl, thumbnailMxc, 128, 128),
            source = StickerPackRef.SOURCE_MATRIX_MSC2545,
            isSaved = false,
            stickers = stickers,
        )
    }

    private fun firstString(objects: List<JsonObject>, vararg keys: String): String? {
        for (obj in objects) {
            for (key in keys) {
                val value = obj[key]?.asStringOrNull()?.trim()
                if (!value.isNullOrEmpty()) return value
            }
        }
        return null
    }

    private fun extractTelegramShortNameFromUrl(url: String?): String? {
        if (url.isNullOrBlank()) return null
        val match = Regex("(?:https?://)?(?:t\\.me|telegram\\.me)/addstickers/([A-Za-z0-9_]+)")
            .find(url.trim())
        return match?.groupValues?.getOrNull(1)
    }

    private fun extractEmojiFromBody(body: String?): String? {
        if (body.isNullOrBlank()) return null
        val trimmed = body.trim()
        // If body is short (e.g. single emoji or ZWJ emoji sequence) and contains non-ASCII symbols
        if (trimmed.length <= 12 && trimmed.any { it.code > 0x2000 }) {
            return trimmed
        }
        return null
    }

    private fun JsonElement.asJsonObjectOrNull(): JsonObject? = this as? JsonObject

    private fun JsonElement.asStringOrNull(): String? = (this as? JsonPrimitive)?.contentOrNull

    private fun JsonElement.asIntOrNull(): Int? = (this as? JsonPrimitive)?.intOrNull

    private fun JsonElement.asStringList(): List<String> = runCatching {
        this.jsonArray.mapNotNull { it.jsonPrimitive.contentOrNull }
    }.getOrDefault(emptyList())
}
