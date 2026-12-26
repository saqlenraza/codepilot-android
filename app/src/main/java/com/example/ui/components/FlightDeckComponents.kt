package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.ui.icons.AppIcons
import com.example.ui.theme.FlightDeckRadii
import com.example.ui.theme.FlightDeckTheme

// ============================================================================
// Flight Deck Shared Design System Components
// Radii: strictly 12.dp (controls/cards) and 20.dp (sheets/dialogs/large panels)
// Depth: Panel vs Midnight/Cloud contrast + 1dp Hairline border, zero shadows
// ============================================================================

private val ControlShape = RoundedCornerShape(FlightDeckRadii.Control)
private val SheetShape = RoundedCornerShape(FlightDeckRadii.Sheet)

@Composable
fun PrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    loading: Boolean = false,
    icon: ImageVector? = null
) {
    val colors = FlightDeckTheme.colors
    val haptic = LocalHapticFeedback.current
    Button(
        onClick = {
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            onClick()
        },
        enabled = enabled && !loading,
        modifier = modifier.defaultMinSize(minHeight = 48.dp),
        shape = ControlShape,
        elevation = ButtonDefaults.buttonElevation(
            defaultElevation = 0.dp,
            pressedElevation = 0.dp,
            focusedElevation = 0.dp,
            hoveredElevation = 0.dp,
            disabledElevation = 0.dp
        ),
        colors = ButtonDefaults.buttonColors(
            containerColor = colors.amber,
            contentColor = colors.onAmber,
            disabledContainerColor = colors.panelAlt,
            disabledContentColor = colors.textMuted
        ),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp)
    ) {
        if (loading) {
            CircularProgressIndicator(
                modifier = Modifier.size(16.dp),
                strokeWidth = 2.dp,
                color = colors.onAmber
            )
            Spacer(Modifier.width(8.dp))
        } else if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(18.dp)
            )
            Spacer(Modifier.width(8.dp))
        }
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
fun SecondaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: ImageVector? = null
) {
    val colors = FlightDeckTheme.colors
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.defaultMinSize(minHeight = 48.dp),
        shape = ControlShape,
        border = BorderStroke(1.dp, if (enabled) colors.hairline else colors.hairline.copy(alpha = 0.5f)),
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = colors.panel,
            contentColor = colors.textPrimary,
            disabledContainerColor = colors.panel.copy(alpha = 0.6f),
            disabledContentColor = colors.textMuted
        ),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp)
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
                tint = if (enabled) colors.textPrimary else colors.textMuted
            )
            Spacer(Modifier.width(8.dp))
        }
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
fun DestructiveButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    filled: Boolean = true,
    icon: ImageVector? = null
) {
    val colors = FlightDeckTheme.colors
    val haptic = LocalHapticFeedback.current
    if (filled) {
        Button(
            onClick = {
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                onClick()
            },
            enabled = enabled,
            modifier = modifier.defaultMinSize(minHeight = 48.dp),
            shape = ControlShape,
            elevation = ButtonDefaults.buttonElevation(
                defaultElevation = 0.dp,
                pressedElevation = 0.dp,
                focusedElevation = 0.dp,
                hoveredElevation = 0.dp,
                disabledElevation = 0.dp
            ),
            colors = ButtonDefaults.buttonColors(
                containerColor = colors.error,
                contentColor = colors.onError,
                disabledContainerColor = colors.panelAlt,
                disabledContentColor = colors.textMuted
            ),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp)
        ) {
            if (icon != null) {
                Icon(imageVector = icon, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
            }
            Text(
                text = text,
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    } else {
        OutlinedButton(
            onClick = {
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                onClick()
            },
            enabled = enabled,
            modifier = modifier.defaultMinSize(minHeight = 48.dp),
            shape = ControlShape,
            border = BorderStroke(1.dp, if (enabled) colors.error else colors.hairline),
            colors = ButtonDefaults.outlinedButtonColors(
                containerColor = colors.errorTint,
                contentColor = colors.error,
                disabledContainerColor = colors.panel,
                disabledContentColor = colors.textMuted
            ),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp)
        ) {
            if (icon != null) {
                Icon(imageVector = icon, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
            }
            Text(
                text = text,
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/**
 * Accessible icon action control:
 * Always guarantees a 48dp minimum touch target, and either shows an inline visible [label]
 * or attaches a long-press [TooltipBox] using [tooltip] plus TalkBack contentDescription.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun IconAction(
    icon: ImageVector,
    tooltip: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    label: String? = null,
    selected: Boolean = false,
    destructive: Boolean = false,
    enabled: Boolean = true
) {
    val colors = FlightDeckTheme.colors
    val tint = when {
        !enabled -> colors.textMuted.copy(alpha = 0.5f)
        destructive -> colors.error
        selected -> colors.amber
        else -> colors.textPrimary
    }
    val containerColor = when {
        selected -> colors.amberTint
        destructive -> colors.errorTint
        else -> Color.Transparent
    }
    val border = when {
        selected -> BorderStroke(1.dp, colors.amber.copy(alpha = 0.55f))
        destructive -> BorderStroke(1.dp, colors.error.copy(alpha = 0.4f))
        else -> null
    }

    val actionBody: @Composable () -> Unit = {
        Surface(
            onClick = onClick,
            enabled = enabled,
            modifier = modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
            shape = ControlShape,
            color = containerColor,
            border = border,
            tonalElevation = 0.dp,
            shadowElevation = 0.dp
        ) {
            Row(
                modifier = Modifier.padding(
                    horizontal = if (label != null) 12.dp else 12.dp,
                    vertical = 10.dp
                ),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = if (label == null) tooltip else null,
                    tint = tint,
                    modifier = Modifier.size(20.dp)
                )
                if (label != null) {
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelLarge,
                        color = tint,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }

    if (label == null) {
        TooltipBox(
            positionProvider = TooltipDefaults.rememberPlainTooltipPositionProvider(),
            tooltip = {
                PlainTooltip(
                    containerColor = colors.panelAlt,
                    contentColor = colors.textPrimary
                ) {
                    Text(text = tooltip, style = MaterialTheme.typography.labelMedium)
                }
            },
            state = rememberTooltipState()
        ) {
            actionBody()
        }
    } else {
        actionBody()
    }
}

/**
 * Flight Deck Toggle with a clearly visible OFF track + border + high-contrast thumb
 * in both Dark and Light themes.
 */
@Composable
fun Toggle(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    val colors = FlightDeckTheme.colors
    val haptic = LocalHapticFeedback.current
    Switch(
        checked = checked,
        onCheckedChange = onCheckedChange?.let { cb ->
            { next ->
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                cb(next)
            }
        },
        enabled = enabled,
        modifier = modifier,
        colors = SwitchDefaults.colors(
            checkedThumbColor = colors.onAmber,
            checkedTrackColor = colors.amber,
            checkedBorderColor = colors.amber,
            uncheckedThumbColor = colors.toggleOffThumb,
            uncheckedTrackColor = colors.toggleOffTrack,
            uncheckedBorderColor = colors.toggleOffBorder,
            disabledCheckedThumbColor = colors.textMuted,
            disabledCheckedTrackColor = colors.panelAlt,
            disabledCheckedBorderColor = colors.hairline,
            disabledUncheckedThumbColor = colors.textMuted.copy(alpha = 0.5f),
            disabledUncheckedTrackColor = colors.panel,
            disabledUncheckedBorderColor = colors.hairline.copy(alpha = 0.6f)
        )
    )
}

enum class ChipVariant {
    Neutral,
    Selected,
    Success,
    Caution,
    Error
}

/**
 * Flight Deck Chip:
 * Neutral by default; Amber tint when Selected; Runway Green for Success;
 * Caution outline/tint for risky states; Signal Red for Error. Sentence case only.
 */
@Composable
fun Chip(
    label: String,
    modifier: Modifier = Modifier,
    variant: ChipVariant = ChipVariant.Neutral,
    icon: ImageVector? = null,
    showDot: Boolean = false,
    onClick: (() -> Unit)? = null
) {
    val colors = FlightDeckTheme.colors
    val (bg, fg, borderColor) = when (variant) {
        ChipVariant.Neutral -> Triple(colors.panelAlt, colors.textMuted, colors.hairline)
        ChipVariant.Selected -> Triple(colors.amberTint, colors.onAmberTint, colors.amber)
        ChipVariant.Success -> Triple(colors.successTint, colors.success, colors.success.copy(alpha = 0.45f))
        ChipVariant.Caution -> Triple(colors.cautionTint, colors.caution, colors.cautionOutline)
        ChipVariant.Error -> Triple(colors.errorTint, colors.error, colors.error.copy(alpha = 0.55f))
    }

    val chipContent: @Composable () -> Unit = {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (showDot) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(fg)
                )
            }
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = fg,
                    modifier = Modifier.size(14.dp)
                )
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = fg,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }

    if (onClick != null) {
        Surface(
            onClick = onClick,
            modifier = modifier.defaultMinSize(minHeight = 36.dp),
            shape = ControlShape,
            color = bg,
            border = BorderStroke(1.dp, borderColor),
            tonalElevation = 0.dp,
            shadowElevation = 0.dp,
            content = chipContent
        )
    } else {
        Surface(
            modifier = modifier,
            shape = ControlShape,
            color = bg,
            border = BorderStroke(1.dp, borderColor),
            tonalElevation = 0.dp,
            shadowElevation = 0.dp,
            content = chipContent
        )
    }
}

/**
 * Flight Deck Panel:
 * Depth strictly from Panel vs Midnight/Cloud contrast + 1dp Hairline border, zero shadows.
 * Radius is 12.dp by default, or 20.dp when [large] is true.
 */
@Composable
fun Panel(
    modifier: Modifier = Modifier,
    large: Boolean = false,
    elevated: Boolean = false,
    borderColor: Color? = null,
    contentPadding: PaddingValues = PaddingValues(16.dp),
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val colors = FlightDeckTheme.colors
    val shape = if (large) SheetShape else ControlShape
    val bg = if (elevated) colors.panelAlt else colors.panel
    val stroke = BorderStroke(1.dp, borderColor ?: colors.hairline)

    if (onClick != null) {
        Surface(
            onClick = onClick,
            modifier = modifier,
            shape = shape,
            color = bg,
            border = stroke,
            tonalElevation = 0.dp,
            shadowElevation = 0.dp
        ) {
            Column(modifier = Modifier.padding(contentPadding), content = content)
        }
    } else {
        Surface(
            modifier = modifier,
            shape = shape,
            color = bg,
            border = stroke,
            tonalElevation = 0.dp,
            shadowElevation = 0.dp
        ) {
            Column(modifier = Modifier.padding(contentPadding), content = content)
        }
    }
}

/**
 * Flight Deck EmptyState:
 * Calm illustration/icon, clear title, concise sentence, and one inviting primary CTA.
 */
@Composable
fun EmptyState(
    title: String,
    description: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    showBrandMark: Boolean = false,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null
) {
    val colors = FlightDeckTheme.colors
    val spacing = FlightDeckTheme.spacing

    Panel(
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = spacing.xl, vertical = spacing.xl)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(spacing.sm)
        ) {
            if (showBrandMark) {
                CodePilotMark(size = 44.dp, contentDescription = null)
            } else if (icon != null) {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(ControlShape)
                        .background(colors.panelAlt)
                        .border(1.dp, colors.hairline, ControlShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = colors.amber,
                        modifier = Modifier.size(24.dp)
                    )
                }
            }
            Spacer(Modifier.height(spacing.xs))
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                color = colors.textPrimary,
                textAlign = TextAlign.Center
            )
            Text(
                text = description,
                style = MaterialTheme.typography.bodyLarge,
                color = colors.textMuted,
                textAlign = TextAlign.Center
            )
            if (actionLabel != null && onAction != null) {
                Spacer(Modifier.height(spacing.sm))
                PrimaryButton(text = actionLabel, onClick = onAction)
            }
        }
    }
}

/**
 * Flight Deck ErrorBanner:
 * Explains what happened and what to do next ([fixHint]), with a Signal Red edge bar.
 */
@Composable
fun ErrorBanner(
    message: String,
    fixHint: String? = null,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null
) {
    val colors = FlightDeckTheme.colors
    val spacing = FlightDeckTheme.spacing

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = ControlShape,
        color = colors.errorTint,
        border = BorderStroke(1.dp, colors.error.copy(alpha = 0.5f)),
        tonalElevation = 0.dp,
        shadowElevation = 0.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Min)
        ) {
            Box(
                modifier = Modifier
                    .width(4.dp)
                    .fillMaxHeight()
                    .background(colors.error)
            )
            Row(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = spacing.md, vertical = spacing.md),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(spacing.md)
            ) {
                Icon(
                    imageVector = AppIcons.ErrorOutline,
                    contentDescription = "Error",
                    tint = colors.error,
                    modifier = Modifier.size(20.dp)
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = message,
                        style = MaterialTheme.typography.titleSmall,
                        color = colors.textPrimary
                    )
                    if (!fixHint.isNullOrBlank()) {
                        Text(
                            text = fixHint,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textMuted
                        )
                    }
                }
                if (actionLabel != null && onAction != null) {
                    Box(
                        modifier = Modifier
                            .clip(ControlShape)
                            .clickable(role = Role.Button, onClick = onAction)
                            .defaultMinSize(minHeight = 48.dp)
                            .padding(horizontal = 10.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = actionLabel,
                            style = MaterialTheme.typography.labelLarge,
                            color = colors.error,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1
                        )
                    }
                }
            }
        }
    }
}

/**
 * Flight Deck ConfirmDialog:
 * 20dp Panel surface with Hairline border, clear sentence-case copy, and
 * Primary or Destructive confirmation button.
 */
@Composable
fun ConfirmDialog(
    title: String,
    message: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    dismissLabel: String = "Cancel",
    destructive: Boolean = false
) {
    val colors = FlightDeckTheme.colors
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = SheetShape,
        containerColor = colors.panel,
        tonalElevation = 0.dp,
        title = {
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                color = colors.textPrimary
            )
        },
        text = {
            Text(
                text = message,
                style = MaterialTheme.typography.bodyLarge,
                color = colors.textMuted
            )
        },
        confirmButton = {
            if (destructive) {
                DestructiveButton(text = confirmLabel, onClick = onConfirm)
            } else {
                PrimaryButton(text = confirmLabel, onClick = onConfirm)
            }
        },
        dismissButton = {
            SecondaryButton(text = dismissLabel, onClick = onDismiss)
        }
    )
}
