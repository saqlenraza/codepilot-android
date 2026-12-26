package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.theme.CodeTextStyle
import com.example.ui.theme.FlightDeckColors
import com.example.ui.theme.FlightDeckRadii
import com.example.ui.theme.FlightDeckTheme
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.MonoMetaTextStyle
import com.example.ui.theme.SpaceGroteskFontFamily
import kotlinx.coroutines.delay

enum class MarkdownTableAlign { LEFT, CENTER, RIGHT }

data class MarkdownListItem(
    val marker: String,
    val content: String,
    val indentLevel: Int = 0,
    val checked: Boolean? = null
)

sealed class MarkdownBlock {
    data class Heading(val level: Int, val text: String) : MarkdownBlock()
    data class Paragraph(val text: String) : MarkdownBlock()
    data class CodeBlock(val language: String, val code: String) : MarkdownBlock()
    data class BulletList(val items: List<MarkdownListItem>) : MarkdownBlock()
    data class OrderedList(val items: List<MarkdownListItem>) : MarkdownBlock()
    data class Blockquote(val text: String) : MarkdownBlock()
    data class Table(
        val headers: List<String>,
        val alignments: List<MarkdownTableAlign>,
        val rows: List<List<String>>
    ) : MarkdownBlock()
    data object HorizontalRule : MarkdownBlock()
}

private val HEADING_REGEX = Regex("""^\s*(#{1,6})\s+(.+?)\s*#*\s*$""")
private val STANDALONE_BOLD_HEADING_REGEX = Regex("""^\s*\*\*([^*\n]{2,110})\*\*:?\s*$""")
private val HR_REGEX = Regex("""^\s*(?:-{3,}|\*{3,}|_{3,})\s*$""")
private val FENCE_START_REGEX = Regex("""^\s*(```+|~~~+)\s*([A-Za-z0-9_+#.-]*)\s*$""")
private val BULLET_ITEM_REGEX = Regex("""^(\s*)[-*+•]\s+(.*)$""")
private val ORDERED_ITEM_REGEX = Regex("""^(\s*)(\d+)[.)]\s+(.*)$""")
private val TASK_PREFIX_REGEX = Regex("""^\[( |x|X)]\s+(.*)$""")
private val TABLE_SEPARATOR_CELL_REGEX = Regex("""^:?-{2,}:?$""")

internal fun parseMarkdownBlocks(rawMarkdown: String): List<MarkdownBlock> {
    val normalized = rawMarkdown.replace("\r\n", "\n").replace("\r", "\n")
    if (normalized.isBlank()) return emptyList()

    val lines = normalized.split("\n")
    val blocks = mutableListOf<MarkdownBlock>()
    var i = 0

    while (i < lines.size) {
        val line = lines[i]
        val trimmed = line.trim()

        if (trimmed.isEmpty()) {
            i++
            continue
        }

        // 1. Fenced code block (``` or ~~~)
        val fenceMatch = FENCE_START_REGEX.matchEntire(line)
        if (fenceMatch != null) {
            val fenceChars = fenceMatch.groupValues[1]
            val fenceChar = fenceChars[0]
            val minLen = fenceChars.length
            val language = fenceMatch.groupValues[2].trim()
            val codeLines = mutableListOf<String>()
            i++
            while (i < lines.size) {
                val closeTrim = lines[i].trim()
                if (closeTrim.length >= minLen && closeTrim.all { it == fenceChar }) {
                    i++
                    break
                }
                codeLines.add(lines[i])
                i++
            }
            blocks.add(MarkdownBlock.CodeBlock(language = language, code = codeLines.joinToString("\n")))
            continue
        }

        // 2. ATX Heading (# .. ######)
        val headingMatch = HEADING_REGEX.matchEntire(line)
        if (headingMatch != null) {
            val level = headingMatch.groupValues[1].length.coerceIn(1, 6)
            val text = headingMatch.groupValues[2].trim()
            blocks.add(MarkdownBlock.Heading(level = level, text = text))
            i++
            continue
        }

        // 3. Horizontal rule (---, ***, ___)
        if (HR_REGEX.matches(line)) {
            blocks.add(MarkdownBlock.HorizontalRule)
            i++
            continue
        }

        // 4. GFM Pipe Table (header row + separator row + 0..N body rows)
        if (i + 1 < lines.size && isTableHeaderAndSeparator(lines[i], lines[i + 1])) {
            val headers = splitTableRow(lines[i])
            val alignments = parseTableAlignments(lines[i + 1], headers.size)
            val rows = mutableListOf<List<String>>()
            i += 2
            while (i < lines.size) {
                val rowLine = lines[i]
                if (rowLine.isBlank() || !rowLine.contains('|')) break
                if (HEADING_REGEX.matches(rowLine) || FENCE_START_REGEX.matches(rowLine)) break
                val rawCells = splitTableRow(rowLine)
                if (rawCells.isEmpty()) break
                val padded = List(headers.size) { col -> rawCells.getOrElse(col) { "" } }
                rows.add(padded)
                i++
            }
            blocks.add(MarkdownBlock.Table(headers = headers, alignments = alignments, rows = rows))
            continue
        }

        // 5. Blockquote (> ...)
        if (trimmed.startsWith(">")) {
            val quoteLines = mutableListOf<String>()
            while (i < lines.size && lines[i].trim().startsWith(">")) {
                quoteLines.add(lines[i].trim().removePrefix(">").removePrefix(" "))
                i++
            }
            blocks.add(MarkdownBlock.Blockquote(quoteLines.joinToString("\n").trim()))
            continue
        }

        // 6. Bullet list (-, *, +, •)
        if (BULLET_ITEM_REGEX.matches(line)) {
            val items = mutableListOf<MarkdownListItem>()
            while (i < lines.size) {
                val m = BULLET_ITEM_REGEX.matchEntire(lines[i]) ?: break
                val indent = (m.groupValues[1].length / 2).coerceIn(0, 3)
                val body = m.groupValues[2].trim()
                val taskMatch = TASK_PREFIX_REGEX.matchEntire(body)
                if (taskMatch != null) {
                    val isChecked = taskMatch.groupValues[1].equals("x", ignoreCase = true)
                    items.add(
                        MarkdownListItem(
                            marker = if (isChecked) "✓" else "○",
                            content = taskMatch.groupValues[2].trim(),
                            indentLevel = indent,
                            checked = isChecked
                        )
                    )
                } else {
                    items.add(MarkdownListItem(marker = "•", content = body, indentLevel = indent))
                }
                i++
            }
            blocks.add(MarkdownBlock.BulletList(items))
            continue
        }

        // 7. Ordered list (1. ..., 2) ...)
        if (ORDERED_ITEM_REGEX.matches(line)) {
            val items = mutableListOf<MarkdownListItem>()
            while (i < lines.size) {
                val m = ORDERED_ITEM_REGEX.matchEntire(lines[i]) ?: break
                val indent = (m.groupValues[1].length / 2).coerceIn(0, 3)
                val num = m.groupValues[2]
                val body = m.groupValues[3].trim()
                items.add(MarkdownListItem(marker = "$num.", content = body, indentLevel = indent))
                i++
            }
            blocks.add(MarkdownBlock.OrderedList(items))
            continue
        }

        // 8. Standalone bold heading line (e.g. "**What changed**" on its own line)
        val prevIsBlankOrStart = i == 0 || lines[i - 1].isBlank()
        val nextIsBlankOrStructure = i + 1 >= lines.size ||
            lines[i + 1].isBlank() ||
            BULLET_ITEM_REGEX.matches(lines[i + 1]) ||
            ORDERED_ITEM_REGEX.matches(lines[i + 1]) ||
            FENCE_START_REGEX.matches(lines[i + 1]) ||
            (i + 2 < lines.size && isTableHeaderAndSeparator(lines[i + 1], lines[i + 2]))
        val boldHeadingMatch = if (prevIsBlankOrStart && nextIsBlankOrStructure) {
            STANDALONE_BOLD_HEADING_REGEX.matchEntire(line)
        } else {
            null
        }
        if (boldHeadingMatch != null && !boldHeadingMatch.groupValues[1].contains("**")) {
            val headingText = boldHeadingMatch.groupValues[1].trim()
            blocks.add(MarkdownBlock.Heading(level = 3, text = headingText))
            i++
            continue
        }

        // 9. Paragraph (collect consecutive text lines until a block boundary)
        val paraLines = mutableListOf<String>()
        while (i < lines.size) {
            val cur = lines[i]
            if (cur.isBlank()) break
            if (paraLines.isNotEmpty() && isBlockBoundaryStart(lines, i)) break
            paraLines.add(cur.trimEnd())
            i++
        }
        if (paraLines.isNotEmpty()) {
            blocks.add(MarkdownBlock.Paragraph(paraLines.joinToString("\n")))
        } else {
            i++
        }
    }

    return blocks
}

private fun isBlockBoundaryStart(lines: List<String>, idx: Int): Boolean {
    val line = lines[idx]
    val trimmed = line.trim()
    if (trimmed.isEmpty()) return true
    if (FENCE_START_REGEX.matches(line)) return true
    if (HEADING_REGEX.matches(line)) return true
    if (HR_REGEX.matches(line)) return true
    if (trimmed.startsWith(">")) return true
    if (BULLET_ITEM_REGEX.matches(line)) return true
    if (ORDERED_ITEM_REGEX.matches(line)) return true
    if (idx + 1 < lines.size && isTableHeaderAndSeparator(line, lines[idx + 1])) return true
    return false
}

internal fun isTableHeaderAndSeparator(headerLine: String, separatorLine: String): Boolean {
    if (!headerLine.contains('|') || !separatorLine.contains('|')) return false
    val headerCells = splitTableRow(headerLine)
    val sepCells = splitTableRow(separatorLine)
    if (headerCells.isEmpty() || sepCells.isEmpty()) return false
    if (headerCells.size != sepCells.size && !(headerCells.size >= 2 && sepCells.size >= 2)) return false
    return sepCells.all { cell ->
        val clean = cell.replace(" ", "")
        TABLE_SEPARATOR_CELL_REGEX.matches(clean)
    }
}

internal fun splitTableRow(rawLine: String): List<String> {
    var line = rawLine.trim()
    if (line.startsWith("|")) line = line.substring(1)
    if (line.endsWith("|") && !line.endsWith("\\|")) line = line.dropLast(1)
    if (line.isBlank()) return emptyList()

    val cells = mutableListOf<String>()
    val current = StringBuilder()
    var inInlineCode = false
    var idx = 0
    while (idx < line.length) {
        val ch = line[idx]
        if (ch == '\\' && idx + 1 < line.length && line[idx + 1] == '|') {
            current.append('|')
            idx += 2
            continue
        }
        if (ch == '`') {
            inInlineCode = !inInlineCode
            current.append(ch)
            idx++
            continue
        }
        if (ch == '|' && !inInlineCode) {
            cells.add(current.toString().trim())
            current.clear()
            idx++
            continue
        }
        current.append(ch)
        idx++
    }
    cells.add(current.toString().trim())
    return cells
}

private fun parseTableAlignments(separatorLine: String, columnCount: Int): List<MarkdownTableAlign> {
    val sepCells = splitTableRow(separatorLine)
    return List(columnCount) { idx ->
        val token = sepCells.getOrElse(idx) { "---" }.replace(" ", "")
        when {
            token.startsWith(":") && token.endsWith(":") -> MarkdownTableAlign.CENTER
            token.endsWith(":") -> MarkdownTableAlign.RIGHT
            else -> MarkdownTableAlign.LEFT
        }
    }
}

internal fun stripInlineMarkdownForWidth(text: String): String {
    return text
        .replace(Regex("""\[([^\]]+)]\([^)]+\)"""), "$1")
        .replace("***", "")
        .replace("**", "")
        .replace("~~", "")
        .replace("`", "")
}

internal fun buildInlineMarkdownAnnotatedString(
    text: String,
    codeBg: Color,
    codeFg: Color,
    linkColor: Color,
    baseFontWeight: FontWeight = FontWeight.Normal
): AnnotatedString = buildAnnotatedString {
    appendInlineMarkdown(
        builder = this,
        src = text,
        codeBg = codeBg,
        codeFg = codeFg,
        linkColor = linkColor,
        baseFontWeight = baseFontWeight
    )
}

private fun appendInlineMarkdown(
    builder: AnnotatedString.Builder,
    src: String,
    codeBg: Color,
    codeFg: Color,
    linkColor: Color,
    baseFontWeight: FontWeight = FontWeight.Normal
) {
    val n = src.length
    var i = 0
    while (i < n) {
        val ch = src[i]

        // Escaped markdown punctuation (\*, \`, \_, \|, \\)
        if (ch == '\\' && i + 1 < n && src[i + 1] in charArrayOf('*', '_', '`', '~', '[', ']', '(', ')', '|', '\\', '#')) {
            builder.append(src[i + 1])
            i += 2
            continue
        }

        // Inline code: `code` (supports ``double backticks`` too)
        if (ch == '`') {
            var ticks = 0
            while (i + ticks < n && src[i + ticks] == '`') ticks++
            val delimiter = "`".repeat(ticks)
            val closeIdx = src.indexOf(delimiter, i + ticks)
            if (closeIdx > i + ticks) {
                val codeContent = src.substring(i + ticks, closeIdx).trim()
                val start = builder.length
                builder.append(" $codeContent ")
                builder.addStyle(
                    SpanStyle(
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = 13.sp,
                        fontWeight = baseFontWeight,
                        color = codeFg,
                        background = codeBg
                    ),
                    start,
                    builder.length
                )
                i = closeIdx + ticks
                continue
            }
        }

        // Bold + Italic: ***text***
        if (src.startsWith("***", i)) {
            val closeIdx = findClosingMarker(src, i + 3, "***")
            if (closeIdx > i + 3) {
                val start = builder.length
                appendInlineMarkdown(builder, src.substring(i + 3, closeIdx), codeBg, codeFg, linkColor, FontWeight.Bold)
                builder.addStyle(SpanStyle(fontWeight = FontWeight.Bold, fontStyle = FontStyle.Italic), start, builder.length)
                i = closeIdx + 3
                continue
            }
        }

        // Bold: **text** or __text__
        if (src.startsWith("**", i) || (src.startsWith("__", i) && isWordBoundaryBefore(src, i))) {
            val marker = src.substring(i, i + 2)
            val closeIdx = findClosingMarker(src, i + 2, marker)
            if (closeIdx > i + 2 && (marker == "**" || isWordBoundaryAfter(src, closeIdx + 2))) {
                val start = builder.length
                appendInlineMarkdown(builder, src.substring(i + 2, closeIdx), codeBg, codeFg, linkColor, FontWeight.SemiBold)
                builder.addStyle(SpanStyle(fontWeight = FontWeight.SemiBold), start, builder.length)
                i = closeIdx + 2
                continue
            }
        }

        // Strikethrough: ~~text~~
        if (src.startsWith("~~", i)) {
            val closeIdx = findClosingMarker(src, i + 2, "~~")
            if (closeIdx > i + 2) {
                val start = builder.length
                appendInlineMarkdown(builder, src.substring(i + 2, closeIdx), codeBg, codeFg, linkColor, baseFontWeight)
                builder.addStyle(SpanStyle(textDecoration = TextDecoration.LineThrough), start, builder.length)
                i = closeIdx + 2
                continue
            }
        }

        // Italic: *text* or _text_ (avoiding snake_case_identifiers and spaces immediately after opening)
        if ((ch == '*' || (ch == '_' && isWordBoundaryBefore(src, i))) &&
            i + 1 < n && !src[i + 1].isWhitespace() && src[i + 1] != ch
        ) {
            val marker = ch.toString()
            val closeIdx = findClosingSingleMarker(src, i + 1, ch)
            if (closeIdx > i + 1 && (ch == '*' || isWordBoundaryAfter(src, closeIdx + 1))) {
                val start = builder.length
                appendInlineMarkdown(builder, src.substring(i + 1, closeIdx), codeBg, codeFg, linkColor, baseFontWeight)
                builder.addStyle(SpanStyle(fontStyle = FontStyle.Italic), start, builder.length)
                i = closeIdx + 1
                continue
            }
        }

        // Markdown link: [label](url)
        if (ch == '[') {
            val closeBracket = src.indexOf(']', i + 1)
            if (closeBracket > i + 1 && closeBracket + 1 < n && src[closeBracket + 1] == '(') {
                val closeParen = src.indexOf(')', closeBracket + 2)
                if (closeParen > closeBracket + 2) {
                    val label = src.substring(i + 1, closeBracket)
                    val start = builder.length
                    appendInlineMarkdown(builder, label, codeBg, codeFg, linkColor, baseFontWeight)
                    builder.addStyle(
                        SpanStyle(
                            color = linkColor,
                            textDecoration = TextDecoration.Underline
                        ),
                        start,
                        builder.length
                    )
                    i = closeParen + 1
                    continue
                }
            }
        }

        builder.append(ch)
        i++
    }
}

private fun findClosingMarker(src: String, start: Int, marker: String): Int {
    var idx = start
    while (idx < src.length) {
        if (src[idx] == '`') {
            val closeTick = src.indexOf('`', idx + 1)
            if (closeTick > idx) {
                idx = closeTick + 1
                continue
            }
        }
        if (src.startsWith(marker, idx) && idx > start && !src[idx - 1].isWhitespace()) {
            return idx
        }
        idx++
    }
    return -1
}

private fun findClosingSingleMarker(src: String, start: Int, marker: Char): Int {
    var idx = start
    while (idx < src.length) {
        if (src[idx] == '`') {
            val closeTick = src.indexOf('`', idx + 1)
            if (closeTick > idx) {
                idx = closeTick + 1
                continue
            }
        }
        if (src[idx] == marker && (idx + 1 >= src.length || src[idx + 1] != marker) && !src[idx - 1].isWhitespace()) {
            return idx
        }
        idx++
    }
    return -1
}

private fun isWordBoundaryBefore(src: String, idx: Int): Boolean {
    if (idx <= 0) return true
    val prev = src[idx - 1]
    return !prev.isLetterOrDigit()
}

private fun isWordBoundaryAfter(src: String, idx: Int): Boolean {
    if (idx >= src.length) return true
    val next = src[idx]
    return !next.isLetterOrDigit()
}

@Composable
fun MarkdownMessageContent(
    markdown: String,
    modifier: Modifier = Modifier,
    isStreaming: Boolean = false
) {
    val colors = FlightDeckTheme.colors
    val blocks = remember(markdown) { parseMarkdownBlocks(markdown) }
    val codeBg = colors.panelAlt
    val codeFg = colors.amber
    val linkColor = colors.amber

    SelectionContainer {
        Column(
            modifier = modifier
                .fillMaxWidth()
                .testTag("markdown_message_content"),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            blocks.forEachIndexed { idx, block ->
                val isLast = idx == blocks.lastIndex
                when (block) {
                    is MarkdownBlock.Heading -> {
                        MarkdownHeadingBlock(
                            level = block.level,
                            text = if (isStreaming && isLast) "${block.text} ▍" else block.text,
                            colors = colors,
                            codeBg = codeBg,
                            codeFg = codeFg,
                            linkColor = linkColor
                        )
                    }

                    is MarkdownBlock.Paragraph -> {
                        val content = if (isStreaming && isLast) "${block.text} ▍" else block.text
                        val annotated = remember(content, codeBg, codeFg, linkColor) {
                            buildInlineMarkdownAnnotatedString(content, codeBg, codeFg, linkColor)
                        }
                        Text(
                            text = annotated,
                            style = MaterialTheme.typography.bodyLarge,
                            color = colors.textPrimary,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    is MarkdownBlock.CodeBlock -> {
                        MarkdownCodeBlockView(
                            language = block.language,
                            code = if (isStreaming && isLast) "${block.code} ▍" else block.code,
                            colors = colors
                        )
                    }

                    is MarkdownBlock.BulletList -> {
                        MarkdownListBlock(
                            items = block.items,
                            colors = colors,
                            codeBg = codeBg,
                            codeFg = codeFg,
                            linkColor = linkColor,
                            appendCursorOnLast = isStreaming && isLast
                        )
                    }

                    is MarkdownBlock.OrderedList -> {
                        MarkdownListBlock(
                            items = block.items,
                            colors = colors,
                            codeBg = codeBg,
                            codeFg = codeFg,
                            linkColor = linkColor,
                            appendCursorOnLast = isStreaming && isLast
                        )
                    }

                    is MarkdownBlock.Blockquote -> {
                        val content = if (isStreaming && isLast) "${block.text} ▍" else block.text
                        val annotated = remember(content, codeBg, codeFg, linkColor) {
                            buildInlineMarkdownAnnotatedString(content, codeBg, codeFg, linkColor)
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(IntrinsicSize.Min)
                                .clip(RoundedCornerShape(8.dp))
                                .background(colors.panel)
                        ) {
                            Box(
                                modifier = Modifier
                                    .width(3.dp)
                                    .fillMaxHeight()
                                    .background(colors.amber)
                            )
                            Text(
                                text = annotated,
                                style = MaterialTheme.typography.bodyMedium,
                                color = colors.textMuted,
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(horizontal = 12.dp, vertical = 8.dp)
                            )
                        }
                    }

                    is MarkdownBlock.Table -> {
                        MarkdownTableView(
                            table = block,
                            colors = colors,
                            codeBg = codeBg,
                            codeFg = codeFg,
                            linkColor = linkColor
                        )
                    }

                    MarkdownBlock.HorizontalRule -> {
                        HorizontalDivider(
                            color = colors.hairline,
                            thickness = 1.dp,
                            modifier = Modifier.padding(vertical = 4.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MarkdownHeadingBlock(
    level: Int,
    text: String,
    colors: FlightDeckColors,
    codeBg: Color,
    codeFg: Color,
    linkColor: Color
) {
    val headingStyle: TextStyle = when (level) {
        1 -> TextStyle(
            fontFamily = SpaceGroteskFontFamily,
            fontWeight = FontWeight.Bold,
            fontSize = 20.sp,
            lineHeight = 26.sp,
            letterSpacing = (-0.3).sp
        )
        2 -> TextStyle(
            fontFamily = SpaceGroteskFontFamily,
            fontWeight = FontWeight.SemiBold,
            fontSize = 18.sp,
            lineHeight = 24.sp,
            letterSpacing = (-0.2).sp
        )
        3 -> MaterialTheme.typography.titleSmall.copy(
            fontWeight = FontWeight.SemiBold,
            fontSize = 16.sp,
            lineHeight = 22.sp
        )
        else -> MaterialTheme.typography.labelLarge.copy(
            fontWeight = FontWeight.SemiBold,
            fontSize = 14.sp,
            lineHeight = 20.sp
        )
    }
    val annotated = remember(text, codeBg, codeFg, linkColor) {
        buildInlineMarkdownAnnotatedString(
            text = text,
            codeBg = codeBg,
            codeFg = codeFg,
            linkColor = linkColor,
            baseFontWeight = FontWeight.SemiBold
        )
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = if (level <= 2) 4.dp else 2.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Text(
            text = annotated,
            style = headingStyle,
            color = colors.textPrimary,
            modifier = Modifier.testTag("markdown_heading_h$level")
        )
        if (level <= 2) {
            HorizontalDivider(color = colors.hairline.copy(alpha = 0.7f), thickness = 1.dp)
        }
    }
}

@Composable
private fun MarkdownListBlock(
    items: List<MarkdownListItem>,
    colors: FlightDeckColors,
    codeBg: Color,
    codeFg: Color,
    linkColor: Color,
    appendCursorOnLast: Boolean
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        items.forEachIndexed { idx, item ->
            val raw = if (appendCursorOnLast && idx == items.lastIndex) "${item.content} ▍" else item.content
            val annotated = remember(raw, codeBg, codeFg, linkColor) {
                buildInlineMarkdownAnnotatedString(raw, codeBg, codeFg, linkColor)
            }
            val markerColor = when (item.checked) {
                true -> colors.success
                false -> colors.textMuted
                null -> colors.amber
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = (item.indentLevel * 14).dp),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = item.marker,
                    style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
                    color = markerColor,
                    modifier = Modifier.padding(top = 0.dp)
                )
                Text(
                    text = annotated,
                    style = MaterialTheme.typography.bodyLarge,
                    color = colors.textPrimary,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun MarkdownCodeBlockView(
    language: String,
    code: String,
    colors: FlightDeckColors
) {
    val clipboard = LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }

    LaunchedEffect(copied) {
        if (copied) {
            delay(1_500L)
            copied = false
        }
    }

    Surface(
        shape = RoundedCornerShape(FlightDeckRadii.Control),
        color = colors.canvas,
        border = BorderStroke(1.dp, colors.hairline),
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("markdown_code_block")
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.panel)
                    .padding(start = 12.dp, end = 6.dp, top = 2.dp, bottom = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = language.ifBlank { "code" }.lowercase(),
                    style = MonoMetaTextStyle,
                    color = colors.textMuted
                )
                TextButton(
                    onClick = {
                        clipboard.setText(AnnotatedString(code))
                        copied = true
                    }
                ) {
                    if (copied) {
                        Icon(
                            Icons.Filled.Check,
                            contentDescription = "Copied",
                            tint = colors.success,
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                    }
                    Text(
                        text = if (copied) "Copied" else "Copy",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (copied) colors.success else colors.amber
                    )
                }
            }
            HorizontalDivider(color = colors.hairline, thickness = 1.dp)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 10.dp)
            ) {
                Text(
                    text = code,
                    style = CodeTextStyle,
                    color = colors.textPrimary
                )
            }
        }
    }
}

@Composable
private fun MarkdownTableView(
    table: MarkdownBlock.Table,
    colors: FlightDeckColors,
    codeBg: Color,
    codeFg: Color,
    linkColor: Color
) {
    val colWidths: List<Dp> = remember(table) {
        List(table.headers.size) { colIdx ->
            val headerLen = stripInlineMarkdownForWidth(table.headers.getOrElse(colIdx) { "" }).length
            val maxRowLen = table.rows.maxOfOrNull { row ->
                stripInlineMarkdownForWidth(row.getOrElse(colIdx) { "" }).length
            } ?: 0
            val bestChars = maxOf(headerLen, maxRowLen)
            val computed = (bestChars * 8.5f + 28f).coerceIn(92f, 224f)
            computed.dp
        }
    }

    Surface(
        shape = RoundedCornerShape(FlightDeckRadii.Control),
        color = colors.panel,
        border = BorderStroke(1.dp, colors.hairline),
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("markdown_table")
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
        ) {
            Column(modifier = Modifier.width(IntrinsicSize.Max)) {
                // Header Row
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(IntrinsicSize.Min)
                        .background(colors.panelAlt)
                ) {
                    table.headers.forEachIndexed { colIdx, header ->
                        val align = table.alignments.getOrElse(colIdx) { MarkdownTableAlign.LEFT }
                        val annotated = remember(header, codeBg, codeFg, linkColor) {
                            buildInlineMarkdownAnnotatedString(
                                text = header,
                                codeBg = colors.canvas,
                                codeFg = codeFg,
                                linkColor = linkColor,
                                baseFontWeight = FontWeight.SemiBold
                            )
                        }
                        Box(
                            modifier = Modifier
                                .width(colWidths[colIdx])
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            contentAlignment = align.toBoxAlignment()
                        ) {
                            Text(
                                text = annotated,
                                style = MaterialTheme.typography.labelLarge,
                                color = colors.textPrimary,
                                textAlign = align.toTextAlign()
                            )
                        }
                        if (colIdx < table.headers.lastIndex) {
                            Box(
                                modifier = Modifier
                                    .width(1.dp)
                                    .fillMaxHeight()
                                    .background(colors.hairline)
                            )
                        }
                    }
                }

                HorizontalDivider(color = colors.hairline, thickness = 1.dp)

                // Body Rows
                table.rows.forEachIndexed { rowIdx, rowCells ->
                    val rowBg = if (rowIdx % 2 == 1) {
                        colors.canvas.copy(alpha = 0.45f)
                    } else {
                        colors.panel
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(IntrinsicSize.Min)
                            .background(rowBg)
                    ) {
                        table.headers.indices.forEach { colIdx ->
                            val cellText = rowCells.getOrElse(colIdx) { "" }
                            val align = table.alignments.getOrElse(colIdx) { MarkdownTableAlign.LEFT }
                            val annotated = remember(cellText, codeBg, codeFg, linkColor) {
                                buildInlineMarkdownAnnotatedString(
                                    text = cellText,
                                    codeBg = codeBg,
                                    codeFg = codeFg,
                                    linkColor = linkColor
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .width(colWidths[colIdx])
                                    .padding(horizontal = 12.dp, vertical = 9.dp),
                                contentAlignment = align.toBoxAlignment()
                            ) {
                                Text(
                                    text = annotated,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = colors.textPrimary,
                                    textAlign = align.toTextAlign()
                                )
                            }
                            if (colIdx < table.headers.lastIndex) {
                                Box(
                                    modifier = Modifier
                                        .width(1.dp)
                                        .fillMaxHeight()
                                        .background(colors.hairline.copy(alpha = 0.65f))
                                )
                            }
                        }
                    }
                    if (rowIdx < table.rows.lastIndex) {
                        HorizontalDivider(
                            color = colors.hairline.copy(alpha = 0.7f),
                            thickness = 1.dp
                        )
                    }
                }
            }
        }
    }
}

private fun MarkdownTableAlign.toTextAlign(): TextAlign = when (this) {
    MarkdownTableAlign.LEFT -> TextAlign.Start
    MarkdownTableAlign.CENTER -> TextAlign.Center
    MarkdownTableAlign.RIGHT -> TextAlign.End
}

private fun MarkdownTableAlign.toBoxAlignment(): Alignment = when (this) {
    MarkdownTableAlign.LEFT -> Alignment.CenterStart
    MarkdownTableAlign.CENTER -> Alignment.Center
    MarkdownTableAlign.RIGHT -> Alignment.CenterEnd
}
