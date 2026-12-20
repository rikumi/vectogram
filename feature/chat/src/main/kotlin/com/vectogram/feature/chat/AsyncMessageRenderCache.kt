package com.vectogram.feature.chat

import com.vectogram.core.model.MessageKind
import com.vectogram.core.model.TimelineMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.LinkedHashMap

/**
 * Precomputed, UI-ready rich text blocks and formatted metadata computed off the main thread.
 */
data class PreparedMessageRender(
    val cacheKey: String,
    val blocks: List<RichBlock>,
    val timeLabel: String,
)

/**
 * Bounded LRU cache and background [Dispatchers.Default] precomputation pipeline for chat messages.
 *
 * Ensures newly visible messages during fast scrolling never stall the UI thread with HTML/Markdown
 * regex parsing or date formatting.
 */
object AsyncMessageRenderCache {
    private const val MAX_ENTRIES = 256

    private val lock = Any()
    private val cache = object : LinkedHashMap<String, PreparedMessageRender>(MAX_ENTRIES + 1, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, PreparedMessageRender>?): Boolean {
            return size > MAX_ENTRIES
        }
    }

    private val backgroundScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    fun cacheKeyFor(message: TimelineMessage): String {
        val textKind = message.kind as? MessageKind.Text
        val body = textKind?.body.orEmpty()
        val html = textKind?.formattedHtml.orEmpty()
        val hasReply = message.replyTo != null
        val minuteBucket = message.timestamp / 60_000L
        // Content-addressed key so local echo -> server eventId transitions hit cache immediately
        // without flashing a placeholder frame or shifting text width.
        return "${minuteBucket}_${hasReply}_${body.length}_${body.hashCode()}_${html.length}_${html.hashCode()}"
    }

    fun peek(message: TimelineMessage): PreparedMessageRender? {
        val key = cacheKeyFor(message)
        return synchronized(lock) { cache[key] }
    }

    suspend fun prepare(message: TimelineMessage): PreparedMessageRender {
        val key = cacheKeyFor(message)
        synchronized(lock) { cache[key] }?.let { return it }

        val computed = withContext(Dispatchers.Default) {
            computeSynchronously(message, key)
        }
        synchronized(lock) {
            cache[key] = computed
        }
        return computed
    }

    /**
     * Fires non-blocking background precomputation for a batch of messages (e.g. items near the viewport).
     */
    fun prefetchAsync(messages: List<TimelineMessage>) {
        if (messages.isEmpty()) return
        backgroundScope.launch {
            for (message in messages) {
                val key = cacheKeyFor(message)
                val exists = synchronized(lock) { cache.containsKey(key) }
                if (!exists) {
                    val computed = computeSynchronously(message, key)
                    synchronized(lock) {
                        cache[key] = computed
                    }
                }
            }
        }
    }

    internal fun clearForTest() {
        synchronized(lock) { cache.clear() }
    }

    internal fun sizeForTest(): Int = synchronized(lock) { cache.size }

    private fun computeSynchronously(
        message: TimelineMessage,
        key: String,
    ): PreparedMessageRender {
        val blocks = when (val kind = message.kind) {
            is MessageKind.Text -> {
                expandBlankLineParagraphs(
                    parseRichMessageBlocks(
                        plainBody = kind.body,
                        formattedHtml = kind.formattedHtml,
                        hasReplyHeader = message.replyTo != null,
                    ),
                )
            }
            else -> emptyList()
        }
        val timeLabel = formatMessageTime(message.timestamp)
        return PreparedMessageRender(
            cacheKey = key,
            blocks = blocks,
            timeLabel = timeLabel,
        )
    }
}
