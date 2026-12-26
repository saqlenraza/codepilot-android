package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.agent.ApprovalDecision
import com.example.agent.PendingApprovalRequest
import com.example.agent.PendingHooksTrustRequest
import com.example.agent.RiskLevel
import com.example.editor.DiffLine
import com.example.editor.DiffLineType
import com.example.ui.icons.AppIcons
import com.example.ui.theme.CodeTextStyle
import com.example.ui.theme.FlightDeckRadii
import com.example.ui.theme.FlightDeckTheme
import com.example.ui.theme.LocalSyntaxColors
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val CardShape = RoundedCornerShape(FlightDeckRadii.Control)
private val DialogShape = RoundedCornerShape(FlightDeckRadii.Sheet)

@Composable
fun IdeCard(
    modifier: Modifier = Modifier,
    containerColor: Color = FlightDeckTheme.colors.panel,
    borderColor: Color = FlightDeckTheme.colors.hairline,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    if (onClick != null) {
        Surface(
            onClick = onClick,
            modifier = modifier,
            shape = CardShape,
            color = containerColor,
            border = BorderStroke(1.dp, borderColor),
            tonalElevation = 0.dp,
            shadowElevation = 0.dp
        ) {
            Column(modifier = Modifier.padding(14.dp), content = content)
        }
    } else {
        Surface(
            modifier = modifier,
            shape = CardShape,
            color = containerColor,
            border = BorderStroke(1.dp, borderColor),
            tonalElevation = 0.dp,
            shadowElevation = 0.dp
        ) {
            Column(modifier = Modifier.padding(14.dp), content = content)
        }
    }
}

@Composable
fun StatusPill(
    label: String,
    color: Color,
    modifier: Modifier = Modifier,
    dot: Boolean = true
) {
    Row(
        modifier = modifier
            .clip(CardShape)
            .background(color.copy(alpha = 0.14f))
            .border(1.dp, color.copy(alpha = 0.42f), CardShape)
            .padding(horizontal = 9.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        if (dot) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(color)
            )
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = color,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
fun SectionHeader(
    title: String,
    subtitle: String? = null,
    trailing: (@Composable () -> Unit)? = null
) {
    val colors = FlightDeckTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                color = colors.textPrimary
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textMuted
                )
            }
        }
        trailing?.invoke()
    }
}

@Composable
fun EmptyStateCard(
    icon: ImageVector,
    title: String,
    description: String,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null
) {
    EmptyState(
        title = title,
        description = description,
        icon = icon,
        actionLabel = actionLabel,
        onAction = onAction
    )
}

@Composable
fun UnifiedDiffViewer(
    lines: List<DiffLine>,
    modifier: Modifier = Modifier
) {
    val syntax = LocalSyntaxColors.current
    val colors = FlightDeckTheme.colors
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(CardShape)
            .background(colors.canvas)
            .border(1.dp, colors.hairline, CardShape)
            .horizontalScroll(rememberScrollState())
            .padding(vertical = 6.dp)
    ) {
        if (lines.isEmpty()) {
            Text(
                text = "No differences detected.",
                style = CodeTextStyle,
                color = colors.textMuted,
                modifier = Modifier.padding(12.dp)
            )
        } else {
            lines.take(250).forEach { line ->
                val (bg, fg, prefix) = when (line.type) {
                    DiffLineType.ADDED -> Triple(syntax.diffAddBg, syntax.diffAddText, "+")
                    DiffLineType.REMOVED -> Triple(syntax.diffDelBg, syntax.diffDelText, "-")
                    DiffLineType.CONTEXT -> Triple(Color.Transparent, colors.textPrimary, " ")
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(bg)
                        .padding(horizontal = 8.dp, vertical = 1.dp)
                ) {
                    Text(
                        text = "${line.oldLineNumber?.toString()?.padStart(3) ?: "   "} ${line.newLineNumber?.toString()?.padStart(3) ?: "   "} $prefix ",
                        style = CodeTextStyle,
                        color = colors.textMuted
                    )
                    Text(text = line.text, style = CodeTextStyle, color = fg)
                }
            }
        }
    }
}

@Composable
fun PermissionApprovalDialog(
    request: PendingApprovalRequest,
    onDecision: (ApprovalDecision) -> Unit
) {
    val colors = FlightDeckTheme.colors
    val riskVariant = when (request.riskLevel) {
        RiskLevel.HIGH -> ChipVariant.Error
        RiskLevel.MEDIUM -> ChipVariant.Caution
        RiskLevel.LOW -> ChipVariant.Success
    }
    val riskColor = when (request.riskLevel) {
        RiskLevel.HIGH -> colors.error
        RiskLevel.MEDIUM -> colors.caution
        RiskLevel.LOW -> colors.success
    }
    AlertDialog(
        onDismissRequest = { onDecision(ApprovalDecision.DENY) },
        shape = DialogShape,
        containerColor = colors.panel,
        tonalElevation = 0.dp,
        icon = {
            Icon(
                imageVector = if (request.riskLevel == RiskLevel.HIGH) Icons.Filled.Warning else AppIcons.Security,
                contentDescription = request.riskLevel.label,
                tint = riskColor
            )
        },
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = request.actionTitle,
                    style = MaterialTheme.typography.titleLarge,
                    color = colors.textPrimary
                )
                Chip(label = request.riskLevel.label, variant = riskVariant, showDot = true)
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 320.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "Target: ${request.target}",
                    style = MaterialTheme.typography.labelLarge,
                    color = colors.textPrimary
                )
                Surface(
                    shape = CardShape,
                    color = colors.panelAlt,
                    border = BorderStroke(1.dp, colors.hairline),
                    tonalElevation = 0.dp,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = request.commandOrDetail,
                        style = CodeTextStyle,
                        color = colors.textPrimary,
                        modifier = Modifier.padding(10.dp)
                    )
                }
                if (!request.diffPreview.isNullOrBlank()) {
                    Text(
                        text = "Diff preview",
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.textMuted
                    )
                    Surface(
                        shape = CardShape,
                        color = colors.canvas,
                        border = BorderStroke(1.dp, colors.hairline),
                        tonalElevation = 0.dp,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = request.diffPreview,
                            style = CodeTextStyle,
                            color = colors.textPrimary,
                            modifier = Modifier.padding(8.dp)
                        )
                    }
                }
                if (request.domain != null) {
                    Text(
                        text = "In Ask mode, approving this domain allows further fetches from ${request.domain} in this session.",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textMuted
                    )
                }
                Spacer(Modifier.height(4.dp))
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    val cmdLabel = if (request.domain != null) {
                        "Always allow this domain (${request.domain})"
                    } else {
                        "Always allow this command"
                    }
                    SecondaryButton(
                        text = cmdLabel,
                        onClick = { onDecision(ApprovalDecision.ALWAYS_ALLOW_COMMAND) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("always_allow_command_button")
                    )
                    if (request.projectId.isNotBlank() && request.isInsideProject) {
                        SecondaryButton(
                            text = "Always allow in this project",
                            onClick = { onDecision(ApprovalDecision.ALWAYS_ALLOW_IN_PROJECT) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("always_allow_project_button")
                        )
                    }
                }
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (request.riskLevel == RiskLevel.HIGH) {
                    DestructiveButton(
                        text = "Allow once",
                        onClick = { onDecision(ApprovalDecision.APPROVE_ONCE) },
                        modifier = Modifier.testTag("approve_once_button")
                    )
                } else {
                    PrimaryButton(
                        text = "Allow once",
                        onClick = { onDecision(ApprovalDecision.APPROVE_ONCE) },
                        modifier = Modifier.testTag("approve_once_button")
                    )
                }
            }
        },
        dismissButton = {
            TextButton(
                onClick = { onDecision(ApprovalDecision.DENY) },
                modifier = Modifier.testTag("deny_permission_button")
            ) {
                Text("Deny", fontWeight = FontWeight.SemiBold, color = colors.textMuted)
            }
        }
    )
}

@Composable
fun HooksTrustDialog(
    request: PendingHooksTrustRequest,
    onDecision: (Boolean) -> Unit
) {
    val colors = FlightDeckTheme.colors
    AlertDialog(
        onDismissRequest = { onDecision(false) },
        shape = DialogShape,
        containerColor = colors.panel,
        tonalElevation = 0.dp,
        icon = {
            Icon(
                imageVector = Icons.Filled.Warning,
                contentDescription = "Project hooks warning",
                tint = colors.caution
            )
        },
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "Trust project hooks?",
                    style = MaterialTheme.typography.titleLarge,
                    color = colors.textPrimary
                )
                Text(
                    text = "${request.projectName} · SHA-256 ${request.sha256.take(12)}",
                    style = CodeTextStyle,
                    color = colors.textMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 320.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "This project defines commands in .codepilot/hooks.json. Only trust hooks from projects you know.",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textMuted
                )
                request.rules.forEachIndexed { idx, rule ->
                    Surface(
                        shape = CardShape,
                        color = colors.panelAlt,
                        border = BorderStroke(1.dp, colors.hairline),
                        tonalElevation = 0.dp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("hooks_trust_rule_$idx")
                    ) {
                        Column(
                            modifier = Modifier.padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(
                                text = "${rule.event.label} · match: ${rule.match}",
                                style = MaterialTheme.typography.labelMedium,
                                color = colors.textMuted
                            )
                            Text(
                                text = rule.run,
                                style = CodeTextStyle,
                                color = colors.textPrimary
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            PrimaryButton(
                text = "Trust these hooks",
                onClick = { onDecision(true) },
                modifier = Modifier.testTag("hooks_trust_approve_btn")
            )
        },
        dismissButton = {
            TextButton(
                onClick = { onDecision(false) },
                modifier = Modifier.testTag("hooks_trust_deny_btn")
            ) {
                Text("Don't run", fontWeight = FontWeight.SemiBold, color = colors.textMuted)
            }
        }
    )
}

fun formatRelativeTime(timestampMs: Long): String {
    val diff = System.currentTimeMillis() - timestampMs
    return when {
        diff < 60_000L -> "Just now"
        diff < 3_600_000L -> "${diff / 60_000L}m ago"
        diff < 86_400_000L -> "${diff / 3_600_000L}h ago"
        else -> SimpleDateFormat("MMM d, HH:mm", Locale.getDefault()).format(Date(timestampMs))
    }
}
