package com.vectogram.feature.chat

import com.vectogram.core.model.MessageKind
import com.vectogram.core.model.TimelineMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneOffset

class ChatFormattingTest {

    private fun textMsg(
        id: String,
        sender: String,
        isMine: Boolean,
        ts: Long,
        body: String = "hello",
    ) = TimelineMessage(
        eventId = id,
        roomId = "!room:matrix.org",
        senderId = sender,
        senderName = sender.removePrefix("@").substringBefore(':'),
        isMine = isMine,
        timestamp = ts,
        kind = MessageKind.Text(body = body),
    )

    @Test
    fun `bubble grouping merges same sender within 3 minutes and assigns tails accurately`() {
        val base = 1_700_000_000_000L
        val messages = listOf(
            textMsg("e1", "@alice:m.org", false, base),
            textMsg("e2", "@alice:m.org", false, base + 60_000L),
            textMsg("e3", "@alice:m.org", false, base + 180_000L), // exactly 3 min after e2
            textMsg("e4", "@alice:m.org", false, base + 400_000L), // > 3 min after e3 -> new SINGLE
        )

        val items = buildChatListItems(messages, isDirectChat = false, zoneId = ZoneOffset.UTC)
        // Reversed order for LazyColumn(reverseLayout = true): e4, e3, e2, e1, DateHeader
        assertEquals(5, items.size)
        assertTrue(items.last() is ChatListItem.DateHeader)

        val byId = items.filterIsInstance<ChatListItem.MessageItem>().associateBy { it.message.eventId }

        val m1 = byId.getValue("e1")
        assertEquals(BubbleGroupPosition.FIRST, m1.groupPosition)
        assertTrue(m1.showSenderHeader)
        assertFalse(m1.showAvatar)
        assertFalse(m1.hasTail)

        val m2 = byId.getValue("e2")
        assertEquals(BubbleGroupPosition.MIDDLE, m2.groupPosition)
        assertFalse(m2.showSenderHeader)
        assertFalse(m2.showAvatar)
        assertFalse(m2.hasTail)

        val m3 = byId.getValue("e3")
        assertEquals(BubbleGroupPosition.LAST, m3.groupPosition)
        assertFalse(m3.showSenderHeader)
        assertTrue(m3.showAvatar)
        assertTrue(m3.hasTail)

        val m4 = byId.getValue("e4")
        assertEquals(BubbleGroupPosition.SINGLE, m4.groupPosition)
        assertTrue(m4.showSenderHeader)
        assertTrue(m4.showAvatar)
        assertTrue(m4.hasTail)
    }

    @Test
    fun `bubble grouping breaks across days and hides group headers in direct chat`() {
        val day1 = 1_700_092_750_000L // near end of UTC day
        val day2 = day1 + 120_000L // 2 minutes later, next UTC day
        val items = buildChatListItems(
            messages = listOf(
                textMsg("d1", "@bob:m.org", false, day1),
                textMsg("d2", "@bob:m.org", false, day2),
            ),
            isDirectChat = true,
            zoneId = ZoneOffset.UTC,
        )

        val dateHeaders = items.filterIsInstance<ChatListItem.DateHeader>()
        assertEquals(2, dateHeaders.size)

        val msgs = items.filterIsInstance<ChatListItem.MessageItem>()
        assertEquals(2, msgs.size)
        msgs.forEach { msg ->
            assertEquals(BubbleGroupPosition.SINGLE, msg.groupPosition)
            assertFalse(msg.showSenderHeader)
            assertFalse(msg.showAvatar)
            assertTrue(msg.hasTail)
        }
    }

    @Test
    fun `stickers do not get bubble tails and break adjacent text bubble groups`() {
        val base = 1_700_000_000_000L
        val sticker = TimelineMessage(
            eventId = "s1",
            roomId = "!room:m.org",
            senderId = "@me:m.org",
            senderName = "Me",
            isMine = true,
            timestamp = base + 10_000L,
            kind = MessageKind.Sticker(body = "wave", mxcUrl = "mxc://m.org/s1", emoji = "👋"),
        )
        val items = buildChatListItems(
            messages = listOf(
                textMsg("t1", "@me:m.org", true, base),
                sticker,
                textMsg("t2", "@me:m.org", true, base + 20_000L),
            ),
            isDirectChat = true,
            zoneId = ZoneOffset.UTC,
        )
        val byId = items.filterIsInstance<ChatListItem.MessageItem>().associateBy { it.message.eventId }
        assertEquals(BubbleGroupPosition.SINGLE, byId.getValue("t1").groupPosition)
        assertFalse(byId.getValue("s1").hasTail)
        assertEquals(BubbleGroupPosition.SINGLE, byId.getValue("t2").groupPosition)
    }

    @Test
    fun `markdownToMatrixHtml converts rich syntax and returns null for plain text`() {
        assertNull(markdownToMatrixHtml("Just a plain message with no formatting"))

        val boldItalicStrike = markdownToMatrixHtml("**bold** *italic* ~~gone~~ `code` ||secret||")
        assertEquals(
            "<strong>bold</strong> <em>italic</em> <del>gone</del> <code>code</code> <span data-mx-spoiler>secret</span>",
            boldItalicStrike,
        )

        val quoted = markdownToMatrixHtml("> quoted line\nnormal **reply**")
        assertEquals("<blockquote>quoted line</blockquote>normal <strong>reply</strong>", quoted)

        val fenced = markdownToMatrixHtml("```kotlin\nval x = 1 < 2\n```")
        assertEquals(
            "<pre><code class=\"language-kotlin\">val x = 1 &lt; 2</code></pre>",
            fenced,
        )
    }

    @Test
    fun `stripMxReplyFallback removes mx-reply header cleanly`() {
        val rawHtml = """
            <mx-reply><blockquote><a href="https://matrix.to/#/!r/$1">In reply to</a> <a href="https://matrix.to/#/@alice:m.org">@alice:m.org</a><br>original</blockquote></mx-reply><strong>Actual reply</strong>
        """.trimIndent()

        val stripped = stripMxReplyFallback(rawHtml)
        assertEquals("<strong>Actual reply</strong>", stripped)
    }

    @Test
    fun `parseRichMessageBlocks parses code block quote spoiler mention and link`() {
        val html = """
            <mx-reply><blockquote>fallback</blockquote></mx-reply>
            <blockquote>quoted text</blockquote>
            Hello @alice:matrix.org visit https://vectogram.app <span data-mx-spoiler>hidden</span>
            <pre><code class="language-kt">println("hi")</code></pre>
        """.trimIndent()

        val blocks = parseRichMessageBlocks(
            plainBody = "fallback",
            formattedHtml = html,
            hasReplyHeader = true,
        )

        assertTrue(blocks.any { it is RichBlock.Quote })
        val codeBlock = blocks.filterIsInstance<RichBlock.CodeBlock>().single()
        assertEquals("kt", codeBlock.language)
        assertEquals("println(\"hi\")", codeBlock.code)

        val paragraph = blocks.filterIsInstance<RichBlock.Paragraph>().first()
        assertTrue(paragraph.spans.any { it.isMention && it.text == "@alice:matrix.org" })
        assertTrue(paragraph.spans.any { it.linkUrl == "https://vectogram.app" })
        assertNotNull(paragraph.spans.firstOrNull { it.text == "hidden" }?.spoilerId)
    }

    @Test
    fun `formatMessageSourceJson outputs structured Matrix event source with escaped content`() {
        val msg = TimelineMessage(
            eventId = "\$evt123",
            roomId = "!room:matrix.org",
            senderId = "@alice:matrix.org",
            senderName = "Alice",
            isMine = false,
            timestamp = 1_700_000_000_000L,
            kind = MessageKind.Text(
                body = "Line 1\n\"quoted\"",
                formattedHtml = "<p>Line 1</p>",
            ),
            isEdited = true,
        )
        val source = formatMessageSourceJson(msg)
        assertTrue(source.contains("\"event_id\": \"\$evt123\""))
        assertTrue(source.contains("\"type\": \"m.room.message\""))
        assertTrue(source.contains("\"msgtype\": \"m.text\""))
        assertTrue(source.contains("\"body\": \"Line 1\\n\\\"quoted\\\"\""))
        assertTrue(source.contains("\"formatted_body\": \"<p>Line 1</p>\""))
        assertTrue(source.contains("\"is_edited\": true"))
    }
}
