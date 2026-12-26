package com.example.ui.screens.workspace

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.runtime.ManagedProcess
import com.example.runtime.ProcessStatus
import com.example.runtime.RuntimeVerificationEntry
import com.example.ui.components.Chip
import com.example.ui.components.ChipVariant
import com.example.ui.components.DestructiveButton
import com.example.ui.components.IconAction
import com.example.ui.components.Panel
import com.example.ui.components.PrimaryButton
import com.example.ui.components.SecondaryButton
import com.example.ui.icons.AppIcons
import com.example.ui.theme.CodeTextStyle
import com.example.ui.theme.FlightDeckRadii
import com.example.ui.theme.FlightDeckTheme
import com.example.ui.theme.MonoMetaTextStyle

private val RuntimeControlShape = RoundedCornerShape(FlightDeckRadii.Control)
private val RuntimeSheetShape = RoundedCornerShape(FlightDeckRadii.Sheet)

@Composable
fun RuntimeVerificationDialog(
    results: List<RuntimeVerificationEntry>,
    isRunning: Boolean,
    onRunVerification: () -> Unit,
    onDismiss: () -> Unit
) {
    val colors = FlightDeckTheme.colors
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RuntimeSheetShape,
        containerColor = colors.panel,
        tonalElevation = 0.dp,
        title = {
            Text(
                text = "Embedded runtime",
                style = MaterialTheme.typography.titleLarge,
                color = colors.textPrimary
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "Runs real checks on this device using the embedded Node.js, CPython 3.11, and JGit runtimes.",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textMuted
                )

                PrimaryButton(
                    text = if (isRunning) "Verifying on device..." else "Run verification checks",
                    icon = Icons.Filled.PlayArrow,
                    loading = isRunning,
                    enabled = !isRunning,
                    onClick = onRunVerification,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("runtime_verify_all_btn")
                )

                if (results.isNotEmpty()) {
                    LazyColumn(
                        modifier = Modifier.weight(1f, fill = false),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(results) { item ->
                            Panel(
                                elevated = true,
                                borderColor = if (item.supported) colors.success.copy(alpha = 0.45f) else colors.error.copy(alpha = 0.5f),
                                contentPadding = PaddingValues(12.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Icon(
                                            imageVector = if (item.supported) Icons.Filled.CheckCircle else AppIcons.ErrorOutline,
                                            contentDescription = null,
                                            tint = if (item.supported) colors.success else colors.error,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Text(
                                            text = "$ ${item.command}",
                                            style = CodeTextStyle,
                                            color = colors.textPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    Chip(
                                        label = "Exit ${item.exitCode}",
                                        variant = if (item.exitCode == 0) ChipVariant.Success else ChipVariant.Error
                                    )
                                }
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    text = item.output,
                                    style = CodeTextStyle,
                                    color = if (item.supported) colors.textPrimary else colors.error,
                                    maxLines = 4,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (item.note.isNotBlank()) {
                                    Spacer(Modifier.height(4.dp))
                                    Text(
                                        text = item.note,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = colors.textMuted
                                    )
                                }
                            }
                        }
                    }
                } else if (!isRunning) {
                    Text(
                        text = "On-device support:\n" +
                            "• Supported: node, npm (pure-JS & scripts), python 3.11, pip (pure-Python wheels), git (JGit), POSIX sh, background servers, and Live Preview.\n" +
                            "• Android limits: native C/Rust addons (esbuild, swc, sharp, numpy/torch) and desktop OpenJDK javac.",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textMuted
                    )
                }
            }
        },
        confirmButton = {
            SecondaryButton(text = "Close", onClick = onDismiss)
        }
    )
}

@Composable
fun EnvVarsEditorDialog(
    envVars: Map<String, String>,
    onAddOrUpdate: (String, String) -> Unit,
    onRemove: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val colors = FlightDeckTheme.colors
    var keyInput by remember { mutableStateOf("") }
    var valInput by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RuntimeSheetShape,
        containerColor = colors.panel,
        tonalElevation = 0.dp,
        title = {
            Text(
                text = "Environment variables",
                style = MaterialTheme.typography.titleLarge,
                color = colors.textPrimary
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 380.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "Shared with Node.js (process.env), Python (os.environ), npm scripts, and sh. Project .env files are also loaded automatically.",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textMuted
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = keyInput,
                        onValueChange = { keyInput = it },
                        label = { Text("Key") },
                        textStyle = MonoMetaTextStyle,
                        singleLine = true,
                        shape = RuntimeControlShape,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("env_key_input")
                    )
                    OutlinedTextField(
                        value = valInput,
                        onValueChange = { valInput = it },
                        label = { Text("Value") },
                        textStyle = MonoMetaTextStyle,
                        singleLine = true,
                        shape = RuntimeControlShape,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("env_value_input")
                    )
                    IconAction(
                        icon = Icons.Filled.Add,
                        tooltip = "Add variable",
                        selected = keyInput.isNotBlank(),
                        enabled = keyInput.isNotBlank(),
                        onClick = {
                            if (keyInput.isNotBlank()) {
                                onAddOrUpdate(keyInput.trim(), valInput)
                                keyInput = ""
                                valInput = ""
                            }
                        },
                        modifier = Modifier.testTag("env_add_btn")
                    )
                }

                HorizontalDivider(color = colors.hairline, thickness = 1.dp)

                if (envVars.isEmpty()) {
                    Text(
                        text = "No session variables set yet. You can also run export KEY=VALUE in Shell.",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textMuted
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier.weight(1f, fill = false),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        items(envVars.entries.toList(), key = { it.key }) { (k, v) ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = "$k=$v",
                                    style = CodeTextStyle,
                                    color = colors.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                IconAction(
                                    icon = AppIcons.DeleteOutline,
                                    tooltip = "Remove $k",
                                    destructive = true,
                                    onClick = { onRemove(k) }
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            PrimaryButton(text = "Done", onClick = onDismiss)
        }
    )
}

@Composable
fun ProcessLogsDialog(
    process: ManagedProcess,
    onOpenInPreview: (String) -> Unit,
    onStop: () -> Unit,
    onDismiss: () -> Unit
) {
    val colors = FlightDeckTheme.colors
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RuntimeSheetShape,
        containerColor = colors.panel,
        tonalElevation = 0.dp,
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "Process #${process.id} (${process.runtimeKind})",
                    style = MaterialTheme.typography.titleLarge,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                Chip(
                    label = when (process.status) {
                        ProcessStatus.RUNNING -> "Running"
                        ProcessStatus.STOPPED -> "Stopped"
                        ProcessStatus.EXITED -> "Exit ${process.exitCode ?: 0}"
                    },
                    variant = when (process.status) {
                        ProcessStatus.RUNNING -> ChipVariant.Success
                        ProcessStatus.STOPPED -> ChipVariant.Caution
                        ProcessStatus.EXITED -> if ((process.exitCode ?: 0) == 0) ChipVariant.Neutral else ChipVariant.Error
                    },
                    showDot = process.status == ProcessStatus.RUNNING
                )
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 360.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "$ ${process.command}",
                    style = CodeTextStyle,
                    color = colors.amber
                )
                if (!process.detectedUrl.isNullOrBlank() && process.status == ProcessStatus.RUNNING) {
                    PrimaryButton(
                        text = "Open ${process.detectedUrl} in preview",
                        icon = AppIcons.Public,
                        onClick = {
                            onOpenInPreview(process.detectedUrl)
                            onDismiss()
                        },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                Surface(
                    shape = RuntimeControlShape,
                    color = colors.canvas,
                    border = BorderStroke(1.dp, colors.hairline),
                    tonalElevation = 0.dp,
                    shadowElevation = 0.dp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                ) {
                    LazyColumn(
                        contentPadding = PaddingValues(10.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        items(process.logs) { line ->
                            Text(
                                text = line.text,
                                style = CodeTextStyle,
                                color = if (line.isError) colors.error else colors.textPrimary
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (process.status == ProcessStatus.RUNNING) {
                DestructiveButton(
                    text = "Stop process",
                    icon = AppIcons.Stop,
                    onClick = {
                        onStop()
                        onDismiss()
                    }
                )
            } else {
                PrimaryButton(text = "Close", onClick = onDismiss)
            }
        },
        dismissButton = {
            if (process.status == ProcessStatus.RUNNING) {
                SecondaryButton(text = "Close", onClick = onDismiss)
            }
        }
    )
}
