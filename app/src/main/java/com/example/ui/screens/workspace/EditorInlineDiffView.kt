package com.example.ui.screens.workspace

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.editor.DiffHunk
import com.example.editor.DiffHunkStatus
import com.example.editor.DiffLineType
import com.example.ui.components.Chip
import com.example.ui.components.ChipVariant
import com.example.ui.theme.CodeTextStyle
import com.example.ui.theme.FlightDeckRadii
import com.example.ui.theme.FlightDeckTheme
import com.example.ui.theme.MonoMetaTextStyle

/**
 * Cursor-style inline hunk-level diff viewer with per-hunk Accept / Reject buttons
 * and top-bar Accept All / Reject All controls backed by CheckpointManager.
 */
@Composable
fun InlineDiffHunkViewer(
    fileName: String,
    hunks: List<DiffHunk>,
    onAcceptHunk: (String) -> Unit,
    onRejectHunk: (String) -> Unit,
    onAcceptAll: () -> Unit,
    onRejectAll: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = FlightDeckTheme.colors
    val controlShape = RoundedCornerShape(FlightDeckRadii.Control)

    val pendingCount = hunks.count { it.status == DiffHunkStatus.PENDING }
    val acceptedCount = hunks.count { it.status == DiffHunkStatus.ACCEPTED }
    val rejectedCount = hunks.count { it.status == DiffHunkStatus.REJECTED }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(colors.canvas)
    ) {
        // Top-bar summary + Accept All / Reject All
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(colors.panel)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Review changes · $fileName",
                    style = MaterialTheme.typography.titleSmall,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "${hunks.size} hunk(s) · $pendingCount pending · $acceptedCount accepted · $rejectedCount rejected",
                    style = MonoMetaTextStyle,
                    color = colors.textMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Surface(
                onClick = onRejectAll,
                shape = controlShape,
                color = colors.errorTint,
                border = BorderStroke(1.dp, colors.error.copy(alpha = 0.5f)),
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("diff_reject_all_btn")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = null,
                        tint = colors.error,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = "Reject all",
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.error
                    )
                }
            }
            Surface(
                onClick = onAcceptAll,
                shape = controlShape,
                color = colors.success.copy(alpha = 0.16f),
                border = BorderStroke(1.dp, colors.success.copy(alpha = 0.6f)),
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("diff_accept_all_btn")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Check,
                        contentDescription = null,
                        tint = colors.success,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = "Accept all",
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.success
                    )
                }
            }
        }
        HorizontalDivider(color = colors.hairline, thickness = 1.dp)

        if (hunks.isEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = "No differences between saved and current buffer.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.textMuted
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(hunks, key = { it.id }) { hunk ->
                    DiffHunkCard(
                        hunk = hunk,
                        onAccept = { onAcceptHunk(hunk.id) },
                        onReject = { onRejectHunk(hunk.id) }
                    )
                }
                item { Spacer(Modifier.height(16.dp)) }
            }
        }
    }
}

@Composable
private fun DiffHunkCard(
    hunk: DiffHunk,
    onAccept: () -> Unit,
    onReject: () -> Unit
) {
    val colors = FlightDeckTheme.colors
    val controlShape = RoundedCornerShape(FlightDeckRadii.Control)
    val borderColor = when (hunk.status) {
        DiffHunkStatus.ACCEPTED -> colors.success.copy(alpha = 0.65f)
        DiffHunkStatus.REJECTED -> colors.error.copy(alpha = 0.55f)
        DiffHunkStatus.PENDING -> colors.hairline
    }

    Surface(
        shape = controlShape,
        color = colors.panel,
        border = BorderStroke(1.dp, borderColor),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("diff_hunk_card_${hunk.index}")
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.panelAlt)
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = hunk.header,
                    style = MonoMetaTextStyle,
                    color = colors.amber,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Chip(
                    label = "+${hunk.addedCount} -${hunk.removedCount}",
                    variant = when (hunk.status) {
                        DiffHunkStatus.ACCEPTED -> ChipVariant.Success
                        DiffHunkStatus.REJECTED -> ChipVariant.Error
                        DiffHunkStatus.PENDING -> ChipVariant.Neutral
                    }
                )
            }

            // Inline red / green hunk lines
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
            ) {
                hunk.lines.forEach { line ->
                    val bg = when (line.type) {
                        DiffLineType.ADDED -> colors.success.copy(alpha = 0.14f)
                        DiffLineType.REMOVED -> colors.error.copy(alpha = 0.14f)
                        DiffLineType.CONTEXT -> colors.canvas
                    }
                    val prefix = when (line.type) {
                        DiffLineType.ADDED -> "+"
                        DiffLineType.REMOVED -> "-"
                        DiffLineType.CONTEXT -> " "
                    }
                    val fg = when (line.type) {
                        DiffLineType.ADDED -> colors.success
                        DiffLineType.REMOVED -> colors.error
                        DiffLineType.CONTEXT -> colors.textPrimary
                    }
                    val lineNumLabel = (line.newLineNumber ?: line.oldLineNumber)?.toString().orEmpty().padStart(4, ' ')
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(bg)
                            .padding(horizontal = 8.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = lineNumLabel,
                            style = MonoMetaTextStyle,
                            color = colors.textMuted,
                            modifier = Modifier.width(38.dp)
                        )
                        Text(
                            text = "$prefix ${line.text}",
                            style = CodeTextStyle,
                            color = fg,
                            softWrap = false
                        )
                    }
                }
            }

            HorizontalDivider(color = colors.hairline, thickness = 1.dp)

            // Per-hunk Accept / Reject action bar (48dp touch targets)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    onClick = onReject,
                    shape = controlShape,
                    color = if (hunk.status == DiffHunkStatus.REJECTED) colors.errorTint else colors.panelAlt,
                    border = BorderStroke(
                        1.dp,
                        if (hunk.status == DiffHunkStatus.REJECTED) colors.error else colors.hairline
                    ),
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("diff_reject_hunk_${hunk.index}")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = "Reject hunk ${hunk.index + 1}",
                            tint = colors.error,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = if (hunk.status == DiffHunkStatus.REJECTED) "Rejected" else "Reject",
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.error
                        )
                    }
                }
                Surface(
                    onClick = onAccept,
                    shape = controlShape,
                    color = if (hunk.status == DiffHunkStatus.ACCEPTED) {
                        colors.success.copy(alpha = 0.22f)
                    } else {
                        colors.panelAlt
                    },
                    border = BorderStroke(
                        1.dp,
                        if (hunk.status == DiffHunkStatus.ACCEPTED) colors.success else colors.hairline
                    ),
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("diff_accept_hunk_${hunk.index}")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Check,
                            contentDescription = "Accept hunk ${hunk.index + 1}",
                            tint = colors.success,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = if (hunk.status == DiffHunkStatus.ACCEPTED) "Accepted" else "Accept",
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.success
                        )
                    }
                }
            }
        }
    }
}
