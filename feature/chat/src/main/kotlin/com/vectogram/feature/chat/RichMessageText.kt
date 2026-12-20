package com.vectogram.feature.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.ceil
import com.vectogram.core.design.VectogramIcons
import com.vectogram.core.design.VectogramTheme
import com.vectogram.core.design.excludeFromSwipeBack
import com.vectogram.core.design.R as DesignR

/**
 * Parsed rich-text block representation for Matrix HTML (`org.matrix.custom.html`) and plain text.
 * Pure Kotlin so it is directly unit-testable on JVM.
 */
sealed interface RichBlock {
    data class Paragraph(val spans: List<RichSpan>) : RichBlock
    data class Quote(val spans: List<RichSpan>) : RichBlock
    data class CodeBlock(val code: String, val language: String? = null) : RichBlock
}

data class RichSpan(
    val text: String,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val strikethrough: Boolean = false,
    val underline: Boolean = false,
    val inlineCode: Boolean = false,
    val spoilerId: Int? = null,
    val linkUrl: String? = null,
    val isMention: Boolean = false,
)

private val CODE_BLOCK_TAG_REGEX = Regex(
    pattern = "<pre(?:\\s[^>]*)?>\\s*<code(?:\\s+class=[\"']language-([^\"']+)[\"'][^>]*)?>([\\s\\S]*?)</code>\\s*</pre>",
    options = setOf(RegexOption.IGNORE_CASE),
)

private val BLOCKQUOTE_TAG_REGEX = Regex(
    pattern = "<blockquote(?:\\s[^>]*)?>([\\s\\S]*?)</blockquote>",
    options = setOf(RegexOption.IGNORE_CASE),
)

private val HTML_TOKEN_REGEX = Regex(
    pattern = "(<[^>]+>)|([^<]+)",
)

private val HREF_ATTR_REGEX = Regex(
    pattern = "href\\s*=\\s*[\"']([^\"']+)[\"']",
    options = setOf(RegexOption.IGNORE_CASE),
)

private val URL_OR_MENTION_REGEX = Regex(
    pattern = "(https?://[^\\s<>()]+|t\\.me/[A-Za-z0-9_/+\\-]+|@[A-Za-z0-9._=\\-/]+:[A-Za-z0-9.\\-]+(?::\\d+)?|@[A-Za-z0-9_]{3,})",
)

/**
 * Parses Matrix `formattedHtml` (automatically stripping `<mx-reply>`) or plain text into
 * renderable [RichBlock]s.
 */
fun parseRichMessageBlocks(
    plainBody: String,
    formattedHtml: String?,
    hasReplyHeader: Boolean = false,
): List<RichBlock> {
    val cleanedHtml = stripMxReplyFallback(formattedHtml)
    if (cleanedHtml.isNullOrBlank()) {
        val cleanedPlain = stripPlainReplyFallback(plainBody, hasReplyHeader)
        return parsePlainTextToBlocks(cleanedPlain)
    }

    val blocks = mutableListOf<RichBlock>()
    val spoilerCounter = intArrayOf(0)

    // Split top-level <pre><code> blocks first
    var cursor = 0
    for (match in CODE_BLOCK_TAG_REGEX.findAll(cleanedHtml)) {
        val before = cleanedHtml.substring(cursor, match.range.first)
        if (before.isNotBlank()) {
            blocks += parseNonCodeHtmlFragment(before, spoilerCounter)
        }
        val language = match.groupValues[1].takeIf { it.isNotBlank() }
        val code = unescapeHtmlEntities(match.groupValues[2]).trimEnd('\n', '\r')
        blocks += RichBlock.CodeBlock(code = code, language = language)
        cursor = match.range.last + 1
    }
    if (cursor < cleanedHtml.length) {
        val tail = cleanedHtml.substring(cursor)
        if (tail.isNotBlank()) {
            blocks += parseNonCodeHtmlFragment(tail, spoilerCounter)
        }
    }

    return if (blocks.isEmpty()) {
        parsePlainTextToBlocks(stripPlainReplyFallback(plainBody, hasReplyHeader))
    } else {
        blocks
    }
}

private fun parseNonCodeHtmlFragment(
    html: String,
    spoilerCounter: IntArray,
): List<RichBlock> {
    val blocks = mutableListOf<RichBlock>()
    var cursor = 0
    for (match in BLOCKQUOTE_TAG_REGEX.findAll(html)) {
        val before = html.substring(cursor, match.range.first)
        if (before.isNotBlank()) {
            val spans = parseInlineHtml(before, spoilerCounter)
            if (spans.isNotEmpty()) blocks += RichBlock.Paragraph(spans)
        }
        val quoteSpans = parseInlineHtml(match.groupValues[1], spoilerCounter)
        if (quoteSpans.isNotEmpty()) {
            blocks += RichBlock.Quote(quoteSpans)
        }
        cursor = match.range.last + 1
    }
    if (cursor < html.length) {
        val tail = html.substring(cursor)
        if (tail.isNotBlank()) {
            val spans = parseInlineHtml(tail, spoilerCounter)
            if (spans.isNotEmpty()) blocks += RichBlock.Paragraph(spans)
        }
    }
    return blocks
}

private fun parseInlineHtml(
    html: String,
    spoilerCounter: IntArray,
): List<RichSpan> {
    val spans = mutableListOf<RichSpan>()
    var boldDepth = 0
    var italicDepth = 0
    var strikeDepth = 0
    var underlineDepth = 0
    var codeDepth = 0
    val spoilerStack = ArrayDeque<Int>()
    val linkStack = ArrayDeque<String>()

    fun emitText(raw: String) {
        val text = unescapeHtmlEntities(raw)
        if (text.isEmpty()) return
        val currentLink = linkStack.lastOrNull()
        val currentSpoiler = spoilerStack.lastOrNull()
        if (currentLink != null || codeDepth > 0) {
            spans += RichSpan(
                text = text,
                bold = boldDepth > 0,
                italic = italicDepth > 0,
                strikethrough = strikeDepth > 0,
                underline = underlineDepth > 0,
                inlineCode = codeDepth > 0,
                spoilerId = currentSpoiler,
                linkUrl = currentLink,
                isMention = currentLink?.contains("matrix.to/#/@") == true || text.startsWith("@"),
            )
        } else {
            spans += splitAutoLinksAndMentions(
                text = text,
                bold = boldDepth > 0,
                italic = italicDepth > 0,
                strikethrough = strikeDepth > 0,
                underline = underlineDepth > 0,
                spoilerId = currentSpoiler,
            )
        }
    }

    for (match in HTML_TOKEN_REGEX.findAll(html)) {
        val tag = match.groupValues[1]
        val text = match.groupValues[2]
        if (text.isNotEmpty()) {
            // Skip pure whitespace-with-newline formatting between HTML block tags
            if (text.isBlank() && text.contains('\n') && (spans.isEmpty() || spans.last().text.endsWith("\n"))) {
                continue
            }
            emitText(text)
            continue
        }

        val lower = tag.lowercase()
        when {
            lower.startsWith("<br") -> spans += RichSpan(text = "\n")
            lower == "</p>" || lower == "</div>" || lower == "</li>" -> {
                if (spans.isNotEmpty() && !spans.last().text.endsWith("\n\n")) {
                    val sep = if (lower == "</p>" && !spans.last().text.endsWith("\n")) "\n\n" else if (!spans.last().text.endsWith("\n")) "\n" else ""
                    if (sep.isNotEmpty()) spans += RichSpan(text = sep)
                }
            }
            lower.startsWith("<li") -> spans += RichSpan(text = "• ")
            lower.startsWith("<b") && !lower.startsWith("<br") && !lower.startsWith("<blockquote") ||
                lower.startsWith("<strong") -> boldDepth++
            lower == "</b>" || lower == "</strong>" -> boldDepth = (boldDepth - 1).coerceAtLeast(0)
            lower.startsWith("<i") && (lower.length == 3 || lower[2].isWhitespace()) ||
                lower.startsWith("<em") -> italicDepth++
            lower == "</i>" || lower == "</em>" -> italicDepth = (italicDepth - 1).coerceAtLeast(0)
            lower.startsWith("<del") || lower.startsWith("<strike") ||
                (lower.startsWith("<s") && (lower.length == 3 || lower[2].isWhitespace())) -> strikeDepth++
            lower == "</del>" || lower == "</strike>" || lower == "</s>" -> strikeDepth = (strikeDepth - 1).coerceAtLeast(0)
            lower.startsWith("<u") && (lower.length == 3 || lower[2].isWhitespace()) -> underlineDepth++
            lower == "</u>" -> underlineDepth = (underlineDepth - 1).coerceAtLeast(0)
            lower.startsWith("<code") -> codeDepth++
            lower == "</code>" -> codeDepth = (codeDepth - 1).coerceAtLeast(0)
            lower.startsWith("<span") && lower.contains("data-mx-spoiler") -> {
                val id = spoilerCounter[0]++
                spoilerStack.addLast(id)
            }
            lower == "</span>" -> {
                if (spoilerStack.isNotEmpty()) spoilerStack.removeLast()
            }
            lower.startsWith("<a") -> {
                val href = HREF_ATTR_REGEX.find(tag)?.groupValues?.getOrNull(1) ?: ""
                linkStack.addLast(href)
            }
            lower == "</a>" -> {
                if (linkStack.isNotEmpty()) linkStack.removeLast()
            }
        }
    }

    // Trim trailing synthetic newlines
    while (spans.isNotEmpty() && spans.last().text == "\n") {
        spans.removeAt(spans.lastIndex)
    }
    return spans
}

private fun parsePlainTextToBlocks(text: String): List<RichBlock> {
    if (text.isEmpty()) return emptyList()
    // If plain text itself contains markdown (e.g. from local echo or older client), render nicely
    val convertedHtml = markdownToMatrixHtml(text)
    if (convertedHtml != null) {
        return parseRichMessageBlocks(
            plainBody = text,
            formattedHtml = convertedHtml,
            hasReplyHeader = false,
        )
    }
    return listOf(RichBlock.Paragraph(splitAutoLinksAndMentions(text = text)))
}

private fun splitAutoLinksAndMentions(
    text: String,
    bold: Boolean = false,
    italic: Boolean = false,
    strikethrough: Boolean = false,
    underline: Boolean = false,
    spoilerId: Int? = null,
): List<RichSpan> {
    val result = mutableListOf<RichSpan>()
    var cursor = 0
    for (match in URL_OR_MENTION_REGEX.findAll(text)) {
        if (match.range.first > cursor) {
            result += RichSpan(
                text = text.substring(cursor, match.range.first),
                bold = bold,
                italic = italic,
                strikethrough = strikethrough,
                underline = underline,
                spoilerId = spoilerId,
            )
        }
        val token = match.value
        val isMention = token.startsWith("@")
        val linkUrl = when {
            isMention -> null
            token.startsWith("http://") || token.startsWith("https://") -> token
            token.startsWith("t.me/") -> "https://$token"
            else -> null
        }
        result += RichSpan(
            text = token,
            bold = bold,
            italic = italic,
            strikethrough = strikethrough,
            underline = underline,
            spoilerId = spoilerId,
            linkUrl = linkUrl,
            isMention = isMention,
        )
        cursor = match.range.last + 1
    }
    if (cursor < text.length) {
        result += RichSpan(
            text = text.substring(cursor),
            bold = bold,
            italic = italic,
            strikethrough = strikethrough,
            underline = underline,
            spoilerId = spoilerId,
        )
    }
    return result
}

private const val TAG_URL = "URL"
private const val TAG_SPOILER = "SPOILER"
private const val TAG_MENTION = "MENTION"

/**
 * Splits a [RichBlock.Paragraph] on blank lines (`\n\n` or `\n   \n`) into compact consecutive
 * paragraph blocks so blank lines render with a crisp fixed spacing (5.dp) instead of huge
 * multi-line gaps. Single newlines inside a paragraph remain untouched.
 */
internal fun expandBlankLineParagraphs(blocks: List<RichBlock>): List<RichBlock> {
    val result = mutableListOf<RichBlock>()
    for (block in blocks) {
        if (block !is RichBlock.Paragraph) {
            result += block
            continue
        }
        val segments = splitSpansOnBlankLines(block.spans)
        if (segments.isEmpty()) {
            result += block
        } else {
            segments.forEach { seg -> result += RichBlock.Paragraph(seg) }
        }
    }
    return result
}

private val BLANK_LINE_SPLIT_REGEX = Regex("\\r?\\n[ \\t]*\\r?\\n+")

private fun splitSpansOnBlankLines(spans: List<RichSpan>): List<List<RichSpan>> {
    if (spans.isEmpty()) return emptyList()
    // Normalize spans so cross-span consecutive newlines (e.g. "a\n" + "\nb") are split accurately
    val segments = mutableListOf<MutableList<RichSpan>>()
    var current = mutableListOf<RichSpan>()
    var trailingNewlineCount = 0

    fun flushSegment() {
        // Trim trailing newlines from last span of segment
        while (current.isNotEmpty()) {
            val last = current.last()
            val trimmed = last.text.trimEnd('\n', '\r')
            if (trimmed.isEmpty()) {
                current.removeAt(current.lastIndex)
            } else {
                if (trimmed.length != last.text.length) {
                    current[current.lastIndex] = last.copy(text = trimmed)
                }
                break
            }
        }
        // Trim leading newlines from first span of segment
        while (current.isNotEmpty()) {
            val first = current.first()
            val trimmed = first.text.trimStart('\n', '\r')
            if (trimmed.isEmpty()) {
                current.removeAt(0)
            } else {
                if (trimmed.length != first.text.length) {
                    current[0] = first.copy(text = trimmed)
                }
                break
            }
        }
        if (current.isNotEmpty()) {
            segments += current
            current = mutableListOf()
        }
        trailingNewlineCount = 0
    }

    for (span in spans) {
        val normalized = span.text.replace("\r\n", "\n")
        if (normalized.isEmpty()) continue

        // Handle leading newlines combining with previous span's trailing newlines
        var working = normalized
        if (working.startsWith('\n') && trailingNewlineCount > 0) {
            val leadingN = working.takeWhile { it == '\n' }.length
            if (trailingNewlineCount + leadingN >= 2) {
                flushSegment()
                working = working.drop(leadingN)
                if (working.isEmpty()) continue
            }
        }

        val parts = BLANK_LINE_SPLIT_REGEX.split(working)
        if (parts.size == 1) {
            current += span.copy(text = working)
            trailingNewlineCount = if (working.all { it == '\n' }) {
                trailingNewlineCount + working.length
            } else {
                working.takeLastWhile { it == '\n' }.length
            }
        } else {
            parts.forEachIndexed { idx, part ->
                if (part.isNotEmpty()) {
                    current += span.copy(text = part)
                }
                if (idx < parts.lastIndex) {
                    flushSegment()
                } else {
                    trailingNewlineCount = part.takeLastWhile { it == '\n' }.length
                }
            }
        }
    }
    flushSegment()
    return segments
}

/**
 * Renders rich Matrix text with Telegram-style inline timestamp/meta placement:
 * places [metaContent] on the same line at the end of the last line of text whenever it fits,
 * and wraps [metaContent] onto a new bottom-right line only when it cannot fit.
 */
@Composable
fun RichMessageWithInlineMeta(
    plainBody: String,
    formattedHtml: String?,
    hasReplyHeader: Boolean,
    isMine: Boolean,
    textColor: Color,
    onCopyCode: (String) -> Unit,
    metaContent: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    precomputedBlocks: List<RichBlock>? = null,
    isAsyncPending: Boolean = false,
    onBubbleClick: () -> Unit = {},
    onBubbleLongClick: () -> Unit = {},
    onMentionClick: ((String) -> Unit)? = null,
    onLinkClick: ((String) -> Unit)? = null,
) {
    val uriHandler = LocalUriHandler.current
    if (isAsyncPending && precomputedBlocks == null) {
        // Lightweight non-blocking placeholder while Dispatchers.Default parses HTML/Markdown/links.
        val fastPlain = remember(plainBody, hasReplyHeader) {
            stripPlainReplyFallback(plainBody, hasReplyHeader)
        }
        ParagraphWithInlineMetaLayout(
            modifier = modifier,
            textContent = { onTextLayout ->
                Text(
                    text = fastPlain,
                    color = textColor,
                    style = TextStyle(
                        fontSize = 15.sp,
                        lineHeight = 18.sp,
                        platformStyle = PlatformTextStyle(includeFontPadding = false),
                        lineHeightStyle = LineHeightStyle(
                            alignment = LineHeightStyle.Alignment.Center,
                            trim = LineHeightStyle.Trim.Both,
                            mode = LineHeightStyle.Mode.Fixed,
                        ),
                    ),
                    onTextLayout = onTextLayout,
                )
            },
            metaContent = metaContent,
        )
        return
    }
    val blocks = precomputedBlocks ?: remember(plainBody, formattedHtml, hasReplyHeader) {
        expandBlankLineParagraphs(
            parseRichMessageBlocks(
                plainBody = plainBody,
                formattedHtml = formattedHtml,
                hasReplyHeader = hasReplyHeader,
            ),
        )
    }
    var revealedSpoilers by remember(plainBody, formattedHtml) { mutableStateOf(emptySet<Int>()) }

    val openLink: (String) -> Unit = { url ->
        if (onLinkClick != null) {
            onLinkClick(url)
        } else {
            runCatching { uriHandler.openUri(url) }
        }
    }

    val lastParagraph = blocks.lastOrNull() as? RichBlock.Paragraph
    val canInlineOnLastParagraph = lastParagraph != null &&
        lastParagraph.spans.none { it.spoilerId != null && it.spoilerId !in revealedSpoilers }

    if (blocks.size == 1 && canInlineOnLastParagraph) {
        ParagraphWithInlineMetaLayout(
            modifier = modifier,
            textContent = { onTextLayout ->
                RichSpanClickableText(
                    spans = lastParagraph.spans,
                    textColor = textColor,
                    revealedSpoilers = revealedSpoilers,
                    onRevealSpoiler = { id -> revealedSpoilers = revealedSpoilers + id },
                    onOpenLink = openLink,
                    onMentionClick = onMentionClick,
                    onBubbleClick = onBubbleClick,
                    onBubbleLongClick = onBubbleLongClick,
                    onTextLayout = onTextLayout,
                )
            },
            metaContent = metaContent,
        )
        return
    }

    // Use a custom multi-block layout so the last inline-meta paragraph also respects parent minWidth
    // and keeps the timestamp pinned strictly to the bottom-right corner of the bubble.
    Layout(
        modifier = modifier,
        content = {
            val leadingBlocks = if (canInlineOnLastParagraph) blocks.dropLast(1) else blocks
            leadingBlocks.forEach { block ->
                RenderRichBlock(
                    block = block,
                    isMine = isMine,
                    textColor = textColor,
                    revealedSpoilers = revealedSpoilers,
                    onRevealSpoiler = { id -> revealedSpoilers = revealedSpoilers + id },
                    onOpenLink = openLink,
                    onCopyCode = onCopyCode,
                    onMentionClick = onMentionClick,
                    onBubbleClick = onBubbleClick,
                    onBubbleLongClick = onBubbleLongClick,
                )
            }

            if (canInlineOnLastParagraph) {
                ParagraphWithInlineMetaLayout(
                    textContent = { onTextLayout ->
                        RichSpanClickableText(
                            spans = lastParagraph.spans,
                            textColor = textColor,
                            revealedSpoilers = revealedSpoilers,
                            onRevealSpoiler = { id -> revealedSpoilers = revealedSpoilers + id },
                            onOpenLink = openLink,
                            onMentionClick = onMentionClick,
                            onBubbleClick = onBubbleClick,
                            onBubbleLongClick = onBubbleLongClick,
                            onTextLayout = onTextLayout,
                        )
                    },
                    metaContent = metaContent,
                )
            } else {
                metaContent()
            }
        },
    ) { measurables, constraints ->
        val spacingPx = 10.dp.roundToPx()
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        if (measurables.isEmpty()) {
            return@Layout layout(constraints.minWidth, 0) {}
        }

        val leadingCount = measurables.size - 1
        val leadingPlaceables = (0 until leadingCount).map { measurables[it].measure(loose) }
        val maxLeadingW = leadingPlaceables.maxOfOrNull { it.width } ?: 0
        val targetMinW = maxOf(constraints.minWidth, maxLeadingW).coerceAtMost(constraints.maxWidth)

        val lastPlaceable = if (canInlineOnLastParagraph) {
            measurables.last().measure(
                constraints.copy(minWidth = targetMinW, minHeight = 0),
            )
        } else {
            measurables.last().measure(loose)
        }

        val totalWidth = maxOf(targetMinW, lastPlaceable.width).coerceIn(constraints.minWidth, constraints.maxWidth)
        val totalHeight = leadingPlaceables.sumOf { it.height } +
            lastPlaceable.height +
            (if (leadingCount > 0) spacingPx * leadingCount else 0)

        layout(totalWidth, totalHeight) {
            var y = 0
            leadingPlaceables.forEach { p ->
                p.placeRelative(0, y)
                y += p.height + spacingPx
            }
            val lastX = if (canInlineOnLastParagraph) 0 else (totalWidth - lastPlaceable.width).coerceAtLeast(0)
            lastPlaceable.placeRelative(lastX, y)
        }
    }
}

@Composable
private fun ParagraphWithInlineMetaLayout(
    textContent: @Composable (onTextLayout: (TextLayoutResult) -> Unit) -> Unit,
    metaContent: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    var textLayoutResult by remember { mutableStateOf<TextLayoutResult?>(null) }

    Layout(
        modifier = modifier,
        content = {
            textContent { result ->
                if (textLayoutResult != result) {
                    textLayoutResult = result
                }
            }
            metaContent()
        },
    ) { measurables, constraints ->
        val looseConstraints = constraints.copy(minWidth = 0, minHeight = 0)
        val textPlaceable = measurables[0].measure(looseConstraints)
        val metaPlaceable = measurables[1].measure(looseConstraints)

        val gapPx = 8.dp.roundToPx()
        val wrapGapPx = 1.dp.roundToPx()
        val inlineDownShiftPx = 2.dp.roundToPx()
        val maxW = constraints.maxWidth

        val lr = textLayoutResult
        val lineCount = lr?.lineCount ?: 1
        val lastLineRightPx = if (lr != null && lineCount > 0) {
            ceil(lr.getLineRight(lineCount - 1)).toInt()
        } else {
            textPlaceable.width
        }

        val neededLastLineWidth = lastLineRightPx + gapPx + metaPlaceable.width
        val fitsOnLastLine = neededLastLineWidth <= maxW

        if (fitsOnLastLine) {
            val layoutWidth = maxOf(textPlaceable.width, neededLastLineWidth)
                .coerceIn(constraints.minWidth, maxW)
            val layoutHeight = maxOf(textPlaceable.height, metaPlaceable.height) + inlineDownShiftPx
            layout(layoutWidth, layoutHeight) {
                textPlaceable.placeRelative(0, 0)
                metaPlaceable.placeRelative(
                    x = layoutWidth - metaPlaceable.width,
                    y = (layoutHeight - metaPlaceable.height).coerceAtLeast(0),
                )
            }
        } else {
            val layoutWidth = maxOf(textPlaceable.width, metaPlaceable.width)
                .coerceIn(constraints.minWidth, maxW)
            val layoutHeight = textPlaceable.height + wrapGapPx + metaPlaceable.height
            layout(layoutWidth, layoutHeight) {
                textPlaceable.placeRelative(0, 0)
                metaPlaceable.placeRelative(
                    x = layoutWidth - metaPlaceable.width,
                    y = textPlaceable.height + wrapGapPx,
                )
            }
        }
    }
}

@Composable
private fun RenderRichBlock(
    block: RichBlock,
    isMine: Boolean,
    textColor: Color,
    revealedSpoilers: Set<Int>,
    onRevealSpoiler: (Int) -> Unit,
    onOpenLink: (String) -> Unit,
    onCopyCode: (String) -> Unit,
    onMentionClick: ((String) -> Unit)?,
    onBubbleClick: () -> Unit = {},
    onBubbleLongClick: () -> Unit = {},
) {
    val colors = VectogramTheme.colors
    when (block) {
        is RichBlock.Paragraph -> {
            RichSpanClickableText(
                spans = block.spans,
                textColor = textColor,
                revealedSpoilers = revealedSpoilers,
                onRevealSpoiler = onRevealSpoiler,
                onOpenLink = onOpenLink,
                onMentionClick = onMentionClick,
                onBubbleClick = onBubbleClick,
                onBubbleLongClick = onBubbleLongClick,
            )
        }

        is RichBlock.Quote -> {
            val barColor = if (isMine) colors.outgoingReplyBar else colors.incomingReplyBar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(IntrinsicSize.Min)
                    .clip(RoundedCornerShape(6.dp))
                    .background(barColor.copy(alpha = 0.12f))
                    .padding(end = 8.dp),
            ) {
                Box(
                    modifier = Modifier
                        .width(3.dp)
                        .fillMaxHeight()
                        .background(barColor),
                )
                Box(modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)) {
                    RichSpanClickableText(
                        spans = block.spans,
                        textColor = textColor.copy(alpha = 0.9f),
                        revealedSpoilers = revealedSpoilers,
                        onRevealSpoiler = onRevealSpoiler,
                        onOpenLink = onOpenLink,
                        onMentionClick = onMentionClick,
                        onBubbleClick = onBubbleClick,
                        onBubbleLongClick = onBubbleLongClick,
                    )
                }
            }
        }

        is RichBlock.CodeBlock -> {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(colors.codeBlockBackground)
                    .padding(horizontal = 10.dp, vertical = 6.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = block.language.orEmpty().uppercase(),
                        color = colors.textSecondary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(4.dp))
                            .clickable { onCopyCode(block.code) }
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = VectogramIcons.Copy,
                            contentDescription = stringResource(DesignR.string.chat_copy_code),
                            tint = colors.linkColor,
                            modifier = Modifier.size(13.dp),
                        )
                        Spacer(modifier = Modifier.width(3.dp))
                        Text(
                            text = stringResource(DesignR.string.chat_copy_code),
                            color = colors.linkColor,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
                Spacer(modifier = Modifier.height(3.dp))
                Box(
                    modifier = Modifier
                        .excludeFromSwipeBack()
                        .horizontalScroll(rememberScrollState()),
                ) {
                    Text(
                        text = block.code,
                        color = textColor,
                        style = TextStyle(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 13.sp,
                            lineHeight = 16.5.sp,
                            platformStyle = PlatformTextStyle(includeFontPadding = false),
                            lineHeightStyle = LineHeightStyle(
                                alignment = LineHeightStyle.Alignment.Center,
                                trim = LineHeightStyle.Trim.Both,
                                mode = LineHeightStyle.Mode.Fixed,
                            ),
                        ),
                    )
                }
            }
        }
    }
}

@Suppress("DEPRECATION")
@Composable
fun RichMessageText(
    plainBody: String,
    formattedHtml: String?,
    hasReplyHeader: Boolean,
    isMine: Boolean,
    textColor: Color,
    onCopyCode: (String) -> Unit,
    modifier: Modifier = Modifier,
    onMentionClick: ((String) -> Unit)? = null,
    onLinkClick: ((String) -> Unit)? = null,
) {
    val colors = VectogramTheme.colors
    val uriHandler = LocalUriHandler.current
    val blocks = remember(plainBody, formattedHtml, hasReplyHeader) {
        parseRichMessageBlocks(
            plainBody = plainBody,
            formattedHtml = formattedHtml,
            hasReplyHeader = hasReplyHeader,
        )
    }
    var revealedSpoilers by remember(plainBody, formattedHtml) { mutableStateOf(emptySet<Int>()) }

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        blocks.forEach { block ->
            when (block) {
                is RichBlock.Paragraph -> {
                    RichSpanClickableText(
                        spans = block.spans,
                        textColor = textColor,
                        revealedSpoilers = revealedSpoilers,
                        onRevealSpoiler = { id -> revealedSpoilers = revealedSpoilers + id },
                        onOpenLink = { url ->
                            if (onLinkClick != null) {
                                onLinkClick(url)
                            } else {
                                runCatching { uriHandler.openUri(url) }
                            }
                        },
                        onMentionClick = onMentionClick,
                    )
                }

                is RichBlock.Quote -> {
                    val barColor = if (isMine) colors.outgoingReplyBar else colors.incomingReplyBar
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(IntrinsicSize.Min)
                            .clip(RoundedCornerShape(6.dp))
                            .background(barColor.copy(alpha = 0.12f))
                            .padding(end = 8.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .width(3.dp)
                                .fillMaxHeight()
                                .background(barColor),
                        )
                        Box(modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp)) {
                            RichSpanClickableText(
                                spans = block.spans,
                                textColor = textColor.copy(alpha = 0.9f),
                                revealedSpoilers = revealedSpoilers,
                                onRevealSpoiler = { id -> revealedSpoilers = revealedSpoilers + id },
                                onOpenLink = { url ->
                                    if (onLinkClick != null) {
                                        onLinkClick(url)
                                    } else {
                                        runCatching { uriHandler.openUri(url) }
                                    }
                                },
                                onMentionClick = onMentionClick,
                            )
                        }
                    }
                }

                is RichBlock.CodeBlock -> {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(colors.codeBlockBackground)
                            .padding(horizontal = 10.dp, vertical = 7.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = block.language.orEmpty().uppercase(),
                                color = colors.textSecondary,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Row(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .clickable { onCopyCode(block.code) }
                                    .padding(horizontal = 6.dp, vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    imageVector = VectogramIcons.Copy,
                                    contentDescription = stringResource(DesignR.string.chat_copy_code),
                                    tint = colors.linkColor,
                                    modifier = Modifier.size(13.dp),
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    text = stringResource(DesignR.string.chat_copy_code),
                                    color = colors.linkColor,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                        Box(
                    modifier = Modifier
                        .excludeFromSwipeBack()
                        .horizontalScroll(rememberScrollState()),
                ) {
                            Text(
                                text = block.code,
                                color = textColor,
                                style = TextStyle(
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 13.sp,
                                    lineHeight = 16.5.sp,
                                    platformStyle = PlatformTextStyle(includeFontPadding = false),
                                    lineHeightStyle = LineHeightStyle(
                                        alignment = LineHeightStyle.Alignment.Center,
                                        trim = LineHeightStyle.Trim.Both,
                                        mode = LineHeightStyle.Mode.Fixed,
                                    ),
                                ),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RichSpanClickableText(
    spans: List<RichSpan>,
    textColor: Color,
    revealedSpoilers: Set<Int>,
    onRevealSpoiler: (Int) -> Unit,
    onOpenLink: (String) -> Unit,
    onMentionClick: ((String) -> Unit)?,
    onBubbleClick: () -> Unit = {},
    onBubbleLongClick: () -> Unit = {},
    onTextLayout: (TextLayoutResult) -> Unit = {},
) {
    val colors = VectogramTheme.colors
    val spoilerHint = stringResource(DesignR.string.chat_spoiler_tap)
    var latestLayout by remember { mutableStateOf<TextLayoutResult?>(null) }
    val annotated: AnnotatedString = remember(spans, textColor, revealedSpoilers, colors) {
        buildAnnotatedString {
            spans.forEach { span ->
                val start = length
                val isHiddenSpoiler = span.spoilerId != null && span.spoilerId !in revealedSpoilers
                val displayText = if (isHiddenSpoiler) {
                    " ".repeat(span.text.length.coerceIn(4, 18))
                } else {
                    span.text
                }
                append(displayText)
                val end = length

                val decorations = buildList {
                    if (span.strikethrough) add(TextDecoration.LineThrough)
                    if (span.underline || (span.linkUrl != null && !isHiddenSpoiler)) {
                        add(TextDecoration.Underline)
                    }
                }

                val style = when {
                    isHiddenSpoiler -> SpanStyle(
                        color = colors.spoilerOverlay,
                        background = colors.spoilerOverlay,
                    )
                    span.inlineCode -> SpanStyle(
                        fontFamily = FontFamily.Monospace,
                        background = colors.codeBlockBackground,
                        color = textColor,
                        fontSize = 14.sp,
                    )
                    span.linkUrl != null -> SpanStyle(
                        color = colors.linkColor,
                        fontWeight = if (span.bold) FontWeight.Bold else FontWeight.Normal,
                        fontStyle = if (span.italic) FontStyle.Italic else FontStyle.Normal,
                        textDecoration = TextDecoration.combine(decorations),
                    )
                    span.isMention -> SpanStyle(
                        color = colors.linkColor,
                        fontWeight = FontWeight.Medium,
                        fontStyle = if (span.italic) FontStyle.Italic else FontStyle.Normal,
                    )
                    else -> SpanStyle(
                        color = textColor,
                        fontWeight = if (span.bold) FontWeight.Bold else FontWeight.Normal,
                        fontStyle = if (span.italic) FontStyle.Italic else FontStyle.Normal,
                        textDecoration = if (decorations.isEmpty()) null else TextDecoration.combine(decorations),
                    )
                }

                addStyle(style, start, end)

                val spoilerId = span.spoilerId
                if (isHiddenSpoiler) {
                    addStringAnnotation(TAG_SPOILER, requireNotNull(spoilerId).toString(), start, end)
                } else if (span.linkUrl != null) {
                    addStringAnnotation(TAG_URL, span.linkUrl, start, end)
                } else if (span.isMention) {
                    addStringAnnotation(TAG_MENTION, span.text, start, end)
                }
            }
        }
    }

    val hasUnrevealedSpoiler = spans.any { it.spoilerId != null && it.spoilerId !in revealedSpoilers }

    Column {
        Text(
            text = annotated,
            style = TextStyle(
                color = textColor,
                fontSize = 15.sp,
                lineHeight = 18.sp,
                platformStyle = PlatformTextStyle(includeFontPadding = false),
                lineHeightStyle = LineHeightStyle(
                    alignment = LineHeightStyle.Alignment.Center,
                    trim = LineHeightStyle.Trim.Both,
                    mode = LineHeightStyle.Mode.Fixed,
                ),
            ),
            onTextLayout = { result ->
                latestLayout = result
                onTextLayout(result)
            },
            modifier = Modifier.pointerInput(annotated, onBubbleClick, onBubbleLongClick) {
                detectTapGestures(
                    onTap = { pos ->
                        val lr = latestLayout
                        if (lr != null) {
                            val offset = lr.getOffsetForPosition(pos)
                            val spoilerAnn = annotated.getStringAnnotations(TAG_SPOILER, offset, offset).firstOrNull()
                            if (spoilerAnn != null) {
                                spoilerAnn.item.toIntOrNull()?.let(onRevealSpoiler)
                                return@detectTapGestures
                            }
                            val urlAnn = annotated.getStringAnnotations(TAG_URL, offset, offset).firstOrNull()
                            if (urlAnn != null) {
                                onOpenLink(urlAnn.item)
                                return@detectTapGestures
                            }
                            val mentionAnn = annotated.getStringAnnotations(TAG_MENTION, offset, offset).firstOrNull()
                            if (mentionAnn != null) {
                                onMentionClick?.invoke(mentionAnn.item)
                                return@detectTapGestures
                            }
                        }
                        onBubbleClick()
                    },
                    onLongPress = {
                        onBubbleLongClick()
                    },
                )
            },
        )
        if (hasUnrevealedSpoiler) {
            Text(
                text = spoilerHint,
                color = colors.textSecondary,
                fontSize = 11.sp,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
    }
}
