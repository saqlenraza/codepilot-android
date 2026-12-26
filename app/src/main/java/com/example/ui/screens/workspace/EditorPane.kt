package com.example.ui.screens.workspace

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.editor.DiffEngine
import com.example.editor.DiffHunk
import com.example.editor.DiffLine
import com.example.editor.SyntaxHighlighter
import com.example.ui.components.Chip
import com.example.ui.components.ChipVariant
import com.example.ui.components.EmptyState
import com.example.ui.components.IconAction
import com.example.ui.components.SecondaryButton
import com.example.ui.components.UnifiedDiffViewer
import com.example.ui.icons.AppIcons
import com.example.ui.theme.CodeTextStyle
import com.example.ui.theme.FlightDeckRadii
import com.example.ui.theme.FlightDeckTheme
import com.example.ui.theme.LocalSyntaxColors
import com.example.ui.theme.MonoMetaTextStyle
import com.example.ui.viewmodel.EditorTab

private val EditorControlShape = RoundedCornerShape(FlightDeckRadii.Control)

@Composable
fun EditorPane(
    openTabs: List<EditorTab>,
    activeTab: EditorTab?,
    showDiffView: Boolean,
    diffLines: List<DiffLine>,
    pendingHunks: List<DiffHunk> = emptyList(),
    onAcceptHunk: (String) -> Unit = {},
    onRejectHunk: (String) -> Unit = {},
    onAcceptAllHunks: () -> Unit = {},
    onRejectAllHunks: () -> Unit = {},
    onSelectTab: (String) -> Unit,
    onCloseTab: (String) -> Unit,
    onUpdateContent: (String) -> Unit,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    onSave: () -> Unit,
    onToggleDiff: () -> Unit,
    onFindReplace: (String, String, Boolean) -> Unit,
    onOpenExplorer: () -> Unit,
    onAskAiAboutFile: (action: String, relativePath: String) -> Unit = { _, _ -> }
) {
    val colors = FlightDeckTheme.colors
    val haptic = LocalHapticFeedback.current
    var showFindBar by remember { mutableStateOf(false) }
    var aiMenuOpen by remember { mutableStateOf(false) }
    var findQuery by remember { mutableStateOf("") }
    var replaceQuery by remember { mutableStateOf("") }

    if (activeTab == null) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(colors.canvas)
                .padding(20.dp),
            contentAlignment = Alignment.Center
        ) {
            EmptyState(
                icon = AppIcons.Code,
                title = "No file open",
                description = "Pick a file from Files to inspect or edit it here.",
                actionLabel = "Open files",
                onAction = onOpenExplorer
            )
        }
        return
    }

    val syntaxColors = LocalSyntaxColors.current
    var textFieldValue by remember(activeTab.relativePath) {
        mutableStateOf(
            TextFieldValue(
                text = activeTab.currentContent,
                selection = TextRange(activeTab.currentContent.length)
            )
        )
    }
    if (textFieldValue.text != activeTab.currentContent) {
        val clampedCursor = textFieldValue.selection.end.coerceIn(0, activeTab.currentContent.length)
        textFieldValue = TextFieldValue(
            text = activeTab.currentContent,
            selection = TextRange(clampedCursor)
        )
    }

    val cursorOffset = textFieldValue.selection.start.coerceIn(0, textFieldValue.text.length)
    val bracketPair = remember(textFieldValue.text, cursorOffset) {
        findMatchingBracketPair(textFieldValue.text, cursorOffset)
    }
    val visualTransformation = remember(activeTab.language, syntaxColors, bracketPair, cursorOffset / 512) {
        val matchHighlight = SpanStyle(
            background = colors.amber.copy(alpha = 0.28f),
            color = colors.amber,
            fontWeight = FontWeight.Bold
        )
        VisualTransformation { text ->
            val raw = text.text
            val styled = buildWindowedSyntaxText(
                raw = raw,
                language = activeTab.language,
                syntaxColors = syntaxColors,
                anchorOffset = cursorOffset,
                bracketPair = bracketPair,
                bracketSpanStyle = matchHighlight
            )
            TransformedText(styled, OffsetMapping.Identity)
        }
    }
    val lastToken = remember(textFieldValue.text, cursorOffset) {
        val beforeCursor = textFieldValue.text.substring(maxOf(0, cursorOffset - 32), cursorOffset)
        beforeCursor
            .substringAfterLast(' ')
            .substringAfterLast('\n')
            .substringAfterLast('\t')
            .substringAfterLast('(')
            .substringAfterLast('{')
            .substringAfterLast('.')
    }
    val completions = remember(activeTab.language, lastToken, textFieldValue.text.length) {
        SyntaxHighlighter.completionsFor(
            activeTab.language,
            lastToken.takeIf { it.length in 1..16 }.orEmpty(),
            textFieldValue.text
        )
    }

    fun insertAtCursor(insertText: String) {
        val current = textFieldValue
        val start = minOf(current.selection.start, current.selection.end).coerceIn(0, current.text.length)
        val end = maxOf(current.selection.start, current.selection.end).coerceIn(0, current.text.length)
        val nextText = buildString(current.text.length - (end - start) + insertText.length) {
            append(current.text, 0, start)
            append(insertText)
            append(current.text, end, current.text.length)
        }
        val nextCursor = start + insertText.length
        textFieldValue = TextFieldValue(text = nextText, selection = TextRange(nextCursor))
        onUpdateContent(nextText)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.canvas)
    ) {
        // Multi-file Tab Strip
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(colors.panel)
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 8.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            openTabs.forEach { tab ->
                val selected = tab.relativePath == activeTab.relativePath
                Surface(
                    shape = EditorControlShape,
                    color = if (selected) colors.amberTint else colors.panelAlt,
                    border = BorderStroke(1.dp, if (selected) colors.amber else colors.hairline),
                    tonalElevation = 0.dp,
                    shadowElevation = 0.dp,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 36.dp)
                        .clip(EditorControlShape)
                        .clickable { onSelectTab(tab.relativePath) }
                ) {
                    Row(
                        modifier = Modifier.padding(start = 10.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = if (tab.isDirty) "${tab.fileName} •" else tab.fileName,
                            style = MonoMetaTextStyle,
                            color = if (selected) colors.onAmberTint else colors.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        IconButton(
                            onClick = { onCloseTab(tab.relativePath) },
                            modifier = Modifier.size(24.dp)
                        ) {
                            Icon(
                                Icons.Filled.Close,
                                contentDescription = "Close ${tab.fileName}",
                                tint = if (selected) colors.onAmberTint else colors.textMuted,
                                modifier = Modifier.size(14.dp)
                            )
                        }
                    }
                }
            }
        }

        // Compact Editor Toolbar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(colors.panel)
                .padding(horizontal = 10.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Chip(
                label = if (activeTab.isDirty) "${activeTab.language.displayName} · Unsaved" else activeTab.language.displayName,
                variant = if (activeTab.isDirty) ChipVariant.Caution else ChipVariant.Neutral,
                showDot = activeTab.isDirty
            )
            Spacer(Modifier.weight(1f))
            Box {
                Chip(
                    label = "AI",
                    icon = AppIcons.AutoAwesome,
                    variant = ChipVariant.Selected,
                    onClick = { aiMenuOpen = true },
                    modifier = Modifier
                        .padding(end = 4.dp)
                        .testTag("editor_ai_actions_btn")
                )
                DropdownMenu(
                    expanded = aiMenuOpen,
                    onDismissRequest = { aiMenuOpen = false },
                    containerColor = colors.panelAlt
                ) {
                    DropdownMenuItem(
                        text = { Text("Explain this file", color = colors.textPrimary) },
                        onClick = {
                            aiMenuOpen = false
                            onAskAiAboutFile("explain", activeTab.relativePath)
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("Find & fix bugs", color = colors.textPrimary) },
                        onClick = {
                            aiMenuOpen = false
                            onAskAiAboutFile("fix", activeTab.relativePath)
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("Refactor & clean up", color = colors.textPrimary) },
                        onClick = {
                            aiMenuOpen = false
                            onAskAiAboutFile("refactor", activeTab.relativePath)
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("Add unit tests", color = colors.textPrimary) },
                        onClick = {
                            aiMenuOpen = false
                            onAskAiAboutFile("tests", activeTab.relativePath)
                        }
                    )
                }
            }
            IconAction(
                icon = AppIcons.Undo,
                tooltip = "Undo",
                enabled = activeTab.undoStack.isNotEmpty(),
                onClick = onUndo
            )
            IconAction(
                icon = AppIcons.Redo,
                tooltip = "Redo",
                enabled = activeTab.redoStack.isNotEmpty(),
                onClick = onRedo
            )
            IconAction(
                icon = AppIcons.FindReplace,
                tooltip = "Find and replace",
                selected = showFindBar,
                onClick = { showFindBar = !showFindBar }
            )
            IconAction(
                icon = AppIcons.CompareArrows,
                tooltip = "Toggle diff view",
                selected = showDiffView,
                onClick = onToggleDiff,
                modifier = Modifier.testTag("editor_diff_toggle_btn")
            )
            IconAction(
                icon = AppIcons.Save,
                tooltip = "Save file",
                selected = activeTab.isDirty,
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onSave()
                },
                modifier = Modifier.testTag("editor_save_btn")
            )
        }

        // Find & Replace Bar
        if (showFindBar) {
            HorizontalDivider(color = colors.hairline, thickness = 1.dp)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.panel)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = findQuery,
                        onValueChange = { findQuery = it },
                        label = { Text("Find") },
                        textStyle = CodeTextStyle,
                        singleLine = true,
                        shape = EditorControlShape,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = colors.amber,
                            unfocusedBorderColor = colors.hairline,
                            focusedContainerColor = colors.canvas,
                            unfocusedContainerColor = colors.canvas
                        ),
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = replaceQuery,
                        onValueChange = { replaceQuery = it },
                        label = { Text("Replace") },
                        textStyle = CodeTextStyle,
                        singleLine = true,
                        shape = EditorControlShape,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = colors.amber,
                            unfocusedBorderColor = colors.hairline,
                            focusedContainerColor = colors.canvas,
                            unfocusedContainerColor = colors.canvas
                        ),
                        modifier = Modifier.weight(1f)
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SecondaryButton(
                        text = "Replace one",
                        enabled = findQuery.isNotEmpty(),
                        onClick = { onFindReplace(findQuery, replaceQuery, false) },
                        modifier = Modifier.weight(1f)
                    )
                    SecondaryButton(
                        text = "Replace all",
                        enabled = findQuery.isNotEmpty(),
                        onClick = { onFindReplace(findQuery, replaceQuery, true) },
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }

        HorizontalDivider(color = colors.hairline, thickness = 1.dp)

        // Main Buffer or Cursor-Style Inline Hunk Diff View
        if (showDiffView || pendingHunks.isNotEmpty()) {
            val hunksToShow = if (pendingHunks.isNotEmpty()) {
                pendingHunks
            } else {
                remember(activeTab.originalContent, activeTab.currentContent) {
                    DiffEngine.computeDiffHunks(activeTab.originalContent, activeTab.currentContent)
                }
            }
            if (hunksToShow.isNotEmpty()) {
                InlineDiffHunkViewer(
                    fileName = activeTab.fileName,
                    hunks = hunksToShow,
                    onAcceptHunk = onAcceptHunk,
                    onRejectHunk = onRejectHunk,
                    onAcceptAll = onAcceptAllHunks,
                    onRejectAll = onRejectAllHunks,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                )
            } else {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(12.dp)
                ) {
                    Text(
                        text = "Unsaved diff · ${activeTab.relativePath}",
                        style = MonoMetaTextStyle,
                        color = colors.amber
                    )
                    Spacer(Modifier.height(8.dp))
                    UnifiedDiffViewer(lines = diffLines)
                }
            }
        } else {
            val linesCount = remember(activeTab.currentContent) {
                maxOf(1, activeTab.currentContent.count { it == '\n' } + 1)
            }
            val verticalScroll = rememberScrollState()
            val horizontalScroll = rememberScrollState()
            Row(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .background(colors.canvas)
                    .verticalScroll(verticalScroll)
            ) {
                // Synchronized Line Numbers Gutter with full-height right border divider
                val dividerColor = colors.hairline
                Column(
                    modifier = Modifier
                        .background(colors.panel)
                        .drawBehind {
                            val stroke = 1.dp.toPx()
                            drawLine(
                                color = dividerColor,
                                start = Offset(size.width - stroke / 2f, 0f),
                                end = Offset(size.width - stroke / 2f, size.height),
                                strokeWidth = stroke
                            )
                        }
                        .padding(horizontal = 10.dp, vertical = 10.dp),
                    horizontalAlignment = Alignment.End
                ) {
                    val gutterText = remember(linesCount) {
                        (1..linesCount).joinToString("\n")
                    }
                    Text(
                        text = gutterText,
                        style = CodeTextStyle,
                        color = colors.textMuted.copy(alpha = 0.7f)
                    )
                }

                // Editable Syntax-Highlighted Code Canvas
                BasicTextField(
                    value = textFieldValue,
                    onValueChange = { incoming ->
                        val previous = textFieldValue
                        val adjusted = applyCursorAutoIndent(previous, incoming)
                        textFieldValue = adjusted
                        if (adjusted.text != previous.text) {
                            onUpdateContent(adjusted.text)
                        }
                    },
                    textStyle = CodeTextStyle.copy(color = colors.textPrimary),
                    cursorBrush = SolidColor(colors.amber),
                    visualTransformation = visualTransformation,
                    modifier = Modifier
                        .weight(1f)
                        .horizontalScroll(horizontalScroll)
                        .padding(10.dp)
                        .testTag("code_editor_input")
                )
            }

            HorizontalDivider(color = colors.hairline, thickness = 1.dp)

            // Completion & Quick Indentation Strip
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.panel)
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Chip(
                    label = "Tab",
                    icon = AppIcons.SpaceBar,
                    variant = ChipVariant.Neutral,
                    onClick = { insertAtCursor("  ") }
                )
                completions.forEach { suggestion ->
                    Surface(
                        onClick = {
                            val suffix = if (lastToken.isNotEmpty() && suggestion.startsWith(lastToken, ignoreCase = true)) {
                                suggestion.drop(lastToken.length)
                            } else {
                                suggestion
                            }
                            insertAtCursor(suffix)
                        },
                        shape = EditorControlShape,
                        color = colors.panelAlt,
                        border = BorderStroke(1.dp, colors.hairline),
                        tonalElevation = 0.dp,
                        shadowElevation = 0.dp,
                        modifier = Modifier.defaultMinSize(minHeight = 36.dp)
                    ) {
                        Box(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = suggestion,
                                style = MonoMetaTextStyle,
                                color = colors.textPrimary,
                                maxLines = 1
                            )
                        }
                    }
                }
            }
        }
    }
}

private const val MAX_SYNTAX_HIGHLIGHT_CHARS = 35_000

private fun applyCursorAutoIndent(
    previous: TextFieldValue,
    incoming: TextFieldValue
): TextFieldValue {
    if (incoming.text.length != previous.text.length + 1) return incoming
    if (!incoming.selection.collapsed) return incoming
    val cursor = incoming.selection.start
    if (cursor <= 0 || cursor > incoming.text.length) return incoming
    if (incoming.text[cursor - 1] != '\n') return incoming

    val lineStart = incoming.text.lastIndexOf('\n', startIndex = (cursor - 2).coerceAtLeast(0))
        .let { if (it < 0) 0 else it + 1 }
    val prevLine = incoming.text.substring(lineStart, cursor - 1)
    val baseIndent = prevLine.takeWhile { it == ' ' || it == '\t' }
    val extraIndent = if (prevLine.trimEnd().endsWith("{") || prevLine.trimEnd().endsWith(":")) "  " else ""
    val fullIndent = baseIndent + extraIndent
    if (fullIndent.isEmpty()) return incoming

    val nextText = buildString(incoming.text.length + fullIndent.length) {
        append(incoming.text, 0, cursor)
        append(fullIndent)
        append(incoming.text, cursor, incoming.text.length)
    }
    return incoming.copy(
        text = nextText,
        selection = TextRange(cursor + fullIndent.length)
    )
}

private fun buildWindowedSyntaxText(
    raw: String,
    language: com.example.editor.CodeLanguage,
    syntaxColors: com.example.ui.theme.SyntaxColors,
    anchorOffset: Int,
    bracketPair: Pair<Int, Int>?,
    bracketSpanStyle: SpanStyle
): AnnotatedString {
    val builder = if (raw.length <= MAX_SYNTAX_HIGHLIGHT_CHARS) {
        AnnotatedString.Builder(SyntaxHighlighter.highlight(raw, language, syntaxColors))
    } else {
        // Viewport-aware sliding window for large (2,000+ line) files so scrolling/typing stays fluid
        val windowRadius = 10_000
        val winStart = (anchorOffset - windowRadius).coerceAtLeast(0).let { idx ->
            if (idx == 0) 0 else (raw.lastIndexOf('\n', idx).takeIf { it >= 0 }?.plus(1) ?: 0)
        }
        val winEnd = (anchorOffset + windowRadius).coerceAtMost(raw.length).let { idx ->
            if (idx >= raw.length) raw.length else (raw.indexOf('\n', idx).takeIf { it >= 0 } ?: raw.length)
        }
        val out = AnnotatedString.Builder(raw)
        if (winEnd > winStart) {
            val highlightedSlice = SyntaxHighlighter.highlight(
                raw.substring(winStart, winEnd),
                language,
                syntaxColors
            )
            highlightedSlice.spanStyles.forEach { span ->
                out.addStyle(span.item, winStart + span.start, winStart + span.end)
            }
        }
        out
    }

    if (bracketPair != null) {
        val (firstIdx, secondIdx) = bracketPair
        if (firstIdx in 0 until raw.length) {
            builder.addStyle(bracketSpanStyle, firstIdx, firstIdx + 1)
        }
        if (secondIdx in 0 until raw.length) {
            builder.addStyle(bracketSpanStyle, secondIdx, secondIdx + 1)
        }
    }
    return builder.toAnnotatedString()
}

internal fun findMatchingBracketPair(text: String, cursor: Int): Pair<Int, Int>? {
    if (text.isEmpty()) return null
    val candidates = listOf(cursor - 1, cursor).filter { it in text.indices }
    for (pos in candidates) {
        val ch = text[pos]
        val openToClose = mapOf('(' to ')', '{' to '}', '[' to ']')
        val closeToOpen = mapOf(')' to '(', '}' to '{', ']' to '[')
        if (ch in openToClose) {
            val target = openToClose[ch] ?: continue
            var depth = 0
            val limit = minOf(text.length, pos + 16_000)
            for (i in pos until limit) {
                when (text[i]) {
                    ch -> depth++
                    target -> {
                        depth--
                        if (depth == 0) return pos to i
                    }
                }
            }
        } else if (ch in closeToOpen) {
            val target = closeToOpen[ch] ?: continue
            var depth = 0
            val limit = maxOf(0, pos - 16_000)
            for (i in pos downTo limit) {
                when (text[i]) {
                    ch -> depth++
                    target -> {
                        depth--
                        if (depth == 0) return i to pos
                    }
                }
            }
        }
    }
    return null
}
