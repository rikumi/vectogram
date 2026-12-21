package com.vectogram.core.model

import kotlinx.serialization.Serializable

@Serializable
data class StickerPackRef(
    val shortName: String,
    val title: String? = null,
    val source: String = SOURCE_TELEGRAM,
    val packUrl: String? = null,
    val stickerId: String? = null,
    val emoji: String? = null,
) {
    companion object {
        const val SOURCE_TELEGRAM = "telegram"
        const val SOURCE_MATRIX_MSC2545 = "matrix_msc2545"
        const val SOURCE_CUSTOM = "custom"

        fun telegramUrl(shortName: String): String = "https://t.me/addstickers/$shortName"
    }
}

@Serializable
data class StickerItem(
    val id: String,
    val body: String,
    val emoji: String = "🙂",
    val mxcUrl: String? = null,
    val remoteUrl: String? = null,
    val thumbnailUrl: String? = null,
    val localCachePath: String? = null,
    val width: Int = 512,
    val height: Int = 512,
    val mimeType: String = "image/webp",
    val packRef: StickerPackRef,
) {
    val isVideoWebm: Boolean
        get() = mimeType.equals("video/webm", ignoreCase = true) ||
            remoteUrl?.substringBefore('?')?.endsWith(".webm", ignoreCase = true) == true ||
            localCachePath?.endsWith(".webm", ignoreCase = true) == true

    val isAnimatedTgs: Boolean
        get() = mimeType.equals("application/x-tgsticker", ignoreCase = true) ||
            remoteUrl?.substringBefore('?')?.endsWith(".tgs", ignoreCase = true) == true
}

@Serializable
data class StickerPack(
    val shortName: String,
    val title: String,
    val thumbnailUrl: String? = null,
    val source: String = StickerPackRef.SOURCE_TELEGRAM,
    val packUrl: String? = null,
    val isSaved: Boolean = false,
    val stickers: List<StickerItem> = emptyList(),
    val updatedAt: Long = 0L,
)

sealed interface StickerDiscoveryResult {
    data class Found(
        val pack: StickerPack,
        val fromTelegramServer: Boolean,
    ) : StickerDiscoveryResult

    data class UnsupportedFormat(
        val query: String,
        val title: String?,
        val formatName: String = "TGS",
        val reason: String,
    ) : StickerDiscoveryResult

    data class NotFound(
        val query: String,
        val reason: String,
    ) : StickerDiscoveryResult
}
