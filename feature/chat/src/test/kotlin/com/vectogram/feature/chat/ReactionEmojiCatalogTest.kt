package com.vectogram.feature.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReactionEmojiCatalogTest {

    @Test
    fun defaultQuickReactionListMatchesExactOrder() {
        assertEquals(
            listOf("😁", "🤣", "😅", "😇", "🤬", "🥰", "👍"),
            DefaultQuickReactionEmojis,
        )
        assertEquals(
            DefaultQuickReactionEmojis,
            buildQuickReactionEmojis(emptyMap()),
        )
    }

    @Test
    fun recentlyUsedReactionsArePrependedLeftmostByUsageCountDescending() {
        val counts = mapOf(
            "🔥" to 3,
            "👍" to 7,
            "🎉" to 1,
            "🚀" to 5,
            "💀" to 0,
        )

        val quick = buildQuickReactionEmojis(counts)
        assertEquals(
            listOf("👍", "🚀", "🔥", "🎉", "😁", "🤣", "😅", "😇", "🤬", "🥰"),
            quick,
        )
    }

    @Test
    fun recommendedAndAllSectionsAreMutuallyExclusiveAndDeduplicated() {
        val recommended = buildRecommendedReactionEmojis(
            mapOf("🔥" to 4, "🚀" to 10),
        )
        // Non-Telegram emoji should not enter the Telegram-recommended section
        assertTrue("🔥" == recommended.first())
        assertTrue("🚀" !in recommended)
        assertEquals(recommended.size, recommended.distinct().size)
        assertEquals(AllOtherReactionEmojis.size, AllOtherReactionEmojis.distinct().size)

        val overlap = recommended.toSet().intersect(AllOtherReactionEmojis.toSet())
        assertTrue("Recommended and All sections must not overlap: $overlap", overlap.isEmpty())
    }
}
